package com.abhishekns.personalhealth.core.database

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.abhishekns.personalhealth.core.data.ChangeRecordStatusCommand
import com.abhishekns.personalhealth.core.data.ChangeRecordStatusResult
import com.abhishekns.personalhealth.core.data.CorrectRecordCommand
import com.abhishekns.personalhealth.core.data.CorrectRecordResult
import com.abhishekns.personalhealth.core.data.CreateRecordResult
import com.abhishekns.personalhealth.core.data.DeleteRecordCommand
import com.abhishekns.personalhealth.core.data.DeleteRecordResult
import com.abhishekns.personalhealth.core.data.PersistenceConflict
import com.abhishekns.personalhealth.core.data.RecordPayloadCodec
import com.abhishekns.personalhealth.core.data.RecordQuery
import com.abhishekns.personalhealth.core.data.expectedVersion
import com.abhishekns.personalhealth.core.domain.CommonRecordValidator
import com.abhishekns.personalhealth.core.domain.CreateRecordCommand
import com.abhishekns.personalhealth.core.model.AcquisitionEvent
import com.abhishekns.personalhealth.core.model.AcquisitionMethod
import com.abhishekns.personalhealth.core.model.FieldPath
import com.abhishekns.personalhealth.core.model.OriginType
import com.abhishekns.personalhealth.core.model.Provenance
import com.abhishekns.personalhealth.core.model.RecordPayload
import com.abhishekns.personalhealth.core.model.RecordStatus
import com.abhishekns.personalhealth.core.model.RecordTime
import com.abhishekns.personalhealth.core.model.RecordType
import com.abhishekns.personalhealth.core.model.SchemaVersion
import com.abhishekns.personalhealth.core.model.SourceDetails
import com.abhishekns.personalhealth.core.model.SourceText
import com.abhishekns.personalhealth.core.model.TimePrecision
import com.abhishekns.personalhealth.core.model.TransformationStep
import com.abhishekns.personalhealth.core.model.ValidationOutcome
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(AndroidJUnit4::class)
class RoomWellnessRecordRepositoryInstrumentedTest {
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
    fun createAndAuditCommitAtomically() = runTest {
        val repository = repository()
        val created = assertIs<CreateRecordResult.Created<TestPayload>>(
            repository.create(command("atomic-create")),
        ).record

        assertEquals(created, repository.read(created.recordId))
        assertEquals(
            listOf("CREATE" to created.recordId.value),
            database.wellnessRecords().auditEvents().map { it.eventType to it.recordId },
        )
    }

    @Test
    fun failedAuditRollsBackCorrection() = runTest {
        val repository = repository(AuditEventIdGenerator { "duplicate-audit-id" })
        val created = assertIs<CreateRecordResult.Created<TestPayload>>(
            repository.create(command("before-failed-correction")),
        ).record

        assertFails {
            repository.correct(
                CorrectRecordCommand(
                    recordId = created.recordId,
                    expectedVersion = created.expectedVersion(),
                    replacement = TestPayload("must-not-commit"),
                    changedFields = setOf(valueField),
                    correctedAt = created.modifiedAt.plusSeconds(1),
                ),
            )
        }

        val persisted = requireNotNull(repository.read(created.recordId))
        assertEquals(listOf("before-failed-correction"), persisted.revisions.map { it.payload.value })
        assertEquals(1, database.wellnessRecords().auditEvents().size)
    }

    @Test
    fun correctionsRemainImmutableAndOrdered() = runTest {
        val repository = repository()
        val initial = assertIs<CreateRecordResult.Created<TestPayload>>(
            repository.create(command("one")),
        ).record
        val first = assertIs<CorrectRecordResult.Corrected<TestPayload>>(
            repository.correct(
                correction(initial, "two", initial.modifiedAt.plusSeconds(1)),
            ),
        ).record
        val second = assertIs<CorrectRecordResult.Corrected<TestPayload>>(
            repository.correct(
                correction(first, "three", first.modifiedAt.plusSeconds(1)),
            ),
        ).record

        val persisted = requireNotNull(repository.read(second.recordId))
        assertEquals(listOf(1, 2, 3), persisted.revisions.map { it.number.value })
        assertEquals(listOf("one", "two", "three"), persisted.revisions.map { it.payload.value })
    }

    @Test
    fun provenanceRoundTripsRestoreAcquisitionWithoutChangingOrigin() = runTest {
        val repository = repository()
        val provenance = provenance(
            externalId = "external-round-trip",
            includeRestore = true,
        )
        val created = assertIs<CreateRecordResult.Created<TestPayload>>(
            repository.create(command("provenance", provenance)),
        ).record

        val restored = requireNotNull(repository.read(created.recordId))
            .currentRevision.provenance

        assertEquals(OriginType.MANUAL, restored.originType)
        assertEquals(
            listOf(AcquisitionMethod.MANUAL_ENTRY, AcquisitionMethod.BACKUP_RESTORE),
            restored.acquisitionHistory.map { it.method },
        )
        assertEquals(provenance.details, restored.details)
        assertEquals(provenance.transformations, restored.transformations)
    }

