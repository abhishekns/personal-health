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
    ): BackupResult = passphrase.consume { secret ->
        if (document == BackupDocumentSelection.Cancelled) {
            return@consume BackupResult.Failure(BackupFailure.Cancelled, false)
        }
        val selectedDocument = (document as BackupDocumentSelection.Selected).document
        validateSelection(selected)?.let {
            return@consume BackupResult.Failure(it, false)
        }
        val createdAt = clock.instant()
        val payload = try {
            val snapshots = snapshotSource.snapshot(selected)
            requireSnapshotMatches(selected, snapshots)
            BackupPayloadCodec(limits).prepare(snapshots, createdAt, appVersion)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            return@consume failed(
                failure = BackupFailure.Serialization(failure),
                failureCode = BackupAuditFailureCode.SERIALIZATION,
                occurredAt = createdAt,
                selected = selected,
            )
        }

        val receipt = try {
            selectedDocument.openOutput().use { output ->
                container.encrypt(payload.zipLength, secret, output) { encrypted ->
                    BackupPayloadCodec(limits).write(payload, encrypted)
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            return@consume failed(
                failure = BackupFailure.DocumentWrite(failure),
                failureCode = BackupAuditFailureCode.DOCUMENT_WRITE,
                occurredAt = createdAt,
                selected = selected,
                recordCount = payload.recordCount(),
                document = selectedDocument,
            )
        }

        val providerLength = try {
            selectedDocument.persistedLength()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            return@consume failed(
                failure = BackupFailure.PersistedDocumentUnreadable(failure),
                failureCode = BackupAuditFailureCode.PERSISTED_READ,
                occurredAt = createdAt,
                selected = selected,
                recordCount = payload.recordCount(),
                document = selectedDocument,
            )
        }
        if (providerLength != null && providerLength != receipt.containerLength) {
            return@consume failed(
                failure = BackupFailure.PersistedLengthMismatch(
                    receipt.containerLength,
                    providerLength,
                ),
                failureCode = BackupAuditFailureCode.PERSISTED_LENGTH,
                occurredAt = createdAt,
                selected = selected,
                recordCount = payload.recordCount(),
                document = selectedDocument,
            )
        }

        val plaintext = try {
            selectedDocument.openInput().use { input ->
                container.decryptAndAuthenticate(
                    input,
                    providerLength ?: receipt.containerLength,
                    secret,
                    receipt.parameters,
                )
            }
        } catch (failure: BackupAuthenticationException) {
            return@consume failed(
                failure = BackupFailure.PersistedAuthentication(failure),
                failureCode = BackupAuditFailureCode.AUTHENTICATION,
                occurredAt = createdAt,
                selected = selected,
                recordCount = payload.recordCount(),
                document = selectedDocument,
            )
        } catch (failure: IOException) {
            return@consume failed(
                failure = BackupFailure.PersistedDocumentUnreadable(failure),
                failureCode = BackupAuditFailureCode.PERSISTED_READ,
                occurredAt = createdAt,
                selected = selected,
                recordCount = payload.recordCount(),
                document = selectedDocument,
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            return@consume failed(
                failure = BackupFailure.PersistedValidation(failure),
                failureCode = BackupAuditFailureCode.SCHEMA_VALIDATION,
                occurredAt = createdAt,
                selected = selected,
                recordCount = payload.recordCount(),
                document = selectedDocument,
            )
        }

        val validationFailure = try {
            BackupPayloadCodec(limits).verify(plaintext, payload.selectedCategories)
            null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            failure
        } finally {
            plaintext.fill(0)
        }
        if (validationFailure != null) {
            return@consume failed(
                failure = BackupFailure.PersistedValidation(validationFailure),
                failureCode = BackupAuditFailureCode.SCHEMA_VALIDATION,
                occurredAt = createdAt,
                selected = selected,
                recordCount = payload.recordCount(),
                document = selectedDocument,
            )
        }

        val metadata = BackupAuditMetadata(
            occurredAt = createdAt,
            result = BackupAuditResult.SUCCESS,
            containerVersion = PhBackupContainer.VERSION,
            categories = selected.toSet(),
            recordCount = payload.recordCount(),
            failureCode = null,
        )
        try {
            auditSink.append(metadata)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            return@consume BackupResult.Failure(
                BackupFailure.AuditWrite(failure),
                unverifiedArtifactMayRemain = true,
            )
        }
        BackupResult.Success(
            BackupReceipt(
                createdAt = createdAt,
                containerVersion = PhBackupContainer.VERSION,
                categories = selected.toSet(),
                recordCount = requireNotNull(metadata.recordCount),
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

    private suspend fun failed(
        failure: BackupFailure,
        failureCode: BackupAuditFailureCode,
        occurredAt: java.time.Instant,
        selected: Set<BackupCategoryId>,
        recordCount: Int? = null,
        document: BackupDocument? = null,
    ): BackupResult.Failure {
        val deleted = if (document == null) {
            true
        } else {
            try {
                document.delete()
            } catch (_: Exception) {
                false
            }
        }
        val auditFailed = try {
            auditSink.append(
                BackupAuditMetadata(
                    occurredAt = occurredAt,
                    result = BackupAuditResult.FAILURE,
                    containerVersion = PhBackupContainer.VERSION,
                    categories = selected.toSet(),
                    recordCount = recordCount,
                    failureCode = failureCode,
                ),
            )
            false
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            true
        }
        return BackupResult.Failure(
            failure,
            unverifiedArtifactMayRemain = !deleted,
            failureAuditWriteFailed = auditFailed,
        )
    }

    private fun PreparedBackupPayload.recordCount(): Int =
        selectedCategories.values.sumOf { it.recordCount }
}
