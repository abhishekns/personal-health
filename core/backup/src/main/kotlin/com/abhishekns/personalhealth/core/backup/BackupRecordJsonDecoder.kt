package com.abhishekns.personalhealth.core.backup

import com.abhishekns.personalhealth.core.domain.CommonRecordValidator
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
import com.abhishekns.personalhealth.core.model.RevisionChange
import com.abhishekns.personalhealth.core.model.RevisionId
import com.abhishekns.personalhealth.core.model.RevisionNumber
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

internal object BackupRecordJsonDecoder {
    fun <P : RecordPayload> decode(
        value: JsonValue.ObjectValue,
        contract: ReleasedRestoreCategory<P>,
    ): WellnessRecord<P> {
        val category = contract.category
        val recordId = RecordId.parse(value.string("recordId")).valid()
        val recordType = category.recordType
        val schemaVersion = category.schemaVersion
        require(value.string("recordType") == recordType.value)
        require(value.int("schemaVersion") == schemaVersion.value)
        val revisions = value.array("revisions").values.map { revisionValue ->
            revisionValue.objectValue().toRevision(recordId, contract)
        }
        val record = WellnessRecord(
            recordId = recordId,
            recordType = recordType,
            schemaVersion = schemaVersion,
            status = when (value.string("status")) {
                "active" -> RecordStatus.ACTIVE
                "entered-in-error" -> RecordStatus.ENTERED_IN_ERROR
                else -> error("Unsupported record status")
            },
            eventTime = value.objectField("eventTime").toRecordTime(),
            createdAt = Instant.parse(value.string("createdAt")),
            modifiedAt = Instant.parse(value.string("modifiedAt")),
            revisions = revisions,
        )
        val validated = when (
            CommonRecordValidator { type, version ->
                type == recordType && version == schemaVersion
            }.validate(record)
        ) {
            is ValidationOutcome.Valid -> record
            is ValidationOutcome.Invalid -> error("Restored record failed structural validation")
        }
        contract.recordValidator.validate(validated)
        return validated
    }

    private fun <P : RecordPayload> JsonValue.ObjectValue.toRevision(
        recordId: RecordId,
        contract: ReleasedRestoreCategory<P>,
    ): RecordRevision<P> {
        val payloadValue = objectField("payload")
        contract.category.payloadValidator.validate(payloadValue)
        return RecordRevision(
            revisionId = RevisionId.parse(string("revisionId")).valid(),
            recordId = RecordId.parse(string("recordId")).valid().also {
                require(it == recordId) { "Revision record identity mismatch" }
            },
            number = RevisionNumber.of(int("number")).valid(),
            payload = contract.payloadDecoder.decode(payloadValue),
            provenance = objectField("provenance").toProvenance(),
            createdAt = Instant.parse(string("createdAt")),
            change = objectField("change").toRevisionChange(),
        )
    }

    private fun JsonValue.ObjectValue.toRecordTime(): RecordTime {
        val precision = string("precision").enumValue<TimePrecision>()
        return when (string("kind")) {
            "date" -> RecordTime.dateOnly(LocalDate.parse(string("value")))
            "instant" -> RecordTime.instant(
                Instant.parse(string("value")),
                precision,
            ).valid()
            "offset-date-time" -> RecordTime.offsetDateTime(
                LocalDateTime.parse(string("value")),
                ZoneOffset.of(string("offset")),
                precision,
            ).valid()
            else -> error("Unsupported event time kind")
        }
    }

    private fun JsonValue.ObjectValue.toRevisionChange(): RevisionChange =
        when (string("kind")) {
            "created" -> RevisionChange.Created
            "correction" -> RevisionChange.Correction(
                previousRevisionId = RevisionId.parse(string("previousRevisionId")).valid(),
                changedFields = array("changedFields").values.mapTo(linkedSetOf()) {
                    FieldPath.parse((it as? JsonValue.StringValue)?.value.orEmpty()).valid()
                },
                reason = nullableString("reason"),
            )
            else -> error("Unsupported revision change")
        }

    private fun JsonValue.ObjectValue.toProvenance(): Provenance {
        val detailsValue = objectField("details")
        val original = when (val value = fields.getValue("originalRepresentation")) {
            JsonValue.NullValue -> null
            is JsonValue.ObjectValue -> OriginalRepresentation(
                value = value.string("value"),
                unit = value.nullableString("unit").toSourceText(),
            )
            else -> error("Invalid original representation")
        }
        return Provenance(
            originType = string("originType").enumValue(),
            acquisitionHistory = array("acquisitionHistory").values.map {
                val event = it.objectValue()
                AcquisitionEvent(
                    method = event.string("method").enumValue(),
                    acquiredAt = Instant.parse(event.string("acquiredAt")),
                )
            },
            details = SourceDetails(
                application = detailsValue.nullableString("application").toSourceText(),
                device = detailsValue.nullableString("device").toSourceText(),
                externalRecordId = detailsValue.nullableString("externalRecordId").toSourceText(),
                externalVersion = detailsValue.nullableString("externalVersion").toSourceText(),
            ),
            originalRepresentation = original,
            transformations = array("transformations").values.map {
                val step = it.objectValue()
                TransformationStep(
                    identifier = step.string("identifier"),
                    version = step.string("version"),
                    appliedAt = Instant.parse(step.string("appliedAt")),
                )
            },
        )
    }

    private fun String?.toSourceText(): SourceText =
        if (this == null) SourceText.Unknown else SourceText.Known(this)

    private inline fun <reified T : Enum<T>> String.enumValue(): T {
        val normalized = uppercase().replace('-', '_')
        return enumValues<T>().singleOrNull { it.name == normalized }
            ?: error("Unsupported ${T::class.java.simpleName}")
    }

    private fun JsonValue.objectValue(): JsonValue.ObjectValue =
        this as? JsonValue.ObjectValue ?: error("Expected JSON object")

    private fun JsonValue.ObjectValue.objectField(name: String): JsonValue.ObjectValue =
        fields[name] as? JsonValue.ObjectValue ?: error("Expected object field $name")

    private fun JsonValue.ObjectValue.array(name: String): JsonValue.ArrayValue =
        fields[name] as? JsonValue.ArrayValue ?: error("Expected array field $name")

    private fun JsonValue.ObjectValue.string(name: String): String =
        (fields[name] as? JsonValue.StringValue)?.value ?: error("Expected string field $name")

    private fun JsonValue.ObjectValue.nullableString(name: String): String? = when (
        val value = fields[name] ?: error("Missing field $name")
    ) {
        JsonValue.NullValue -> null
        is JsonValue.StringValue -> value.value
        else -> error("Expected nullable string field $name")
    }

    private fun JsonValue.ObjectValue.int(name: String): Int =
        (fields[name] as? JsonValue.NumberValue)?.value?.toIntOrNull()
            ?: error("Expected integer field $name")

    private fun <T, E> ValidationOutcome<T, E>.valid(): T =
        (this as? ValidationOutcome.Valid)?.value ?: error("Invalid restored value")
}
