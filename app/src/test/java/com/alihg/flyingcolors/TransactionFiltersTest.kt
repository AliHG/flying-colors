package com.alihg.flyingcolors

import com.alihg.flyingcolors.data.searchPattern
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset

class TransactionFiltersTest {
    private val utc = ZoneOffset.UTC
    private val today = LocalDate.of(2026, 11, 29)
    private fun ms(y: Int, m: Int, d: Int) = LocalDate.of(y, m, d).atStartOfDay(utc).toInstant().toEpochMilli()

    @Test fun presetsCoverWholeCalendarPeriods() {
        assertEquals(ms(2026, 11, 1) to ms(2026, 12, 1), periodRange(PeriodPreset.THIS_MONTH, today, utc))
        assertEquals(ms(2026, 10, 1) to ms(2026, 11, 1), periodRange(PeriodPreset.LAST_MONTH, today, utc))
        assertEquals(ms(2026, 9, 1) to ms(2026, 12, 1), periodRange(PeriodPreset.LAST_3_MONTHS, today, utc))
        assertEquals(ms(2026, 1, 1) to ms(2027, 1, 1), periodRange(PeriodPreset.THIS_YEAR, today, utc))
        assertEquals(Long.MIN_VALUE to Long.MAX_VALUE, periodRange(PeriodPreset.ALL, today, utc))
    }

    @Test fun lastMonthAcrossNewYear() {
        assertEquals(ms(2026, 12, 1) to ms(2027, 1, 1), periodRange(PeriodPreset.LAST_MONTH, LocalDate.of(2027, 1, 15), utc))
    }

    @Test fun customRangeIncludesTheWholeLastDayAndToleratesReversedDates() {
        val expected = ms(2026, 11, 3) to ms(2026, 11, 11)
        assertEquals(expected, periodRange(PeriodPreset.CUSTOM, today, utc, LocalDate.of(2026, 11, 3), LocalDate.of(2026, 11, 10)))
        assertEquals(expected, periodRange(PeriodPreset.CUSTOM, today, utc, LocalDate.of(2026, 11, 10), LocalDate.of(2026, 11, 3)))
        // Single day when no end is chosen
        assertEquals(ms(2026, 11, 3) to ms(2026, 11, 4), periodRange(PeriodPreset.CUSTOM, today, utc, LocalDate.of(2026, 11, 3), null))
    }

    @Test fun searchWildcardsAreLiteral() {
        assertEquals("", searchPattern("   "))
        assertEquals("%rent%", searchPattern(" rent "))
        assertEquals("%50!%%", searchPattern("50%"))
        assertEquals("%a!_b%", searchPattern("a_b"))
        assertEquals("%wow!!%", searchPattern("wow!"))
    }
}
