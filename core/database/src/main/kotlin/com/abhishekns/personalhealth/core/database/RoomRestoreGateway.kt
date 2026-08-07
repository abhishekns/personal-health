package com.abhishekns.personalhealth.core.database

import android.database.sqlite.SQLiteException
import androidx.room.withTransaction
import com.abhishekns.personalhealth.core.backup.BackupAuditResult
import com.abhishekns.personalhealth.core.backup.BackupCategoryId
import com.abhishekns.personalhealth.core.backup.BackupPayloadSemantics
import com.abhishekns.personalhealth.core.backup.ReleasedRestoreCategory
import com.abhishekns.personalhealth.core.backup.RestoreApplyCommand
import com.abhishekns.personalhealth.core.backup.RestoreAuditMetadata
import com.abhishekns.personalhealth.core.backup.RestoreAuditSink
import com.abhishekns.personalhealth.core.backup.RestoreConflict
import com.abhishekns.personalhealth.core.backup.RestoreConflictResolution
import com.abhishekns.personalhealth.core.backup.RestoreGateway
import com.abhishekns.personalhealth.core.backup.RestoreGatewayResult
import com.abhishekns.personalhealth.core.backup.RestoreInspection
import com.abhishekns.personalhealth.core.backup.RestoredBackupRecord
import com.abhishekns.personalhealth.core.data.RecordPayloadCodec
import com.abhishekns.personalhealth.core.domain.RestoreConflictPolicy
import com.abhishekns.personalhealth.core.domain.RestoreRecordClassification
import com.abhishekns.personalhealth.core.model.AcquisitionEvent
import com.abhishekns.personalhealth.core.model.AcquisitionMethod
import com.abhishekns.personalhealth.core.model.RecordId
import com.abhishekns.personalhealth.core.model.RecordPayload
import com.abhishekns.personalhealth.core.model.RecordRevision
import com.abhishekns.personalhealth.core.model.RevisionChange
import com.abhishekns.personalhealth.core.model.RevisionId
import com.abhishekns.personalhealth.core.model.WellnessRecord

class RoomRestoreCategory<P : RecordPayload>(
    val contract: ReleasedRestoreCategory<P>,
    internal val payloadCodec: RecordPayloadCodec<P>,
)

fun interface RestoreRecordIdGenerator {
    fun generate(): RecordId
}

fun interface RestoreRevisionIdGenerator {
    fun generate(): RevisionId
}

