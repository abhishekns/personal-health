package com.abhishekns.personalhealth.core.domain

import com.abhishekns.personalhealth.core.model.RecordPayload
import com.abhishekns.personalhealth.core.model.RecordStatus
import com.abhishekns.personalhealth.core.model.WellnessRecord
import java.time.Instant

sealed interface StatusTransitionOutcome<out P : RecordPayload> {
    data class Transitioned<P : RecordPayload>(
        val record: WellnessRecord<P>,
    ) : StatusTransitionOutcome<P>

    data class Rejected(
        val error: StatusTransitionError,
    ) : StatusTransitionOutcome<Nothing>
}

sealed interface StatusTransitionError {
    data class AlreadyInStatus(val status: RecordStatus) : StatusTransitionError

    data object TransitionNotAfterCurrentModification : StatusTransitionError

    data class InvalidRecord(val errors: List<StructuralValidationError>) : StatusTransitionError
}

class RecordStatusPolicy(
    private val validator: CommonRecordValidator,
) {
    fun <P : RecordPayload> transition(
        record: WellnessRecord<P>,
        target: RecordStatus,
        changedAt: Instant,
    ): StatusTransitionOutcome<P> {
        when (val validation = validator.validate(record)) {
            is com.abhishekns.personalhealth.core.model.ValidationOutcome.Invalid ->
                return StatusTransitionOutcome.Rejected(StatusTransitionError.InvalidRecord(validation.errors))

            is com.abhishekns.personalhealth.core.model.ValidationOutcome.Valid -> Unit
        }
        if (record.status == target) {
            return StatusTransitionOutcome.Rejected(StatusTransitionError.AlreadyInStatus(target))
        }
        if (!changedAt.isAfter(record.modifiedAt)) {
            return StatusTransitionOutcome.Rejected(
                StatusTransitionError.TransitionNotAfterCurrentModification,
            )
        }

        return StatusTransitionOutcome.Transitioned(
            record.copy(status = target, modifiedAt = changedAt),
        )
    }
}
