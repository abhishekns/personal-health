package com.abhishekns.personalhealth.core.database

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.abhishekns.personalhealth.core.backup.BackupCategoryId
import com.abhishekns.personalhealth.core.backup.BackupPayloadDecoder
import com.abhishekns.personalhealth.core.backup.BackupPayloadSemantics
import com.abhishekns.personalhealth.core.backup.BackupPayloadValidator
import com.abhishekns.personalhealth.core.backup.JsonValue
import com.abhishekns.personalhealth.core.backup.ReleasedBackupCategory
import com.abhishekns.personalhealth.core.backup.ReleasedRestoreCategory
import com.abhishekns.personalhealth.core.backup.RestoreApplyCommand
import com.abhishekns.personalhealth.core.backup.RestoreConflict
import com.abhishekns.personalhealth.core.backup.RestoreConflictResolution
import com.abhishekns.personalhealth.core.backup.RestoreGatewayResult
import com.abhishekns.personalhealth.core.backup.RestoredBackupRecord
import com.abhishekns.personalhealth.core.data.RecordPayloadCodec
import com.abhishekns.personalhealth.core.model.AcquisitionEvent
import com.abhishekns.personalhealth.core.model.AcquisitionMethod
import com.abhishekns.personalhealth.core.model.OriginType
import com.abhishekns.personalhealth.core.model.Provenance
import com.abhishekns.personalhealth.core.model.RecordId
import com.abhishekns.personalhealth.core.model.RecordPayload
import com.abhishekns.personalhealth.core.model.RecordRevision
import com.abhishekns.personalhealth.core.model.RecordStatus
import com.abhishekns.personalhealth.core.model.RecordTime
import com.abhishekns.personalhealth.core.model.RecordType
import com.abhishekns.personalhealth.core.model.RevisionChange
import com.abhishekns.personalhealth.core.model.RevisionId
import com.abhishekns.personalhealth.core.model.RevisionNumber
import com.abhishekns.personalhealth.core.model.SchemaVersion
import com.abhishekns.personalhealth.core.model.SourceDetails
import com.abhishekns.personalhealth.core.model.SourceText
import com.abhishekns.personalhealth.core.model.ValidationOutcome
import com.abhishekns.personalhealth.core.model.WellnessRecord
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.time.LocalDate
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(AndroidJUnit4::class)
class RoomRestoreGatewayInstrumentedTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var database: WellnessDatabase

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(context, WellnessDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(WellnessDatabase.SCHEMA_CALLBACK)
            .build()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun previewIsReadOnlyAndSelectedRecordsAuditAndProvenanceCommitAtomically() = runTest {
        val gateway = gateway()
        val hydration = restored(HYDRATION, contract(HYDRATION, HYDRATION_TYPE), record())
        val sleepRecord = record(
            id = "00000000-0000-0000-0000-000000000002",
            type = SLEEP_TYPE,
            revision = "10000000-0000-0000-0000-000000000002",
            value = "sleep",
        )
        val sleep = restored(SLEEP, contract(SLEEP, SLEEP_TYPE), sleepRecord)

        val preview = gateway.inspect(listOf(hydration, sleep))

        assertEquals(emptyList(), preview.conflicts)
        assertEquals(0, countRecords())
        val applied = assertIs<RestoreGatewayResult.Applied>(
            gateway.apply(command(listOf(hydration))),
        )
        assertEquals(1, applied.insertedRecordCount)
        assertEquals(1, countRecords())
        assertNull(database.wellnessRecords().findByRecordId(sleepRecord.recordId.value))
        val persisted = requireNotNull(
            database.wellnessRecords().findByRecordId(hydration.record.recordId.value),
        ).toDomain(TestPayloadCodec)
        assertEquals(OriginType.MANUAL, persisted.currentRevision.provenance.originType)
        assertEquals(
            listOf(AcquisitionMethod.MANUAL_ENTRY, AcquisitionMethod.BACKUP_RESTORE),
            persisted.currentRevision.provenance.acquisitionHistory.map { it.method },
        )
        assertEquals(
            listOf(Triple("RESTORE", "SUCCESS", null)),
            database.wellnessRecords().auditEvents()
                .map { Triple(it.eventType, it.result, it.recordId) },
        )
        assertEquals(1, gateway.inspect(listOf(hydration)).identicalRecordCount)
    }

    @Test
    fun identityConflictKeepsLocalOrCreatesValidSeparateCopyOnlyByExplicitPolicy() = runTest {
        val copiedRecordId = recordId("70000000-0000-0000-0000-000000000001")
        val copiedRevisionId = revisionId("80000000-0000-0000-0000-000000000001")
        val gateway = gateway(
            recordIds = RestoreRecordIdGenerator { copiedRecordId },
            revisionIds = RestoreRevisionIdGenerator { copiedRevisionId },
        )
        val original = restored(HYDRATION, contract(), record(value = "local"))
        assertIs<RestoreGatewayResult.Applied>(gateway.apply(command(listOf(original))))
        val incoming = restored(
            HYDRATION,
            contract(),
            record(value = "incoming"),
        )
        val conflict = assertIs<RestoreConflict.RecordIdentity>(
            gateway.inspect(listOf(incoming)).conflicts.single(),
        )
        assertTrue(conflict.separateCopyAllowed)

        val kept = assertIs<RestoreGatewayResult.Applied>(
            gateway.apply(
                command(
                    records = listOf(incoming),
                    conflicts = listOf(conflict),
                    resolutions = mapOf(
                        incoming.record.recordId to RestoreConflictResolution.KEEP_LOCAL,
                    ),
                ),
            ),
        )
        assertEquals(0, kept.insertedRecordCount)
        assertEquals("local", stored(original.record.recordId).currentRevision.payload.value)

        val copied = assertIs<RestoreGatewayResult.Applied>(
            gateway.apply(
                command(
                    records = listOf(incoming),
                    conflicts = listOf(conflict),
                    resolutions = mapOf(
                        incoming.record.recordId to RestoreConflictResolution.RESTORE_SEPARATE_COPY,
                    ),
                ),
            ),
        )
        assertEquals(1, copied.insertedRecordCount)
        assertEquals("incoming", stored(copiedRecordId).currentRevision.payload.value)
        assertEquals(copiedRevisionId, stored(copiedRecordId).currentRevision.revisionId)
        assertEquals(2, countRecords())
    }

    @Test
    fun sourceIdentityConflictCannotBecomeASeparateCopy() = runTest {
        val gateway = gateway()
        val local = restored(
            HYDRATION,
            contract(),
            record(
                id = "00000000-0000-0000-0000-000000000001",
                revision = "10000000-0000-0000-0000-000000000001",
                externalId = "shared-source",
            ),
        )
        assertIs<RestoreGatewayResult.Applied>(gateway.apply(command(listOf(local))))
        val incoming = restored(
            HYDRATION,
            contract(),
            record(
                id = "00000000-0000-0000-0000-000000000002",
                revision = "10000000-0000-0000-0000-000000000002",
                externalId = "shared-source",
            ),
        )
        val conflict = assertIs<RestoreConflict.SourceIdentity>(
            gateway.inspect(listOf(incoming)).conflicts.single(),
        )

        val result = gateway.apply(
            command(
                records = listOf(incoming),
                conflicts = listOf(conflict),
                resolutions = mapOf(
                    incoming.record.recordId to RestoreConflictResolution.RESTORE_SEPARATE_COPY,
                ),
            ),
        )

        assertEquals(RestoreGatewayResult.InvalidConflictResolution, result)
        assertEquals(1, countRecords())
    }

    @Test
    fun successAuditFailureRollsBackEverySelectedRecord() = runTest {
        val gateway = gateway(auditIds = AuditEventIdGenerator { "same-audit-id" })
        val first = restored(HYDRATION, contract(), record())
        assertIs<RestoreGatewayResult.Applied>(gateway.apply(command(listOf(first))))
        val second = restored(
            HYDRATION,
            contract(),
            record(
                id = "00000000-0000-0000-0000-000000000002",
                revision = "10000000-0000-0000-0000-000000000002",
                value = "must roll back",
            ),
        )

        val result = gateway.apply(command(listOf(second)))

        assertIs<RestoreGatewayResult.AuditFailure>(result)
        assertEquals(1, countRecords())
        assertNull(database.wellnessRecords().findByRecordId(second.record.recordId.value))
        assertEquals(1, database.wellnessRecords().auditEvents().size)
    }

    private fun gateway(
        auditIds: AuditEventIdGenerator = RandomAuditEventIdGenerator,
        recordIds: RestoreRecordIdGenerator = RestoreRecordIdGenerator(RecordId::random),
        revisionIds: RestoreRevisionIdGenerator = RestoreRevisionIdGenerator(RevisionId::random),
    ): RoomRestoreGateway = RoomRestoreGateway(
        database = database,
        categories = listOf(
            RoomRestoreCategory(contract(HYDRATION, HYDRATION_TYPE), TestPayloadCodec),
            RoomRestoreCategory(contract(SLEEP, SLEEP_TYPE), TestPayloadCodec),
        ),
        auditIds = auditIds,
        recordIds = recordIds,
        revisionIds = revisionIds,
    )

    private fun command(
        records: List<RestoredBackupRecord>,
        conflicts: List<RestoreConflict> = emptyList(),
        resolutions: Map<RecordId, RestoreConflictResolution> = emptyMap(),
    ): RestoreApplyCommand = RestoreApplyCommand(
        records = records,
        selectedCategories = records.mapTo(linkedSetOf()) { it.category },
        conflictResolutions = resolutions,
        expectedConflicts = conflicts,
        restoredAt = RESTORED_AT,
        containerVersion = 1,
    )

    private fun restored(
        category: BackupCategoryId,
        contract: ReleasedRestoreCategory<TestPayload>,
        record: WellnessRecord<TestPayload>,
    ): RestoredBackupRecord = RestoredBackupRecord(category, record, contract)

    private fun contract(
        category: BackupCategoryId = HYDRATION,
        type: RecordType = HYDRATION_TYPE,
    ): ReleasedRestoreCategory<TestPayload> = ReleasedRestoreCategory(
        category = ReleasedBackupCategory(
            category,
            type,
            VERSION,
            BackupPayloadValidator { },
        ),
        payloadDecoder = BackupPayloadDecoder { TestPayload("unused") },
        payloadSemantics = BackupPayloadSemantics { local, incoming -> local == incoming },
    )

    private fun record(
        id: String = "00000000-0000-0000-0000-000000000001",
        type: RecordType = HYDRATION_TYPE,
        revision: String = "10000000-0000-0000-0000-000000000001",
        value: String = "water",
        externalId: String? = null,
    ): WellnessRecord<TestPayload> {
        val recordId = recordId(id)
        return WellnessRecord(
            recordId = recordId,
            recordType = type,
            schemaVersion = VERSION,
            status = RecordStatus.ACTIVE,
            eventTime = RecordTime.dateOnly(LocalDate.parse("2026-08-06")),
            createdAt = CREATED_AT,
            modifiedAt = CREATED_AT,
            revisions = listOf(
                RecordRevision(
                    revisionId = revisionId(revision),
                    recordId = recordId,
                    number = revisionNumber(1),
                    payload = TestPayload(value),
                    provenance = Provenance(
                        originType = OriginType.MANUAL,
                        acquisitionHistory = listOf(
                            AcquisitionEvent(AcquisitionMethod.MANUAL_ENTRY, CREATED_AT),
                        ),
                        details = SourceDetails(
                            application = SourceText.Known("personal-health"),
                            externalRecordId = externalId?.let(SourceText::Known)
                                ?: SourceText.Unknown,
                        ),
                    ),
                    createdAt = CREATED_AT,
                    change = RevisionChange.Created,
                ),
            ),
        )
    }

    private suspend fun stored(recordId: RecordId): WellnessRecord<TestPayload> =
        requireNotNull(database.wellnessRecords().findByRecordId(recordId.value))
            .toDomain(TestPayloadCodec)

    private suspend fun countRecords(): Int =
        database.wellnessRecords().query(
            HYDRATION_TYPE.value,
            VERSION.value,
            true,
        ).size +
            database.wellnessRecords().query(
                SLEEP_TYPE.value,
                VERSION.value,
                true,
            ).size

    private data class TestPayload(val value: String) : RecordPayload

    private object TestPayloadCodec : RecordPayloadCodec<TestPayload> {
        override fun encode(payload: TestPayload): ByteArray = payload.value.toByteArray()

        override fun decode(bytes: ByteArray): TestPayload = TestPayload(bytes.toString(Charsets.UTF_8))
    }

    private companion object {
        val HYDRATION = BackupCategoryId("hydration")
        val SLEEP = BackupCategoryId("sleep")
        val HYDRATION_TYPE = valid(RecordType.parse("wellness.hydration"))
        val SLEEP_TYPE = valid(RecordType.parse("wellness.sleep"))
        val VERSION = valid(SchemaVersion.of(1))
        val CREATED_AT: Instant = Instant.parse("2026-08-06T08:00:00Z")
        val RESTORED_AT: Instant = Instant.parse("2026-08-07T08:00:00Z")

        fun recordId(value: String): RecordId = valid(RecordId.parse(value))

        fun revisionId(value: String): RevisionId = valid(RevisionId.parse(value))

        fun revisionNumber(value: Int): RevisionNumber = valid(RevisionNumber.of(value))

        fun <T, E> valid(outcome: ValidationOutcome<T, E>): T =
            (outcome as ValidationOutcome.Valid).value
    }
}