class RoomRestoreGateway(
    private val database: WellnessDatabase,
    categories: Collection<RoomRestoreCategory<out RecordPayload>>,
    private val auditIds: AuditEventIdGenerator = RandomAuditEventIdGenerator,
    private val recordIds: RestoreRecordIdGenerator = RestoreRecordIdGenerator(RecordId::random),
    private val revisionIds: RestoreRevisionIdGenerator = RestoreRevisionIdGenerator(RevisionId::random),
) : RestoreGateway {
    private val categories = categories.associateBy { it.contract.category.id }
    private val dao = database.wellnessRecords()

    init {
        require(this.categories.size == categories.size) { "Duplicate Room restore category" }
        require(this.categories.isNotEmpty()) { "At least one Room restore category is required" }
    }

    override suspend fun inspect(records: List<RestoredBackupRecord>): RestoreInspection =
        database.withTransaction {
            classify(records).inspection()
        }

    override suspend fun apply(command: RestoreApplyCommand): RestoreGatewayResult {
        val selected = command.records.filter { it.category in command.selectedCategories }
        if (selected.size != command.records.size) {
            return RestoreGatewayResult.InvalidRecords(
                IllegalArgumentException("Restore records do not match selected categories"),
            )
        }
        return try {
            database.withTransaction {
                val classified = classify(selected)
                val conflicts = classified.mapNotNull { it.conflict }
                if (conflicts != command.expectedConflicts) {
                    return@withTransaction RestoreGatewayResult.ConflictsChanged(conflicts)
                }
                val prepared = mutableListOf<PreparedRecord>()
                var skipped = 0
                classified.forEach { item ->
                    when (item.kind) {
                        ClassificationKind.INSERT -> {
                            prepared += prepare(item.incoming.record, item.adapter, command.restoredAt)
                        }
                        ClassificationKind.IDENTICAL -> skipped++
                        ClassificationKind.CONFLICT -> {
                            when (command.conflictResolutions[item.incoming.record.recordId]) {
                                RestoreConflictResolution.KEEP_LOCAL -> skipped++
                                RestoreConflictResolution.RESTORE_SEPARATE_COPY -> {
                                    if (item.conflict?.separateCopyAllowed() != true) {
                                        return@withTransaction RestoreGatewayResult.InvalidConflictResolution
                                    }
                                    prepared += prepare(
                                        separateCopy(item.incoming.record),
                                        item.adapter,
                                        command.restoredAt,
                                    )
                                }
                                RestoreConflictResolution.CANCEL, null ->
                                    return@withTransaction RestoreGatewayResult.InvalidConflictResolution
                            }
                        }
                    }
                }
                prepared.forEach { insert(it) }
                try {
                    dao.insertAuditEvent(
                        AuditEventEntity(
                            eventId = auditIds.generate(),
                            eventType = AuditEventType.RESTORE.name,
                            occurredAt = command.restoredAt.toStorageText(),
                            result = AuditResult.SUCCESS.name,
                            appSchemaVersion = WellnessDatabase.VERSION,
                            recordId = null,
                        ),
                    )
                } catch (failure: SQLiteException) {
                    throw RestoreAbort.Audit(failure)
                }
                RestoreGatewayResult.Applied(
                    insertedRecordCount = prepared.size,
                    skippedRecordCount = skipped,
                )
            }
        } catch (failure: RestoreAbort.InvalidRecord) {
            RestoreGatewayResult.InvalidRecords(failure.cause)
        } catch (failure: RestoreAbort.Audit) {
            RestoreGatewayResult.AuditFailure(failure.cause)
        } catch (failure: SQLiteException) {
            RestoreGatewayResult.StorageFailure(failure)
        }
    }

    private suspend fun classify(records: List<RestoredBackupRecord>): List<ClassifiedRecord> {
        val seenSources = mutableSetOf<String>()
        return records.sortedWith(
            compareBy<RestoredBackupRecord>({ it.category.value }, { it.record.recordId.value }),
        ).map { incoming ->
            val adapter = requireNotNull(categories[incoming.category]) {
                "Missing Room restore category"
            }
            require(
                incoming.record.recordType == adapter.contract.category.recordType &&
                    incoming.record.schemaVersion == adapter.contract.category.schemaVersion,
            ) {
                "Restore record does not match its released category"
            }
            val sourceKey = incoming.record.currentRevision.provenance.sourceIdentityKey()
            val duplicateIncomingSource = sourceKey != null && !seenSources.add(sourceKey)
            when {
                duplicateIncomingSource -> ClassifiedRecord(
                    incoming,
                    adapter,
                    ClassificationKind.CONFLICT,
                    RestoreConflict.SourceIdentity(incoming.record.recordId),
                )
                else -> classifyAgainstDatabase(incoming, adapter, sourceKey)
            }
        }
    }

    private suspend fun classifyAgainstDatabase(
        incoming: RestoredBackupRecord,
        adapter: RoomRestoreCategory<out RecordPayload>,
        sourceKey: String?,
    ): ClassifiedRecord {
        val localById = dao.findByRecordId(incoming.record.recordId.value)
        if (localById != null) {
            if (
                localById.record.recordType == adapter.contract.category.recordType.value &&
                localById.record.schemaVersion == adapter.contract.category.schemaVersion.value &&
                semanticallyIdentical(adapter, localById, incoming.record)
            ) {
                return ClassifiedRecord(incoming, adapter, ClassificationKind.IDENTICAL, null)
            }
            val localRevision = localById.revisions.maxBy { it.revision.revisionNumber }
                .revision.revisionId.toRevisionId()
            return ClassifiedRecord(
                incoming,
                adapter,
                ClassificationKind.CONFLICT,
                RestoreConflict.RecordIdentity(
                    incomingRecordId = incoming.record.recordId,
                    localRevisionId = localRevision,
                    incomingRevisionId = incoming.record.currentRevision.revisionId,
                    separateCopyAllowed = separateCopyAllowed(sourceKey),
                ),
            )
        }
        if (sourceKey != null && dao.findBySourceIdentity(sourceKey) != null) {
            return ClassifiedRecord(
                incoming,
                adapter,
                ClassificationKind.CONFLICT,
                RestoreConflict.SourceIdentity(incoming.record.recordId),
            )
        }
        val revisionCollision = incoming.record.revisions.firstNotNullOfOrNull { revision ->
            dao.findByRevisionId(revision.revisionId.value)?.let { revision }
        }
        if (revisionCollision != null) {
            return ClassifiedRecord(
                incoming,
                adapter,
                ClassificationKind.CONFLICT,
                RestoreConflict.RevisionIdentity(
                    incomingRecordId = incoming.record.recordId,
                    incomingRevisionId = revisionCollision.revisionId,
                    separateCopyAllowed = separateCopyAllowed(sourceKey),
                ),
            )
        }
        return ClassifiedRecord(incoming, adapter, ClassificationKind.INSERT, null)
    }

    private suspend fun separateCopyAllowed(
        sourceKey: String?,
    ): Boolean {
        if (sourceKey == null) return true
        return dao.findBySourceIdentity(sourceKey) == null
    }

    private fun semanticallyIdentical(
        adapter: RoomRestoreCategory<out RecordPayload>,
        local: RecordAggregate,
        incoming: WellnessRecord<out RecordPayload>,
    ): Boolean = semanticallyIdenticalTyped(adapter, local, incoming)

    @Suppress("UNCHECKED_CAST")
    private fun <P : RecordPayload> semanticallyIdenticalTyped(
        adapter: RoomRestoreCategory<P>,
        local: RecordAggregate,
        incoming: WellnessRecord<out RecordPayload>,
    ): Boolean {
        val typedIncoming = incoming as WellnessRecord<P>
        val policy = RestoreConflictPolicy(
            payloadSemantics = adapter.contract.payloadSemantics.asDomainSemantics(),
        )
        return policy.classify(
            local.toDomain(adapter.payloadCodec).withoutRestoreAcquisitions(),
            typedIncoming.withoutRestoreAcquisitions(),
        ) ==
            RestoreRecordClassification.SkipIdentical
    }

    private fun <P : RecordPayload> WellnessRecord<P>.withoutRestoreAcquisitions(): WellnessRecord<P> =
        copy(
            revisions = revisions.map { revision ->
                revision.copy(
                    provenance = revision.provenance.copy(
                        acquisitionHistory = revision.provenance.acquisitionHistory.filterNot {
                            it.method == AcquisitionMethod.BACKUP_RESTORE
                        },
                    ),
                )
            },
        )

    private fun <P : RecordPayload> BackupPayloadSemantics<P>.asDomainSemantics() =
        com.abhishekns.personalhealth.core.domain.RecordPayloadSemantics<P> { local, incoming ->
            areEquivalent(local, incoming)
        }

    private fun prepare(
        record: WellnessRecord<out RecordPayload>,
        adapter: RoomRestoreCategory<out RecordPayload>,
        restoredAt: java.time.Instant,
    ): PreparedRecord = prepareTyped(record, adapter, restoredAt)

    @Suppress("UNCHECKED_CAST")
    private fun <P : RecordPayload> prepareTyped(
        record: WellnessRecord<out RecordPayload>,
        adapter: RoomRestoreCategory<P>,
        restoredAt: java.time.Instant,
    ): PreparedRecord {
        val typed = record as WellnessRecord<P>
        val restored = try {
            typed.copy(
                revisions = typed.revisions.map { revision ->
                    val lastAcquisition = revision.provenance.acquisitionHistory.lastOrNull()
                    require(lastAcquisition == null || !restoredAt.isBefore(lastAcquisition.acquiredAt)) {
                        "Restore time precedes provenance history"
                    }
                    revision.copy(
                        provenance = revision.provenance.copy(
                            acquisitionHistory = revision.provenance.acquisitionHistory +
                                AcquisitionEvent(AcquisitionMethod.BACKUP_RESTORE, restoredAt),
                        ),
                    )
                },
            )
        } catch (failure: IllegalArgumentException) {
            throw RestoreAbort.InvalidRecord(failure)
        }
        return PreparedRecord(
            record = restored.toRecordEntity(),
            revisions = restored.revisions.map { it.toEntities(adapter.payloadCodec) },
        )
    }

    private fun separateCopy(
        record: WellnessRecord<out RecordPayload>,
    ): WellnessRecord<out RecordPayload> = separateCopyTyped(record)

    private fun <P : RecordPayload> separateCopyTyped(
        record: WellnessRecord<P>,
    ): WellnessRecord<P> {
        val newRecordId = recordIds.generate()
        val revisionMap = record.revisions.associate { it.revisionId to revisionIds.generate() }
        return record.copy(
            recordId = newRecordId,
            revisions = record.revisions.map { revision ->
                revision.copy(
                    revisionId = revisionMap.getValue(revision.revisionId),
                    recordId = newRecordId,
                    change = when (val change = revision.change) {
                        RevisionChange.Created -> change
                        is RevisionChange.Correction -> change.copy(
                            previousRevisionId = revisionMap.getValue(change.previousRevisionId),
                        )
                    },
                )
            },
        )
    }

    private suspend fun insert(prepared: PreparedRecord) {
        if (dao.insertRecord(prepared.record) == -1L) {
            throw RestoreAbort.InvalidRecord(
                IllegalStateException("Restore record identity changed after preview"),
            )
        }
        prepared.revisions.forEach { revision ->
            if (dao.insertRevision(revision.revision) == -1L) {
                throw RestoreAbort.InvalidRecord(
                    IllegalStateException("Restore revision identity changed after preview"),
                )
            }
            if (revision.acquisitions.isNotEmpty()) {
                dao.insertAcquisitions(revision.acquisitions)
            }
            if (revision.transformations.isNotEmpty()) {
                dao.insertTransformations(revision.transformations)
            }
            if (revision.changedFields.isNotEmpty()) {
                dao.insertChangedFields(revision.changedFields)
            }
        }
    }

    private fun List<ClassifiedRecord>.inspection(): RestoreInspection =
        RestoreInspection(
            conflicts = mapNotNull { it.conflict },
            identicalRecordCount = count { it.kind == ClassificationKind.IDENTICAL },
        )

    private fun RestoreConflict.separateCopyAllowed(): Boolean = when (this) {
        is RestoreConflict.RecordIdentity -> separateCopyAllowed
        is RestoreConflict.RevisionIdentity -> separateCopyAllowed
        is RestoreConflict.SourceIdentity -> false
    }

    private fun String.toRevisionId(): RevisionId =
        (RevisionId.parse(this) as com.abhishekns.personalhealth.core.model.ValidationOutcome.Valid).value

    private data class ClassifiedRecord(
        val incoming: RestoredBackupRecord,
        val adapter: RoomRestoreCategory<out RecordPayload>,
        val kind: ClassificationKind,
        val conflict: RestoreConflict?,
    )

    private enum class ClassificationKind {
        INSERT,
        IDENTICAL,
        CONFLICT,
    }

    private data class PreparedRecord(
        val record: RecordEntity,
        val revisions: List<RevisionEntities>,
    )

    private sealed class RestoreAbort(
        override val cause: Throwable,
    ) : RuntimeException(cause) {
        class InvalidRecord(cause: Throwable) : RestoreAbort(cause)

        class Audit(cause: Throwable) : RestoreAbort(cause)
    }
}

class RoomRestoreAuditSink(
    private val database: WellnessDatabase,
    private val auditIds: AuditEventIdGenerator = RandomAuditEventIdGenerator,
) : RestoreAuditSink {
    override suspend fun append(metadata: RestoreAuditMetadata) {
        require(metadata.result == BackupAuditResult.FAILURE) {
            "Successful restore audit must be committed with restored records"
        }
        database.withTransaction {
            database.wellnessRecords().insertAuditEvent(
                AuditEventEntity(
                    eventId = auditIds.generate(),
                    eventType = AuditEventType.RESTORE.name,
                    occurredAt = metadata.occurredAt.toStorageText(),
                    result = AuditResult.FAILURE.name,
                    appSchemaVersion = WellnessDatabase.VERSION,
                    recordId = null,
                ),
            )
        }
    }
}
