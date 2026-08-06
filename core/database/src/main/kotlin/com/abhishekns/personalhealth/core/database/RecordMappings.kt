package com.abhishekns.personalhealth.core.database

import com.abhishekns.personalhealth.core.data.RecordPayloadCodec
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
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder

internal enum class AuditEventType {
    CREATE,
    CORRECT,
    STATUS_CHANGE,
    DELETE,
    MIGRATION,
    INTEGRITY,
    BACKUP,
}

internal enum class AuditResult {
    SUCCESS,
    FAILURE,
}

internal class CorruptPersistedRecordException(
    recordId: String,
    field: String,
) : IllegalStateException("Persisted record $recordId has invalid $field")

internal fun <P : RecordPayload> WellnessRecord<P>.toRecordEntity(): RecordEntity {
    val encodedTime = eventTime.toEncoded()
    return RecordEntity(
        recordId = recordId.value,
        recordType = recordType.value,
        schemaVersion = schemaVersion.value,
        status = status.name,
        eventTimeKind = encodedTime.kind,
        eventTimeValue = encodedTime.value,
        eventTimeOffsetSeconds = encodedTime.offsetSeconds,
        eventTimePrecision = eventTime.precision.name,
        createdAt = createdAt.toStorageText(),
        modifiedAt = modifiedAt.toStorageText(),
        currentRevisionNumber = currentRevision.number.value,
        sourceIdentityKey = currentRevision.provenance.sourceIdentityKey(),
    )
}

internal data class RevisionEntities(
    val revision: RecordRevisionEntity,
    val acquisitions: List<AcquisitionEntity>,
    val transformations: List<TransformationEntity>,
    val changedFields: List<ChangedFieldEntity>,
)

internal fun <P : RecordPayload> RecordRevision<P>.toEntities(
    codec: RecordPayloadCodec<P>,
): RevisionEntities {
    val correction = change as? RevisionChange.Correction
    val details = provenance.details
    return RevisionEntities(
        revision = RecordRevisionEntity(
            revisionId = revisionId.value,
            recordId = recordId.value,
            revisionNumber = number.value,
            payloadBytes = codec.encode(payload).copyOf(),
            createdAt = createdAt.toStorageText(),
            changeKind = if (change == RevisionChange.Created) "CREATED" else "CORRECTION",
            previousRevisionId = correction?.previousRevisionId?.value,
            changeReason = correction?.reason,
            originType = provenance.originType.name,
            sourceApplication = details.application.knownValue(),
            sourceDevice = details.device.knownValue(),
            externalRecordId = details.externalRecordId.knownValue(),
            externalVersion = details.externalVersion.knownValue(),
            originalValue = provenance.originalRepresentation?.value,
            originalUnit = provenance.originalRepresentation?.unit?.knownValue(),
        ),
        acquisitions = provenance.acquisitionHistory.mapIndexed { index, event ->
            AcquisitionEntity(
                revisionId = revisionId.value,
                position = index,
                method = event.method.name,
                acquiredAt = event.acquiredAt.toStorageText(),
            )
        },
        transformations = provenance.transformations.mapIndexed { index, step ->
            TransformationEntity(
                revisionId = revisionId.value,
                position = index,
                identifier = step.identifier,
                version = step.version,
                appliedAt = step.appliedAt.toStorageText(),
            )
        },
        changedFields = correction?.changedFields.orEmpty().map {
            ChangedFieldEntity(revisionId.value, it.value)
        },
    )
}

internal fun <P : RecordPayload> RecordAggregate.toDomain(
    codec: RecordPayloadCodec<P>,
): WellnessRecord<P> {
    val id = record.recordId
    val revisions = revisions
        .sortedBy { it.revision.revisionNumber }
        .map { it.toDomain(codec, id) }
    if (revisions.lastOrNull()?.number?.value != record.currentRevisionNumber) {
        throw CorruptPersistedRecordException(id, "current revision")
    }
    return WellnessRecord(
        recordId = RecordId.parse(id).validOrCorrupt(id, "record id"),
        recordType = RecordType.parse(record.recordType).validOrCorrupt(id, "record type"),
        schemaVersion = SchemaVersion.of(record.schemaVersion).validOrCorrupt(id, "schema version"),
        status = enumOrCorrupt<RecordStatus>(record.status, id, "status"),
        eventTime = record.toRecordTime(id),
        createdAt = parseInstant(record.createdAt, id, "created time"),
        modifiedAt = parseInstant(record.modifiedAt, id, "modified time"),
        revisions = revisions,
    )
}

