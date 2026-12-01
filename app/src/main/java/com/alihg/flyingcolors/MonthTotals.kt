package com.alihg.flyingcolors

import com.alihg.flyingcolors.data.EntryKind
import com.alihg.flyingcolors.data.MoneyMove
import com.alihg.flyingcolors.rates.ExchangeRates
import com.alihg.flyingcolors.rates.RateSources
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId

/** One month's header: income and expenses in one currency. Both are normally positive. */
data class MonthSummary(
    val month: YearMonth,
    val incomeMinor: Long,
    val expenseMinor: Long,
    /** True when any amount had to be converted, so the figures are approximate. */
    val converted: Boolean,
    /** Currencies left out because there's no rate for them. */
    val missingCurrencies: Set<String>,
)

/**
 * Every month that has any entry, newest first, in [target] currency using today's rates.
 * Months are local calendar months in [zone]. Transfers make a month appear but never count as income or
 * expense; reversals net out against their own kind. Each currency's monthly sum is converted once.
 */
fun monthSummaries(moves: List<MoneyMove>, zone: ZoneId, target: String, sources: RateSources): List<MonthSummary> =
    moves.groupBy { YearMonth.from(Instant.ofEpochMilli(it.occurredAtEpochMs).atZone(zone)) }
        .toSortedMap(reverseOrder())
        .map { (month, inMonth) ->
            fun sums(kind: EntryKind, sign: Long): List<Pair<Long, String>> =
                inMonth.filter { it.kind == kind }
                    .groupBy { it.currencyCode }
                    .map { (currency, list) -> list.sumOf { it.amountMinor } * sign to currency }
                    .filter { it.first != 0L }

            val incomeSums = sums(EntryKind.INCOME, 1)
            val expenseSums = sums(EntryKind.EXPENSE, -1)
            val income = ExchangeRates.total(incomeSums, target, sources)
            val expense = ExchangeRates.total(expenseSums, target, sources)
            MonthSummary(
                month = month,
                incomeMinor = income.amountMinor,
                expenseMinor = expense.amountMinor,
                converted = (incomeSums + expenseSums).any { it.second != target },
                missingCurrencies = income.missingCurrencies + expense.missingCurrencies,
            )
        }
