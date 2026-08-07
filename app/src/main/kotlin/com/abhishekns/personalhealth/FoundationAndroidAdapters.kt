package com.abhishekns.personalhealth

import android.content.Context
import android.os.Build
import com.abhishekns.personalhealth.core.backup.AndroidRestoreStagingArea
import com.abhishekns.personalhealth.core.database.DatabaseInitialization
import com.abhishekns.personalhealth.core.database.EncryptedDatabaseBootstrap
import com.abhishekns.personalhealth.core.database.EncryptedDatabaseState
import com.abhishekns.personalhealth.core.database.StorageRecoveryReason
import com.abhishekns.personalhealth.core.database.WellnessDatabase
import com.abhishekns.personalhealth.core.foundation.ArtifactOperationResult
import com.abhishekns.personalhealth.core.foundation.DatabaseAccessStopper
import com.abhishekns.personalhealth.core.foundation.DeletionOperationState
import com.abhishekns.personalhealth.core.foundation.DeletionStateFailureReason
import com.abhishekns.personalhealth.core.foundation.DeletionStateStore
import com.abhishekns.personalhealth.core.foundation.EncryptedStorageGateway
import com.abhishekns.personalhealth.core.foundation.RestoreStagingRecovery
import com.abhishekns.personalhealth.core.foundation.SecurityCapabilityClass
import com.abhishekns.personalhealth.core.foundation.SensitiveArtifactCleaner
import com.abhishekns.personalhealth.core.foundation.SensitiveArtifactKind
import com.abhishekns.personalhealth.core.foundation.StagingRecoveryResult
import com.abhishekns.personalhealth.core.foundation.StorageInitialization
import com.abhishekns.personalhealth.core.foundation.StorageOpenResult
import com.abhishekns.personalhealth.core.foundation.StorageRecoveryCode
import com.abhishekns.personalhealth.core.security.AndroidDatabaseKeyManager
import com.abhishekns.personalhealth.core.security.CorruptEnvelopeReason
import com.abhishekns.personalhealth.core.security.KeySecurityLevel
import com.abhishekns.personalhealth.core.security.KeyUnavailableReason
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal class AndroidEncryptedStorageSession(
    private val bootstrap: EncryptedDatabaseBootstrap,
) : EncryptedStorageGateway, DatabaseAccessStopper {
    private val accessLock = Mutex()
    private var database: WellnessDatabase? = null
    private var readyState: StorageOpenResult.Ready? = null

    override suspend fun open(): StorageOpenResult = accessLock.withLock {
        readyState?.let { return@withLock it }
        when (val state = bootstrap.open()) {
            is EncryptedDatabaseState.Ready -> {
                database = state.database
                StorageOpenResult.Ready(
                    initialization = state.initialization.foundation(),
                    securityCapability = state.securityLevel.foundation(),
                ).also { readyState = it }
            }
            is EncryptedDatabaseState.RecoveryRequired ->
                StorageOpenResult.RecoveryRequired(state.reason.foundation())
        }
    }

    override suspend fun stopAccess(): ArtifactOperationResult = accessLock.withLock {
        database?.close()
        database = null
        readyState = null
        return ArtifactOperationResult.Removed
    }

    suspend fun aggregateRecordCount(): Long? = accessLock.withLock {
        database?.aggregateRecordCount()
    }

    suspend fun requireOpenDatabase(): WellnessDatabase = accessLock.withLock {
        checkNotNull(database) { "Encrypted storage is not ready" }
    }
}

