package com.example.candlealert

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.Month

/**
 * Offline market-calendar rules for the five Forex session centres shown by Candle Alert.
 *
 * The rules use the local financial-centre calendars:
 * - Sydney: New South Wales (Australia)
 * - Tokyo: Japanese national holidays and JPX year-end bank closures
 * - Frankfurt: Hesse state public holidays
 * - London: England and Wales bank holidays
 * - New York: NYSE full-day holidays
 *
 * No network service, API key, or paid calendar is required.
 */
object MarketHolidayCalendar {

    // nextTrigger can evaluate many candidate candle times while searching for the
    // next open session. Cache each centre/year calendar to avoid rebuilding date sets
    // inside that loop and on every clock redraw.
    private val holidayCache = mutableMapOf<Pair<String, Int>, Set<LocalDate>>()

    /**
     * Returns the session hours for a local market date.
     * A null result means the session is closed for the whole local date.
     */
    fun sessionHours(
        sessionName: String,
        date: LocalDate,
        regularStartHour: Int,
        regularEndHour: Int
    ): Pair<Int, Int>? {
        if (date.dayOfWeek == DayOfWeek.SATURDAY || date.dayOfWeek == DayOfWeek.SUNDAY) return null
        if (isHoliday(sessionName, date)) return null

        val end = when (sessionName) {
            // NYSE full-day holidays plus common 1:00 p.m. early-close days.
            "New York" -> newYorkEarlyCloseHour(date) ?: regularEndHour
            else -> regularEndHour
        }
        return regularStartHour to end
    }

    fun isHoliday(sessionName: String, date: LocalDate): Boolean =
        date in holidaysFor(sessionName, date.year)

    /**
     * Full-day global FX closures use the New York trading-day convention.
     * Regional holidays are still handled independently for each session.
     */
    fun isGlobalForexClosure(instant: java.time.Instant): Boolean {
        val newYorkDate = instant.atZone(java.time.ZoneId.of("America/New_York")).toLocalDate()
        return (newYorkDate.month == Month.DECEMBER && newYorkDate.dayOfMonth == 25) ||
            (newYorkDate.month == Month.JANUARY && newYorkDate.dayOfMonth == 1)
    }

    private fun holidaysFor(sessionName: String, year: Int): Set<LocalDate> =
        synchronized(holidayCache) {
            holidayCache.getOrPut(sessionName to year) {
                when (sessionName) {
                    "Sydney" -> sydneyHolidays(year)
                    "Tokyo" -> tokyoHolidays(year)
                    "Frankfurt" -> frankfurtHolidays(year)
                    "London" -> londonHolidays(year)
                    "New York" -> newYorkHolidays(year)
                    else -> emptySet()
                }
            }
        }

    private fun sydneyHolidays(year: Int): Set<LocalDate> {
        val easter = easterSunday(year)
        val dates = mutableSetOf(
            LocalDate.of(year, 1, 1),                 // New Year's Day
            LocalDate.of(year, 1, 26),                // Australia Day
            LocalDate.of(year, 4, 25),                // Anzac Day
            nthWeekday(year, Month.JUNE, DayOfWeek.MONDAY, 2), // King's Birthday (NSW)
            nthWeekday(year, Month.AUGUST, DayOfWeek.MONDAY, 1), // NSW Bank Holiday
            nthWeekday(year, Month.OCTOBER, DayOfWeek.MONDAY, 1), // Labour Day (NSW)
            LocalDate.of(year, 12, 25),               // Christmas Day
            LocalDate.of(year, 12, 26),               // Boxing Day
            easter.minusDays(2),                      // Good Friday
            easter.plusDays(1)                        // Easter Monday
        )
        // NSW provides substitute/additional weekdays when the fixed holidays
        // New Year, Australia Day, Anzac Day, Christmas and Boxing Day fall on weekends.
        return withWeekendSubstitutes(dates)
    }

