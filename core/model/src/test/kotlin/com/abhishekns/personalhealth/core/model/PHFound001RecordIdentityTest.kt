package com.abhishekns.personalhealth.core.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class PHFound001RecordIdentityTest {
    @Test
    fun `PH-FOUND-001 generated identities are distinct and canonically stable`() {
        val generated = List(10_000) { RecordId.random() }

        assertEquals(generated.size, generated.toSet().size)
        generated.forEach { original ->
            val parsed = assertIs<ValidationOutcome.Valid<RecordId>>(RecordId.parse(original.value))
            assertEquals(original, parsed.value)
        }
    }

    @Test
    fun `PH-FOUND-001 malformed identity is rejected with a typed error`() {
        val result = assertIs<ValidationOutcome.Invalid<IdentityValidationError>>(
            RecordId.parse("not-a-record-id"),
        )

        assertIs<IdentityValidationError.InvalidRecordId>(result.errors.single())
    }
}
