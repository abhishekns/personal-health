package com.abhishekns.personalhealth.core.model

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset

enum class TimePrecision {
    DATE,
    MINUTE,
    SECOND,
    MILLISECOND,
    NANOSECOND,
}

sealed interface RecordTime {
    val precision: TimePrecision
    val normalizedInstant: Instant?

    @ConsistentCopyVisibility
    data class DateOnly internal constructor(
        val date: LocalDate,
    ) : RecordTime {
        override val precision: TimePrecision = TimePrecision.DATE
        override val normalizedInstant: Instant? = null
    }

    @ConsistentCopyVisibility
    data class InstantValue internal constructor(
        val instant: Instant,
        override val precision: TimePrecision,
    ) : RecordTime {
        override val normalizedInstant: Instant = instant
    }

    @ConsistentCopyVisibility
    data class OffsetDateTimeValue internal constructor(
        val localDateTime: LocalDateTime,
        val offset: ZoneOffset,
        override val precision: TimePrecision,
    ) : RecordTime {
        override val normalizedInstant: Instant = localDateTime.toInstant(offset)
    }

    companion object {
        fun dateOnly(date: LocalDate): DateOnly = DateOnly(date)

        fun instant(
            instant: Instant,
            precision: TimePrecision,
        ): ValidationOutcome<InstantValue, TimeValidationError> =
            if (precision == TimePrecision.DATE) {
                ValidationOutcome.Invalid(listOf(TimeValidationError.InvalidPrecision(precision)))
            } else if (!instant.matches(precision)) {
                ValidationOutcome.Invalid(
                    listOf(TimeValidationError.ComponentsExceedPrecision(precision)),
                )
            } else {
                ValidationOutcome.Valid(InstantValue(instant, precision))
            }

        fun offsetDateTime(
            localDateTime: LocalDateTime,
            offset: ZoneOffset,
            precision: TimePrecision,
        ): ValidationOutcome<OffsetDateTimeValue, TimeValidationError> =
            if (precision == TimePrecision.DATE) {
                ValidationOutcome.Invalid(listOf(TimeValidationError.InvalidPrecision(precision)))
            } else if (!localDateTime.matches(precision)) {
                ValidationOutcome.Invalid(
                    listOf(TimeValidationError.ComponentsExceedPrecision(precision)),
                )
            } else {
                ValidationOutcome.Valid(OffsetDateTimeValue(localDateTime, offset, precision))
            }
    }
}

sealed interface TimeValidationError {
    data class InvalidPrecision(val precision: TimePrecision) : TimeValidationError

    data class ComponentsExceedPrecision(val precision: TimePrecision) : TimeValidationError
}

private fun Instant.matches(precision: TimePrecision): Boolean =
    when (precision) {
        TimePrecision.DATE -> false
        TimePrecision.MINUTE -> Math.floorMod(epochSecond, 60L) == 0L && nano == 0
        TimePrecision.SECOND -> nano == 0
        TimePrecision.MILLISECOND -> nano % 1_000_000 == 0
        TimePrecision.NANOSECOND -> true
    }

private fun LocalDateTime.matches(precision: TimePrecision): Boolean =
    when (precision) {
        TimePrecision.DATE -> false
        TimePrecision.MINUTE -> second == 0 && nano == 0
        TimePrecision.SECOND -> nano == 0
        TimePrecision.MILLISECOND -> nano % 1_000_000 == 0
        TimePrecision.NANOSECOND -> true
    }