    private fun tokyoHolidays(year: Int): Set<LocalDate> {
        val dates = mutableSetOf(
            LocalDate.of(year, 1, 1),                 // New Year's Day
            LocalDate.of(year, 2, 11),                // National Foundation Day
            LocalDate.of(year, 2, 23),                // Emperor's Birthday
            LocalDate.of(year, 4, 29),                // Showa Day
            LocalDate.of(year, 5, 3),                 // Constitution Memorial Day
            LocalDate.of(year, 5, 4),                 // Greenery Day
            LocalDate.of(year, 5, 5),                 // Children's Day
            LocalDate.of(year, 8, 11),                // Mountain Day
            LocalDate.of(year, 11, 3),                // Culture Day
            LocalDate.of(year, 11, 23),               // Labour Thanksgiving Day
            nthWeekday(year, Month.JANUARY, DayOfWeek.MONDAY, 2), // Coming of Age Day
            nthWeekday(year, Month.JULY, DayOfWeek.MONDAY, 3), // Marine Day
            nthWeekday(year, Month.SEPTEMBER, DayOfWeek.MONDAY, 3), // Respect for the Aged Day
            nthWeekday(year, Month.OCTOBER, DayOfWeek.MONDAY, 2), // Sports Day
            LocalDate.of(year, 3, japaneseVernalEquinoxDay(year)),
            LocalDate.of(year, 9, japaneseAutumnalEquinoxDay(year))
        )

        // JPX/banks are closed around the turn of the year. Keep these operational
        // closures separate from national holidays so they do not generate substitute days.
        val yearEndBankClosures = setOf(
            LocalDate.of(year, 1, 2),
            LocalDate.of(year, 1, 3),
            LocalDate.of(year, 12, 31)
        )

        // Japan's substitute-holiday rule: when a national holiday falls on Sunday,
        // the next date that is not already a holiday becomes a holiday.
        val observed = dates.toMutableSet()
        dates.filter { it.dayOfWeek == DayOfWeek.SUNDAY }.sorted().forEach { holiday ->
            var candidate = holiday.plusDays(1)
            while (candidate in observed || candidate.dayOfWeek == DayOfWeek.SUNDAY) {
                candidate = candidate.plusDays(1)
            }
            observed.add(candidate)
        }

        // A weekday between two national holidays is also a Japanese holiday.
        // Iterate more than once so substitute holidays can participate in the rule.
        var changed = true
        while (changed) {
            changed = false
            var date = LocalDate.of(year, 1, 2)
            val last = LocalDate.of(year, 12, 30)
            while (!date.isAfter(last)) {
                if (date.dayOfWeek != DayOfWeek.SUNDAY &&
                    date !in observed &&
                    date.minusDays(1) in observed &&
                    date.plusDays(1) in observed
                ) {
                    observed.add(date)
                    changed = true
                }
                date = date.plusDays(1)
            }
        }
        return observed + yearEndBankClosures
    }

    private fun frankfurtHolidays(year: Int): Set<LocalDate> {
        val easter = easterSunday(year)
        return setOf(
            LocalDate.of(year, 1, 1),                 // New Year's Day
            easter.minusDays(2),                      // Good Friday
            easter.plusDays(1),                       // Easter Monday
            LocalDate.of(year, 5, 1),                 // Labour Day
            easter.plusDays(39),                      // Ascension Day
            easter.plusDays(50),                      // Whit Monday
            easter.plusDays(60),                      // Corpus Christi (Hesse)
            LocalDate.of(year, 10, 3),                // German Unity Day
            LocalDate.of(year, 12, 25),               // Christmas Day
            LocalDate.of(year, 12, 26)                // Second Christmas Day
        )
    }

    private fun londonHolidays(year: Int): Set<LocalDate> {
        val easter = easterSunday(year)
        val base = setOf(
            LocalDate.of(year, 1, 1),                 // New Year's Day
            easter.minusDays(2),                      // Good Friday
            easter.plusDays(1),                       // Easter Monday
            nthWeekday(year, Month.MAY, DayOfWeek.MONDAY, 1), // Early May bank holiday
            lastWeekday(year, Month.MAY, DayOfWeek.MONDAY), // Spring bank holiday
            lastWeekday(year, Month.AUGUST, DayOfWeek.MONDAY), // Summer bank holiday
            LocalDate.of(year, 12, 25),               // Christmas Day
            LocalDate.of(year, 12, 26)                // Boxing Day
        )
        return withWeekendSubstitutes(base)
    }

    private fun newYorkHolidays(year: Int): Set<LocalDate> {
        val easter = easterSunday(year)
        val dates = mutableSetOf(
            nthWeekday(year, Month.JANUARY, DayOfWeek.MONDAY, 3), // Martin Luther King Jr. Day
            nthWeekday(year, Month.FEBRUARY, DayOfWeek.MONDAY, 3), // Washington's Birthday
            easter.minusDays(2),                      // Good Friday
            lastWeekday(year, Month.MAY, DayOfWeek.MONDAY), // Memorial Day
            nthWeekday(year, Month.SEPTEMBER, DayOfWeek.MONDAY, 1), // Labor Day
            nthWeekday(year, Month.NOVEMBER, DayOfWeek.THURSDAY, 4), // Thanksgiving
        )

        addNyseObservedDate(dates, LocalDate.of(year, 1, 1), saturdayIsObserved = false)
        addNyseObservedDate(dates, LocalDate.of(year, 6, 19), saturdayIsObserved = true) // Juneteenth
        addNyseObservedDate(dates, LocalDate.of(year, 7, 4), saturdayIsObserved = true) // Independence Day
        addNyseObservedDate(dates, LocalDate.of(year, 12, 25), saturdayIsObserved = true) // Christmas
        return dates
    }

