package com.alihg.flyingcolors

import com.alihg.flyingcolors.rates.ExchangeRates
import com.alihg.flyingcolors.rates.ManualRate
import com.alihg.flyingcolors.rates.RateOrigin
import com.alihg.flyingcolors.rates.RateSources
import com.alihg.flyingcolors.rates.RateTable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.math.BigDecimal

class TransferQuoteTest {
    private val table = RateTable(
        baseCode = "USD",
        rates = mapOf("EGP" to BigDecimal("54.69"), "EUR" to BigDecimal("0.90"), "SAR" to BigDecimal("3.75")),
        providerUpdatedAtEpochMs = 0,
        fetchedAtEpochMs = 0,
    )
    private val manual = listOf(ManualRate("USD", "SAR", BigDecimal("3.8")), ManualRate("EUR", "SAR", BigDecimal("4.1")))
    private val both = RateSources(manual, table)

    private fun quote(
        sent: Long?,
        from: String,
        to: String,
        basis: TransferBasis,
        sources: RateSources = both,
        flip: Boolean? = null,
    ) = transferQuote(sent, from, to, sources, basis, flip)

    @Test
    fun rateForPrefersYourRateInEitherDirectionThenOnline() {
        val direct = ExchangeRates.rateFor("USD", "SAR", both)!!
        assertEquals("3.8", formatRate(direct.value))
        assertEquals(RateOrigin.MANUAL, direct.origin)
        assertEquals("0.26315789", formatRate(ExchangeRates.rateFor("SAR", "USD", both)!!.value))

        // Both currencies have a rate against SAR, but that is never combined into a USD/EUR rate.
        val other = ExchangeRates.rateFor("USD", "EUR", both)!!
        assertEquals("0.9", formatRate(other.value))
        assertEquals(RateOrigin.DOWNLOADED, other.origin)

        val online = ExchangeRates.rateFor("USD", "EGP", both)!!
        assertEquals("54.69", formatRate(online.value))
        assertEquals(RateOrigin.DOWNLOADED, online.origin)

        assertNull(ExchangeRates.rateFor("USD", "JPY", both))
    }

    @Test
    fun defaultRateFillsTheReceivedAmount() {
        val q = quote(1000, "USD", "SAR", TransferBasis.DefaultRate)
        assertEquals("38.00", q.receivedText)
        assertEquals(3800L, q.receivedMinor)
        assertEquals(QuoteSource.YOUR_RATE, q.source)

        val online = quote(10_000, "USD", "EGP", TransferBasis.DefaultRate)
        assertEquals("54.69", online.rateText)
        assertEquals(546_900L, online.receivedMinor)
        assertEquals(QuoteSource.ONLINE_RATE, online.source)
    }

    @Test
    fun defaultRateUsesTheExactRateNotTheShownText() {
        // 1/3.8 shown to 8 decimals would give a different result on a very large amount.
        val q = quote(380_000_000_000L, "SAR", "USD", TransferBasis.DefaultRate)
        assertEquals(100_000_000_000L, q.receivedMinor)
    }

    @Test
    fun rateIsShownBeforeAnAmountIsTyped() {
        val q = quote(null, "USD", "SAR", TransferBasis.DefaultRate)
        assertEquals("3.8", q.rateText)
        assertEquals("", q.receivedText)
        assertNull(q.receivedMinor)
    }

    @Test
    fun typedRateDrivesTheReceivedAmount() {
        val q = quote(10_000, "USD", "EGP", TransferBasis.CustomRate("50,5"))
        assertEquals("50,5", q.rateText) // left exactly as typed
        assertEquals(505_000L, q.receivedMinor)
        assertEquals(QuoteSource.TYPED_RATE, q.source)
        assertEquals(101_000L, quote(2000, "USD", "EGP", TransferBasis.CustomRate("50.5")).receivedMinor)
    }

    @Test
    fun badTypedRatesCannotBeSaved() {
        for (text in listOf("abc", "0", "-2", "1.123456789")) {
            val q = quote(1000, "USD", "EGP", TransferBasis.CustomRate(text))
            assertNotNull(text, q.rateError)
            assertNull(text, q.receivedMinor)
        }
        val empty = quote(1000, "USD", "EGP", TransferBasis.CustomRate(""))
        assertNull(empty.rateError)
        assertNull(empty.receivedMinor)
    }

