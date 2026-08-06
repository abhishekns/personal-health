package com.abhishekns.personalhealth.core.domain

import com.abhishekns.personalhealth.core.model.RecordStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class PHFound008StatusPolicyTest {
    private val policy = RecordStatusPolicy(TestFixtures.validator)

    @Test
    fun `PH-FOUND-008 entered-in-error can be restored without changing identity`() {
        val active = TestFixtures.record()
        val enteredInError = assertIs<StatusTransitionOutcome.Transitioned<TestPayload>>(
            policy.transition(
                active,
                RecordStatus.ENTERED_IN_ERROR,
                active.modifiedAt.plusSeconds(1),
            ),
        ).record
        val restored = assertIs<StatusTransitionOutcome.Transitioned<TestPayload>>(
            policy.transition(
                enteredInError,
                RecordStatus.ACTIVE,
                enteredInError.modifiedAt.plusSeconds(1),
            ),
        ).record

        assertEquals(active.recordId, restored.recordId)
        assertEquals(RecordStatus.ACTIVE, restored.status)
    }

    @Test
    fun `PH-FOUND-008 duplicate and stale transitions are rejected`() {
        val active = TestFixtures.record()

        val duplicate = assertIs<StatusTransitionOutcome.Rejected>(
            policy.transition(active, RecordStatus.ACTIVE, active.modifiedAt.plusSeconds(1)),
        )
        val stale = assertIs<StatusTransitionOutcome.Rejected>(
            policy.transition(active, RecordStatus.ENTERED_IN_ERROR, active.modifiedAt),
        )

        assertEquals(StatusTransitionError.AlreadyInStatus(RecordStatus.ACTIVE), duplicate.error)
        assertEquals(StatusTransitionError.TransitionNotAfterCurrentModification, stale.error)
    }
}
