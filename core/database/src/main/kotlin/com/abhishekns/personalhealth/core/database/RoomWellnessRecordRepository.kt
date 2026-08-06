package com.abhishekns.personalhealth.core.database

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
import com.abhishekns.personalhealth.core.data.RecordPayloadCodec
import com.abhishekns.personalhealth.core.data.RecordQuery
import com.abhishekns.personalhealth.core.data.WellnessRecordRepository
import com.abhishekns.personalhealth.core.domain.CommonRecordValidator
import com.abhishekns.personalhealth.core.domain.CorrectionOutcome
import com.abhishekns.personalhealth.core.domain.CorrectionPolicy
import com.abhishekns.personalhealth.core.domain.CreateRecordCommand
import com.abhishekns.personalhealth.core.domain.CreateWellnessRecord
import com.abhishekns.personalhealth.core.domain.RecordStatusPolicy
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
import java.time.Instant
import java.util.UUID

fun interface AuditEventIdGenerator {
    fun generate(): String
}

object RandomAuditEventIdGenerator : AuditEventIdGenerator {
    override fun generate(): String = UUID.randomUUID().toString()
}

class RoomWellnessRecordRepository<P : RecordPayload>(
    private val database: WellnessDatabase,
    private val recordType: RecordType,
    private val schemaVersion: SchemaVersion,
    private val codec: RecordPayloadCodec<P>,
    private val validator: CommonRecordValidator,
    private val auditIds: AuditEventIdGenerator = RandomAuditEventIdGenerator,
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
            is ValidationOutcome.Invalid -> return CreateRecordResult.Rejected(result.errors)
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
                insertAudit(AuditEventType.CREATE, command.committedAt, record.recordId.value)
                CreateRecordResult.Created(record)
            }
        } catch (abort: MutationAbort.CreateConflict) {
            CreateRecordResult.Conflict(abort.conflict)
        }
    }

    override suspend fun read(
        recordId: RecordId,
        includeEnteredInError: Boolean,
    ): WellnessRecord<P>? =
        dao.find(recordId.value, includeEnteredInError)?.validatedDomain()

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
                val current = dao.findIncludingEnteredInError(command.recordId.value)
                    ?.validatedDomain()
                    ?: throw MutationAbort.NotFound
                requireExpectedVersion(current, command.expectedVersion)
                val corrected = when (
                    val outcome = correctionPolicy.correct(
                        record = current,
                        replacement = command.replacement,
                        changedFields = command.changedFields,
                        correctedAt = command.correctedAt,
                        reason = command.reason,
                    )
                ) {
                    is CorrectionOutcome.Corrected -> outcome.record
                    is CorrectionOutcome.Rejected ->
                        throw MutationAbort.CorrectionRejected(outcome.error)
                }
                val newRevision = corrected.currentRevision
                val entities = newRevision.toEntities(codec)
                if (dao.insertRevision(entities.revision) == -1L) {
                    throw MutationAbort.CorrectionRejected(
                        com.abhishekns.personalhealth.core.domain.CorrectionError
                            .DuplicateRevisionIdentity,
                    )
                }
                insertRevisionChildren(entities)
                if (
                    dao.advanceRevision(
                        recordId = current.recordId.value,
                        expectedRevisionNumber = current.currentRevision.number.value,
                        expectedModifiedAt = current.modifiedAt.toStorageText(),
                        newRevisionNumber = newRevision.number.value,
                        modifiedAt = corrected.modifiedAt.toStorageText(),
                    ) != 1
                ) {
                    throw MutationAbort.Stale(command.recordId)
                }
                insertAudit(AuditEventType.CORRECT, command.correctedAt, current.recordId.value)
                CorrectRecordResult.Corrected(corrected)
            }
        } catch (_: MutationAbort.NotFound) {
            CorrectRecordResult.NotFound
        } catch (abort: MutationAbort.CorrectionRejected) {
            CorrectRecordResult.Rejected(abort.error)
        } catch (abort: MutationAbort.Stale) {
            CorrectRecordResult.Conflict(PersistenceConflict.StaleRecord(abort.recordId))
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
    ): DeleteRecordResult =
        try {
            database.withTransaction {
                val current = dao.findIncludingEnteredInError(command.recordId.value)
                    ?.validatedDomain()
                    ?: throw MutationAbort.NotFound
                requireExpectedVersion(current, command.expectedVersion)
                if (
                    dao.deleteRecord(
                        recordId = current.recordId.value,
                        expectedRevisionNumber = current.currentRevision.number.value,
                        expectedModifiedAt = current.modifiedAt.toStorageText(),
                    ) != 1
                ) {
                    throw MutationAbort.Stale(command.recordId)
                }
                insertAudit(AuditEventType.DELETE, command.deletedAt, null)
                DeleteRecordResult.Deleted
            }
        } catch (_: MutationAbort.NotFound) {
            DeleteRecordResult.NotFound
        } catch (abort: MutationAbort.Stale) {
            DeleteRecordResult.Conflict(PersistenceConflict.StaleRecord(abort.recordId))
        }

    private suspend fun changeStatus(
        command: ChangeRecordStatusCommand,
        target: RecordStatus,
    ): ChangeRecordStatusResult<P> =
        try {
            database.withTransaction {
                val current = dao.findIncludingEnteredInError(command.recordId.value)
                    ?.validatedDomain()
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
                    current.recordId.value,
                )
                ChangeRecordStatusResult.Changed(changed)
            }
        } catch (_: MutationAbort.NotFound) {
            ChangeRecordStatusResult.NotFound
        } catch (abort: MutationAbort.StatusRejected) {
            ChangeRecordStatusResult.Rejected(abort.error)
        } catch (abort: MutationAbort.Stale) {
            ChangeRecordStatusResult.Conflict(PersistenceConflict.StaleRecord(abort.recordId))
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
        return when (val result = validator.validate(domain)) {
            is ValidationOutcome.Valid -> result.value
            is ValidationOutcome.Invalid ->
                throw CorruptPersistedRecordException(record.recordId, "domain structure")
        }
    }

    private suspend fun insertRevision(entities: RevisionEntities) {
        if (dao.insertRevision(entities.revision) == -1L) {
            throw CorruptPersistedRecordException(
                entities.revision.recordId,
                "duplicate revision",
            )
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
        recordId: String?,
    ) {
        dao.insertAuditEvent(
            AuditEventEntity(
                eventId = auditIds.generate(),
                eventType = eventType.name,
                occurredAt = occurredAt.toStorageText(),
                result = AuditResult.SUCCESS.name,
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
            val error: com.abhishekns.personalhealth.core.domain.CorrectionError,
        ) : MutationAbort()

        class StatusRejected(
            val error: com.abhishekns.personalhealth.core.domain.StatusTransitionError,
        ) : MutationAbort()

        class Stale(
            val recordId: RecordId,
        ) : MutationAbort()
    }
}
