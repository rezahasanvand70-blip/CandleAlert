package com.example.candlealert

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Test
import java.time.Instant
import java.time.LocalDate

class MarketHolidayCalendarTest {

    @Test
    fun sydneyUsesNswPublicHolidayAndSubstituteDates() {
        assertNull(MarketHolidayCalendar.sessionHours("Sydney", LocalDate.of(2026, 4, 27), 9, 18))
        assertNull(MarketHolidayCalendar.sessionHours("Sydney", LocalDate.of(2026, 8, 3), 9, 18))
        assertNull(MarketHolidayCalendar.sessionHours("Sydney", LocalDate.of(2026, 12, 28), 9, 18))
        assertNotNull(MarketHolidayCalendar.sessionHours("Sydney", LocalDate.of(2026, 4, 28), 9, 18))
    }

    @Test
    fun tokyoUsesNationalCitizensAndYearEndHolidays() {
        assertNull(MarketHolidayCalendar.sessionHours("Tokyo", LocalDate.of(2026, 5, 6), 9, 18))
        assertNull(MarketHolidayCalendar.sessionHours("Tokyo", LocalDate.of(2026, 9, 22), 9, 18))
        assertNull(MarketHolidayCalendar.sessionHours("Tokyo", LocalDate.of(2026, 12, 31), 9, 18))
        assertNotNull(MarketHolidayCalendar.sessionHours("Tokyo", LocalDate.of(2027, 1, 4), 9, 18))
        assertNotNull(MarketHolidayCalendar.sessionHours("Tokyo", LocalDate.of(2026, 5, 7), 9, 18))
    }

    @Test
    fun frankfurtUsesHesseStateHolidays() {
        assertNull(MarketHolidayCalendar.sessionHours("Frankfurt", LocalDate.of(2026, 6, 4), 8, 17))
        assertNull(MarketHolidayCalendar.sessionHours("Frankfurt", LocalDate.of(2026, 4, 3), 8, 17))
        assertNotNull(MarketHolidayCalendar.sessionHours("Frankfurt", LocalDate.of(2026, 6, 5), 8, 17))
    }

    @Test
    fun londonUsesEnglandAndWalesSubstituteBankHolidays() {
        assertNull(MarketHolidayCalendar.sessionHours("London", LocalDate.of(2026, 12, 28), 8, 17))
        assertNull(MarketHolidayCalendar.sessionHours("London", LocalDate.of(2027, 12, 27), 8, 17))
        assertNull(MarketHolidayCalendar.sessionHours("London", LocalDate.of(2027, 12, 28), 8, 17))
        assertNotNull(MarketHolidayCalendar.sessionHours("London", LocalDate.of(2026, 12, 29), 8, 17))
    }

    @Test
    fun newYorkUsesNyseHolidaysAndEarlyCloses() {
        assertNull(MarketHolidayCalendar.sessionHours("New York", LocalDate.of(2026, 1, 19), 8, 17))
        assertNull(MarketHolidayCalendar.sessionHours("New York", LocalDate.of(2026, 7, 3), 8, 17))
        assertNull(MarketHolidayCalendar.sessionHours("New York", LocalDate.of(2026, 11, 26), 8, 17))
        assertEquals(8 to 13, MarketHolidayCalendar.sessionHours("New York", LocalDate.of(2026, 11, 27), 8, 17))
        assertEquals(8 to 13, MarketHolidayCalendar.sessionHours("New York", LocalDate.of(2026, 12, 24), 8, 17))
        assertEquals(8 to 13, MarketHolidayCalendar.sessionHours("New York", LocalDate.of(2028, 7, 3), 8, 17))
        assertEquals(8 to 17, MarketHolidayCalendar.sessionHours("New York", LocalDate.of(2026, 11, 30), 8, 17))
    }

    @Test
    fun christmasAndNewYearAreGlobalForexClosures() {
        assertEquals(true, MarketHolidayCalendar.isGlobalForexClosure(Instant.parse("2026-12-25T16:00:00Z")))
        assertEquals(true, MarketHolidayCalendar.isGlobalForexClosure(Instant.parse("2027-01-01T16:00:00Z")))
        assertEquals(false, MarketHolidayCalendar.isGlobalForexClosure(Instant.parse("2026-12-24T16:00:00Z")))
        assertEquals(false, MarketHolidayCalendar.isGlobalForexClosure(Instant.parse("2026-12-26T16:00:00Z")))
    }

    @Test
    fun weekendsCloseEveryForexSession() {
        val saturday = LocalDate.of(2026, 6, 6)
        listOf("Sydney", "Tokyo", "Frankfurt", "London", "New York").forEach { session ->
            assertNull(MarketHolidayCalendar.sessionHours(session, saturday, 8, 17))
        }
    }
}