internal class AndroidDeletionStateStore(
    context: Context,
) : DeletionStateStore {
    private val directory = File(context.noBackupFilesDir, CONTROL_DIRECTORY)
    private val stateFile = File(directory, STATE_FILE)
    private val stagingFile = File(directory, STAGING_FILE)

    override suspend fun read(): DeletionOperationState {
        if (!stateFile.exists()) return DeletionOperationState.NotStarted
        return try {
            val parts = stateFile.readText(Charsets.US_ASCII).trim().split(':')
            require(parts.size == 2) { "Invalid deletion control state" }
            val attempt = parts[1].toLong()
            require(attempt > 0) { "Invalid deletion attempt" }
            when (parts[0]) {
                "PENDING" -> DeletionOperationState.Pending(attempt)
                "COMPLETED" -> DeletionOperationState.Completed(attempt)
                "FAILED" -> DeletionOperationState.Failed(attempt)
                else -> throw IllegalArgumentException(
                    "Unsupported deletion control state",
                )
            }
        } catch (_: IllegalArgumentException) {
            DeletionOperationState.Failed(
                attempt = 0,
                reason = DeletionStateFailureReason.CONTROL_STATE_CORRUPT,
            )
        }
    }

    override suspend fun write(state: DeletionOperationState) {
        if (state == DeletionOperationState.NotStarted) {
            check(!stateFile.exists() || stateFile.delete())
            return
        }
        check(directory.isDirectory || (!directory.exists() && directory.mkdirs())) {
            "Unable to create deletion control storage"
        }
        val encoded = when (state) {
            DeletionOperationState.NotStarted -> error("Handled above")
            is DeletionOperationState.Pending -> "PENDING:${state.attempt}"
            is DeletionOperationState.Completed -> "COMPLETED:${state.attempt}"
            is DeletionOperationState.Failed -> "FAILED:${state.attempt}"
        }
        FileOutputStream(stagingFile, false).use { output ->
            output.write(encoded.toByteArray(Charsets.US_ASCII))
            output.fd.sync()
        }
        Files.move(
            stagingFile.toPath(),
            stateFile.toPath(),
            StandardCopyOption.ATOMIC_MOVE,
            StandardCopyOption.REPLACE_EXISTING,
        )
    }

    private companion object {
        const val CONTROL_DIRECTORY = "deletion-control"
        const val STATE_FILE = "state.v1"
        const val STAGING_FILE = "state.staging"
    }
}

internal class AndroidFileArtifactCleaner(
    override val kind: SensitiveArtifactKind,
    private val roots: List<File>,
) : SensitiveArtifactCleaner {
    override suspend fun remove(): ArtifactOperationResult =
        if (roots.all(::removeRoot) && roots.none(File::exists)) {
            ArtifactOperationResult.Removed
        } else {
            ArtifactOperationResult.NotRemoved
        }

    override suspend fun isPresent(): Boolean = roots.any(File::exists)

    private fun removeRoot(root: File): Boolean {
        if (!root.exists()) return true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            Files.isSymbolicLink(root.toPath())
        ) {
            return root.delete()
        }
        if (root.isDirectory) {
            val children = root.listFiles() ?: return root.delete()
            children.forEach { child ->
                if (!removeRoot(child)) return false
            }
        }
        return root.delete()
    }
}

internal class AndroidKeyEnvelopeCleaner(
    private val keyManager: AndroidDatabaseKeyManager,
) : SensitiveArtifactCleaner {
    override val kind = SensitiveArtifactKind.WRAPPED_DATABASE_KEY

    override suspend fun remove(): ArtifactOperationResult =
        keyManager.removeWrappedKeyEnvelopeArtifacts().result()

    override suspend fun isPresent(): Boolean =
        keyManager.hasWrappedKeyEnvelopeArtifacts()
}

internal class AndroidWrappingKeyCleaner(
    private val keyManager: AndroidDatabaseKeyManager,
) : SensitiveArtifactCleaner {
    override val kind = SensitiveArtifactKind.KEYSTORE_WRAPPING_KEY

    override suspend fun remove(): ArtifactOperationResult =
        keyManager.removeWrappingKey().result()

    override suspend fun isPresent(): Boolean = keyManager.hasWrappingKey()
}

internal class AndroidRestoreStagingRecovery(
    private val stagingArea: AndroidRestoreStagingArea,
) : RestoreStagingRecovery {
    override suspend fun recover(): StagingRecoveryResult =
        try {
            stagingArea.recover()
            StagingRecoveryResult.Clean
        } catch (_: Exception) {
            StagingRecoveryResult.CleanupFailed
        }
}

