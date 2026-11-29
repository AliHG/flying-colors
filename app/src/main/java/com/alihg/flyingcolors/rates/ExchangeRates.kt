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

/** Sum of several amounts in one currency, plus any currencies that couldn't be converted. */
data class ConvertedTotal(val amountMinor: Long, val currencyCode: String, val missingCurrencies: Set<String>)

object ExchangeRates {
    /**
     * Converts [amountMinor] of [from] into minor units of [to] via the table's base currency,
     * using exact decimals and rounding half-even to [to]'s decimal places. Null if a rate is missing.
     */
    fun convertMinor(amountMinor: Long, from: String, to: String, table: RateTable): Long? {
        if (from == to) return amountMinor
        val fromRate = rateOf(from, table) ?: return null
        val toRate = rateOf(to, table) ?: return null
        val major = BigDecimal.valueOf(amountMinor, fractionDigits(from))
        val converted = major.multiply(toRate).divide(fromRate, MathContext.DECIMAL128)
        return converted.setScale(fractionDigits(to), RoundingMode.HALF_EVEN).unscaledValue().longValueExact()
    }

    /** Totals balances given as (amountMinor, currency) pairs in [target]. Unconvertible ones are skipped and listed. */
    fun total(amounts: List<Pair<Long, String>>, target: String, table: RateTable?): ConvertedTotal {
        var sum = 0L
        val missing = sortedSetOf<String>()
        for ((amount, code) in amounts) {
            val converted = if (code == target) amount else table?.let { convertMinor(amount, code, target, it) }
            if (converted == null) missing += code else sum = Math.addExact(sum, converted)
        }
        return ConvertedTotal(sum, target, missing)
    }

    private fun rateOf(code: String, table: RateTable): BigDecimal? =
        if (code == table.baseCode) BigDecimal.ONE else table.rates[code]
}