    @Test
    fun enteredInErrorIsExcludedByDefaultAndCanBeRestored() = runTest {
        val repository = repository()
        val active = assertIs<CreateRecordResult.Created<TestPayload>>(
            repository.create(command("status")),
        ).record
        val enteredInError = assertIs<ChangeRecordStatusResult.Changed<TestPayload>>(
            repository.markEnteredInError(
                ChangeRecordStatusCommand(
                    active.recordId,
                    active.expectedVersion(),
                    active.modifiedAt.plusSeconds(1),
                ),
            ),
        ).record

        assertNull(repository.read(active.recordId))
        assertEquals(emptyList(), repository.query(RecordQuery(recordType)))
        assertEquals(emptyList(), repository.observe(RecordQuery(recordType)).first())
        assertEquals(
            RecordStatus.ENTERED_IN_ERROR,
            repository.read(active.recordId, includeEnteredInError = true)?.status,
        )

        val restored = assertIs<ChangeRecordStatusResult.Changed<TestPayload>>(
            repository.restoreEnteredInError(
                ChangeRecordStatusCommand(
                    enteredInError.recordId,
                    enteredInError.expectedVersion(),
                    enteredInError.modifiedAt.plusSeconds(1),
                ),
            ),
        ).record
        assertEquals(RecordStatus.ACTIVE, repository.read(restored.recordId)?.status)
    }

    @Test
    fun staleWriterReceivesTypedConflict() = runTest {
        val repository = repository()
        val initial = assertIs<CreateRecordResult.Created<TestPayload>>(
            repository.create(command("initial")),
        ).record
        assertIs<CorrectRecordResult.Corrected<TestPayload>>(
            repository.correct(
                correction(initial, "winner", initial.modifiedAt.plusSeconds(1)),
            ),
        )

        val conflict = assertIs<CorrectRecordResult.Conflict>(
            repository.correct(
                correction(initial, "stale", initial.modifiedAt.plusSeconds(2)),
            ),
        )

        assertEquals(PersistenceConflict.StaleRecord(initial.recordId), conflict.conflict)
        assertEquals(
            "winner",
            repository.read(initial.recordId)?.currentRevision?.payload?.value,
        )
    }

    @Test
    fun sourceIdentityConstraintMakesRepeatedImportIdempotent() = runTest {
        val repository = repository()
        val source = provenance(externalId = "same-external-id")
        assertIs<CreateRecordResult.Created<TestPayload>>(
            repository.create(command("first", source)),
        )

        val duplicate = assertIs<CreateRecordResult.Conflict>(
            repository.create(command("second", source)),
        )

        assertEquals(PersistenceConflict.SourceIdentity, duplicate.conflict)
        assertEquals(1, repository.query(RecordQuery(recordType)).size)
    }

    @Test
    fun permanentDeleteCascadesSensitiveRowsAndLeavesNoIdentifierTombstone() = runTest {
        val repository = repository()
        val created = assertIs<CreateRecordResult.Created<TestPayload>>(
            repository.create(command("sensitive-delete-seed")),
        ).record
        val corrected = assertIs<CorrectRecordResult.Corrected<TestPayload>>(
            repository.correct(
                correction(created, "sensitive-history-seed", created.modifiedAt.plusSeconds(1)),
            ),
        ).record

        assertEquals(
            DeleteRecordResult.Deleted,
            repository.permanentlyDelete(
                DeleteRecordCommand(
                    corrected.recordId,
                    corrected.expectedVersion(),
                    corrected.modifiedAt.plusSeconds(1),
                ),
            ),
        )

        assertNull(repository.read(corrected.recordId, includeEnteredInError = true))
        assertEquals(emptyList(), repository.query(RecordQuery(recordType, true)))
        assertEquals(0, rowCount("record_revisions"))
        assertEquals(0, rowCount("record_acquisitions"))
        assertEquals(0, rowCount("record_transformations"))
        assertEquals(0, rowCount("revision_changed_fields"))
        assertTrue(database.wellnessRecords().auditEvents().all { it.recordId == null })
    }

