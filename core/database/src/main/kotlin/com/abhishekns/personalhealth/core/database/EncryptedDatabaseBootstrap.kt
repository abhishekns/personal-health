package com.abhishekns.personalhealth.core.database

import android.content.Context
import android.database.sqlite.SQLiteException
import androidx.room.Room
import androidx.room.RoomDatabase
import com.abhishekns.personalhealth.core.security.CorruptEnvelopeReason
import com.abhishekns.personalhealth.core.security.DatabaseKeyManager
import com.abhishekns.personalhealth.core.security.DatabaseKeyMaterial
import com.abhishekns.personalhealth.core.security.DatabaseKeyState
import com.abhishekns.personalhealth.core.security.KeySecurityLevel
import com.abhishekns.personalhealth.core.security.KeyUnavailableReason
import net.zetetic.database.Logger
import net.zetetic.database.NoopTarget
import net.zetetic.database.sqlcipher.SQLiteConnection
import net.zetetic.database.sqlcipher.SQLiteDatabaseHook
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import java.io.File

class EncryptedDatabaseBootstrap(
    context: Context,
    private val keyManager: DatabaseKeyManager,
) {
    private val applicationContext = context.applicationContext

    fun open(): EncryptedDatabaseState = when (val keyState = keyManager.acquire()) {
        is DatabaseKeyState.FirstUse -> openDatabase(
            keyState.material,
            DatabaseInitialization.FIRST_USE,
            keyState.securityLevel,
        )
        is DatabaseKeyState.Available -> openDatabase(
            keyState.material,
            DatabaseInitialization.EXISTING,
            keyState.securityLevel,
        )
        is DatabaseKeyState.Unavailable -> EncryptedDatabaseState.RecoveryRequired(
            StorageRecoveryReason.KeyUnavailable(keyState.reason),
            keyState.cause,
        )
        is DatabaseKeyState.CorruptEnvelope ->
            EncryptedDatabaseState.RecoveryRequired(
                StorageRecoveryReason.CorruptEnvelope(keyState.reason),
                keyState.cause,
            )
    }

    private fun openDatabase(
        material: DatabaseKeyMaterial,
        initialization: DatabaseInitialization,
        securityLevel: KeySecurityLevel,
    ): EncryptedDatabaseState {
        var materialRetainedByDatabase = false
        try {
            val artifactFailure = DatabaseArtifactPolicy.validate(
                applicationContext.getDatabasePath(EncryptedDatabaseFactory.DATABASE_NAME),
                initialization,
            )
            if (artifactFailure != null) {
                return EncryptedDatabaseState.RecoveryRequired(artifactFailure)
            }

            val result = material.withBytes { databaseKey ->
                EncryptedDatabaseFactory.open(applicationContext, databaseKey)
            }
            return result.fold(
                onSuccess = { database ->
                    database.retainKeyMaterial(material)
                    materialRetainedByDatabase = true
                    EncryptedDatabaseState.Ready(
                        database,
                        initialization,
                        securityLevel,
                    )
                },
                onFailure = { failure ->
                    EncryptedDatabaseState.RecoveryRequired(
                        failure.reason,
                        failure.cause,
                    )
                },
            )
        } finally {
            if (!materialRetainedByDatabase) {
                material.close()
            }
        }
    }
}

sealed interface EncryptedDatabaseState {
    data class Ready(
        val database: WellnessDatabase,
        val initialization: DatabaseInitialization,
        val securityLevel: KeySecurityLevel,
    ) : EncryptedDatabaseState

    data class RecoveryRequired(
        val reason: StorageRecoveryReason,
        val cause: Throwable? = null,
    ) : EncryptedDatabaseState
}

enum class DatabaseInitialization {
    FIRST_USE,
    EXISTING,
}

sealed interface StorageRecoveryReason {
    data class KeyUnavailable(
        val reason: KeyUnavailableReason,
    ) : StorageRecoveryReason

    data class CorruptEnvelope(
        val reason: CorruptEnvelopeReason,
    ) : StorageRecoveryReason

    data object DatabaseUnreadable : StorageRecoveryReason

    data object DatabaseMissing : StorageRecoveryReason

    data object UnexpectedDatabaseArtifacts : StorageRecoveryReason

