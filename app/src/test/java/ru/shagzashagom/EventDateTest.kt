package ru.shagzashagom

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

class EventDateTest {
    private val today = LocalDate.of(2026, 11, 28)

    @Test
    fun digitsAndPastedDatesResolveToTheSameCalendarDate() {
        for (input in listOf("29022024", "29.02.2024", "29-02-2024", " 2024-02-29 ")) {
            val digits = requireNotNull(eventDateDigits(input))
            assertEquals("29022024", digits)
            assertEquals(LocalDate.of(2024, 2, 29), parseEventDate(digits))
        }
        assertEquals("03022024", eventDateDigits("3.2.2024"))
        assertEquals("03022024", eventDateDigits("3-2-2024"))
        assertEquals("28112026", eventDateDigits(today.toString()))
    }

    @Test
    fun acceptsPartialInputWithoutTreatingItAsACompleteDate() {
        val date = "15022024"
        for (length in 0..date.length) {
            val prefix = date.take(length)
            assertEquals(prefix, eventDateDigits(prefix))
            if (length < date.length) assertNull(parseEventDate(prefix))
        }
        assertNull(eventDateDigits("150220240"))
        assertNull(eventDateDigits("15 февраля 2024"))
    }

    @Test
    fun validatesCalendarDatesAndAllowsAnOptionalEmptyField() {
        for (digits in listOf("29022023", "31042025", "01132025", "00012024", "01010000")) {
            assertNull(parseEventDate(digits))
            assertNotNull(eventDateError(digits, null, today))
        }
        assertNotNull(eventDateError("1502202", null, today))
        assertNull(eventDateError("", null, today))
        assertNull(eventDateError("28112026", parseEventDate("28112026"), today))
        assertNotNull(eventDateError("29112026", parseEventDate("29112026"), today))
    }
}
