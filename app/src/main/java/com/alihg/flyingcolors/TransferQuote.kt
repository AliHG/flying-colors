package com.alihg.flyingcolors

import com.alihg.flyingcolors.data.parseManualRate
import com.alihg.flyingcolors.rates.ExchangeRates
import com.alihg.flyingcolors.rates.RateOrigin
import com.alihg.flyingcolors.rates.RateSources
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode

/**
 * What the user last changed on a cross-currency transfer. The amount sent is always typed; of the rate
 * and the amount received, one is given and the other follows from it. Nothing here is saved: the ledger
 * stores only the two amounts, and a rate changed here never touches the rates in Settings.
 */
sealed interface TransferBasis {
    /** Your rate from Settings, or else the downloaded one. */
    data object DefaultRate : TransferBasis

    /** A rate typed for this transfer; the received amount follows the sent amount at this rate. */
    data class CustomRate(val text: String) : TransferBasis

    /** What actually arrived; it stays put and the rate is worked out from the two amounts. */
    data class CustomReceived(val text: String) : TransferBasis
}

enum class QuoteSource { YOUR_RATE, ONLINE_RATE, TYPED_RATE, FROM_RECEIVED, NO_RATE }

/** What the rate and received fields show. [receivedMinor] is set only when the transfer can be saved. */
data class TransferQuote(
    val rateText: String,
    val receivedText: String,
    val receivedMinor: Long?,
    val source: QuoteSource,
    val rateError: String? = null,
    val receivedError: String? = null,
)

private const val RATE_DECIMALS = 8 // the most that parseManualRate accepts, so a shown rate can be edited

/** A rate as editable text: up to 8 decimals, or 4 significant digits for very small rates. */
fun formatRate(rate: BigDecimal): String {
    var rounded = rate.setScale(RATE_DECIMALS, RoundingMode.HALF_EVEN)
    if (rounded.signum() == 0) rounded = rate.round(MathContext(4, RoundingMode.HALF_EVEN))
    return rounded.stripTrailingZeros().toPlainString()
}

fun transferQuote(
    sentMinor: Long?,
    from: String,
    to: String,
    sources: RateSources,
    basis: TransferBasis,
): TransferQuote = when (basis) {
    TransferBasis.DefaultRate -> {
        val rate = ExchangeRates.rateFor(from, to, sources)
        if (rate == null) {
            TransferQuote("", "", null, QuoteSource.NO_RATE)
        } else {
            // Uses the exact rate, not the rounded text on screen.
            val received = sentMinor?.let { runCatching { ExchangeRates.applyRate(it, from, to, rate.numerator, rate.denominator) } }
            calculated(
                rateText = formatRate(rate.value),
                received = received,
                to = to,
                source = if (rate.origin == RateOrigin.MANUAL) QuoteSource.YOUR_RATE else QuoteSource.ONLINE_RATE,
            )
        }
    }

    is TransferBasis.CustomRate -> {
        val parsed = runCatching { parseManualRate(basis.text) }
        val rate = parsed.getOrNull()
        if (rate == null) {
            TransferQuote(
                rateText = basis.text,
                receivedText = "",
                receivedMinor = null,
                source = QuoteSource.TYPED_RATE,
                rateError = if (basis.text.isBlank()) null else parsed.exceptionOrNull()?.message,
            )
        } else {
            val received = sentMinor?.let { runCatching { ExchangeRates.applyRate(it, from, to, rate) } }
            calculated(basis.text, received, to, QuoteSource.TYPED_RATE)
        }
    }

    is TransferBasis.CustomReceived -> {
        val parsed = parseAmount(basis.text, to)
        val received = parsed.minor
        val rateText = if (sentMinor != null && sentMinor > 0 && received != null) {
            formatRate(
                BigDecimal.valueOf(received, fractionDigits(to))
                    .divide(BigDecimal.valueOf(sentMinor, fractionDigits(from)), MathContext.DECIMAL128),
            )
        } else {
            ""
        }
        TransferQuote(rateText, basis.text, received, QuoteSource.FROM_RECEIVED, receivedError = parsed.error)
    }
}

private fun calculated(rateText: String, received: Result<Long>?, to: String, source: QuoteSource): TransferQuote {
    if (received == null) return TransferQuote(rateText, "", null, source) // no amount sent yet
    val minor = received.getOrNull()
        ?: return TransferQuote(rateText, "", null, source, receivedError = "Amount is too large.")
    val text = BigDecimal.valueOf(minor, fractionDigits(to)).toPlainString()
    return if (minor > 0) {
        TransferQuote(rateText, text, minor, source)
    } else {
        TransferQuote(rateText, text, null, source, receivedError = "At this rate nothing would arrive.")
    }
}