internal object AndroidOwnedArtifactCleaners {
    fun create(
        context: Context,
        keyManager: AndroidDatabaseKeyManager,
    ): List<SensitiveArtifactCleaner> {
        val database = context.getDatabasePath("personal-health.db")
        val dataDirectory = File(context.applicationInfo.dataDir)
        return listOf(
            AndroidFileArtifactCleaner(
                SensitiveArtifactKind.DATABASE,
                listOf(database),
            ),
            AndroidFileArtifactCleaner(
                SensitiveArtifactKind.DATABASE_JOURNALS,
                listOf(
                    File(database.path + "-wal"),
                    File(database.path + "-shm"),
                    File(database.path + "-journal"),
                ),
            ),
            AndroidFileArtifactCleaner(
                SensitiveArtifactKind.BACKUP_STAGING,
                listOf(File(context.noBackupFilesDir, "backup-staging")),
            ),
            AndroidFileArtifactCleaner(
                SensitiveArtifactKind.RESTORE_STAGING,
                listOf(File(context.noBackupFilesDir, "restore-staging")),
            ),
            AndroidFileArtifactCleaner(
                SensitiveArtifactKind.SENSITIVE_PREFERENCES,
                listOf(File(dataDirectory, "shared_prefs")),
            ),
            AndroidFileArtifactCleaner(
                SensitiveArtifactKind.SENSITIVE_FILES,
                listOf(context.filesDir),
            ),
            AndroidFileArtifactCleaner(
                SensitiveArtifactKind.SENSITIVE_CACHE,
                listOf(context.cacheDir, context.codeCacheDir),
            ),
            AndroidKeyEnvelopeCleaner(keyManager),
            AndroidWrappingKeyCleaner(keyManager),
        )
    }
}

private fun Boolean.result(): ArtifactOperationResult =
    if (this) ArtifactOperationResult.Removed else ArtifactOperationResult.NotRemoved

private fun DatabaseInitialization.foundation(): StorageInitialization = when (this) {
    DatabaseInitialization.FIRST_USE -> StorageInitialization.FIRST_USE
    DatabaseInitialization.EXISTING -> StorageInitialization.EXISTING
}

private fun KeySecurityLevel.foundation(): SecurityCapabilityClass = when (this) {
    KeySecurityLevel.STRONGBOX -> SecurityCapabilityClass.STRONGBOX
    KeySecurityLevel.TRUSTED_ENVIRONMENT -> SecurityCapabilityClass.TRUSTED_HARDWARE
    KeySecurityLevel.HARDWARE_BACKED -> SecurityCapabilityClass.HARDWARE_BACKED
    KeySecurityLevel.SOFTWARE -> SecurityCapabilityClass.SOFTWARE
    KeySecurityLevel.UNKNOWN -> SecurityCapabilityClass.UNKNOWN
}

private fun StorageRecoveryReason.foundation(): StorageRecoveryCode = when (this) {
    is StorageRecoveryReason.KeyUnavailable -> reason.foundation()
    is StorageRecoveryReason.CorruptEnvelope -> reason.foundation()
    StorageRecoveryReason.DatabaseUnreadable -> StorageRecoveryCode.DATABASE_UNREADABLE
    StorageRecoveryReason.DatabaseMissing -> StorageRecoveryCode.DATABASE_MISSING
    StorageRecoveryReason.UnexpectedDatabaseArtifacts ->
        StorageRecoveryCode.UNEXPECTED_DATABASE_ARTIFACTS
    StorageRecoveryReason.MigrationOrSchemaInvalid ->
        StorageRecoveryCode.MIGRATION_OR_SCHEMA_INVALID
    StorageRecoveryReason.NativeCipherUnavailable ->
        StorageRecoveryCode.NATIVE_CIPHER_UNAVAILABLE
}

private fun KeyUnavailableReason.foundation(): StorageRecoveryCode = when (this) {
    KeyUnavailableReason.WRAPPING_KEY_MISSING -> StorageRecoveryCode.WRAPPING_KEY_MISSING
    KeyUnavailableReason.WRAPPED_KEY_ENVELOPE_MISSING ->
        StorageRecoveryCode.KEY_ENVELOPE_MISSING
    KeyUnavailableReason.WRAPPING_KEY_INVALIDATED ->
        StorageRecoveryCode.WRAPPING_KEY_INVALIDATED
    KeyUnavailableReason.KEYSTORE_UNAVAILABLE -> StorageRecoveryCode.KEYSTORE_UNAVAILABLE
    KeyUnavailableReason.STORAGE_UNAVAILABLE ->
        StorageRecoveryCode.KEY_STORAGE_UNAVAILABLE
}

private fun CorruptEnvelopeReason.foundation(): StorageRecoveryCode = when (this) {
    CorruptEnvelopeReason.INVALID_FORMAT -> StorageRecoveryCode.KEY_ENVELOPE_INVALID
    CorruptEnvelopeReason.UNSUPPORTED_VERSION ->
        StorageRecoveryCode.KEY_ENVELOPE_UNSUPPORTED
    CorruptEnvelopeReason.AUTHENTICATION_FAILED ->
        StorageRecoveryCode.KEY_ENVELOPE_AUTHENTICATION_FAILED
}