    @Test
    fun aRateTooSmallToDeliverAnythingCannotBeSaved() {
        val q = quote(1, "USD", "EUR", TransferBasis.CustomRate("0.001"))
        assertNull(q.receivedMinor)
        assertNotNull(q.receivedError)
    }

    @Test
    fun typedReceivedAmountSetsTheRateAndStaysPut() {
        val q = quote(10_000, "USD", "EGP", TransferBasis.CustomReceived("5400"))
        assertEquals("54", q.rateText)
        assertEquals(540_000L, q.receivedMinor)
        assertEquals(QuoteSource.FROM_RECEIVED, q.source)

        val changedSent = quote(20_000, "USD", "EGP", TransferBasis.CustomReceived("5400"))
        assertEquals("27", changedSent.rateText)
        assertEquals(540_000L, changedSent.receivedMinor)
    }

    @Test
    fun noDivisionWithoutAnAmountSent() {
        assertEquals("", quote(null, "USD", "EGP", TransferBasis.CustomReceived("5400")).rateText)
    }

    @Test
    fun withNoRateEitherFieldStillWorks() {
        val none = RateSources()
        val q = quote(1000, "USD", "EGP", TransferBasis.DefaultRate, none)
        assertEquals(QuoteSource.NO_RATE, q.source)
        assertNull(q.receivedMinor)
        assertEquals(50_000L, quote(1000, "USD", "EGP", TransferBasis.CustomRate("50"), none).receivedMinor)
        assertEquals(50_000L, quote(1000, "USD", "EGP", TransferBasis.CustomReceived("500"), none).receivedMinor)
    }

    @Test
    fun theRateIsShownTheWayRoundThatIsOneOrMore() {
        val q = quote(100_00, "EGP", "USD", TransferBasis.DefaultRate)
        assertEquals(true, q.rateInverted)
        assertEquals("54.69", q.rateText) // 1 USD = 54.69 EGP
        assertEquals(false, quote(null, "USD", "EGP", TransferBasis.DefaultRate).rateInverted)
        assertEquals("1.11111111", quote(1000, "USD", "EUR", TransferBasis.DefaultRate).rateText)
    }

    @Test
    fun flippingNeverChangesTheAmountReceived() {
        val bases = listOf(
            TransferBasis.DefaultRate,
            TransferBasis.CustomRate("1.1", inverted = true),
            TransferBasis.CustomRate("0.9"),
            TransferBasis.CustomReceived("9.50"),
        )
        for (basis in bases) {
            assertEquals(
                basis.toString(),
                quote(1000, "USD", "EUR", basis, flip = false).receivedMinor,
                quote(1000, "USD", "EUR", basis, flip = true).receivedMinor,
            )
        }
        assertEquals("0.9", quote(1000, "USD", "EUR", TransferBasis.DefaultRate, flip = false).rateText)
    }

    @Test
    fun aRateTypedTheOtherWayRoundDivides() {
        assertEquals(200L, quote(100_00, "EGP", "USD", TransferBasis.CustomRate("50", inverted = true)).receivedMinor)

        val typed = TransferBasis.CustomRate("1.1", inverted = true) // 1 EUR = 1.1 USD
        assertEquals(909L, quote(1000, "USD", "EUR", typed).receivedMinor)
        assertEquals("1.1", quote(1000, "USD", "EUR", typed).rateText)
        assertEquals("0.90909091", quote(1000, "USD", "EUR", typed, flip = false).rateText)
    }

    @Test
    fun aReceivedAmountShowsItsRateInTheCurrentDirection() {
        val received = TransferBasis.CustomReceived("2")
        assertEquals("50", quote(100_00, "EGP", "USD", received).rateText)
        assertEquals("0.02", quote(100_00, "EGP", "USD", received, flip = false).rateText)
    }

    @Test
    fun decimalPlacesFollowTheTargetCurrency() {
        assertEquals("1500", quote(1000, "USD", "JPY", TransferBasis.CustomRate("150")).receivedText)
    }

    @Test
    fun verySmallRatesKeepSignificantDigits() {
        assertEquals("0.000000001235", formatRate(BigDecimal("0.0000000012349")))
    }
}
