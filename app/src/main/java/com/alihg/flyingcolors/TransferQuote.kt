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

    /**
     * A rate typed for this transfer; the received amount follows the sent amount at this rate.
     * Normally "1 from = [text] to"; when [inverted], "1 to = [text] from".
     */
    data class CustomRate(val text: String, val inverted: Boolean = false) : TransferBasis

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
    /** True when [rateText] reads "1 to = x from" instead of "1 from = x to". */
    val rateInverted: Boolean = false,
)

private const val RATE_DECIMALS = 8 // the most that parseManualRate accepts, so a shown rate can be edited

/** A rate as editable text: up to 8 decimals, or 4 significant digits for very small rates. */
fun formatRate(rate: BigDecimal): String {
    var rounded = rate.setScale(RATE_DECIMALS, RoundingMode.HALF_EVEN)
    if (rounded.signum() == 0) rounded = rate.round(MathContext(4, RoundingMode.HALF_EVEN))
    return rounded.stripTrailingZeros().toPlainString()
}

/**
 * [flip] is the direction the user chose to read the rate in; when null, the direction in which your
 * (or the online) rate is 1 or more is used, e.g. "1 USD = 54.69 EGP" rather than "1 EGP = 0.0183 USD".
 * The direction only changes how the rate is shown, never the amounts.
 */
fun transferQuote(
    sentMinor: Long?,
    from: String,
    to: String,
    sources: RateSources,
    basis: TransferBasis,
    flip: Boolean? = null,
): TransferQuote {
    val defaultRate = ExchangeRates.rateFor(from, to, sources)
    val inverted = flip ?: (defaultRate != null && defaultRate.value < BigDecimal.ONE)

    val quote = when (basis) {
        TransferBasis.DefaultRate -> {
            if (defaultRate == null) {
                TransferQuote("", "", null, QuoteSource.NO_RATE)
            } else {
                // Uses the exact rate, not the rounded text on screen.
                val received = sentMinor?.let {
                    runCatching { ExchangeRates.applyRate(it, from, to, defaultRate.numerator, defaultRate.denominator) }
                }
                val shown = if (inverted) {
                    defaultRate.denominator.divide(defaultRate.numerator, MathContext.DECIMAL128)
                } else {
                    defaultRate.value
                }
                calculated(
                    rateText = formatRate(shown),
                    received = received,
                    to = to,
                    source = if (defaultRate.origin == RateOrigin.MANUAL) QuoteSource.YOUR_RATE else QuoteSource.ONLINE_RATE,
                )
            }
        }

        is TransferBasis.CustomRate -> {
            val parsed = runCatching { parseManualRate(basis.text) }
            val rate = parsed.getOrNull()
            val shownText = when {
                basis.inverted == inverted -> basis.text // left exactly as typed
                rate != null -> formatRate(BigDecimal.ONE.divide(rate, MathContext.DECIMAL128))
                else -> ""
            }
            if (rate == null) {
                TransferQuote(
                    rateText = shownText,
                    receivedText = "",
                    receivedMinor = null,
                    source = QuoteSource.TYPED_RATE,
                    rateError = if (basis.text.isBlank()) null else parsed.exceptionOrNull()?.message,
                )
            } else {
                val received = sentMinor?.let {
                    runCatching {
                        if (basis.inverted) {
                            ExchangeRates.applyRate(it, from, to, BigDecimal.ONE, rate)
                        } else {
                            ExchangeRates.applyRate(it, from, to, rate)
                        }
                    }
                }
                calculated(shownText, received, to, QuoteSource.TYPED_RATE)
            }
        }

        is TransferBasis.CustomReceived -> {
            val parsed = parseAmount(basis.text, to)
            val received = parsed.minor
            val rateText = if (sentMinor != null && sentMinor > 0 && received != null) {
                val receivedMajor = BigDecimal.valueOf(received, fractionDigits(to))
                val sentMajor = BigDecimal.valueOf(sentMinor, fractionDigits(from))
                formatRate(
                    if (inverted) {
                        sentMajor.divide(receivedMajor, MathContext.DECIMAL128)
                    } else {
                        receivedMajor.divide(sentMajor, MathContext.DECIMAL128)
                    },
                )
            } else {
                ""
            }
            TransferQuote(rateText, basis.text, received, QuoteSource.FROM_RECEIVED, receivedError = parsed.error)
        }
    }
    return quote.copy(rateInverted = inverted)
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
