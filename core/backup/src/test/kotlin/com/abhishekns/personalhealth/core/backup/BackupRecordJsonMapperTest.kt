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
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class BackupRecordJsonMapperTest {
    @Test
    fun `stable JSON preserves offset provenance revisions units and multilingual text`() {
        val recordId = recordId("00000000-0000-0000-0000-000000000001")
        val firstRevision = revisionId("10000000-0000-0000-0000-000000000001")
        val provenance = Provenance(
            originType = OriginType.MANUAL,
            acquisitionHistory = listOf(
                AcquisitionEvent(AcquisitionMethod.MANUAL_ENTRY, Instant.parse("2026-08-06T08:00:00Z")),
            ),
            details = SourceDetails(
                application = SourceText.Known("व्यक्तिगत स्वास्थ्य"),
                device = SourceText.Known("τηλέφωνο"),
            ),
            originalRepresentation = OriginalRepresentation("250.00", SourceText.Known("mL")),
            transformations = listOf(
                TransformationStep("canonical-volume", "1", Instant.parse("2026-08-06T08:00:01Z")),
            ),
        )
        val record = WellnessRecord(
            recordId = recordId,
            recordType = valid(RecordType.parse("wellness.hydration")),
            schemaVersion = valid(SchemaVersion.of(1)),
            status = RecordStatus.ACTIVE,
            eventTime = valid(
                RecordTime.offsetDateTime(
                    LocalDateTime.parse("2026-08-06T13:30:00"),
                    ZoneOffset.ofHoursMinutes(5, 30),
                    TimePrecision.SECOND,
                ),
            ),
            createdAt = Instant.parse("2026-08-06T08:00:00Z"),
            modifiedAt = Instant.parse("2026-08-06T09:00:00Z"),
            revisions = listOf(
                RecordRevision(
                    firstRevision,
                    recordId,
                    revisionNumber(1),
                    TestPayload("पानी", "250.00", "millilitre"),
                    provenance,
                    Instant.parse("2026-08-06T08:00:00Z"),
                    RevisionChange.Created,
                ),
                RecordRevision(
                    revisionId("10000000-0000-0000-0000-000000000002"),
                    recordId,
                    revisionNumber(2),
                    TestPayload("νερό", "275.00", "millilitre"),
                    provenance,
                    Instant.parse("2026-08-06T09:00:00Z"),
                    RevisionChange.Correction(
                        firstRevision,
                        setOf(fieldPath("amount.value")),
                        "माप सुधारा",
                    ),
                ),
            ),
        )
        val mapper = BackupPayloadMapper<TestPayload> {
            jsonObject(
                "note" to it.note.json(),
                "unit" to it.unit.json(),
                "value" to JsonValue.NumberValue(it.value),
            )
        }

        val first = CanonicalJson.encode(BackupRecordJsonMapper.map(record, mapper))
        val second = CanonicalJson.encode(BackupRecordJsonMapper.map(record, mapper))
        val text = first.toString(Charsets.UTF_8)

        assertTrue(first.contentEquals(second))
        assertTrue(text.contains("\"offset\":\"+05:30\""))
        assertTrue(text.contains("\"previousRevisionId\":\"${firstRevision.value}\""))
        assertTrue(text.contains("\"unit\":\"millilitre\""))
        assertTrue(text.contains("माप सुधारा"))
        assertTrue(text.contains("τηλέφωνο"))
        assertEquals(2, "\"revisionId\"".toRegex().findAll(text).count())

        val dateOnlyText = CanonicalJson.encode(
            BackupRecordJsonMapper.map(
                record.copy(eventTime = RecordTime.dateOnly(LocalDate.parse("2026-08-06"))),
                mapper,
            ),
        ).toString(Charsets.UTF_8)
        assertTrue(dateOnlyText.contains("\"kind\":\"date\""))
        assertTrue(dateOnlyText.contains("\"precision\":\"date\""))
        assertTrue(dateOnlyText.contains("\"value\":\"2026-08-06\""))
        assertTrue(!dateOnlyText.contains("\"offset\""))
    }
}

private data class TestPayload(
    val note: String,
    val value: String,
    val unit: String,
) : RecordPayload

private fun recordId(value: String): RecordId = valid(RecordId.parse(value))

private fun revisionId(value: String): RevisionId = valid(RevisionId.parse(value))

private fun revisionNumber(value: Int): RevisionNumber = valid(RevisionNumber.of(value))

private fun fieldPath(value: String): FieldPath = valid(FieldPath.parse(value))

private fun <T, E> valid(outcome: ValidationOutcome<T, E>): T =
    (outcome as ValidationOutcome.Valid).value
