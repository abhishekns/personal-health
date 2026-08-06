package com.abhishekns.personalhealth.core.model

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class PHFound002RecordTimeTest {
    @Test
    fun `PH-FOUND-002 date-only values never invent a midnight or offset`() {
        val time = RecordTime.dateOnly(LocalDate.of(2026, 8, 6))

        assertEquals(TimePrecision.DATE, time.precision)
        assertNull(time.normalizedInstant)
    }

    @Test
    fun `PH-FOUND-002 offset representation and normalized instant are both retained`() {
        val local = LocalDateTime.of(2026, 8, 6, 11, 52, 47)
        val offset = ZoneOffset.ofHoursMinutes(5, 30)
        val result = assertIs<ValidationOutcome.Valid<RecordTime.OffsetDateTimeValue>>(
            RecordTime.offsetDateTime(local, offset, TimePrecision.SECOND),
        )

        assertEquals(local, result.value.localDateTime)
        assertEquals(offset, result.value.offset)
        assertEquals(Instant.parse("2026-08-06T06:22:47Z"), result.value.normalizedInstant)
    }

    @Test
    fun `PH-FOUND-002 date precision is invalid for an instant`() {
        val result = assertIs<ValidationOutcome.Invalid<TimeValidationError>>(
            RecordTime.instant(Instant.EPOCH, TimePrecision.DATE),
        )

        assertEquals(
            TimeValidationError.InvalidPrecision(TimePrecision.DATE),
            result.errors.single(),
        )
    }

    @Test
    fun `PH-FOUND-002 instant precision accepts exact component boundaries`() {
        val cases = listOf(
            TimePrecision.MINUTE to Instant.parse("1969-12-31T23:59:00Z"),
            TimePrecision.SECOND to Instant.parse("2026-08-06T06:22:47Z"),
            TimePrecision.MILLISECOND to Instant.parse("2026-08-06T06:22:47.123Z"),
            TimePrecision.NANOSECOND to Instant.parse("2026-08-06T06:22:47.123456789Z"),
        )

        cases.forEach { (precision, instant) ->
            val result = assertIs<ValidationOutcome.Valid<RecordTime.InstantValue>>(
                RecordTime.instant(instant, precision),
            )
            assertEquals(precision, result.value.precision)
            assertEquals(instant, result.value.instant)
        }
    }

    @Test
    fun `PH-FOUND-002 instant precision rejects lower-order components`() {
        val cases = listOf(
            TimePrecision.MINUTE to Instant.parse("2026-08-06T06:22:01Z"),
            TimePrecision.SECOND to Instant.parse("2026-08-06T06:22:47.000000001Z"),
            TimePrecision.MILLISECOND to Instant.parse("2026-08-06T06:22:47.123000001Z"),
        )

        cases.forEach { (precision, instant) ->
            val result = assertIs<ValidationOutcome.Invalid<TimeValidationError>>(
                RecordTime.instant(instant, precision),
            )
            assertEquals(
                TimeValidationError.ComponentsExceedPrecision(precision),
                result.errors.single(),
            )
        }
    }

    @Test
    fun `PH-FOUND-002 offset precision accepts boundaries and rejects contradictions`() {
        val offset = ZoneOffset.ofHoursMinutes(5, 30)
        val validCases = listOf(
            TimePrecision.MINUTE to LocalDateTime.of(2026, 8, 6, 11, 52, 0, 0),
            TimePrecision.SECOND to LocalDateTime.of(2026, 8, 6, 11, 52, 47, 0),
            TimePrecision.MILLISECOND to LocalDateTime.of(2026, 8, 6, 11, 52, 47, 123_000_000),
            TimePrecision.NANOSECOND to LocalDateTime.of(2026, 8, 6, 11, 52, 47, 123_456_789),
        )
        val invalidCases = listOf(
            TimePrecision.MINUTE to LocalDateTime.of(2026, 8, 6, 11, 52, 1, 0),
            TimePrecision.SECOND to LocalDateTime.of(2026, 8, 6, 11, 52, 47, 1),
            TimePrecision.MILLISECOND to LocalDateTime.of(2026, 8, 6, 11, 52, 47, 123_000_001),
        )

        validCases.forEach { (precision, localDateTime) ->
            assertIs<ValidationOutcome.Valid<RecordTime.OffsetDateTimeValue>>(
                RecordTime.offsetDateTime(localDateTime, offset, precision),
            )
        }
        invalidCases.forEach { (precision, localDateTime) ->
            val result = assertIs<ValidationOutcome.Invalid<TimeValidationError>>(
                RecordTime.offsetDateTime(localDateTime, offset, precision),
            )
            assertEquals(
                TimeValidationError.ComponentsExceedPrecision(precision),
                result.errors.single(),
            )
        }
    }
}
