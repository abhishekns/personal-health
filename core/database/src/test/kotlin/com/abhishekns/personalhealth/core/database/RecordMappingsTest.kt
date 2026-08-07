package com.abhishekns.personalhealth.core.database

import com.abhishekns.personalhealth.core.data.RecordPayloadCodec
import com.abhishekns.personalhealth.core.domain.CommonRecordValidator
import com.abhishekns.personalhealth.core.domain.CreateRecordCommand
import com.abhishekns.personalhealth.core.domain.CreateWellnessRecord
import com.abhishekns.personalhealth.core.model.AcquisitionEvent
import com.abhishekns.personalhealth.core.model.AcquisitionMethod
import com.abhishekns.personalhealth.core.model.OriginType
import com.abhishekns.personalhealth.core.model.OriginalRepresentation
import com.abhishekns.personalhealth.core.model.Provenance
import com.abhishekns.personalhealth.core.model.RecordPayload
import com.abhishekns.personalhealth.core.model.RecordTime
import com.abhishekns.personalhealth.core.model.RecordType
import com.abhishekns.personalhealth.core.model.SchemaVersion
import com.abhishekns.personalhealth.core.model.SourceDetails
import com.abhishekns.personalhealth.core.model.SourceText
import com.abhishekns.personalhealth.core.model.TimePrecision
import com.abhishekns.personalhealth.core.model.TransformationStep
import com.abhishekns.personalhealth.core.model.ValidationOutcome
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

class RecordMappingsTest {
    @Test
    fun `PH-FOUND-002 and 003 mapping preserves time and ordered provenance`() {
        val recordType = RecordType.parse("foundation.mapping").valid()
        val schemaVersion = SchemaVersion.of(1).valid()
        val createdAt = Instant.parse("2026-08-06T07:00:00.123456789Z")
        val manualAcquisition = AcquisitionEvent(
            AcquisitionMethod.MANUAL_ENTRY,
            createdAt.minusSeconds(10),
        )
        val restoreAcquisition = AcquisitionEvent(
            AcquisitionMethod.BACKUP_RESTORE,
            createdAt.minusSeconds(5),
        )
        val provenance = Provenance(
            originType = OriginType.MANUAL,
            acquisitionHistory = listOf(manualAcquisition, restoreAcquisition),
            details = SourceDetails(
                application = SourceText.Known("source-app"),
                device = SourceText.Known("source-device"),
                externalRecordId = SourceText.Known("external-record"),
                externalVersion = SourceText.Known("4"),
            ),
            originalRepresentation = OriginalRepresentation(
                value = "seed-value",
                unit = SourceText.Known("seed-unit"),
            ),
            transformations = listOf(
                TransformationStep("normalize", "1", createdAt.minusSeconds(4)),
                TransformationStep("canonicalize", "2", createdAt.minusSeconds(3)),
            ),
        )
        val validator = CommonRecordValidator { type, version ->
            type == recordType && version == schemaVersion
        }
        val command = CreateRecordCommand(
            recordType = recordType,
            schemaVersion = schemaVersion,
            eventTime = RecordTime.offsetDateTime(
                LocalDateTime.parse("2026-08-06T12:30:00.123456789"),
                ZoneOffset.ofHoursMinutes(5, 30),
                TimePrecision.NANOSECOND,
            ).valid(),
            provenance = provenance,
            payload = MappingPayload("payload"),
            committedAt = createdAt,
        )
        val record = CreateWellnessRecord(validator = validator).create(command).valid()
        val revisionEntities = record.currentRevision.toEntities(MappingPayloadCodec)
        val aggregate = RecordAggregate(
            record = record.toRecordEntity(),
            revisions = listOf(
                RevisionAggregate(
                    revision = revisionEntities.revision,
                    acquisitions = revisionEntities.acquisitions.reversed(),
                    transformations = revisionEntities.transformations.reversed(),
                    changedFields = revisionEntities.changedFields,
                ),
            ),
        )

        val restored = aggregate.toDomain(MappingPayloadCodec)

        assertEquals(record, restored)
        assertEquals(OriginType.MANUAL, restored.currentRevision.provenance.originType)
        assertEquals(
            listOf(AcquisitionMethod.MANUAL_ENTRY, AcquisitionMethod.BACKUP_RESTORE),
            restored.currentRevision.provenance.acquisitionHistory.map { it.method },
        )
        assertEquals(
            listOf("normalize", "canonicalize"),
            restored.currentRevision.provenance.transformations.map { it.identifier },
        )
        assertNotNull(aggregate.record.sourceIdentityKey)
    }

