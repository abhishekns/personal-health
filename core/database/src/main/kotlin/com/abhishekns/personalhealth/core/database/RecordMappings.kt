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
    SECURE_CLEANUP,
    MIGRATION,
    INTEGRITY,
    BACKUP,
    RESTORE,
}

internal enum class AuditResult {
    SUCCESS,
    FAILURE,
}

internal enum class PersistedRecordCorruption {
    IDENTITY,
    SCHEMA,
    STATUS,
    TIME,
    REVISION,
    PROVENANCE,
    CHANGE,
    DOMAIN_STRUCTURE,
    SECURE_CLEANUP_STATE,
}

internal class CorruptPersistedRecordException(
    val corruption: PersistedRecordCorruption,
) : IllegalStateException("Persisted record failed integrity validation: ${corruption.name}")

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
        .map { it.toDomain(codec) }
    if (revisions.lastOrNull()?.number?.value != record.currentRevisionNumber) {
        throw CorruptPersistedRecordException(PersistedRecordCorruption.REVISION)
    }
    return WellnessRecord(
        recordId = RecordId.parse(id).validOrCorrupt(PersistedRecordCorruption.IDENTITY),
        recordType = RecordType.parse(record.recordType)
            .validOrCorrupt(PersistedRecordCorruption.SCHEMA),
        schemaVersion = SchemaVersion.of(record.schemaVersion)
            .validOrCorrupt(PersistedRecordCorruption.SCHEMA),
        status = enumOrCorrupt(record.status, PersistedRecordCorruption.STATUS),
        eventTime = record.toRecordTime(),
        createdAt = parseInstant(record.createdAt, PersistedRecordCorruption.TIME),
        modifiedAt = parseInstant(record.modifiedAt, PersistedRecordCorruption.TIME),
        revisions = revisions,
    )
}

private fun <P : RecordPayload> RevisionAggregate.toDomain(
    codec: RecordPayloadCodec<P>,
): RecordRevision<P> {
    val entity = revision
    val revisionId = RevisionId.parse(entity.revisionId)
        .validOrCorrupt(PersistedRecordCorruption.REVISION)
    val change = when (entity.changeKind) {
        "CREATED" -> {
            if (entity.previousRevisionId != null || changedFields.isNotEmpty()) {
                throw CorruptPersistedRecordException(PersistedRecordCorruption.CHANGE)
            }
            RevisionChange.Created
        }
        "CORRECTION" -> RevisionChange.Correction(
            previousRevisionId = RevisionId.parse(
                entity.previousRevisionId
                    ?: throw CorruptPersistedRecordException(PersistedRecordCorruption.CHANGE),
            ).validOrCorrupt(PersistedRecordCorruption.CHANGE),
            changedFields = changedFields.mapTo(linkedSetOf()) {
                FieldPath.parse(it.fieldPath)
                    .validOrCorrupt(PersistedRecordCorruption.CHANGE)
            },
            reason = entity.changeReason,
        )
        else -> throw CorruptPersistedRecordException(PersistedRecordCorruption.CHANGE)
    }
    val details = SourceDetails(
        application = entity.sourceApplication.toSourceText(),
        device = entity.sourceDevice.toSourceText(),
        externalRecordId = entity.externalRecordId.toSourceText(),
        externalVersion = entity.externalVersion.toSourceText(),
    )
    val provenance = Provenance(
        originType = enumOrCorrupt(
            entity.originType,
            PersistedRecordCorruption.PROVENANCE,
        ),
        acquisitionHistory = acquisitions.sortedBy { it.position }.map {
            AcquisitionEvent(
                method = enumOrCorrupt(
                    it.method,
                    PersistedRecordCorruption.PROVENANCE,
                ),
                acquiredAt = parseInstant(
                    it.acquiredAt,
                    PersistedRecordCorruption.PROVENANCE,
                ),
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
                appliedAt = parseInstant(
                    it.appliedAt,
                    PersistedRecordCorruption.PROVENANCE,
                ),
            )
        },
    )
    return RecordRevision(
        revisionId = revisionId,
        recordId = RecordId.parse(entity.recordId)
            .validOrCorrupt(PersistedRecordCorruption.REVISION),
        number = RevisionNumber.of(entity.revisionNumber)
            .validOrCorrupt(PersistedRecordCorruption.REVISION),
        payload = codec.decode(entity.payloadBytes.copyOf()),
        provenance = provenance,
        createdAt = parseInstant(entity.createdAt, PersistedRecordCorruption.REVISION),
        change = change,
    )
}

