package com.abhishekns.personalhealth.core.database

import android.database.sqlite.SQLiteBindOrColumnIndexOutOfRangeException
import android.database.sqlite.SQLiteDatatypeMismatchException
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteMisuseException
import androidx.room.withTransaction
import com.abhishekns.personalhealth.core.data.ChangeRecordStatusCommand
import com.abhishekns.personalhealth.core.data.ChangeRecordStatusResult
import com.abhishekns.personalhealth.core.data.CorrectRecordCommand
import com.abhishekns.personalhealth.core.data.CorrectRecordResult
import com.abhishekns.personalhealth.core.data.CreateRecordResult
import com.abhishekns.personalhealth.core.data.DeleteRecordCommand
import com.abhishekns.personalhealth.core.data.DeleteRecordResult
import com.abhishekns.personalhealth.core.data.ExpectedRecordVersion
import com.abhishekns.personalhealth.core.data.PersistenceConflict
import com.abhishekns.personalhealth.core.data.PersistenceFailure
import com.abhishekns.personalhealth.core.data.RecordPayloadCodec
import com.abhishekns.personalhealth.core.data.RecordQuery
import com.abhishekns.personalhealth.core.data.SecureCleanupResult
import com.abhishekns.personalhealth.core.data.WellnessRecordRepository
import com.abhishekns.personalhealth.core.domain.CommonRecordValidator
import com.abhishekns.personalhealth.core.domain.CorrectionError
import com.abhishekns.personalhealth.core.domain.CorrectionOutcome
import com.abhishekns.personalhealth.core.domain.CorrectionPolicy
import com.abhishekns.personalhealth.core.domain.CreateRecordCommand
import com.abhishekns.personalhealth.core.domain.CreateWellnessRecord
import com.abhishekns.personalhealth.core.domain.RecordStatusPolicy
import com.abhishekns.personalhealth.core.domain.StatusTransitionError
import com.abhishekns.personalhealth.core.domain.StatusTransitionOutcome
import com.abhishekns.personalhealth.core.model.RecordId
import com.abhishekns.personalhealth.core.model.RecordPayload
import com.abhishekns.personalhealth.core.model.RecordStatus
import com.abhishekns.personalhealth.core.model.RecordType
import com.abhishekns.personalhealth.core.model.SchemaVersion
import com.abhishekns.personalhealth.core.model.ValidationOutcome
import com.abhishekns.personalhealth.core.model.WellnessRecord
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.util.UUID

fun interface AuditEventIdGenerator {
    fun generate(): String
}

object RandomAuditEventIdGenerator : AuditEventIdGenerator {
    override fun generate(): String = UUID.randomUUID().toString()
}

fun interface DeletionFinalizer {
    suspend fun finalizeDeletion(database: WellnessDatabase): Boolean
}

object TruncateWalDeletionFinalizer : DeletionFinalizer {
    override suspend fun finalizeDeletion(database: WellnessDatabase): Boolean =
        withContext(Dispatchers.IO) {
            database.openHelper.writableDatabase.query("PRAGMA wal_checkpoint(TRUNCATE)").use {
                check(it.moveToFirst())
                it.getInt(0) == 0
            }
        }
}

fun interface CleanupTimeSource {
    fun now(): Instant
}

object SystemCleanupTimeSource : CleanupTimeSource {
    override fun now(): Instant = Instant.now()
}

