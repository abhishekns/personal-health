package com.abhishekns.personalhealth.core.model

import java.util.UUID

sealed interface IdentityValidationError {
    data class InvalidRecordId(val input: String) : IdentityValidationError

    data class InvalidRevisionId(val input: String) : IdentityValidationError

    data class InvalidRecordType(val input: String) : IdentityValidationError

    data class InvalidSchemaVersion(val input: Int) : IdentityValidationError

    data class InvalidRevisionNumber(val input: Int) : IdentityValidationError

    data class InvalidFieldPath(val input: String) : IdentityValidationError
}

@JvmInline
value class RecordId private constructor(val value: String) {
    companion object {
        fun random(): RecordId = RecordId(UUID.randomUUID().toString())

        fun parse(input: String): ValidationOutcome<RecordId, IdentityValidationError> =
            parseCanonicalUuid(input)?.let { ValidationOutcome.Valid(RecordId(it)) }
                ?: ValidationOutcome.Invalid(listOf(IdentityValidationError.InvalidRecordId(input)))
    }
}

@JvmInline
value class RevisionId private constructor(val value: String) {
    companion object {
        fun random(): RevisionId = RevisionId(UUID.randomUUID().toString())

        fun parse(input: String): ValidationOutcome<RevisionId, IdentityValidationError> =
            parseCanonicalUuid(input)?.let { ValidationOutcome.Valid(RevisionId(it)) }
                ?: ValidationOutcome.Invalid(listOf(IdentityValidationError.InvalidRevisionId(input)))
    }
}

@JvmInline
value class RecordType private constructor(val value: String) {
    companion object {
        private val format = Regex("[a-z][a-z0-9]*(?:[.-][a-z0-9]+)*")

        fun parse(input: String): ValidationOutcome<RecordType, IdentityValidationError> =
            if (input.length in 1..80 && format.matches(input)) {
                ValidationOutcome.Valid(RecordType(input))
            } else {
                ValidationOutcome.Invalid(listOf(IdentityValidationError.InvalidRecordType(input)))
            }
    }
}

@JvmInline
value class SchemaVersion private constructor(val value: Int) {
    companion object {
        fun of(input: Int): ValidationOutcome<SchemaVersion, IdentityValidationError> =
            if (input > 0) {
                ValidationOutcome.Valid(SchemaVersion(input))
            } else {
                ValidationOutcome.Invalid(listOf(IdentityValidationError.InvalidSchemaVersion(input)))
            }
    }
}

@JvmInline
value class RevisionNumber private constructor(val value: Int) {
    fun next(): RevisionNumber = RevisionNumber(Math.addExact(value, 1))

    companion object {
        fun of(input: Int): ValidationOutcome<RevisionNumber, IdentityValidationError> =
            if (input > 0) {
                ValidationOutcome.Valid(RevisionNumber(input))
            } else {
                ValidationOutcome.Invalid(listOf(IdentityValidationError.InvalidRevisionNumber(input)))
            }
    }
}

@JvmInline
value class FieldPath private constructor(val value: String) {
    companion object {
        private val format = Regex("[a-z][A-Za-z0-9]*(?:\\.[a-z][A-Za-z0-9]*)*")

        fun parse(input: String): ValidationOutcome<FieldPath, IdentityValidationError> =
            if (input.length in 1..120 && format.matches(input)) {
                ValidationOutcome.Valid(FieldPath(input))
            } else {
                ValidationOutcome.Invalid(listOf(IdentityValidationError.InvalidFieldPath(input)))
            }
    }
}

private fun parseCanonicalUuid(input: String): String? =
    runCatching { UUID.fromString(input) }
        .getOrNull()
        ?.toString()
        ?.takeIf { it == input.lowercase() }