    private fun addNyseObservedDate(
        holidays: MutableSet<LocalDate>,
        date: LocalDate,
        saturdayIsObserved: Boolean
    ) {
        when (date.dayOfWeek) {
            DayOfWeek.SATURDAY -> if (saturdayIsObserved) holidays.add(date.minusDays(1))
            DayOfWeek.SUNDAY -> holidays.add(date.plusDays(1))
            else -> holidays.add(date)
        }
    }

    private fun newYorkEarlyCloseHour(date: LocalDate): Int? {
        // NYSE/Nasdaq typically close at 1:00 p.m. ET on the Friday after
        // Thanksgiving and on weekday Christmas Eve. The official NYSE calendar
        // also specifies the Thanksgiving Friday early close.
        val fridayAfterThanksgiving =
            nthWeekday(date.year, Month.NOVEMBER, DayOfWeek.THURSDAY, 4).plusDays(1)
        if (date == fridayAfterThanksgiving) return 13

        if (date.month == Month.DECEMBER && date.dayOfMonth == 24 &&
            date.dayOfWeek != DayOfWeek.SATURDAY &&
            date.dayOfWeek != DayOfWeek.SUNDAY &&
            !isHoliday("New York", date)
        ) return 13

        // The NYSE calendar also specifies a 1:00 p.m. close on July 3
        // when that date is a regular weekday trading day (for example 2028).
        if (date.month == Month.JULY && date.dayOfMonth == 3 &&
            date.dayOfWeek != DayOfWeek.SATURDAY &&
            date.dayOfWeek != DayOfWeek.SUNDAY &&
            !isHoliday("New York", date)
        ) return 13

        return null
    }

    private fun withWeekendSubstitutes(baseDates: Set<LocalDate>): Set<LocalDate> {
        val result = baseDates.toMutableSet()
        baseDates.sorted().forEach { date ->
            when (date.dayOfWeek) {
                DayOfWeek.SATURDAY -> {
                    var substitute = date.plusDays(2)
                    while (substitute in result || substitute.dayOfWeek == DayOfWeek.SATURDAY ||
                        substitute.dayOfWeek == DayOfWeek.SUNDAY
                    ) substitute = substitute.plusDays(1)
                    result.add(substitute)
                }
                DayOfWeek.SUNDAY -> {
                    var substitute = date.plusDays(1)
                    while (substitute in result || substitute.dayOfWeek == DayOfWeek.SATURDAY ||
                        substitute.dayOfWeek == DayOfWeek.SUNDAY
                    ) substitute = substitute.plusDays(1)
                    result.add(substitute)
                }
                else -> Unit
            }
        }
        return result
    }

    private fun nthWeekday(
        year: Int,
        month: Month,
        dayOfWeek: DayOfWeek,
        occurrence: Int
    ): LocalDate {
        require(occurrence in 1..5)
        var date = LocalDate.of(year, month, 1)
        while (date.dayOfWeek != dayOfWeek) date = date.plusDays(1)
        return date.plusWeeks((occurrence - 1).toLong())
    }

    private fun lastWeekday(year: Int, month: Month, dayOfWeek: DayOfWeek): LocalDate {
        var date = LocalDate.of(year, month, month.length(java.time.Year.isLeap(year.toLong())))
        while (date.dayOfWeek != dayOfWeek) date = date.minusDays(1)
        return date
    }

    /**
     * Anonymous Gregorian computus; Easter dates are used by the Australian,
     * German, UK and US market calendars.
     */
    private fun easterSunday(year: Int): LocalDate {
        val a = year % 19
        val b = year / 100
        val c = year % 100
        val d = b / 4
        val e = b % 4
        val f = (b + 8) / 25
        val g = (b - f + 1) / 3
        val h = (19 * a + b - d - g + 15) % 30
        val i = c / 4
        val k = c % 4
        val l = (32 + 2 * e + 2 * i - h - k) % 7
        val m = (a + 11 * h + 22 * l) / 451
        val month = (h + l - 7 * m + 114) / 31
        val day = ((h + l - 7 * m + 114) % 31) + 1
        return LocalDate.of(year, month, day)
    }

    // Japanese equinox-day approximation published for the 1980–2099 range.
    private fun japaneseVernalEquinoxDay(year: Int): Int =
        (20.8431 + 0.242194 * (year - 1980) - kotlin.math.floor((year - 1980) / 4.0)).toInt()

    private fun japaneseAutumnalEquinoxDay(year: Int): Int =
        (23.2488 + 0.242194 * (year - 1980) - kotlin.math.floor((year - 1980) / 4.0)).toInt()
}