private fun <P : RecordPayload> RevisionAggregate.toDomain(
    codec: RecordPayloadCodec<P>,
    expectedRecordId: String,
): RecordRevision<P> {
    val entity = revision
    val revisionId = RevisionId.parse(entity.revisionId)
        .validOrCorrupt(expectedRecordId, "revision id")
    val change = when (entity.changeKind) {
        "CREATED" -> {
            if (entity.previousRevisionId != null || changedFields.isNotEmpty()) {
                throw CorruptPersistedRecordException(expectedRecordId, "creation metadata")
            }
            RevisionChange.Created
        }
        "CORRECTION" -> RevisionChange.Correction(
            previousRevisionId = RevisionId.parse(
                entity.previousRevisionId
                    ?: throw CorruptPersistedRecordException(
                        expectedRecordId,
                        "previous revision id",
                    ),
            ).validOrCorrupt(expectedRecordId, "previous revision id"),
            changedFields = changedFields.mapTo(linkedSetOf()) {
                FieldPath.parse(it.fieldPath)
                    .validOrCorrupt(expectedRecordId, "changed field")
            },
            reason = entity.changeReason,
        )
        else -> throw CorruptPersistedRecordException(expectedRecordId, "change kind")
    }
    val details = SourceDetails(
        application = entity.sourceApplication.toSourceText(),
        device = entity.sourceDevice.toSourceText(),
        externalRecordId = entity.externalRecordId.toSourceText(),
        externalVersion = entity.externalVersion.toSourceText(),
    )
    val provenance = Provenance(
        originType = enumOrCorrupt(entity.originType, expectedRecordId, "origin type"),
        acquisitionHistory = acquisitions.sortedBy { it.position }.map {
            AcquisitionEvent(
                method = enumOrCorrupt(
                    it.method,
                    expectedRecordId,
                    "acquisition method",
                ),
                acquiredAt = parseInstant(it.acquiredAt, expectedRecordId, "acquisition time"),
            )
        },
        details = details,
        originalRepresentation = entity.originalValue?.let {
            OriginalRepresentation(it, entity.originalUnit.toSourceText())
        },
        transformations = transformations.sortedBy { it.position }.map {
            TransformationStep(
                identifier = it.identifier,
                version = it.version,
                appliedAt = parseInstant(it.appliedAt, expectedRecordId, "transformation time"),
            )
        },
    )
    return RecordRevision(
        revisionId = revisionId,
        recordId = RecordId.parse(entity.recordId)
            .validOrCorrupt(expectedRecordId, "revision record id"),
        number = RevisionNumber.of(entity.revisionNumber)
            .validOrCorrupt(expectedRecordId, "revision number"),
        payload = codec.decode(entity.payloadBytes.copyOf()),
        provenance = provenance,
        createdAt = parseInstant(entity.createdAt, expectedRecordId, "revision time"),
        change = change,
    )
}

private fun RecordEntity.toRecordTime(recordId: String): RecordTime {
    val precision = enumOrCorrupt<TimePrecision>(
        eventTimePrecision,
        recordId,
        "event precision",
    )
    return when (eventTimeKind) {
        "DATE" -> {
            if (precision != TimePrecision.DATE || eventTimeOffsetSeconds != null) {
                throw CorruptPersistedRecordException(recordId, "date-only time")
            }
            RecordTime.dateOnly(
                parseDate(eventTimeValue, recordId, "event date"),
            )
        }
        "INSTANT" -> RecordTime.instant(
            parseInstant(eventTimeValue, recordId, "event instant"),
            precision,
        ).validOrCorrupt(recordId, "event precision")
        "OFFSET_DATE_TIME" -> RecordTime.offsetDateTime(
            parseDateTime(eventTimeValue, recordId, "event local date-time"),
            ZoneOffset.ofTotalSeconds(
                eventTimeOffsetSeconds
                    ?: throw CorruptPersistedRecordException(recordId, "event offset"),
            ),
            precision,
        ).validOrCorrupt(recordId, "event precision")
        else -> throw CorruptPersistedRecordException(recordId, "event time kind")
    }
}

private data class EncodedRecordTime(
    val kind: String,
    val value: String,
    val offsetSeconds: Int?,
)

private fun RecordTime.toEncoded(): EncodedRecordTime = when (this) {
    is RecordTime.DateOnly -> EncodedRecordTime("DATE", date.toString(), null)
    is RecordTime.InstantValue -> EncodedRecordTime("INSTANT", instant.toStorageText(), null)
    is RecordTime.OffsetDateTimeValue -> EncodedRecordTime(
        "OFFSET_DATE_TIME",
        localDateTime.toString(),
        offset.totalSeconds,
    )
}

private fun Provenance.sourceIdentityKey(): String? {
    val externalId = details.externalRecordId.knownValue() ?: return null
    val application = details.application.knownValue().orEmpty()
    val input = "${originType.name}\u0000$application\u0000$externalId"
    val bytes = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
    val digits = "0123456789abcdef"
    return buildString(bytes.size * 2) {
        bytes.forEach { byte ->
            val value = byte.toInt() and 0xff
            append(digits[value ushr 4])
            append(digits[value and 0x0f])
        }
    }
}

private fun SourceText.knownValue(): String? = when (this) {
    SourceText.Unknown -> null
    is SourceText.Known -> value
}

private fun String?.toSourceText(): SourceText =
    if (this == null) SourceText.Unknown else SourceText.Known(this)

private inline fun <reified T : Enum<T>> enumOrCorrupt(
    value: String,
    recordId: String,
    field: String,
): T = enumValues<T>().singleOrNull { it.name == value }
    ?: throw CorruptPersistedRecordException(recordId, field)

private fun parseInstant(value: String, recordId: String, field: String): Instant =
    try {
        Instant.parse(value)
    } catch (_: java.time.format.DateTimeParseException) {
        throw CorruptPersistedRecordException(recordId, field)
    }

internal fun Instant.toStorageText(): String = STORAGE_INSTANT_FORMATTER.format(this)

private val STORAGE_INSTANT_FORMATTER: DateTimeFormatter =
    DateTimeFormatterBuilder().appendInstant(9).toFormatter()

private fun parseDate(value: String, recordId: String, field: String): LocalDate =
    try {
        LocalDate.parse(value)
    } catch (_: java.time.format.DateTimeParseException) {
        throw CorruptPersistedRecordException(recordId, field)
    }

private fun parseDateTime(value: String, recordId: String, field: String): LocalDateTime =
    try {
        LocalDateTime.parse(value)
    } catch (_: java.time.format.DateTimeParseException) {
        throw CorruptPersistedRecordException(recordId, field)
    }

private fun <T, E> ValidationOutcome<T, E>.validOrCorrupt(
    recordId: String,
    field: String,
): T = when (this) {
    is ValidationOutcome.Valid -> value
    is ValidationOutcome.Invalid -> throw CorruptPersistedRecordException(recordId, field)
}
