package ru.shagzashagom

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalTime
import java.time.ZonedDateTime

class ReminderTimeTest {
    @Test
    fun nextOccurrenceUsesTheChosenLocalTime() {
        val now = ZonedDateTime.parse("2026-11-22T09:12:00+03:00[Europe/Moscow]")
        val requested = LocalTime.of(10, 15)
        assertEquals(now.withHour(10).withMinute(15), nextReminderAt(now, requested))
        assertEquals(now.plusDays(1).withHour(8).withMinute(0), nextReminderAt(now, LocalTime.of(8, 0)))
    }

    @Test
    fun nextDayUsesItsOwnOffsetAfterClockChange() {
        val now = ZonedDateTime.parse("2026-03-28T12:00:00+01:00[Europe/Berlin]")
        val expected = ZonedDateTime.parse("2026-03-29T10:15:00+02:00[Europe/Berlin]")
        assertEquals(expected, nextReminderAt(now, LocalTime.of(10, 15)))
    }
}
