package com.abhishekns.personalhealth.core.domain

import com.abhishekns.personalhealth.core.model.AcquisitionEvent
import com.abhishekns.personalhealth.core.model.AcquisitionMethod
import com.abhishekns.personalhealth.core.model.FieldPath
import com.abhishekns.personalhealth.core.model.OriginType
import com.abhishekns.personalhealth.core.model.Provenance
import com.abhishekns.personalhealth.core.model.RecordPayload
import com.abhishekns.personalhealth.core.model.RecordTime
import com.abhishekns.personalhealth.core.model.RecordType
import com.abhishekns.personalhealth.core.model.SchemaVersion
import com.abhishekns.personalhealth.core.model.TimePrecision
import com.abhishekns.personalhealth.core.model.ValidationOutcome
import com.abhishekns.personalhealth.core.model.WellnessRecord
import java.time.Instant

internal data class TestPayload(
    val value: Int,
) : RecordPayload

internal object TestFixtures {
    val recordType: RecordType = RecordType.parse("foundation.test").validValue()
    val schemaVersion: SchemaVersion = SchemaVersion.of(1).validValue()
    val valueField: FieldPath = FieldPath.parse("value").validValue()
    val committedAt: Instant = Instant.parse("2026-08-06T06:22:47Z")
    val validator = CommonRecordValidator { type, version ->
        type == recordType && version == schemaVersion
    }

    fun record(payload: TestPayload = TestPayload(1)): WellnessRecord<TestPayload> {
        val command = CreateRecordCommand(
            recordType = recordType,
            schemaVersion = schemaVersion,
            eventTime = RecordTime.instant(committedAt, TimePrecision.SECOND).validValue(),
            provenance = Provenance(
                originType = OriginType.MANUAL,
                acquisitionHistory = listOf(
                    AcquisitionEvent(AcquisitionMethod.MANUAL_ENTRY, committedAt),
                ),
            ),
            payload = payload,
            committedAt = committedAt,
        )
        return CreateWellnessRecord(validator = validator).create(command).validValue()
    }
}

internal fun <T, E> ValidationOutcome<T, E>.validValue(): T =
    when (this) {
        is ValidationOutcome.Valid -> value
        is ValidationOutcome.Invalid -> error("Expected valid outcome, got $errors")
    }