    @Test
    fun foreignKeysAndAuditColumnAllowListAreEnforced() {
        val sqlite = database.openHelper.writableDatabase
        val foreignKeys = sqlite.query("PRAGMA foreign_keys").use { cursor ->
            check(cursor.moveToFirst())
            cursor.getInt(0)
        }
        val auditColumns = sqlite.query("PRAGMA table_info(record_audit_events)").use { cursor ->
            buildSet {
                val nameIndex = cursor.getColumnIndexOrThrow("name")
                while (cursor.moveToNext()) add(cursor.getString(nameIndex))
            }
        }

        assertEquals(1, foreignKeys)
        assertEquals(
            setOf(
                "event_id",
                "event_type",
                "occurred_at",
                "result",
                "app_schema_version",
                "record_id",
            ),
            auditColumns,
        )
        assertFails {
            sqlite.execSQL(
                """
                INSERT INTO record_acquisitions(revision_id, position, method, acquired_at)
                VALUES('missing-revision', 0, 'MANUAL_ENTRY', '2026-08-06T07:00:00Z')
                """.trimIndent(),
            )
        }
        sqlite.execSQL(
            """
            INSERT INTO wellness_records(
                record_id,
                record_type,
                schema_version,
                status,
                event_time_kind,
                event_time_value,
                event_time_offset_seconds,
                event_time_precision,
                created_at,
                modified_at,
                current_revision_number,
                source_identity_key
            ) VALUES(
                '00000000-0000-0000-0000-000000000001',
                'foundation.test',
                1,
                'ACTIVE',
                'INSTANT',
                '2026-08-06T07:00:00Z',
                NULL,
                'SECOND',
                '2026-08-06T07:00:00Z',
                '2026-08-06T07:00:00Z',
                1,
                NULL
            )
            """.trimIndent(),
        )
        assertFails {
            sqlite.execSQL(
                """
                INSERT INTO record_revisions(
                    revision_id,
                    record_id,
                    revision_number,
                    payload_bytes,
                    created_at,
                    change_kind,
                    previous_revision_id,
                    change_reason,
                    origin_type,
                    source_application,
                    source_device,
                    external_record_id,
                    external_version,
                    original_value,
                    original_unit
                ) VALUES(
                    '00000000-0000-0000-0000-000000000002',
                    '00000000-0000-0000-0000-000000000001',
                    2,
                    X'00',
                    '2026-08-06T07:00:00Z',
                    'CREATED',
                    NULL,
                    NULL,
                    'MANUAL',
                    NULL,
                    NULL,
                    NULL,
                    NULL,
                    NULL,
                    NULL
                )
                """.trimIndent(),
            )
        }
    }

    private fun repository(
        auditIds: AuditEventIdGenerator = AuditEventIdGenerator {
            UUID.randomUUID().toString()
        },
    ): RoomWellnessRecordRepository<TestPayload> =
        RoomWellnessRecordRepository(
            database = database,
            recordType = recordType,
            schemaVersion = schemaVersion,
            codec = TestPayloadCodec,
            validator = validator,
            auditIds = auditIds,
        )

    private fun command(
        value: String,
        provenance: Provenance = provenance(),
    ): CreateRecordCommand<TestPayload> =
        CreateRecordCommand(
            recordType = recordType,
            schemaVersion = schemaVersion,
            eventTime = RecordTime.instant(baseTime, TimePrecision.NANOSECOND).valid(),
            provenance = provenance,
            payload = TestPayload(value),
            committedAt = baseTime,
        )

    private fun correction(
        record: com.abhishekns.personalhealth.core.model.WellnessRecord<TestPayload>,
        value: String,
        correctedAt: Instant,
    ): CorrectRecordCommand<TestPayload> =
        CorrectRecordCommand(
            recordId = record.recordId,
            expectedVersion = record.expectedVersion(),
            replacement = TestPayload(value),
            changedFields = setOf(valueField),
            correctedAt = correctedAt,
            reason = "user correction",
        )

    private fun provenance(
        externalId: String? = null,
        includeRestore: Boolean = false,
    ): Provenance =
        Provenance(
            originType = OriginType.MANUAL,
            acquisitionHistory = buildList {
                add(AcquisitionEvent(AcquisitionMethod.MANUAL_ENTRY, baseTime.minusSeconds(2)))
                if (includeRestore) {
                    add(AcquisitionEvent(AcquisitionMethod.BACKUP_RESTORE, baseTime.minusSeconds(1)))
                }
            },
            details = SourceDetails(
                application = SourceText.Known("fixture-source"),
                device = SourceText.Known("fixture-device"),
                externalRecordId = externalId?.let(SourceText::Known) ?: SourceText.Unknown,
                externalVersion = SourceText.Known("1"),
            ),
            transformations = listOf(
                TransformationStep("fixture-transform", "1", baseTime.minusSeconds(1)),
            ),
        )

    private fun rowCount(table: String): Int =
        database.openHelper.readableDatabase.query("SELECT COUNT(*) FROM $table").use { cursor ->
            check(cursor.moveToFirst())
            cursor.getInt(0)
        }

    private companion object {
        val baseTime: Instant = Instant.parse("2026-08-06T07:00:00.123456789Z")
        val recordType: RecordType = RecordType.parse("foundation.test").valid()
        val schemaVersion: SchemaVersion = SchemaVersion.of(1).valid()
        val valueField: FieldPath = FieldPath.parse("value").valid()
        val validator = CommonRecordValidator { type, version ->
            type == recordType && version == schemaVersion
        }
    }
}

private data class TestPayload(
    val value: String,
) : RecordPayload

private object TestPayloadCodec : RecordPayloadCodec<TestPayload> {
    override fun encode(payload: TestPayload): ByteArray =
        payload.value.toByteArray(Charsets.UTF_8)

    override fun decode(bytes: ByteArray): TestPayload =
        TestPayload(bytes.toString(Charsets.UTF_8))
}

private fun <T, E> ValidationOutcome<T, E>.valid(): T = when (this) {
    is ValidationOutcome.Valid -> value
    is ValidationOutcome.Invalid -> error("Expected valid value, got $errors")
}
