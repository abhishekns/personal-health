package com.abhishekns.personalhealth.core.domain

import com.abhishekns.personalhealth.core.model.Provenance
import com.abhishekns.personalhealth.core.model.RecordPayload
import com.abhishekns.personalhealth.core.model.RecordRevision
import com.abhishekns.personalhealth.core.model.RecordStatus
import com.abhishekns.personalhealth.core.model.RecordTime
import com.abhishekns.personalhealth.core.model.RecordType
import com.abhishekns.personalhealth.core.model.RevisionChange
import com.abhishekns.personalhealth.core.model.RevisionNumber
import com.abhishekns.personalhealth.core.model.SchemaVersion
import com.abhishekns.personalhealth.core.model.ValidationOutcome
import com.abhishekns.personalhealth.core.model.WellnessRecord
import java.time.Instant

data class CreateRecordCommand<P : RecordPayload>(
    val recordType: RecordType,
    val schemaVersion: SchemaVersion,
    val eventTime: RecordTime,
    val provenance: Provenance,
    val payload: P,
    val committedAt: Instant,
)

class CreateWellnessRecord(
    private val recordIds: RecordIdGenerator = RandomRecordIdGenerator,
    private val revisionIds: RevisionIdGenerator = RandomRevisionIdGenerator,
    private val validator: CommonRecordValidator,
) {
    fun <P : RecordPayload> create(
        command: CreateRecordCommand<P>,
    ): ValidationOutcome<WellnessRecord<P>, StructuralValidationError> {
        val recordId = recordIds.generate()
        val revision = RecordRevision(
            revisionId = revisionIds.generate(),
            recordId = recordId,
            number = validRevisionNumber(1),
            payload = command.payload,
            provenance = command.provenance,
            createdAt = command.committedAt,
            change = RevisionChange.Created,
        )
        val record = WellnessRecord(
            recordId = recordId,
            recordType = command.recordType,
            schemaVersion = command.schemaVersion,
            status = RecordStatus.ACTIVE,
            eventTime = command.eventTime,
            createdAt = command.committedAt,
            modifiedAt = command.committedAt,
            revisions = listOf(revision),
        )
        return validator.validate(record)
    }
}

internal fun validRevisionNumber(value: Int): RevisionNumber =
    when (val result = RevisionNumber.of(value)) {
        is ValidationOutcome.Valid -> result.value
        is ValidationOutcome.Invalid -> error("Internal revision number must be positive")
    }
