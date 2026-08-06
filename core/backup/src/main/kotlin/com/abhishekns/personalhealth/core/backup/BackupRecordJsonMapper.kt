package com.abhishekns.personalhealth.core.backup

import com.abhishekns.personalhealth.core.model.Provenance
import com.abhishekns.personalhealth.core.model.RecordPayload
import com.abhishekns.personalhealth.core.model.RecordRevision
import com.abhishekns.personalhealth.core.model.RecordTime
import com.abhishekns.personalhealth.core.model.RevisionChange
import com.abhishekns.personalhealth.core.model.SourceText
import com.abhishekns.personalhealth.core.model.WellnessRecord

internal object BackupRecordJsonMapper {
    fun <P : RecordPayload> map(
        record: WellnessRecord<P>,
        payloadMapper: BackupPayloadMapper<P>,
    ): JsonValue.ObjectValue = jsonObject(
        "createdAt" to record.createdAt.toString().json(),
        "eventTime" to record.eventTime.toJson(),
        "modifiedAt" to record.modifiedAt.toString().json(),
        "recordId" to record.recordId.value.json(),
        "recordType" to record.recordType.value.json(),
        "revisions" to jsonArray(record.revisions.map { it.toJson(payloadMapper) }),
        "schemaVersion" to record.schemaVersion.value.json(),
        "status" to record.status.name.lowercase().replace('_', '-').json(),
    )

    private fun RecordTime.toJson(): JsonValue.ObjectValue = when (this) {
        is RecordTime.DateOnly -> jsonObject(
            "kind" to "date".json(),
            "precision" to precision.name.lowercase().json(),
            "value" to date.toString().json(),
        )
        is RecordTime.InstantValue -> jsonObject(
            "kind" to "instant".json(),
            "precision" to precision.name.lowercase().json(),
            "value" to instant.toString().json(),
        )
        is RecordTime.OffsetDateTimeValue -> jsonObject(
            "kind" to "offset-date-time".json(),
            "offset" to offset.id.json(),
            "precision" to precision.name.lowercase().json(),
            "value" to localDateTime.toString().json(),
        )
    }

    private fun <P : RecordPayload> RecordRevision<P>.toJson(
        payloadMapper: BackupPayloadMapper<P>,
    ): JsonValue.ObjectValue {
        val correction = change as? RevisionChange.Correction
        return jsonObject(
            "change" to if (correction == null) {
                jsonObject("kind" to "created".json())
            } else {
                jsonObject(
                    "changedFields" to jsonArray(
                        correction.changedFields.sortedBy { it.value }.map { it.value.json() },
                    ),
                    "kind" to "correction".json(),
                    "previousRevisionId" to correction.previousRevisionId.value.json(),
                    "reason" to correction.reason.nullableJson(),
                )
            },
            "createdAt" to createdAt.toString().json(),
            "number" to number.value.json(),
            "payload" to payloadMapper.map(payload),
            "provenance" to provenance.toJson(),
            "recordId" to recordId.value.json(),
            "revisionId" to revisionId.value.json(),
        )
    }

    private fun Provenance.toJson(): JsonValue.ObjectValue = jsonObject(
        "acquisitionHistory" to jsonArray(acquisitionHistory.map {
            jsonObject(
                "acquiredAt" to it.acquiredAt.toString().json(),
                "method" to it.method.name.lowercase().replace('_', '-').json(),
            )
        }),
        "details" to jsonObject(
            "application" to details.application.valueOrNull().nullableJson(),
            "device" to details.device.valueOrNull().nullableJson(),
            "externalRecordId" to details.externalRecordId.valueOrNull().nullableJson(),
            "externalVersion" to details.externalVersion.valueOrNull().nullableJson(),
        ),
        "originalRepresentation" to (originalRepresentation?.let {
            jsonObject(
                "unit" to it.unit.valueOrNull().nullableJson(),
                "value" to it.value.json(),
            )
        } ?: JsonValue.NullValue),
        "originType" to originType.name.lowercase().replace('_', '-').json(),
        "transformations" to jsonArray(transformations.map {
            jsonObject(
                "appliedAt" to it.appliedAt.toString().json(),
                "identifier" to it.identifier.json(),
                "version" to it.version.json(),
            )
        }),
    )

    private fun SourceText.valueOrNull(): String? = when (this) {
        SourceText.Unknown -> null
        is SourceText.Known -> value
    }
}
