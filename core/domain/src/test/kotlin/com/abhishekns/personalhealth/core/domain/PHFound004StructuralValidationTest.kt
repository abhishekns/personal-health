package com.abhishekns.personalhealth.core.domain

import com.abhishekns.personalhealth.core.model.AcquisitionEvent
import com.abhishekns.personalhealth.core.model.AcquisitionMethod
import com.abhishekns.personalhealth.core.model.RecordType
import com.abhishekns.personalhealth.core.model.RevisionChange
import com.abhishekns.personalhealth.core.model.RevisionNumber
import com.abhishekns.personalhealth.core.model.ValidationOutcome
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertIs
import kotlin.test.assertTrue

class PHFound004StructuralValidationTest {
    @Test
    fun `PH-FOUND-004 unsupported record schema is rejected without interpretation`() {
        val record = TestFixtures.record().copy(
            recordType = RecordType.parse("unsupported.test").validValue(),
        )

        val result = assertIs<ValidationOutcome.Invalid<StructuralValidationError>>(
            TestFixtures.validator.validate(record),
        )

        assertIs<StructuralValidationError.UnsupportedSchema>(result.errors.single())
    }

    @Test
    fun `PH-FOUND-004 malformed revision ordering returns typed field-independent errors`() {
        val record = TestFixtures.record()
        val invalid = record.copy(
            revisions = listOf(
                record.currentRevision.copy(number = RevisionNumber.of(2).validValue()),
            ),
        )

        val result = assertIs<ValidationOutcome.Invalid<StructuralValidationError>>(
            TestFixtures.validator.validate(invalid),
        )

        assertTrue(result.errors.any { it is StructuralValidationError.RevisionNumberOutOfOrder })
    }

    @Test
    fun `PH-FOUND-007 duplicate revision identity is rejected even when self-referential`() {
        val record = TestFixtures.record()
        val corrected = assertIs<CorrectionOutcome.Corrected<TestPayload>>(
            CorrectionPolicy(validator = TestFixtures.validator).correct(
                record = record,
                replacement = TestPayload(2),
                changedFields = setOf(TestFixtures.valueField),
                correctedAt = record.modifiedAt.plusSeconds(1),
            ),
        ).record
        val duplicate = corrected.copy(
            revisions = corrected.revisions.mapIndexed { index, revision ->
                if (index == 1) {
                    revision.copy(revisionId = corrected.revisions.first().revisionId)
                } else {
                    revision
                }
            },
        )

        val result = assertIs<ValidationOutcome.Invalid<StructuralValidationError>>(
            TestFixtures.validator.validate(duplicate),
        )
        val error = assertIs<StructuralValidationError.DuplicateRevisionIdentity>(
            result.errors.single(),
        )

        assertTrue(error.firstRevisionIndex == 0 && error.revisionIndex == 1)
        assertTrue(error.revisionId == corrected.revisions.first().revisionId)
    }

    @Test
    fun `PH-FOUND-004 one structural defect produces one typed error`() {
        val record = TestFixtures.record()
        val invalid = record.copy(
            revisions = listOf(
                record.currentRevision.copy(
                    change = RevisionChange.Correction(
                        previousRevisionId = record.currentRevision.revisionId,
                        changedFields = setOf(TestFixtures.valueField),
                        reason = null,
                    ),
                ),
            ),
        )

        val result = assertIs<ValidationOutcome.Invalid<StructuralValidationError>>(
            TestFixtures.validator.validate(invalid),
        )

        assertIs<StructuralValidationError.FirstRevisionNotCreation>(result.errors.single())
    }

    @Test
    fun `PH-FOUND-003 acquisition history is required and ordered`() {
        val record = TestFixtures.record()
        val missingHistory = record.copy(
            revisions = listOf(
                record.currentRevision.copy(
                    provenance = record.currentRevision.provenance.copy(
                        acquisitionHistory = emptyList(),
                    ),
                ),
            ),
        )
        val reversedHistory = record.copy(
            revisions = listOf(
                record.currentRevision.copy(
                    provenance = record.currentRevision.provenance.copy(
                        acquisitionHistory = listOf(
                            AcquisitionEvent(
                                AcquisitionMethod.MANUAL_ENTRY,
                                Instant.parse("2026-08-06T10:00:00Z"),
                            ),
                            AcquisitionEvent(
                                AcquisitionMethod.BACKUP_RESTORE,
                                Instant.parse("2026-08-05T10:00:00Z"),
                            ),
                        ),
                    ),
                ),
            ),
        )
        val mismatchedOrigin = record.copy(
            revisions = listOf(
                record.currentRevision.copy(
                    provenance = record.currentRevision.provenance.copy(
                        acquisitionHistory = listOf(
                            AcquisitionEvent(
                                AcquisitionMethod.HEALTH_CONNECT_IMPORT,
                                record.createdAt,
                            ),
                        ),
                    ),
                ),
            ),
        )

        val missingResult = assertIs<ValidationOutcome.Invalid<StructuralValidationError>>(
            TestFixtures.validator.validate(missingHistory),
        )
        val reversedResult = assertIs<ValidationOutcome.Invalid<StructuralValidationError>>(
            TestFixtures.validator.validate(reversedHistory),
        )
        val mismatchResult = assertIs<ValidationOutcome.Invalid<StructuralValidationError>>(
            TestFixtures.validator.validate(mismatchedOrigin),
        )

        assertIs<StructuralValidationError.MissingAcquisitionHistory>(missingResult.errors.single())
        assertIs<StructuralValidationError.AcquisitionTimeOutOfOrder>(
            reversedResult.errors.single(),
        )
        assertIs<StructuralValidationError.OriginAcquisitionMismatch>(
            mismatchResult.errors.single(),
        )
    }
}
