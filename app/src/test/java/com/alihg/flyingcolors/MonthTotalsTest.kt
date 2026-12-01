package com.alihg.flyingcolors

import com.alihg.flyingcolors.data.EntryKind
import com.alihg.flyingcolors.data.MoneyMove
import com.alihg.flyingcolors.rates.ManualRate
import com.alihg.flyingcolors.rates.RateSources
import org.junit.Assert.assertEquals
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneId

class MonthTotalsTest {
    private val cairo = ZoneId.of("Africa/Cairo")
    private val sources = RateSources(listOf(ManualRate("USD", "SAR", BigDecimal("3.8"))))

    private fun move(date: String, kind: EntryKind, amount: Long, currency: String = "USD") =
        MoneyMove(LocalDateTime.parse(date).atZone(cairo).toInstant().toEpochMilli(), currency, kind, amount)

    private fun summaries(vararg moves: MoneyMove) = monthSummaries(moves.toList(), cairo, "SAR", sources)

    @Test
    fun lateOnTheLastDayStaysInItsLocalMonth() {
        // 23:30 in Cairo on 30 November is already December elsewhere, but not here.
        val result = summaries(move("2026-11-30T23:30", EntryKind.INCOME, 100))
        assertEquals(listOf(YearMonth.of(2026, 11)), result.map { it.month })
    }

    @Test
    fun newestMonthFirstAndAMonthOfOnlyTransfersStillAppears() {
        val result = summaries(
            move("2026-10-05T10:00", EntryKind.EXPENSE, -100),
            move("2026-12-01T10:00", EntryKind.TRANSFER_OUT, -500),
            move("2026-12-01T10:00", EntryKind.TRANSFER_IN, 500),
        )
        assertEquals(listOf(YearMonth.of(2026, 12), YearMonth.of(2026, 10)), result.map { it.month })
        assertEquals(0L, result[0].incomeMinor)
        assertEquals(0L, result[0].expenseMinor)
    }

    @Test
    fun matchesTheExpectedConversion() {
        val result = summaries(
            move("2026-11-29T20:09", EntryKind.INCOME, 2550),
            move("2026-11-29T20:10", EntryKind.EXPENSE, -1025),
        ).single()
        assertEquals(9690L, result.incomeMinor) // 25.50 * 3.8
        assertEquals(3895L, result.expenseMinor) // 10.25 * 3.8
        assertEquals(true, result.converted)
    }

    @Test
    fun aReversedExpenseNetsToNothing() {
        val result = summaries(
            move("2026-11-29T20:12", EntryKind.EXPENSE, -100),
            move("2026-11-29T20:12", EntryKind.EXPENSE, 100),
        ).single()
        assertEquals(0L, result.expenseMinor)
        assertEquals(0L, result.incomeMinor)
        assertEquals(false, result.converted)
    }

    @Test
    fun aCurrencyWithoutARateIsReportedNotSilentlyDropped() {
        val result = summaries(
            move("2026-11-01T10:00", EntryKind.INCOME, 1000, "SAR"),
            move("2026-11-01T10:00", EntryKind.INCOME, 1000, "EUR"),
        ).single()
        assertEquals(1000L, result.incomeMinor)
        assertEquals(setOf("EUR"), result.missingCurrencies)
    }

    @Test
    fun eachCurrencyIsConvertedOnceNotEntryByEntry() {
        // 3 x 0.01 USD: converted one at a time each rounds to 0.04; together 0.03 * 3.8 = 0.114 -> 0.11.
        val one = move("2026-11-01T10:00", EntryKind.INCOME, 1)
        assertEquals(11L, summaries(one, one, one).single().incomeMinor)
    }
}
