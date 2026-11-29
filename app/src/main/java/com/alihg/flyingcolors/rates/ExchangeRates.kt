package com.alihg.flyingcolors.rates

import com.alihg.flyingcolors.fractionDigits
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode

/**
 * A table of exchange rates: how many units of each currency one unit of [baseCode] buys.
 * Display-only. Ledger amounts are never converted or stored in another currency.
 */
data class RateTable(
    val baseCode: String,
    val rates: Map<String, BigDecimal>,
    /** When the provider last updated these rates. */
    val providerUpdatedAtEpochMs: Long,
    /** When this phone downloaded them. */
    val fetchedAtEpochMs: Long,
) {
    fun has(code: String) = code == baseCode || rates.containsKey(code)
}

/** A user-entered rate: 1 [base] = [rate] [quote]. Takes priority over downloaded rates for that pair. */
data class ManualRate(val base: String, val quote: String, val rate: BigDecimal)

/** Everything conversion can use: the user's own rates first, then the downloaded table. */
data class RateSources(val manual: List<ManualRate> = emptyList(), val table: RateTable? = null)

enum class RateOrigin { SAME_CURRENCY, MANUAL, DOWNLOADED }

data class Conversion(val amountMinor: Long, val origin: RateOrigin)

/** Sum of several amounts in one currency, plus any currencies that couldn't be converted. */
data class ConvertedTotal(
    val amountMinor: Long,
    val currencyCode: String,
    val missingCurrencies: Set<String>,
    /** Currencies converted with the user's own rate rather than a downloaded one. */
    val manualCurrencies: Set<String> = emptySet(),
)

object ExchangeRates {
    /**
     * Converts [amountMinor] of [from] into minor units of [to]. Order of preference:
     * 1. a manual rate for exactly this pair, in either direction (1 from = r to, or 1 to = r from);
     * 2. the downloaded table, cross-rated through its base currency.
     * Exact decimals, rounded half-even to [to]'s decimal places. Null if no rate is available.
     */
    fun convert(amountMinor: Long, from: String, to: String, sources: RateSources): Conversion? {
        if (from == to) return Conversion(amountMinor, RateOrigin.SAME_CURRENCY)
        val major = BigDecimal.valueOf(amountMinor, fractionDigits(from))

        sources.manual.firstOrNull { it.base == from && it.quote == to }?.let {
            return Conversion(round(major.multiply(it.rate), to), RateOrigin.MANUAL)
        }
        sources.manual.firstOrNull { it.base == to && it.quote == from }?.let {
            return Conversion(round(major.divide(it.rate, MathContext.DECIMAL128), to), RateOrigin.MANUAL)
        }

        val table = sources.table ?: return null
        val fromRate = rateOf(from, table) ?: return null
        val toRate = rateOf(to, table) ?: return null
        return Conversion(
            round(major.multiply(toRate).divide(fromRate, MathContext.DECIMAL128), to),
            RateOrigin.DOWNLOADED,
        )
    }

    /** Downloaded-table-only conversion (kept for callers and tests that have no manual rates). */
    fun convertMinor(amountMinor: Long, from: String, to: String, table: RateTable): Long? =
        convert(amountMinor, from, to, RateSources(table = table))?.amountMinor

    /** Totals balances given as (amountMinor, currency) pairs in [target]. Unconvertible ones are skipped and listed. */
    fun total(amounts: List<Pair<Long, String>>, target: String, sources: RateSources): ConvertedTotal {
        var sum = 0L
        val missing = sortedSetOf<String>()
        val manual = sortedSetOf<String>()
        for ((amount, code) in amounts) {
            val converted = convert(amount, code, target, sources)
            if (converted == null) {
                missing += code
            } else {
                sum = Math.addExact(sum, converted.amountMinor)
                if (converted.origin == RateOrigin.MANUAL) manual += code
            }
        }
        return ConvertedTotal(sum, target, missing, manual)
    }

    fun total(amounts: List<Pair<Long, String>>, target: String, table: RateTable?): ConvertedTotal =
        total(amounts, target, RateSources(table = table))

    private fun round(value: BigDecimal, to: String): Long =
        value.setScale(fractionDigits(to), RoundingMode.HALF_EVEN).unscaledValue().longValueExact()

    private fun rateOf(code: String, table: RateTable): BigDecimal? =
        if (code == table.baseCode) BigDecimal.ONE else table.rates[code]
}