private fun RecordEntity.toRecordTime(): RecordTime {
    val precision = enumOrCorrupt<TimePrecision>(
        eventTimePrecision,
        PersistedRecordCorruption.TIME,
    )
    return when (eventTimeKind) {
        "DATE" -> {
            if (precision != TimePrecision.DATE || eventTimeOffsetSeconds != null) {
                throw CorruptPersistedRecordException(PersistedRecordCorruption.TIME)
            }
            RecordTime.dateOnly(
                parseDate(eventTimeValue, PersistedRecordCorruption.TIME),
            )
        }
        "INSTANT" -> RecordTime.instant(
            parseInstant(eventTimeValue, PersistedRecordCorruption.TIME),
            precision,
        ).validOrCorrupt(PersistedRecordCorruption.TIME)
        "OFFSET_DATE_TIME" -> RecordTime.offsetDateTime(
            parseDateTime(eventTimeValue, PersistedRecordCorruption.TIME),
            ZoneOffset.ofTotalSeconds(
                eventTimeOffsetSeconds
                    ?: throw CorruptPersistedRecordException(PersistedRecordCorruption.TIME),
            ),
            precision,
        ).validOrCorrupt(PersistedRecordCorruption.TIME)
        else -> throw CorruptPersistedRecordException(PersistedRecordCorruption.TIME)
    }
}

internal data class EncodedRecordTime(
    val kind: String,
    val value: String,
    val offsetSeconds: Int?,
)

internal fun RecordTime.toEncoded(): EncodedRecordTime = when (this) {
    is RecordTime.DateOnly -> EncodedRecordTime("DATE", date.toString(), null)
    is RecordTime.InstantValue -> EncodedRecordTime("INSTANT", instant.toStorageText(), null)
    is RecordTime.OffsetDateTimeValue -> EncodedRecordTime(
        "OFFSET_DATE_TIME",
        localDateTime.toString(),
        offset.totalSeconds,
    )
}

internal fun Provenance.sourceIdentityKey(): String? {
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
    corruption: PersistedRecordCorruption,
): T = enumValues<T>().singleOrNull { it.name == value }
    ?: throw CorruptPersistedRecordException(corruption)

private fun parseInstant(
    value: String,
    corruption: PersistedRecordCorruption,
): Instant =
    try {
        Instant.parse(value)
    } catch (_: java.time.format.DateTimeParseException) {
        throw CorruptPersistedRecordException(corruption)
    }

internal fun Instant.toStorageText(): String = STORAGE_INSTANT_FORMATTER.format(this)

private val STORAGE_INSTANT_FORMATTER: DateTimeFormatter =
    DateTimeFormatterBuilder().appendInstant(9).toFormatter()

private fun parseDate(
    value: String,
    corruption: PersistedRecordCorruption,
): LocalDate =
    try {
        LocalDate.parse(value)
    } catch (_: java.time.format.DateTimeParseException) {
        throw CorruptPersistedRecordException(corruption)
    }

private fun parseDateTime(
    value: String,
    corruption: PersistedRecordCorruption,
): LocalDateTime =
    try {
        LocalDateTime.parse(value)
    } catch (_: java.time.format.DateTimeParseException) {
        throw CorruptPersistedRecordException(corruption)
    }

private fun <T, E> ValidationOutcome<T, E>.validOrCorrupt(
    corruption: PersistedRecordCorruption,
): T = when (this) {
    is ValidationOutcome.Valid -> value
    is ValidationOutcome.Invalid -> throw CorruptPersistedRecordException(corruption)
}
