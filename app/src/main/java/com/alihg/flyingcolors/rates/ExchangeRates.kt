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

/** 1 unit of the source currency = [numerator] / [denominator] units of the target currency. */
data class Rate(val numerator: BigDecimal, val denominator: BigDecimal, val origin: RateOrigin) {
    val value: BigDecimal get() = numerator.divide(denominator, MathContext.DECIMAL128)
}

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
     * The rate used between [from] and [to]: 1 [from] = value [to]. Order of preference:
     * 1. your manual rate for exactly this pair, in either direction (1 from = r to, or 1 to = r from);
     * 2. two of your manual rates chained through a currency they share, e.g. USD->SAR and EUR->SAR give
     *    USD->EUR = 3.8 / 4.1 (if several currencies could link them, the alphabetically first is used);
     * 3. the downloaded table, cross-rated through its base currency.
     * Null if no rate exists.
     */
    fun rateFor(from: String, to: String, sources: RateSources): Rate? {
        if (from == to) return Rate(BigDecimal.ONE, BigDecimal.ONE, RateOrigin.SAME_CURRENCY)

        manualFactor(from, to, sources.manual)?.let { return Rate(it, BigDecimal.ONE, RateOrigin.MANUAL) }
        val pivots = sources.manual.flatMap { listOf(it.base, it.quote) }.toSortedSet() - setOf(from, to)
        for (pivot in pivots) {
            val first = manualFactor(from, pivot, sources.manual) ?: continue
            val second = manualFactor(pivot, to, sources.manual) ?: continue
            return Rate(first.multiply(second), BigDecimal.ONE, RateOrigin.MANUAL)
        }

        val table = sources.table ?: return null
        val fromRate = rateOf(from, table) ?: return null
        val toRate = rateOf(to, table) ?: return null
        return Rate(toRate, fromRate, RateOrigin.DOWNLOADED)
    }

    /**
     * Converts [amountMinor] of [from] into minor units of [to] using [rateFor].
     * Exact decimals, rounded half-even once at the end to [to]'s decimal places. Null if no rate exists.
     */
    fun convert(amountMinor: Long, from: String, to: String, sources: RateSources): Conversion? {
        if (from == to) return Conversion(amountMinor, RateOrigin.SAME_CURRENCY)
        val rate = rateFor(from, to, sources) ?: return null
        return Conversion(applyRate(amountMinor, from, to, rate.numerator, rate.denominator), rate.origin)
    }

    /** [amountMinor] of [from] times numerator/denominator, in minor units of [to]; dividing comes last. */
    fun applyRate(
        amountMinor: Long,
        from: String,
        to: String,
        numerator: BigDecimal,
        denominator: BigDecimal = BigDecimal.ONE,
    ): Long {
        val product = BigDecimal.valueOf(amountMinor, fractionDigits(from)).multiply(numerator)
        val exact = if (denominator.compareTo(BigDecimal.ONE) == 0) product else product.divide(denominator, MathContext.DECIMAL128)
        return round(exact, to)
    }

    /** How many [b] one [a] is worth by your manual rates for exactly this pair (either direction), or null. */
    private fun manualFactor(a: String, b: String, manual: List<ManualRate>): BigDecimal? {
        manual.firstOrNull { it.base == a && it.quote == b }?.let { return it.rate }
        manual.firstOrNull { it.base == b && it.quote == a }?.let { return BigDecimal.ONE.divide(it.rate, MathContext.DECIMAL128) }
        return null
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
