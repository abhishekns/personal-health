package com.abhishekns.personalhealth.core.domain

import com.abhishekns.personalhealth.core.model.FieldPath
import com.abhishekns.personalhealth.core.model.Provenance
import com.abhishekns.personalhealth.core.model.RecordPayload
import com.abhishekns.personalhealth.core.model.RecordRevision
import com.abhishekns.personalhealth.core.model.RecordTime
import com.abhishekns.personalhealth.core.model.RevisionChange
import com.abhishekns.personalhealth.core.model.WellnessRecord
import java.time.Instant

sealed interface CorrectionOutcome<out P : RecordPayload> {
    data class Corrected<P : RecordPayload>(
        val record: WellnessRecord<P>,
    ) : CorrectionOutcome<P>

    data class Rejected(
        val error: CorrectionError,
    ) : CorrectionOutcome<Nothing>
}

sealed interface CorrectionError {
    data object NoChangedFields : CorrectionError

    data object CorrectionNotAfterCurrentRevision : CorrectionError

    data object DuplicateRevisionIdentity : CorrectionError

    data class InvalidRecord(
        val errors: List<StructuralValidationError>,
    ) : CorrectionError
}

class CorrectionPolicy(
    private val revisionIds: RevisionIdGenerator = RandomRevisionIdGenerator,
    private val validator: CommonRecordValidator,
) {
    fun <P : RecordPayload> correct(
        record: WellnessRecord<P>,
        replacement: P,
        changedFields: Set<FieldPath>,
        correctedAt: Instant,
        replacementEventTime: RecordTime? = null,
        replacementProvenance: Provenance? = null,
        reason: String? = null,
    ): CorrectionOutcome<P> {
        when (val validation = validator.validate(record)) {
            is com.abhishekns.personalhealth.core.model.ValidationOutcome.Invalid ->
                return CorrectionOutcome.Rejected(CorrectionError.InvalidRecord(validation.errors))

            is com.abhishekns.personalhealth.core.model.ValidationOutcome.Valid -> Unit
        }
        if (changedFields.isEmpty()) {
            return CorrectionOutcome.Rejected(CorrectionError.NoChangedFields)
        }
        if (!correctedAt.isAfter(record.modifiedAt)) {
            return CorrectionOutcome.Rejected(CorrectionError.CorrectionNotAfterCurrentRevision)
        }

        val revisionId = revisionIds.generate()
        if (record.revisions.any { it.revisionId == revisionId }) {
            return CorrectionOutcome.Rejected(CorrectionError.DuplicateRevisionIdentity)
        }
        val current = record.currentRevision
        val revision = RecordRevision(
            revisionId = revisionId,
            recordId = record.recordId,
            number = current.number.next(),
            payload = replacement,
            provenance = replacementProvenance ?: current.provenance,
            createdAt = correctedAt,
            change = RevisionChange.Correction(
                previousRevisionId = current.revisionId,
                changedFields = changedFields.toSet(),
                reason = reason,
            ),
        )
        val corrected = record.copy(
            eventTime = replacementEventTime ?: record.eventTime,
            modifiedAt = correctedAt,
            revisions = record.revisions + revision,
        )
        return when (val validation = validator.validate(corrected)) {
            is com.abhishekns.personalhealth.core.model.ValidationOutcome.Valid ->
                CorrectionOutcome.Corrected(validation.value)

            is com.abhishekns.personalhealth.core.model.ValidationOutcome.Invalid ->
                CorrectionOutcome.Rejected(CorrectionError.InvalidRecord(validation.errors))
        }
    }
}