    data object MigrationOrSchemaInvalid : StorageRecoveryReason

    data object NativeCipherUnavailable : StorageRecoveryReason
}

internal data class DatabaseOpenFailure(
    val reason: StorageRecoveryReason,
    val cause: Throwable,
)

internal object DatabaseArtifactPolicy {
    fun validate(
        databaseFile: File,
        initialization: DatabaseInitialization,
    ): StorageRecoveryReason? {
        val auxiliaryFiles = listOf(
            File(databaseFile.path + "-wal"),
            File(databaseFile.path + "-shm"),
            File(databaseFile.path + "-journal"),
        )
        return when (initialization) {
            DatabaseInitialization.FIRST_USE ->
                if (databaseFile.exists() || auxiliaryFiles.any(File::exists)) {
                    StorageRecoveryReason.UnexpectedDatabaseArtifacts
                } else {
                    null
                }
            DatabaseInitialization.EXISTING ->
                if (databaseFile.isFile && databaseFile.length() > 0L) {
                    null
                } else {
                    StorageRecoveryReason.DatabaseMissing
                }
        }
    }
}

internal object EncryptedDatabaseFactory {
    internal const val DATABASE_NAME = "personal-health.db"

    fun open(
        context: Context,
        databaseKey: ByteArray,
    ): Result<WellnessDatabase, DatabaseOpenFailure> {
        try {
            System.loadLibrary("sqlcipher")
        } catch (error: UnsatisfiedLinkError) {
            return Result.failure(
                DatabaseOpenFailure(
                    StorageRecoveryReason.NativeCipherUnavailable,
                    error,
                ),
            )
        }

        Logger.setTarget(NoopTarget())
        val factory = SupportOpenHelperFactory(
            databaseKey,
            CipherLoggingDisabledHook,
            true,
        )
        val database = Room.databaseBuilder(
            context,
            WellnessDatabase::class.java,
            context.getDatabasePath(DATABASE_NAME).absolutePath,
        )
            .openHelperFactory(factory)
            .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
            .addMigrations(*WellnessDatabase.ALL_MIGRATIONS)
            .addCallback(WellnessDatabase.SCHEMA_CALLBACK)
            .build()

        return try {
            database.openHelper.writableDatabase
            Result.success(database)
        } catch (error: MigrationOrSchemaException) {
            database.close()
            Result.failure(
                DatabaseOpenFailure(
                    StorageRecoveryReason.MigrationOrSchemaInvalid,
                    error,
                ),
            )
        } catch (error: SQLiteException) {
            database.close()
            Result.failure(
                DatabaseOpenFailure(StorageRecoveryReason.DatabaseUnreadable, error),
            )
        } catch (error: IllegalStateException) {
            database.close()
            Result.failure(DatabaseOpenFailure(classifyOpenFailure(error), error))
        }
    }

    private object CipherLoggingDisabledHook : SQLiteDatabaseHook {
        override fun preKey(connection: SQLiteConnection) = Unit

        override fun postKey(connection: SQLiteConnection) {
            connection.executeRaw("PRAGMA cipher_log = NONE", null, null)
            connection.executeRaw("PRAGMA secure_delete = ON", null, null)
        }
    }
}

internal class MigrationOrSchemaException(
    cause: Throwable,
) : IllegalStateException("Database migration or schema validation failed", cause)

internal fun classifyOpenFailure(error: RuntimeException): StorageRecoveryReason =
    when (error) {
        is MigrationOrSchemaException -> StorageRecoveryReason.MigrationOrSchemaInvalid
        is SQLiteException -> StorageRecoveryReason.DatabaseUnreadable
        is IllegalStateException -> StorageRecoveryReason.MigrationOrSchemaInvalid
        else -> throw error
    }

internal sealed interface Result<out T, out E> {
    data class Success<T>(val value: T) : Result<T, Nothing>

    data class Failure<E>(val error: E) : Result<Nothing, E>

    fun <R> fold(onSuccess: (T) -> R, onFailure: (E) -> R): R = when (this) {
        is Success -> onSuccess(value)
        is Failure -> onFailure(error)
    }

    companion object {
        fun <T> success(value: T): Result<T, Nothing> = Success(value)

        fun <E> failure(error: E): Result<Nothing, E> = Failure(error)
    }
}
