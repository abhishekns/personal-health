package com.abhishekns.personalhealth.core.backup

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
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
    private val stagingArea: BackupStagingArea,
) {
    constructor(
        knownCategories: Set<BackupCategoryId>,
        snapshotSource: BackupSnapshotSource,
        auditSink: BackupAuditSink,
        appVersion: String,
        stagingArea: BackupStagingArea,
        clock: Clock = Clock.systemUTC(),
    ) : this(
        knownCategories,
        snapshotSource,
        auditSink,
        appVersion,
        clock,
        BackupLimits(),
        PhBackupContainer.production,
        stagingArea,
    )

    suspend fun preview(selected: Set<BackupCategoryId>): BackupPreview {
        validateSelection(selected)?.let { throw IllegalArgumentException(it.toString()) }
        val counts = linkedMapOf<BackupCategoryId, Int>()
        snapshotSource.snapshot(selected) { snapshot ->
            require(snapshot.category.id in selected && counts.put(snapshot.category.id, snapshot.records.size) == null) {
                "Snapshot categories did not match explicit selection"
            }
        }
        require(counts.keys == selected) { "Snapshot categories did not match explicit selection" }
        return BackupPreview(counts)
    }

    suspend fun create(
        selected: Set<BackupCategoryId>,
        passphrase: MutableBackupPassphrase,
        document: BackupDocumentSelection,
    ): BackupResult = when (document) {
        BackupDocumentSelection.Cancelled -> passphrase.consume {
            BackupResult.Failure(BackupFailure.Cancelled, false)
        }
        is BackupDocumentSelection.Selected ->
            createWithSelectedDocument(selected, passphrase, document.document)
    }

    private suspend fun createWithSelectedDocument(
        selected: Set<BackupCategoryId>,
        passphrase: MutableBackupPassphrase,
        selectedDocument: BackupDocument,
    ): BackupResult =
        try {
            val result = passphrase.consume { secret ->
                createSelected(selected, secret, selectedDocument)
            }
            if (result is BackupResult.Failure) {
                result.copy(unverifiedArtifactMayRemain = !cleanupDocument(selectedDocument))
            } else {
                result
            }
        } catch (cancelled: CancellationException) {
            if (!cleanupDocument(selectedDocument)) {
                cancelled.addSuppressed(BackupArtifactCleanupException())
            }
            throw cancelled
        } catch (failure: Exception) {
            if (!cleanupDocument(selectedDocument)) {
                failure.addSuppressed(BackupArtifactCleanupException())
            }
            throw failure
        }

    private suspend fun createSelected(
        selected: Set<BackupCategoryId>,
        secret: CharArray,
        selectedDocument: BackupDocument,
    ): BackupResult {
        validateSelection(selected)?.let { return BackupResult.Failure(it, false) }
        val createdAt = clock.instant()
        val codec = BackupPayloadCodec(limits)
        val payload = try {
            stagingArea.recover()
            val preparation = codec.preparation(stagingArea, createdAt, appVersion)
            var completed: PreparedBackupPayload? = null
            try {
                val seen = linkedSetOf<BackupCategoryId>()
                snapshotSource.snapshot(selected) { snapshot ->
                    require(snapshot.category.id in selected && seen.add(snapshot.category.id)) {
                        "Snapshot categories did not match explicit selection"
                    }
                    preparation.add(snapshot)
                }
                require(seen == selected) { "Snapshot categories did not match explicit selection" }
                preparation.finish().also { completed = it }
            } finally {
                try {
                    preparation.close()
                } catch (failure: Exception) {
                    completed?.delete()
                    throw failure
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            return failed(
                failure = BackupFailure.Serialization(failure),
                failureCode = BackupAuditFailureCode.SERIALIZATION,
                occurredAt = createdAt,
                selected = selected,
            )
        }

        try {
            val receipt = try {
                selectedDocument.openOutput().use { output ->
                    container.encrypt(payload.zipLength, secret, output) { encrypted ->
                        payload.openInput().use { staged ->
                            staged.copyTo(encrypted, STREAM_BUFFER_BYTES)
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                return failed(
                    failure = BackupFailure.DocumentWrite(failure),
                    failureCode = BackupAuditFailureCode.DOCUMENT_WRITE,
                    occurredAt = createdAt,
                    selected = selected,
                    recordCount = payload.recordCount(),
                )
            }

            val providerLength = try {
                selectedDocument.persistedLength()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                return failed(
                    failure = BackupFailure.PersistedDocumentUnreadable(failure),
                    failureCode = BackupAuditFailureCode.PERSISTED_READ,
                    occurredAt = createdAt,
                    selected = selected,
                    recordCount = payload.recordCount(),
                )
            }
            if (providerLength != null && providerLength != receipt.containerLength) {
                return failed(
                    failure = BackupFailure.PersistedLengthMismatch(
                        receipt.containerLength,
                        providerLength,
                    ),
                    failureCode = BackupAuditFailureCode.PERSISTED_LENGTH,
                    occurredAt = createdAt,
                    selected = selected,
                    recordCount = payload.recordCount(),
                )
            }

            val verifiedPlaintext = try {
                stagingArea.create()
            } catch (failure: Exception) {
                return failed(
                    failure = BackupFailure.PersistedDocumentUnreadable(failure),
                    failureCode = BackupAuditFailureCode.PERSISTED_READ,
                    occurredAt = createdAt,
                    selected = selected,
                    recordCount = payload.recordCount(),
                )
            }
            try {
                try {
                    val plaintextLength = selectedDocument.openInput().use { input ->
                        verifiedPlaintext.openOutput().use { output ->
                            container.decryptAndAuthenticate(
                                input,
                                providerLength ?: receipt.containerLength,
                                secret,
                                output,
                                receipt.parameters,
                            )
                        }
                    }
                    require(verifiedPlaintext.length() == plaintextLength) {
                        "Staged plaintext length mismatch"
                    }
                    verifiedPlaintext.openInput().use { input ->
                        codec.verify(input, plaintextLength, payload.selectedCategories)
                    }
                } catch (failure: BackupAuthenticationException) {
                    return failed(
                        failure = BackupFailure.PersistedAuthentication(failure),
                        failureCode = BackupAuditFailureCode.AUTHENTICATION,
                        occurredAt = createdAt,
                        selected = selected,
                        recordCount = payload.recordCount(),
                    )
                } catch (failure: IOException) {
                    return failed(
                        failure = BackupFailure.PersistedDocumentUnreadable(failure),
                        failureCode = BackupAuditFailureCode.PERSISTED_READ,
                        occurredAt = createdAt,
                        selected = selected,
                        recordCount = payload.recordCount(),
                    )
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    return failed(
                        failure = BackupFailure.PersistedValidation(failure),
                        failureCode = BackupAuditFailureCode.SCHEMA_VALIDATION,
                        occurredAt = createdAt,
                        selected = selected,
                        recordCount = payload.recordCount(),
                    )
                }
            } finally {
                require(verifiedPlaintext.delete()) { "Unable to remove verification staging" }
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
                return BackupResult.Failure(
                    BackupFailure.AuditWrite(failure),
                    unverifiedArtifactMayRemain = false,
                )
            }
            return BackupResult.Success(
                BackupReceipt(
                    createdAt = createdAt,
                    containerVersion = PhBackupContainer.VERSION,
                    categories = selected.toSet(),
                    recordCount = requireNotNull(metadata.recordCount),
                    persistedLength = receipt.containerLength,
                ),
            )
        } finally {
            require(payload.delete()) { "Unable to remove ZIP staging" }
        }
    }

    private fun validateSelection(selected: Set<BackupCategoryId>): BackupFailure? = when {
        selected.isEmpty() -> BackupFailure.NoCategoriesSelected
        !knownCategories.containsAll(selected) ->
            BackupFailure.UnknownCategories(selected - knownCategories)
        else -> null
    }

    private suspend fun failed(
        failure: BackupFailure,
        failureCode: BackupAuditFailureCode,
        occurredAt: java.time.Instant,
        selected: Set<BackupCategoryId>,
        recordCount: Int? = null,
    ): BackupResult.Failure {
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
            unverifiedArtifactMayRemain = false,
            failureAuditWriteFailed = auditFailed,
        )
    }

    private suspend fun cleanupDocument(document: BackupDocument): Boolean =
        withContext(NonCancellable) {
            try {
                document.delete()
            } catch (_: Exception) {
                false
            }
        }

    private fun PreparedBackupPayload.recordCount(): Int =
        selectedCategories.values.sumOf { it.recordCount }

    private companion object {
        const val STREAM_BUFFER_BYTES = 8 * 1024
    }
}

private class BackupArtifactCleanupException :
    IllegalStateException("Unverified backup artifact could not be removed")
