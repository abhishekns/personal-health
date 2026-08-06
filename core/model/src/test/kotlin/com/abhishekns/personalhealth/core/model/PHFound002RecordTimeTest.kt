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
}
