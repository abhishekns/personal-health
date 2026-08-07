package com.abhishekns.personalhealth.core.backup

import com.abhishekns.personalhealth.core.model.AcquisitionEvent
import com.abhishekns.personalhealth.core.model.AcquisitionMethod
import com.abhishekns.personalhealth.core.model.FieldPath
import com.abhishekns.personalhealth.core.model.OriginType
import com.abhishekns.personalhealth.core.model.OriginalRepresentation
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
import com.abhishekns.personalhealth.core.model.TimePrecision
import com.abhishekns.personalhealth.core.model.TransformationStep
import com.abhishekns.personalhealth.core.model.ValidationOutcome
import com.abhishekns.personalhealth.core.model.WellnessRecord
import kotlinx.coroutines.runBlocking
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.concurrent.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EncryptedRestoreServiceTest {
    @Test
    fun `authenticated preview round trips typed records before selected atomic apply`() = runBlocking {
        val hydration = record(
            id = "00000000-0000-0000-0000-000000000001",
            type = HYDRATION_TYPE,
            time = valid(
                RecordTime.offsetDateTime(
                    LocalDateTime.parse("2026-08-06T13:30:00"),
                    ZoneOffset.ofHoursMinutes(5, 30),
                    TimePrecision.SECOND,
                ),
            ),
            note = "पानी νερό",
        )
        val sleep = record(
            id = "00000000-0000-0000-0000-000000000002",
            type = SLEEP_TYPE,
            time = RecordTime.dateOnly(LocalDate.parse("2026-08-05")),
            note = "rested",
        )
        val document = document(listOf(snapshot(HYDRATION, hydration), snapshot(SLEEP, sleep)), "a")
        val staging = InMemoryStagingArea()
        val gateway = RecordingGateway()
        val audits = mutableListOf<RestoreAuditMetadata>()
        val callerSecret = "a".toCharArray()

        val ready = assertIs<RestorePreviewResult.Ready>(
            service(gateway, staging, audits).preview(
                RestoreDocumentSelection.Selected(document),
                MutableBackupPassphrase.forRestore(callerSecret),
            ),
        )

        assertTrue(callerSecret.all { it == '\u0000' })
        assertEquals(0, gateway.applyCommands.size)
        assertEquals(
            listOf(
                RestoreCategoryPreview(HYDRATION, VERSION, 1),
                RestoreCategoryPreview(SLEEP, VERSION, 1),
            ),
            ready.session.preview.categories,
        )
        assertEquals(listOf(hydration, sleep), gateway.inspected.single().map { it.record })
        assertEquals(1, staging.activeCount)
        assertTrue(audits.isEmpty())

        val result = assertIs<RestoreResult.Success>(
            ready.session.confirm(
                RestoreConfirmation(
                    selectedCategories = setOf(HYDRATION),
                    conflictResolutions = emptyMap(),
                ),
            ),
        )

        assertEquals(1, result.receipt.insertedRecordCount)
        assertEquals(setOf(HYDRATION), result.receipt.categories)
        assertEquals(listOf(HYDRATION), gateway.applyCommands.single().records.map { it.category })
        assertFalse(result.plaintextCleanupFailed)
        assertEquals(0, staging.activeCount)
    }

    @Test
    fun `wrong secret tamper truncation appended bytes version and hostile KDF never parse`() =
        runBlocking {
            val valid = document(
                listOf(snapshot(HYDRATION, record(type = HYDRATION_TYPE))),
                "historical",
            ).bytes
            val cases = listOf(
                valid to "wrong",
                valid.copyOf().also { it[it.lastIndex] = (it.last() + 1).toByte() } to "historical",
                valid.copyOf(valid.size - 1) to "historical",
                valid + 0x01 to "historical",
                valid.copyOf().also { it[4] = 2 } to "historical",
                valid.copyOf().also {
                    ByteBuffer.wrap(it, 9, 4).putInt(KdfPolicy.OPERATIONAL_MAXIMUM_MEMORY_KIBIBYTES + 1)
                } to "historical",
            )

            cases.forEach { (bytes, secret) ->
                val gateway = RecordingGateway()
                val staging = InMemoryStagingArea()
                val audits = mutableListOf<RestoreAuditMetadata>()
                val result = service(gateway, staging, audits).preview(
                    RestoreDocumentSelection.Selected(ByteDocument(bytes)),
                    MutableBackupPassphrase.forRestore(secret.toCharArray()),
                )

                assertIs<RestorePreviewResult.Failure>(result)
                assertTrue(gateway.inspected.isEmpty())
                assertEquals(0, staging.activeCount)
                assertEquals(1, audits.size)
                assertEquals(BackupAuditResult.FAILURE, audits.single().result)
                assertNull(audits.single().recordCount)
                assertTrue(audits.single().categories.isEmpty())
            }
        }

    @Test
    fun `unknown category schema and bounded JSON fail only after authentication`() = runBlocking {
        val hydration = record(type = HYDRATION_TYPE)
        val unknownCategoryDocument = document(listOf(snapshot(HYDRATION, hydration)), "a")
        val schemaTwo = ReleasedBackupCategory(
            HYDRATION,
            HYDRATION_TYPE,
            valid(SchemaVersion.of(2)),
            PAYLOAD_VALIDATOR,
        )
        val schemaDocument = document(
            listOf(
                BackupCategorySnapshot(
                    schemaTwo,
                    listOf(
                        BackupRecordJsonMapper.map(
                            hydration.copy(schemaVersion = schemaTwo.schemaVersion),
                            PAYLOAD_MAPPER,
                        ),
                    ),
                ),
            ),
            "a",
        )

        val unknown = service(
            gateway = RecordingGateway(),
            restoreCategories = listOf(restoreCategory(SLEEP, SLEEP_TYPE)),
        ).preview(
            RestoreDocumentSelection.Selected(unknownCategoryDocument),
            MutableBackupPassphrase.forRestore("a".toCharArray()),
        )
        val unsupportedSchema = service(gateway = RecordingGateway()).preview(
            RestoreDocumentSelection.Selected(schemaDocument),
            MutableBackupPassphrase.forRestore("a".toCharArray()),
        )
        val boundedJson = service(
            gateway = RecordingGateway(),
            limits = BackupLimits(json = JsonLimits(maximumDepth = 3, maximumStringLength = 16_384)),
        ).preview(
            RestoreDocumentSelection.Selected(unknownCategoryDocument),
            MutableBackupPassphrase.forRestore("a".toCharArray()),
        )

        assertIs<RestoreFailure.Validation>(assertIs<RestorePreviewResult.Failure>(unknown).reason)
        assertIs<RestoreFailure.Validation>(
            assertIs<RestorePreviewResult.Failure>(unsupportedSchema).reason,
        )
        assertIs<RestoreFailure.Validation>(
            assertIs<RestorePreviewResult.Failure>(boundedJson).reason,
        )
        Unit
    }

    @Test
    fun `explicit conflict choices gate mutation and cancellation cleans staging`() = runBlocking {
        val incoming = record(type = HYDRATION_TYPE)
        val conflict = RestoreConflict.RecordIdentity(
            incomingRecordId = incoming.recordId,
            localRevisionId = revisionId("90000000-0000-0000-0000-000000000001"),
            incomingRevisionId = incoming.currentRevision.revisionId,
            separateCopyAllowed = true,
        )
        val gateway = RecordingGateway(
            inspection = RestoreInspection(listOf(conflict), 0),
        )
        val staging = InMemoryStagingArea()
        val ready = assertIs<RestorePreviewResult.Ready>(
            service(gateway, staging).preview(
                RestoreDocumentSelection.Selected(
                    document(listOf(snapshot(HYDRATION, incoming)), "a"),
                ),
                MutableBackupPassphrase.forRestore("a".toCharArray()),
            ),
        )

        val result = ready.session.confirm(
            RestoreConfirmation(
                selectedCategories = setOf(HYDRATION),
                conflictResolutions = mapOf(incoming.recordId to RestoreConflictResolution.CANCEL),
            ),
        )

        assertIs<RestoreFailure.Cancelled>(assertIs<RestoreResult.Failure>(result).reason)
        assertTrue(gateway.applyCommands.isEmpty())
        assertEquals(0, staging.activeCount)
    }

    @Test
    fun `picker and coroutine cancellation clear secrets and current plaintext`() = runBlocking {
        val pickerSecret = "a".toCharArray()
        val picker = service(RecordingGateway()).preview(
            RestoreDocumentSelection.Cancelled,
            MutableBackupPassphrase.forRestore(pickerSecret),
        )
        assertIs<RestoreFailure.Cancelled>(assertIs<RestorePreviewResult.Failure>(picker).reason)
        assertTrue(pickerSecret.all { it == '\u0000' })

        val staging = InMemoryStagingArea()
        val gateway = RecordingGateway(inspectFailure = CancellationException("cancelled"))
        val secret = "a".toCharArray()
        assertFailsWith<CancellationException> {
            service(gateway, staging).preview(
                RestoreDocumentSelection.Selected(
                    document(listOf(snapshot(HYDRATION, record(type = HYDRATION_TYPE))), "a"),
                ),
                MutableBackupPassphrase.forRestore(secret),
            )
        }
        assertTrue(secret.all { it == '\u0000' })
        assertEquals(0, staging.activeCount)
    }

    @Test
    fun `restore secret accepts historical strength but rejects invalid Unicode and is metadata only`() {
        val weak = "a".toCharArray()
        MutableBackupPassphrase.forRestore(weak).close()
        assertTrue(weak.all { it == '\u0000' })
        val invalid = charArrayOf('\uD800')
        assertFailsWith<IllegalArgumentException> {
            MutableBackupPassphrase.forRestore(invalid)
        }
        assertTrue(invalid.all { it == '\u0000' })
        assertEquals(
            setOf(
                "categories",
                "containerVersion",
                "failureCode",
                "occurredAt",
                "recordCount",
                "result",
            ),
            RestoreAuditMetadata::class.java.declaredFields
                .filterNot { it.isSynthetic }
                .map { it.name }
                .toSet(),
        )
    }

    private fun service(
        gateway: RecordingGateway,
        staging: InMemoryStagingArea = InMemoryStagingArea(),
        audits: MutableList<RestoreAuditMetadata> = mutableListOf(),
        restoreCategories: List<ReleasedRestoreCategory<TestPayload>> = listOf(
            restoreCategory(HYDRATION, HYDRATION_TYPE),
            restoreCategory(SLEEP, SLEEP_TYPE),
        ),
        limits: BackupLimits = BackupLimits(),
    ): EncryptedRestoreService = EncryptedRestoreService(
        restoreCategories = restoreCategories,
        gateway = gateway,
        auditSink = RestoreAuditSink { audits += it },
        clock = Clock.fixed(RESTORED_AT, ZoneOffset.UTC),
        limits = limits,
        container = container(limits),
        stagingArea = staging,
    )

    private fun document(
        snapshots: List<BackupCategorySnapshot>,
        passphrase: String,
    ): ByteDocument {
        val staging = InMemoryStagingArea()
        val codec = BackupPayloadCodec(BackupLimits())
        val preparation = codec.preparation(staging, CREATED_AT, "0.1.0")
        val payload = try {
            snapshots.forEach(preparation::add)
            preparation.finish()
        } finally {
            preparation.close()
        }
        return try {
            val output = ByteArrayOutputStream()
            container(BackupLimits()).encrypt(
                payload.zipLength,
                passphrase.toCharArray(),
                output,
            ) { encrypted -> codec.write(payload, encrypted) }
            ByteDocument(output.toByteArray())
        } finally {
            assertTrue(payload.delete())
        }
    }

    private fun snapshot(
        id: BackupCategoryId,
        record: WellnessRecord<TestPayload>,
    ): BackupCategorySnapshot = BackupCategorySnapshot(
        category = ReleasedBackupCategory(
            id = id,
            recordType = record.recordType,
            schemaVersion = record.schemaVersion,
            payloadValidator = PAYLOAD_VALIDATOR,
        ),
        records = listOf(BackupRecordJsonMapper.map(record, PAYLOAD_MAPPER)),
    )

    private fun restoreCategory(
        id: BackupCategoryId,
        type: RecordType,
    ): ReleasedRestoreCategory<TestPayload> = ReleasedRestoreCategory(
        category = ReleasedBackupCategory(id, type, VERSION, PAYLOAD_VALIDATOR),
        payloadDecoder = BackupPayloadDecoder { payload ->
            TestPayload(
                note = payload.string("note"),
                value = payload.number("value"),
                unit = payload.string("unit"),
            )
        },
        payloadSemantics = BackupPayloadSemantics { local, incoming -> local == incoming },
    )

    private fun record(
        id: String = "00000000-0000-0000-0000-000000000001",
        type: RecordType,
        time: RecordTime = RecordTime.dateOnly(LocalDate.parse("2026-08-06")),
        note: String = "water",
    ): WellnessRecord<TestPayload> {
        val recordId = recordId(id)
        val identitySuffix = id.takeLast(12)
        val firstRevisionId = revisionId("10000000-0000-0000-0000-$identitySuffix")
        val provenance = Provenance(
            originType = OriginType.MANUAL,
            acquisitionHistory = listOf(
                AcquisitionEvent(AcquisitionMethod.MANUAL_ENTRY, CREATED_AT),
            ),
            details = SourceDetails(
                application = SourceText.Known("स्वास्थ्य"),
                device = SourceText.Known("τηλέφωνο"),
                externalVersion = SourceText.Known("1"),
            ),
            originalRepresentation = OriginalRepresentation("250.00", SourceText.Known("mL")),
            transformations = listOf(
                TransformationStep("canonical-volume", "1", CREATED_AT),
            ),
        )
        return WellnessRecord(
            recordId = recordId,
            recordType = type,
            schemaVersion = VERSION,
            status = RecordStatus.ACTIVE,
            eventTime = time,
            createdAt = CREATED_AT,
            modifiedAt = CREATED_AT.plusSeconds(1),
            revisions = listOf(
                RecordRevision(
                    revisionId = firstRevisionId,
                    recordId = recordId,
                    number = revisionNumber(1),
                    payload = TestPayload(note, "250.00", "millilitre"),
                    provenance = provenance,
                    createdAt = CREATED_AT,
                    change = RevisionChange.Created,
                ),
                RecordRevision(
                    revisionId = revisionId("20000000-0000-0000-0000-$identitySuffix"),
                    recordId = recordId,
                    number = revisionNumber(2),
                    payload = TestPayload("$note corrected", "275.00", "millilitre"),
                    provenance = provenance,
                    createdAt = CREATED_AT.plusSeconds(1),
                    change = RevisionChange.Correction(
                        previousRevisionId = firstRevisionId,
                        changedFields = setOf(fieldPath("amount.value")),
                        reason = "माप सुधारा",
                    ),
                ),
            ),
        )
    }

    private class RecordingGateway(
        private val inspection: RestoreInspection = RestoreInspection(emptyList(), 0),
        private val inspectFailure: Throwable? = null,
        private val applyResult: RestoreGatewayResult = RestoreGatewayResult.Applied(1, 0),
    ) : RestoreGateway {
        val inspected = mutableListOf<List<RestoredBackupRecord>>()
        val applyCommands = mutableListOf<RestoreApplyCommand>()

        override suspend fun inspect(records: List<RestoredBackupRecord>): RestoreInspection {
            inspectFailure?.let { throw it }
            inspected += records
            return inspection
        }

        override suspend fun apply(command: RestoreApplyCommand): RestoreGatewayResult {
            applyCommands += command
            return applyResult
        }
    }

    private class ByteDocument(val bytes: ByteArray) : RestoreDocument {
        override fun openInput(): InputStream = ByteArrayInputStream(bytes)

        override fun persistedLength(): Long = bytes.size.toLong()
    }

    private class InMemoryStagingArea(
        private val deleteResult: Boolean = true,
    ) : BackupStagingArea {
        private val files = mutableListOf<MemoryFile>()
        val activeCount: Int
            get() = files.count { !it.deleted }

        override fun recover() {
            files.forEach { it.delete() }
        }

        override fun create(): BackupStagedFile =
            MemoryFile(deleteResult).also(files::add)
    }

    private class MemoryFile(
        private val deleteResult: Boolean,
    ) : BackupStagedFile {
        private var bytes = ByteArray(0)
        var deleted = false
            private set

        override fun openOutput(): OutputStream = object : ByteArrayOutputStream() {
            override fun close() {
                super.close()
                bytes = toByteArray()
            }
        }

        override fun openInput(): InputStream {
            check(!deleted)
            return ByteArrayInputStream(bytes)
        }

        override fun length(): Long = bytes.size.toLong()

        override fun delete(): Boolean {
            if (deleteResult) {
                bytes.fill(0)
                bytes = ByteArray(0)
                deleted = true
            }
            return deleteResult
        }
    }

    private data class TestPayload(
        val note: String,
        val value: String,
        val unit: String,
    ) : RecordPayload

    private companion object {
        val HYDRATION = BackupCategoryId("hydration")
        val SLEEP = BackupCategoryId("sleep")
        val HYDRATION_TYPE = valid(RecordType.parse("wellness.hydration"))
        val SLEEP_TYPE = valid(RecordType.parse("wellness.sleep"))
        val VERSION = valid(SchemaVersion.of(1))
        val CREATED_AT: Instant = Instant.parse("2026-08-06T08:00:00Z")
        val RESTORED_AT: Instant = Instant.parse("2026-08-07T08:00:00Z")
        val PAYLOAD_MAPPER = BackupPayloadMapper<TestPayload> {
            jsonObject(
                "note" to it.note.json(),
                "unit" to it.unit.json(),
                "value" to JsonValue.NumberValue(it.value),
            )
        }
        val PAYLOAD_VALIDATOR = BackupPayloadValidator {
            require(it.fields.keys == setOf("note", "unit", "value"))
            it.string("note")
            it.string("unit")
            it.number("value")
        }

        fun container(limits: BackupLimits): PhBackupContainer = PhBackupContainer(
            parameters = Argon2idParameters(1, 1, 1),
            policy = PhBackupContainer.RESTORE_POLICY,
            keyDeriver = KeyDeriver { passphrase, salt, _, destination ->
                val digest = MessageDigest.getInstance("SHA-256")
                digest.update(String(passphrase).toByteArray())
                digest.update(salt)
                digest.digest().copyInto(destination, endIndex = destination.size)
            },
            secureRandom = SecureRandom(),
            limits = limits,
        )

        fun JsonValue.ObjectValue.string(name: String): String =
            (fields[name] as JsonValue.StringValue).value

        fun JsonValue.ObjectValue.number(name: String): String =
            (fields[name] as JsonValue.NumberValue).value

        fun recordId(value: String): RecordId = valid(RecordId.parse(value))

        fun revisionId(value: String): RevisionId = valid(RevisionId.parse(value))

        fun revisionNumber(value: Int): RevisionNumber = valid(RevisionNumber.of(value))

        fun fieldPath(value: String): FieldPath = valid(FieldPath.parse(value))

        fun <T, E> valid(outcome: ValidationOutcome<T, E>): T =
            (outcome as ValidationOutcome.Valid).value
    }
}
