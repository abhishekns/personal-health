package com.abhishekns.personalhealth.core.backup

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.time.Clock
import java.time.Instant
import java.util.concurrent.CancellationException

class EncryptedRestoreService internal constructor(
    restoreCategories: Collection<ReleasedRestoreCategory<out com.abhishekns.personalhealth.core.model.RecordPayload>>,
    private val gateway: RestoreGateway,
    private val auditSink: RestoreAuditSink,
    private val clock: Clock,
    private val limits: BackupLimits,
    private val container: PhBackupContainer,
    private val stagingArea: BackupStagingArea,
) {
    private val categories = restoreCategories.associateBy { it.category.id }

    init {
        require(categories.size == restoreCategories.size) { "Duplicate restore category contract" }
        require(categories.isNotEmpty()) { "At least one restore category contract is required" }
    }

    constructor(
        restoreCategories: Collection<ReleasedRestoreCategory<out com.abhishekns.personalhealth.core.model.RecordPayload>>,
        gateway: RestoreGateway,
        auditSink: RestoreAuditSink,
        stagingArea: BackupStagingArea,
        clock: Clock = Clock.systemUTC(),
    ) : this(
        restoreCategories = restoreCategories,
        gateway = gateway,
        auditSink = auditSink,
        clock = clock,
        limits = BackupLimits(),
        container = PhBackupContainer.restore,
        stagingArea = stagingArea,
    )

    suspend fun preview(
        document: RestoreDocumentSelection,
        passphrase: MutableBackupPassphrase,
    ): RestorePreviewResult = when (document) {
        RestoreDocumentSelection.Cancelled -> passphrase.consume {
            failedPreview(
                reason = RestoreFailure.Cancelled,
                failureCode = RestoreAuditFailureCode.CANCELLED,
                occurredAt = clock.instant(),
                staged = null,
            )
        }
        is RestoreDocumentSelection.Selected -> previewSelected(document.document, passphrase)
    }

    fun recoverInterruptedRestore() {
        stagingArea.recover()
    }

    private suspend fun previewSelected(
        document: RestoreDocument,
        passphrase: MutableBackupPassphrase,
    ): RestorePreviewResult {
        val occurredAt = clock.instant()
        var staged: BackupStagedFile? = null
        return try {
            passphrase.consume { secret ->
                try {
                    stagingArea.recover()
                    staged = stagingArea.create()
                } catch (failure: Exception) {
                    return@consume failedPreview(
                        RestoreFailure.Storage(failure),
                        RestoreAuditFailureCode.STORAGE,
                        occurredAt,
                        staged,
                    )
                }
                val actualLength = try {
                    document.persistedLength()
                        ?: error("Selected document length is unavailable")
                } catch (failure: Exception) {
                    return@consume failedPreview(
                        RestoreFailure.DocumentUnreadable(failure),
                        RestoreAuditFailureCode.DOCUMENT_READ,
                        occurredAt,
                        staged,
                    )
                }
                val plaintextLength = try {
                    document.openInput().use { input ->
                        requireNotNull(staged).openOutput().use { output ->
                            container.decryptAndAuthenticate(
                                input = input,
                                actualLength = actualLength,
                                passphrase = secret,
                                output = output,
                            )
                        }
                    }
                } catch (failure: BackupAuthenticationException) {
                    return@consume failedPreview(
                        RestoreFailure.Authentication(failure),
                        RestoreAuditFailureCode.AUTHENTICATION,
                        occurredAt,
                        staged,
                    )
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: java.io.IOException) {
                    return@consume failedPreview(
                        RestoreFailure.DocumentUnreadable(failure),
                        RestoreAuditFailureCode.DOCUMENT_READ,
                        occurredAt,
                        staged,
                    )
                } catch (failure: Exception) {
                    return@consume failedPreview(
                        RestoreFailure.Validation(failure),
                        RestoreAuditFailureCode.SCHEMA_VALIDATION,
                        occurredAt,
                        staged,
                    )
                }
                val stagedPlaintext = requireNotNull(staged)
                if (stagedPlaintext.length() != plaintextLength) {
                    return@consume failedPreview(
                        RestoreFailure.Validation(
                            IllegalArgumentException("Staged plaintext length mismatch"),
                        ),
                        RestoreAuditFailureCode.SCHEMA_VALIDATION,
                        occurredAt,
                        staged,
                    )
                }
                val decoded = try {
                    stagedPlaintext.openInput().use { input ->
                        BackupPayloadCodec(limits).readRestore(
                            plaintext = input,
                            plaintextLength = plaintextLength,
                            restoreCategories = categories,
                        )
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    return@consume failedPreview(
                        RestoreFailure.Validation(failure),
                        RestoreAuditFailureCode.SCHEMA_VALIDATION,
                        occurredAt,
                        staged,
                    )
                }
                val inspection = try {
                    gateway.inspect(decoded.records)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    return@consume failedPreview(
                        RestoreFailure.Storage(failure),
                        RestoreAuditFailureCode.STORAGE,
                        occurredAt,
                        staged,
                        decoded.categories.mapTo(linkedSetOf()) { it.category },
                        decoded.records.size,
                        PhBackupContainer.VERSION,
                    )
                }
                staged = null
                RestorePreviewResult.Ready(
                    RestoreSession(
                        preview = RestorePreview(
                            containerVersion = PhBackupContainer.VERSION,
                            createdAt = decoded.createdAt,
                            categories = decoded.categories,
                            conflicts = inspection.conflicts,
                            identicalRecordCount = inspection.identicalRecordCount,
                        ),
                        records = decoded.records,
                        stagedPlaintext = stagedPlaintext,
                        gateway = gateway,
                        auditSink = auditSink,
                        clock = clock,
                    ),
                )
            }
        } catch (cancelled: CancellationException) {
            if (!cleanup(staged)) cancelled.addSuppressed(RestorePlaintextCleanupException())
            throw cancelled
        } catch (failure: Exception) {
            if (!cleanup(staged)) failure.addSuppressed(RestorePlaintextCleanupException())
            throw failure
        }
    }

    private suspend fun failedPreview(
        reason: RestoreFailure,
        failureCode: RestoreAuditFailureCode,
        occurredAt: Instant,
        staged: BackupStagedFile?,
        selectedCategories: Set<BackupCategoryId> = emptySet(),
        recordCount: Int? = null,
        containerVersion: Int? = null,
    ): RestorePreviewResult.Failure {
        val cleanupFailed = !cleanup(staged)
        val auditFailed = !appendFailureAudit(
            occurredAt,
            selectedCategories,
            recordCount,
            failureCode,
            containerVersion,
        )
        return RestorePreviewResult.Failure(reason, cleanupFailed, auditFailed)
    }

    private suspend fun appendFailureAudit(
        occurredAt: Instant,
        selectedCategories: Set<BackupCategoryId>,
        recordCount: Int?,
        failureCode: RestoreAuditFailureCode,
        containerVersion: Int?,
    ): Boolean =
        try {
            auditSink.append(
                RestoreAuditMetadata(
                    occurredAt = occurredAt,
                    result = BackupAuditResult.FAILURE,
                    containerVersion = containerVersion,
                    categories = selectedCategories,
                    recordCount = recordCount,
                    failureCode = failureCode,
                ),
            )
            true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }

    private suspend fun cleanup(staged: BackupStagedFile?): Boolean =
        withContext(NonCancellable) {
            if (staged == null) {
                true
            } else {
                try {
                    staged.delete()
                } catch (_: Exception) {
                    false
                }
            }
        }
}

class RestoreSession internal constructor(
    val preview: RestorePreview,
    private val records: List<RestoredBackupRecord>,
    private val stagedPlaintext: BackupStagedFile,
    private val gateway: RestoreGateway,
    private val auditSink: RestoreAuditSink,
    private val clock: Clock,
) : AutoCloseable {
    private var closed = false

    suspend fun confirm(confirmation: RestoreConfirmation): RestoreResult {
        check(!closed) { "Restore session is closed" }
        val restoredAt = clock.instant()
        try {
            val available = preview.categories.mapTo(linkedSetOf()) { it.category }
            val invalidSelection = when {
                confirmation.selectedCategories.isEmpty() -> RestoreFailure.NoCategoriesSelected
                !available.containsAll(confirmation.selectedCategories) ->
                    RestoreFailure.UnknownCategories(confirmation.selectedCategories - available)
                else -> null
            }

            suspend fun cancel(): RestoreResult {
                check(!closed) { "Restore session is closed" }
                val result = failed(
                    RestoreFailure.Cancelled,
                    RestoreAuditFailureCode.CANCELLED,
                    clock.instant(),
                )
                return result.copy(plaintextCleanupFailed = !cleanup())
            }
            val result = if (invalidSelection != null) {
                failed(invalidSelection, RestoreAuditFailureCode.SCHEMA_VALIDATION, restoredAt)
            } else {
                val selectedConflicts = preview.conflicts.filter {
                    records.any { record ->
                        record.category in confirmation.selectedCategories &&
                            record.record.recordId == it.incomingRecordId
                    }
                }
                val unresolved = selectedConflicts.filter {
                    it.incomingRecordId !in confirmation.conflictResolutions
                }
                when {
                    unresolved.isNotEmpty() -> failed(
                        RestoreFailure.ConflictResolutionRequired(unresolved),
                        RestoreAuditFailureCode.CONFLICT,
                        restoredAt,
                    )
                    selectedConflicts.any {
                        confirmation.conflictResolutions[it.incomingRecordId] ==
                            RestoreConflictResolution.CANCEL
                    } -> failed(
                        RestoreFailure.Cancelled,
                        RestoreAuditFailureCode.CANCELLED,
                        restoredAt,
                    )
                    else -> apply(confirmation, restoredAt)
                }
            }
            val cleanupFailed = !cleanup()
            return when (result) {
                is RestoreResult.Failure -> result.copy(plaintextCleanupFailed = cleanupFailed)
                is RestoreResult.Success -> result.copy(plaintextCleanupFailed = cleanupFailed)
            }
        } catch (cancelled: CancellationException) {
            if (!cleanup()) cancelled.addSuppressed(RestorePlaintextCleanupException())
            throw cancelled
        } catch (failure: Exception) {
            if (!cleanup()) failure.addSuppressed(RestorePlaintextCleanupException())
            throw failure
        }
    }

    override fun close() {
        if (!closed) {
            closed = true
            check(stagedPlaintext.delete()) { "Unable to remove restore staging" }
        }
    }

    private suspend fun apply(
        confirmation: RestoreConfirmation,
        restoredAt: Instant,
    ): RestoreResult {
        val selectedRecords = records.filter { it.category in confirmation.selectedCategories }
        return when (
            val result = gateway.apply(
                RestoreApplyCommand(
                    records = selectedRecords,
                    selectedCategories = confirmation.selectedCategories,
                    conflictResolutions = confirmation.conflictResolutions,
                    expectedConflicts = preview.conflicts.filter { conflict ->
                        selectedRecords.any {
                            it.record.recordId == conflict.incomingRecordId
                        }
                    },
                    restoredAt = restoredAt,
                    containerVersion = preview.containerVersion,
                ),
            )
        ) {
            is RestoreGatewayResult.Applied -> RestoreResult.Success(
                RestoreReceipt(
                    restoredAt = restoredAt,
                    containerVersion = preview.containerVersion,
                    categories = confirmation.selectedCategories,
                    insertedRecordCount = result.insertedRecordCount,
                    skippedRecordCount = result.skippedRecordCount,
                ),
            )
            is RestoreGatewayResult.ConflictsChanged -> failed(
                RestoreFailure.ConflictResolutionRequired(result.conflicts),
                RestoreAuditFailureCode.CONFLICT,
                restoredAt,
            )
            RestoreGatewayResult.InvalidConflictResolution -> failed(
                RestoreFailure.ConflictResolutionRequired(preview.conflicts),
                RestoreAuditFailureCode.CONFLICT,
                restoredAt,
            )
            is RestoreGatewayResult.InvalidRecords -> failed(
                RestoreFailure.Validation(result.cause),
                RestoreAuditFailureCode.SCHEMA_VALIDATION,
                restoredAt,
            )
            is RestoreGatewayResult.StorageFailure -> failed(
                RestoreFailure.Storage(result.cause),
                RestoreAuditFailureCode.STORAGE,
                restoredAt,
            )
            is RestoreGatewayResult.AuditFailure -> failed(
                RestoreFailure.AuditWrite(result.cause),
                RestoreAuditFailureCode.AUDIT,
                restoredAt,
            )
        }
    }

    private suspend fun failed(
        reason: RestoreFailure,
        failureCode: RestoreAuditFailureCode,
        occurredAt: Instant,
    ): RestoreResult.Failure {
        val selected = preview.categories.mapTo(linkedSetOf()) { it.category }
        val auditFailed = try {
            auditSink.append(
                RestoreAuditMetadata(
                    occurredAt = occurredAt,
                    result = BackupAuditResult.FAILURE,
                    containerVersion = preview.containerVersion,
                    categories = selected,
                    recordCount = records.size,
                    failureCode = failureCode,
                ),
            )
            false
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            true
        }
        return RestoreResult.Failure(reason, false, auditFailed)
    }

    private suspend fun cleanup(): Boolean =
        withContext(NonCancellable) {
            if (closed) {
                true
            } else {
                closed = true
                try {
                    stagedPlaintext.delete()
                } catch (_: Exception) {
                    false
                }
            }
        }
}

private class RestorePlaintextCleanupException :
    IllegalStateException("Restore plaintext staging could not be removed")
