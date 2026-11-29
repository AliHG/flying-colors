package com.alihg.flyingcolors

import java.math.BigDecimal
import java.text.NumberFormat
import java.util.Currency

/** Result of reading a user-typed amount. [minor] is set only when the input is valid. */
data class AmountParse(val minor: Long? = null, val error: String? = null)

/**
 * Parses a positive amount typed by the user into minor units of [currencyCode].
 * Accepts "10.50" or "10,50". Empty input is neither valid nor an error (nothing typed yet).
 */
fun parseAmount(input: String, currencyCode: String): AmountParse {
    val text = input.trim().replace(',', '.')
    if (text.isEmpty()) return AmountParse()

    val value = text.toBigDecimalOrNull() ?: return AmountParse(error = "Enter a number, e.g. 12.50")
    if (value.signum() <= 0) return AmountParse(error = "Enter an amount above zero.")

    val digits = fractionDigits(currencyCode)
    if (value.stripTrailingZeros().scale() > digits) {
        val error = if (digits == 0) {
            "$currencyCode amounts can't have decimals."
        } else {
            "$currencyCode allows at most $digits decimal places."
        }
        return AmountParse(error = error)
    }

    val minor = runCatching { value.movePointRight(digits).longValueExact() }.getOrNull()
        ?: return AmountParse(error = "Amount is too large.")
    return AmountParse(minor = minor)
}

/** Turns stored minor units into display money, e.g. 1050 + USD -> "$10.50", 1050 + JPY -> "¥1,050". */
fun formatMoney(amountMinor: Long, currencyCode: String): String {
    val currency = runCatching { Currency.getInstance(currencyCode) }.getOrNull()
        ?: return "$amountMinor $currencyCode"
    val digits = fractionDigits(currencyCode)
    val format = NumberFormat.getCurrencyInstance().apply {
        this.currency = currency
        minimumFractionDigits = digits
        maximumFractionDigits = digits
    }
    return format.format(BigDecimal.valueOf(amountMinor, digits))
}

/** Like [formatMoney] but always shows the sign, e.g. "+$25.50" / "−$10.25". */
fun formatSignedMoney(amountMinor: Long, currencyCode: String): String {
    val sign = when {
        amountMinor > 0 -> "+"
        amountMinor < 0 -> "−" // proper minus sign
        else -> ""
    }
    return sign + formatMoney(kotlin.math.abs(amountMinor), currencyCode)
}

private fun fractionDigits(currencyCode: String): Int =
    runCatching { Currency.getInstance(currencyCode).defaultFractionDigits }.getOrDefault(2).coerceAtLeast(0)
