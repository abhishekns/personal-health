package com.abhishekns.personalhealth.core.backup

import java.io.IOException
import java.time.Clock
import java.util.concurrent.CancellationException

class EncryptedBackupService internal constructor(
    private val knownCategories: Set<BackupCategoryId>,
    private val snapshotSource: BackupSnapshotSource,
    private val auditSink: BackupAuditSink,
    private val appVersion: String,
    private val clock: Clock,
    private val limits: BackupLimits,
    private val container: PhBackupContainer,
) {
    constructor(
        knownCategories: Set<BackupCategoryId>,
        snapshotSource: BackupSnapshotSource,
        auditSink: BackupAuditSink,
        appVersion: String,
        clock: Clock = Clock.systemUTC(),
    ) : this(
        knownCategories,
        snapshotSource,
        auditSink,
        appVersion,
        clock,
        BackupLimits(),
        PhBackupContainer.production,
    )

    suspend fun preview(selected: Set<BackupCategoryId>): BackupPreview {
        validateSelection(selected)?.let { throw IllegalArgumentException(it.toString()) }
        val snapshots = snapshotSource.snapshot(selected)
        requireSnapshotMatches(selected, snapshots)
        return BackupPreview(snapshots.associate { it.category.id to it.records.size })
    }

    suspend fun create(
        selected: Set<BackupCategoryId>,
        passphrase: MutableBackupPassphrase,
        document: BackupDocumentSelection,
    ): BackupResult = passphrase.use { secret ->
        if (document == BackupDocumentSelection.Cancelled) {
            return@use BackupResult.Failure(BackupFailure.Cancelled, false)
        }
        val selectedDocument = (document as BackupDocumentSelection.Selected).document
        validateSelection(selected)?.let {
            return@use BackupResult.Failure(it, false)
        }
        val createdAt = clock.instant()
        val payload = try {
            val snapshots = snapshotSource.snapshot(selected)
            requireSnapshotMatches(selected, snapshots)
            BackupPayloadCodec(limits).prepare(snapshots, createdAt, appVersion)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            return@use BackupResult.Failure(BackupFailure.Serialization(failure), false)
        }

        val receipt = try {
            selectedDocument.openOutput().use { output ->
                container.encrypt(payload.zipLength, secret.chars(), output) { encrypted ->
                    BackupPayloadCodec(limits).write(payload, encrypted)
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            return@use failedWithCleanup(
                selectedDocument,
                BackupFailure.DocumentWrite(failure),
            )
        }

        val providerLength = try {
            selectedDocument.persistedLength()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            return@use failedWithCleanup(
                selectedDocument,
                BackupFailure.PersistedDocumentUnreadable(failure),
            )
        }
        if (providerLength != null && providerLength != receipt.containerLength) {
            return@use failedWithCleanup(
                selectedDocument,
                BackupFailure.PersistedLengthMismatch(receipt.containerLength, providerLength),
            )
        }

        val plaintext = try {
            selectedDocument.openInput().use { input ->
                container.decryptAndAuthenticate(
                    input,
                    providerLength ?: receipt.containerLength,
                    secret.chars(),
                )
            }
        } catch (failure: BackupAuthenticationException) {
            return@use failedWithCleanup(
                selectedDocument,
                BackupFailure.PersistedAuthentication(failure),
            )
        } catch (failure: IOException) {
            return@use failedWithCleanup(
                selectedDocument,
                BackupFailure.PersistedDocumentUnreadable(failure),
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            return@use failedWithCleanup(
                selectedDocument,
                BackupFailure.PersistedValidation(failure),
            )
        }

        try {
            BackupPayloadCodec(limits).verify(plaintext, payload.selectedCategories)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            plaintext.fill(0)
            return@use failedWithCleanup(
                selectedDocument,
                BackupFailure.PersistedValidation(failure),
            )
        }
        plaintext.fill(0)

        val metadata = BackupAuditMetadata(
            occurredAt = createdAt,
            containerVersion = PhBackupContainer.VERSION,
            categories = selected.toSet(),
            recordCount = payload.selectedCategories.values.sumOf { it.recordCount },
        )
        try {
            auditSink.appendSuccessfulBackup(metadata)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            return@use BackupResult.Failure(
                BackupFailure.AuditWrite(failure),
                unverifiedArtifactMayRemain = true,
            )
        }
        BackupResult.Success(
            BackupReceipt(
                createdAt = createdAt,
                containerVersion = PhBackupContainer.VERSION,
                categories = selected.toSet(),
                recordCount = metadata.recordCount,
                persistedLength = receipt.containerLength,
            ),
        )
    }

    private fun validateSelection(selected: Set<BackupCategoryId>): BackupFailure? = when {
        selected.isEmpty() -> BackupFailure.NoCategoriesSelected
        !knownCategories.containsAll(selected) ->
            BackupFailure.UnknownCategories(selected - knownCategories)
        else -> null
    }

    private fun requireSnapshotMatches(
        selected: Set<BackupCategoryId>,
        snapshots: List<BackupCategorySnapshot>,
    ) {
        require(snapshots.map { it.category.id }.toSet() == selected) {
            "Snapshot categories did not match explicit selection"
        }
    }

    private fun failedWithCleanup(
        document: BackupDocument,
        failure: BackupFailure,
    ): BackupResult.Failure {
        val deleted = try {
            document.delete()
        } catch (_: Exception) {
            false
        }
        return BackupResult.Failure(failure, unverifiedArtifactMayRemain = !deleted)
    }
}
