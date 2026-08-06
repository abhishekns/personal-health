package com.abhishekns.personalhealth.core.domain

import com.abhishekns.personalhealth.core.model.RecordType
import com.abhishekns.personalhealth.core.model.RevisionChange
import com.abhishekns.personalhealth.core.model.RevisionNumber
import com.abhishekns.personalhealth.core.model.ValidationOutcome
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
}