    @Test
    fun `PH-FOUND-009 audit representation has only allow-listed metadata`() {
        val fields = AuditEventEntity::class.java.declaredFields
            .map { it.name }
            .filterNot { it.startsWith("$") }
            .toSet()

        assertEquals(
            setOf(
                "eventId",
                "eventType",
                "occurredAt",
                "result",
                "appSchemaVersion",
                "recordId",
            ),
            fields,
        )
        assertEquals(
            setOf(
                "CREATE",
                "CORRECT",
                "STATUS_CHANGE",
                "DELETE",
                "SECURE_CLEANUP",
                "MIGRATION",
                "INTEGRITY",
                "BACKUP",
                "RESTORE",
            ),
            AuditEventType.entries.map { it.name }.toSet(),
        )
    }

    @Test
    fun `persisted instants retain nanoseconds and chronological sort order`() {
        val earlier = Instant.parse("2026-08-06T07:00:00Z")
        val later = Instant.parse("2026-08-06T07:00:00.100000001Z")

        assertEquals(earlier, Instant.parse(earlier.toStorageText()))
        assertEquals(later, Instant.parse(later.toStorageText()))
        assertEquals(
            listOf(earlier.toStorageText(), later.toStorageText()),
            listOf(later.toStorageText(), earlier.toStorageText()).sorted(),
        )
    }

    @Test
    fun `corruption diagnostics never contain stable identifiers or persisted values`() {
        val stableId = "8ea8f2f2-15a5-4e9f-b29e-6c69d89df444"
        val aggregate = RecordAggregate(
            record = RecordEntity(
                recordId = stableId,
                recordType = "INVALID SENSITIVE VALUE",
                schemaVersion = 1,
                status = "ACTIVE",
                eventTimeKind = "INSTANT",
                eventTimeValue = "2026-08-06T07:00:00.000000000Z",
                eventTimeOffsetSeconds = null,
                eventTimePrecision = "SECOND",
                createdAt = "2026-08-06T07:00:00.000000000Z",
                modifiedAt = "2026-08-06T07:00:00.000000000Z",
                currentRevisionNumber = 0,
                sourceIdentityKey = null,
            ),
            revisions = emptyList(),
        )

        val error = assertFailsWith<CorruptPersistedRecordException> {
            aggregate.toDomain(MappingPayloadCodec)
        }

        assertEquals(PersistedRecordCorruption.REVISION, error.corruption)
        assertFalse(error.message.orEmpty().contains(stableId))
        assertFalse(error.message.orEmpty().contains("SENSITIVE"))
    }
}

private data class MappingPayload(
    val value: String,
) : RecordPayload

private object MappingPayloadCodec : RecordPayloadCodec<MappingPayload> {
    override fun encode(payload: MappingPayload): ByteArray =
        payload.value.toByteArray(Charsets.UTF_8)

    override fun decode(bytes: ByteArray): MappingPayload =
        MappingPayload(bytes.toString(Charsets.UTF_8))
}

private fun <T, E> ValidationOutcome<T, E>.valid(): T = when (this) {
    is ValidationOutcome.Valid -> value
    is ValidationOutcome.Invalid -> error("Expected valid value, got $errors")
}