class RoomWellnessRecordRepository<P : RecordPayload>(
    private val database: WellnessDatabase,
    private val recordType: RecordType,
    private val schemaVersion: SchemaVersion,
    private val codec: RecordPayloadCodec<P>,
    private val validator: CommonRecordValidator,
    private val auditIds: AuditEventIdGenerator = RandomAuditEventIdGenerator,
    private val deletionFinalizer: DeletionFinalizer = TruncateWalDeletionFinalizer,
    private val cleanupTimeSource: CleanupTimeSource = SystemCleanupTimeSource,
) : WellnessRecordRepository<P> {
    private val dao = database.wellnessRecords()
    private val creator = CreateWellnessRecord(validator = validator)
    private val correctionPolicy = CorrectionPolicy(validator = validator)
    private val statusPolicy = RecordStatusPolicy(validator)

    override suspend fun create(
        command: CreateRecordCommand<P>,
    ): CreateRecordResult<P> {
        require(command.recordType == recordType && command.schemaVersion == schemaVersion) {
            "Command schema does not match this repository"
        }
        val record = when (val result = creator.create(command)) {
            is ValidationOutcome.Valid -> result.value
            is ValidationOutcome.Invalid -> {
                val auditFailure = appendFailureAudit(
                    AuditEventType.CREATE,
                    command.committedAt,
                    null,
                )
                return auditFailure?.let { CreateRecordResult.Failed(it) }
                    ?: CreateRecordResult.Rejected(result.errors)
            }
        }

        return try {
            database.withTransaction {
                val entity = record.toRecordEntity()
                if (dao.insertRecord(entity) == -1L) {
                    val conflict = when {
                        dao.recordExists(record.recordId.value) ->
                            PersistenceConflict.RecordIdentity(record.recordId)
                        entity.sourceIdentityKey != null &&
                            dao.sourceIdentityExists(entity.sourceIdentityKey) ->
                            PersistenceConflict.SourceIdentity
                        else -> PersistenceConflict.RecordIdentity(record.recordId)
                    }
                    throw MutationAbort.CreateConflict(conflict)
                }
                record.revisions.forEach { insertRevision(it.toEntities(codec)) }
                insertAudit(
                    AuditEventType.CREATE,
                    command.committedAt,
                    AuditResult.SUCCESS,
                    record.recordId.value,
                )
                CreateRecordResult.Created(record)
            }
        } catch (abort: MutationAbort.CreateConflict) {
            val auditFailure = appendFailureAudit(
                AuditEventType.CREATE,
                command.committedAt,
                null,
            )
            auditFailure?.let { CreateRecordResult.Failed(it) }
                ?: CreateRecordResult.Conflict(abort.conflict)
        } catch (error: SQLiteException) {
            error.rethrowIfProgrammerFault()
            CreateRecordResult.Failed(
                storageFailureAfterAudit(AuditEventType.CREATE, command.committedAt, null),
            )
        }
    }

    override suspend fun read(
        recordId: RecordId,
        includeEnteredInError: Boolean,
    ): WellnessRecord<P>? =
        dao.find(
            recordId.value,
            recordType.value,
            schemaVersion.value,
            includeEnteredInError,
        )?.validatedDomain()

    override fun observe(query: RecordQuery): Flow<List<WellnessRecord<P>>> {
        requireQueryMatches(query)
        return dao.observe(
            recordType.value,
            schemaVersion.value,
            query.includeEnteredInError,
        ).map { records -> records.map { it.validatedDomain() } }
    }

    override suspend fun query(query: RecordQuery): List<WellnessRecord<P>> {
        requireQueryMatches(query)
        return dao.query(
            recordType.value,
            schemaVersion.value,
            query.includeEnteredInError,
        ).map { it.validatedDomain() }
    }

    override suspend fun correct(
        command: CorrectRecordCommand<P>,
    ): CorrectRecordResult<P> =
        try {
            database.withTransaction {
                val current = findForMutation(command.recordId)
                    ?: throw MutationAbort.NotFound
                requireExpectedVersion(current, command.expectedVersion)
                val corrected = when (
                    val outcome = correctionPolicy.correct(
                        record = current,
                        replacement = command.replacement,
                        changedFields = command.changedFields,
                        correctedAt = command.correctedAt,
                        replacementEventTime = command.replacementEventTime,
                        replacementProvenance = command.replacementProvenance,
                        reason = command.reason,
                    )
                ) {
                    is CorrectionOutcome.Corrected -> outcome.record
                    is CorrectionOutcome.Rejected ->
                        throw MutationAbort.CorrectionRejected(outcome.error)
                }
                val encodedTime = corrected.eventTime.toEncoded()
                val entities = corrected.currentRevision.toEntities(codec)
                if (dao.insertRevision(entities.revision) == -1L) {
                    throw MutationAbort.CorrectionRejected(
                        CorrectionError.DuplicateRevisionIdentity,
                    )
                }
                insertRevisionChildren(entities)
                if (
                    dao.advanceRevision(
                        recordId = current.recordId.value,
                        recordType = recordType.value,
                        schemaVersion = schemaVersion.value,
                        expectedRevisionNumber = current.currentRevision.number.value,
                        expectedModifiedAt = current.modifiedAt.toStorageText(),
                        newRevisionNumber = corrected.currentRevision.number.value,
                        eventTimeKind = encodedTime.kind,
                        eventTimeValue = encodedTime.value,
                        eventTimeOffsetSeconds = encodedTime.offsetSeconds,
                        eventTimePrecision = corrected.eventTime.precision.name,
                        modifiedAt = corrected.modifiedAt.toStorageText(),
                    ) != 1
                ) {
                    throw MutationAbort.Stale(command.recordId)
                }
                insertAudit(
                    AuditEventType.CORRECT,
                    command.correctedAt,
                    AuditResult.SUCCESS,
                    current.recordId.value,
                )
                CorrectRecordResult.Corrected(corrected)
            }
        } catch (_: MutationAbort.NotFound) {
            correctFailureAudit(command, null)?.let { CorrectRecordResult.Failed(it) }
                ?: CorrectRecordResult.NotFound
        } catch (abort: MutationAbort.CorrectionRejected) {
            correctFailureAudit(command, command.recordId.value)
                ?.let { CorrectRecordResult.Failed(it) }
                ?: CorrectRecordResult.Rejected(abort.error)
        } catch (abort: MutationAbort.Stale) {
            correctFailureAudit(command, command.recordId.value)
                ?.let { CorrectRecordResult.Failed(it) }
                ?: CorrectRecordResult.Conflict(PersistenceConflict.StaleRecord(abort.recordId))
        } catch (error: SQLiteException) {
            error.rethrowIfProgrammerFault()
            CorrectRecordResult.Failed(
                storageFailureAfterAudit(
                    AuditEventType.CORRECT,
                    command.correctedAt,
                    null,
                ),
            )
        }

    override suspend fun markEnteredInError(
        command: ChangeRecordStatusCommand,
    ): ChangeRecordStatusResult<P> =
        changeStatus(command, RecordStatus.ENTERED_IN_ERROR)

    override suspend fun restoreEnteredInError(
        command: ChangeRecordStatusCommand,
    ): ChangeRecordStatusResult<P> =
        changeStatus(command, RecordStatus.ACTIVE)

    override suspend fun permanentlyDelete(
        command: DeleteRecordCommand,
    ): DeleteRecordResult {
        val expectedCleanupGeneration = try {
            database.withTransaction {
                val current = findForMutation(command.recordId)
                    ?: throw MutationAbort.NotFound
                requireExpectedVersion(current, command.expectedVersion)
                if (
                    dao.deleteRecord(
                        recordId = current.recordId.value,
                        recordType = recordType.value,
                        schemaVersion = schemaVersion.value,
                        expectedRevisionNumber = current.currentRevision.number.value,
                        expectedModifiedAt = current.modifiedAt.toStorageText(),
                    ) != 1
                ) {
                    throw MutationAbort.Stale(command.recordId)
                }
                dao.ensureSecureCleanupState(
                    SecureCleanupStateEntity(
                        generation = completedSecureCleanupGeneration(),
                    ),
                )
                check(dao.advanceSecureCleanupGeneration() == 1) {
                    "Secure cleanup state could not be marked pending"
                }
                dao.pendingSecureCleanupGeneration()
                    ?: throw CorruptPersistedRecordException(
                        PersistedRecordCorruption.SECURE_CLEANUP_STATE,
                    )
            }
        } catch (_: MutationAbort.NotFound) {
            val result = DeleteRecordResult.NotFound
            val auditFailure = appendFailureAudit(
                AuditEventType.DELETE,
                command.deletedAt,
                null,
            )
            return auditFailure?.let { DeleteRecordResult.Failed(it) } ?: result
        } catch (abort: MutationAbort.Stale) {
            val result = DeleteRecordResult.Conflict(
                PersistenceConflict.StaleRecord(abort.recordId),
            )
            val auditFailure = appendFailureAudit(
                AuditEventType.DELETE,
                command.deletedAt,
                null,
            )
            return auditFailure?.let { DeleteRecordResult.Failed(it) } ?: result
        } catch (error: SQLiteException) {
            error.rethrowIfProgrammerFault()
            return DeleteRecordResult.Failed(
                storageFailureAfterAudit(
                    AuditEventType.DELETE,
                    command.deletedAt,
                    null,
                ),
            )
        }

        return when (
            val cleanup = finalizeExpectedSecureCleanup(
                expectedGeneration = expectedCleanupGeneration,
                completionEventType = AuditEventType.DELETE,
                occurredAt = command.deletedAt,
            )
        ) {
            SecureCleanupResult.Completed -> DeleteRecordResult.Deleted
            SecureCleanupResult.NoPendingCleanup ->
                DeleteRecordResult.Failed(PersistenceFailure.SecureDeletionIncomplete)
            is SecureCleanupResult.Failed -> DeleteRecordResult.Failed(cleanup.failure)
        }
    }

    override suspend fun hasPendingSecureCleanup(): Boolean =
        dao.hasPendingSecureCleanup()

    override suspend fun retryPendingSecureCleanup(): SecureCleanupResult =
        dao.pendingSecureCleanupGeneration()?.let { generation ->
            finalizeExpectedSecureCleanup(
                expectedGeneration = generation,
                completionEventType = AuditEventType.SECURE_CLEANUP,
                occurredAt = cleanupTimeSource.now(),
            )
        } ?: SecureCleanupResult.NoPendingCleanup

    private suspend fun changeStatus(
        command: ChangeRecordStatusCommand,
        target: RecordStatus,
    ): ChangeRecordStatusResult<P> =
        try {
            database.withTransaction {
                val current = findForMutation(command.recordId)
                    ?: throw MutationAbort.NotFound
                requireExpectedVersion(current, command.expectedVersion)
                val changed = when (
                    val outcome = statusPolicy.transition(current, target, command.changedAt)
                ) {
                    is StatusTransitionOutcome.Transitioned -> outcome.record
                    is StatusTransitionOutcome.Rejected ->
                        throw MutationAbort.StatusRejected(outcome.error)
                }
                if (
                    dao.updateStatus(
                        recordId = current.recordId.value,
                        recordType = recordType.value,
                        schemaVersion = schemaVersion.value,
                        expectedRevisionNumber = current.currentRevision.number.value,
                        expectedModifiedAt = current.modifiedAt.toStorageText(),
                        newStatus = changed.status.name,
                        modifiedAt = changed.modifiedAt.toStorageText(),
                    ) != 1
                ) {
                    throw MutationAbort.Stale(command.recordId)
                }
                insertAudit(
                    AuditEventType.STATUS_CHANGE,
                    command.changedAt,
                    AuditResult.SUCCESS,
                    current.recordId.value,
                )
                ChangeRecordStatusResult.Changed(changed)
            }
        } catch (_: MutationAbort.NotFound) {
            statusFailureAudit(command, null)?.let { ChangeRecordStatusResult.Failed(it) }
                ?: ChangeRecordStatusResult.NotFound
        } catch (abort: MutationAbort.StatusRejected) {
            statusFailureAudit(command, command.recordId.value)
                ?.let { ChangeRecordStatusResult.Failed(it) }
                ?: ChangeRecordStatusResult.Rejected(abort.error)
        } catch (abort: MutationAbort.Stale) {
            statusFailureAudit(command, command.recordId.value)
                ?.let { ChangeRecordStatusResult.Failed(it) }
                ?: ChangeRecordStatusResult.Conflict(
                    PersistenceConflict.StaleRecord(abort.recordId),
                )
        } catch (error: SQLiteException) {
            error.rethrowIfProgrammerFault()
            ChangeRecordStatusResult.Failed(
                storageFailureAfterAudit(
                    AuditEventType.STATUS_CHANGE,
                    command.changedAt,
                    null,
                ),
            )
        }

    private suspend fun findForMutation(recordId: RecordId): WellnessRecord<P>? =
        dao.findIncludingEnteredInError(
            recordId.value,
            recordType.value,
            schemaVersion.value,
        )?.validatedDomain()

    private suspend fun correctFailureAudit(
        command: CorrectRecordCommand<P>,
        recordId: String?,
    ): PersistenceFailure? =
        appendFailureAudit(AuditEventType.CORRECT, command.correctedAt, recordId)

    private suspend fun statusFailureAudit(
        command: ChangeRecordStatusCommand,
        recordId: String?,
    ): PersistenceFailure? =
        appendFailureAudit(AuditEventType.STATUS_CHANGE, command.changedAt, recordId)

    private suspend fun storageFailureAfterAudit(
        eventType: AuditEventType,
        occurredAt: Instant,
        recordId: String?,
    ): PersistenceFailure =
        appendFailureAudit(eventType, occurredAt, recordId)
            ?: PersistenceFailure.StorageUnavailable

    private suspend fun appendFailureAudit(
        eventType: AuditEventType,
        occurredAt: Instant,
        recordId: String?,
    ): PersistenceFailure? =
        try {
            database.withTransaction {
                insertAudit(eventType, occurredAt, AuditResult.FAILURE, recordId)
            }
            null
        } catch (error: SQLiteException) {
            error.rethrowIfProgrammerFault()
            PersistenceFailure.AuditUnavailable
        }

    private suspend fun finalizeExpectedSecureCleanup(
        expectedGeneration: Long,
        completionEventType: AuditEventType,
        occurredAt: Instant,
    ): SecureCleanupResult {
        val pendingGeneration = dao.pendingSecureCleanupGeneration()
        if (pendingGeneration == null) {
            return resolveExpectedSecureCleanup(
                expectedGeneration,
                completionEventType,
                occurredAt,
            )
        }
        if (pendingGeneration < expectedGeneration) {
            return resolveExpectedSecureCleanup(
                expectedGeneration,
                completionEventType,
                occurredAt,
            )
        }
        val finalized = try {
            deletionFinalizer.finalizeDeletion(database)
        } catch (error: SQLiteException) {
            error.rethrowIfProgrammerFault()
            false
        }
        if (!finalized) {
            return resolveExpectedSecureCleanup(
                expectedGeneration,
                completionEventType,
                occurredAt,
            )
        }

        return try {
            database.withTransaction {
                val completedGeneration = completedSecureCleanupGeneration()
                if (dao.clearPendingSecureCleanup(pendingGeneration) != 1) {
                    return@withTransaction resolveExpectedSecureCleanupInTransaction(
                        expectedGeneration,
                        completionEventType,
                        occurredAt,
                    )
                }
                dao.putStorageMetadata(
                    StorageMetadata(
                        name = COMPLETED_CLEANUP_GENERATION_KEY,
                        value = maxOf(completedGeneration, pendingGeneration).toString(),
                        updatedAtEpochMillis = occurredAt.toEpochMilli(),
                    ),
                )
                insertAudit(
                    completionEventType,
                    occurredAt,
                    AuditResult.SUCCESS,
                    null,
                )
                SecureCleanupResult.Completed
            }
        } catch (error: SQLiteException) {
            error.rethrowIfProgrammerFault()
            SecureCleanupResult.Failed(PersistenceFailure.AuditUnavailable)
        }
    }

    private suspend fun resolveExpectedSecureCleanup(
        expectedGeneration: Long,
        eventType: AuditEventType,
        occurredAt: Instant,
    ): SecureCleanupResult =
        try {
            database.withTransaction {
                resolveExpectedSecureCleanupInTransaction(
                    expectedGeneration,
                    eventType,
                    occurredAt,
                )
            }
        } catch (error: SQLiteException) {
            error.rethrowIfProgrammerFault()
            SecureCleanupResult.Failed(PersistenceFailure.AuditUnavailable)
        }

    private suspend fun resolveExpectedSecureCleanupInTransaction(
        expectedGeneration: Long,
        eventType: AuditEventType,
        occurredAt: Instant,
    ): SecureCleanupResult {
        val completedGeneration = completedSecureCleanupGeneration()
        val pendingGeneration = dao.pendingSecureCleanupGeneration()
        val state = when {
            completedGeneration >= expectedGeneration -> ExpectedCleanupState.COMPLETED
            pendingGeneration != null && pendingGeneration >= expectedGeneration ->
                ExpectedCleanupState.PENDING
            else -> ExpectedCleanupState.UNVERIFIED
        }
        val result = when (state) {
            ExpectedCleanupState.COMPLETED -> SecureCleanupResult.Completed
            ExpectedCleanupState.PENDING,
            ExpectedCleanupState.UNVERIFIED,
            -> SecureCleanupResult.Failed(PersistenceFailure.SecureDeletionIncomplete)
        }
        insertAudit(
            eventType,
            occurredAt,
            if (state == ExpectedCleanupState.COMPLETED) {
                AuditResult.SUCCESS
            } else {
                AuditResult.FAILURE
            },
            null,
        )
        return result
    }

    private suspend fun completedSecureCleanupGeneration(): Long {
        val value = dao.storageMetadataValue(COMPLETED_CLEANUP_GENERATION_KEY)
            ?: return 0
        return value.toLongOrNull()?.takeIf { it >= 0 }
            ?: throw CorruptPersistedRecordException(
                PersistedRecordCorruption.SECURE_CLEANUP_STATE,
            )
    }

    private fun requireQueryMatches(query: RecordQuery) {
        require(query.recordType == recordType) {
            "Query record type does not match this repository"
        }
    }

    private fun requireExpectedVersion(
        current: WellnessRecord<P>,
        expected: ExpectedRecordVersion,
    ) {
        if (
            current.currentRevision.revisionId != expected.revisionId ||
            current.modifiedAt != expected.modifiedAt
        ) {
            throw MutationAbort.Stale(current.recordId)
        }
    }

    private fun RecordAggregate.validatedDomain(): WellnessRecord<P> {
        val domain = toDomain(codec)
        return when (validator.validate(domain)) {
            is ValidationOutcome.Valid -> domain
            is ValidationOutcome.Invalid ->
                throw CorruptPersistedRecordException(
                    PersistedRecordCorruption.DOMAIN_STRUCTURE,
                )
        }
    }

    private suspend fun insertRevision(entities: RevisionEntities) {
        if (dao.insertRevision(entities.revision) == -1L) {
            throw CorruptPersistedRecordException(PersistedRecordCorruption.REVISION)
        }
        insertRevisionChildren(entities)
    }

    private suspend fun insertRevisionChildren(entities: RevisionEntities) {
        if (entities.acquisitions.isNotEmpty()) {
            dao.insertAcquisitions(entities.acquisitions)
        }
        if (entities.transformations.isNotEmpty()) {
            dao.insertTransformations(entities.transformations)
        }
        if (entities.changedFields.isNotEmpty()) {
            dao.insertChangedFields(entities.changedFields)
        }
    }

    private suspend fun insertAudit(
        eventType: AuditEventType,
        occurredAt: Instant,
        result: AuditResult,
        recordId: String?,
    ) {
        dao.insertAuditEvent(
            AuditEventEntity(
                eventId = auditIds.generate(),
                eventType = eventType.name,
                occurredAt = occurredAt.toStorageText(),
                result = result.name,
                appSchemaVersion = WellnessDatabase.VERSION,
                recordId = recordId,
            ),
        )
    }

    private sealed class MutationAbort : RuntimeException(null, null, false, false) {
        data object NotFound : MutationAbort()

        class CreateConflict(
            val conflict: PersistenceConflict,
        ) : MutationAbort()

        class CorrectionRejected(
            val error: CorrectionError,
        ) : MutationAbort()

        class StatusRejected(
            val error: StatusTransitionError,
        ) : MutationAbort()

        class Stale(
            val recordId: RecordId,
        ) : MutationAbort()

    }

    private enum class ExpectedCleanupState {
        COMPLETED,
        PENDING,
        UNVERIFIED,
    }

    private companion object {
        const val COMPLETED_CLEANUP_GENERATION_KEY =
            "secure_cleanup_completed_generation"
    }
}

private fun SQLiteException.rethrowIfProgrammerFault() {
    if (
        this is SQLiteMisuseException ||
        this is SQLiteBindOrColumnIndexOutOfRangeException ||
        this is SQLiteDatatypeMismatchException
    ) {
        throw this
    }
}
