package com.abhishekns.personalhealth.core.domain

import com.abhishekns.personalhealth.core.model.RevisionChange
import java.time.temporal.ChronoUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class PHFound007CorrectionPolicyTest {
    private val policy = CorrectionPolicy(validator = TestFixtures.validator)

    @Test
    fun `PH-FOUND-007 multiple corrections are immutable and strictly ordered`() {
        val initial = TestFixtures.record()
        val first = assertIs<CorrectionOutcome.Corrected<TestPayload>>(
            policy.correct(
                record = initial,
                replacement = TestPayload(2),
                changedFields = setOf(TestFixtures.valueField),
                correctedAt = initial.modifiedAt.plus(1, ChronoUnit.SECONDS),
                reason = "Corrected entry",
            ),
        ).record
        val second = assertIs<CorrectionOutcome.Corrected<TestPayload>>(
            policy.correct(
                record = first,
                replacement = TestPayload(3),
                changedFields = setOf(TestFixtures.valueField),
                correctedAt = first.modifiedAt.plus(1, ChronoUnit.SECONDS),
            ),
        ).record

        assertEquals(listOf(1, 2, 3), second.revisions.map { it.number.value })
        assertEquals(listOf(1), initial.revisions.map { it.payload.value })
        assertEquals(listOf(1, 2), first.revisions.map { it.payload.value })
        assertEquals(listOf(1, 2, 3), second.revisions.map { it.payload.value })
        second.revisions.drop(1).forEachIndexed { index, revision ->
            val correction = assertIs<RevisionChange.Correction>(revision.change)
            assertEquals(second.revisions[index].revisionId, correction.previousRevisionId)
        }
    }

    @Test
    fun `PH-FOUND-007 stale correction is rejected without replacing current state`() {
        val record = TestFixtures.record()

        val result = assertIs<CorrectionOutcome.Rejected>(
            policy.correct(
                record = record,
                replacement = TestPayload(2),
                changedFields = setOf(TestFixtures.valueField),
                correctedAt = record.modifiedAt,
            ),
        )

        assertEquals(CorrectionError.CorrectionNotAfterCurrentRevision, result.error)
        assertEquals(TestPayload(1), record.currentRevision.payload)
    }

    @Test
    fun `PH-FOUND-007 correction requires explicit changed fields`() {
        val record = TestFixtures.record()

        val result = assertIs<CorrectionOutcome.Rejected>(
            policy.correct(
                record = record,
                replacement = TestPayload(2),
                changedFields = emptySet(),
                correctedAt = record.modifiedAt.plusSeconds(1),
            ),
        )

        assertEquals(CorrectionError.NoChangedFields, result.error)
    }
}
