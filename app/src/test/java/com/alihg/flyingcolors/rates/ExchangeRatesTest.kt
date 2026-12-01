package com.alihg.flyingcolors.rates

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal

class ExchangeRatesTest {
    // Real values from open.er-api.com on 2026-11-29 (base USD).
    private val table = RateTable(
        baseCode = "USD",
        rates = mapOf(
            "USD" to BigDecimal("1"),
            "EGP" to BigDecimal("54.822326"),
            "EUR" to BigDecimal("0.913638"),
            "JPY" to BigDecimal("159.51762"),
            "KWD" to BigDecimal("0.312234"),
        ),
        providerUpdatedAtEpochMs = 0,
        fetchedAtEpochMs = 0,
    )

    @Test fun sameCurrencyIsUnchanged() {
        assertEquals(1525L, ExchangeRates.convertMinor(1525, "EGP", "EGP", table))
    }

    @Test fun usdToEgp() {
        // $15.25 * 54.822326 = 836.0404715 -> EGP 836.04
        assertEquals(83604L, ExchangeRates.convertMinor(1525, "USD", "EGP", table))
    }

    @Test fun crossRateEurToEgpGoesThroughBase() {
        // €10.00 / 0.913638 * 54.822326 = 600.044... -> EGP 600.04
        assertEquals(60004L, ExchangeRates.convertMinor(1000, "EUR", "EGP", table))
    }

    @Test fun respectsDecimalPlacesOfBothCurrencies() {
        // ¥1,000 (0 decimals) -> USD 6.27 (2 decimals)
        assertEquals(627L, ExchangeRates.convertMinor(1000, "JPY", "USD", table))
        // KWD 1.000 (3 decimals, minor 1000) -> USD 3.20
        assertEquals(320L, ExchangeRates.convertMinor(1000, "KWD", "USD", table))
    }

    @Test fun negativeAmountsConvertSymmetrically() {
        assertEquals(-83604L, ExchangeRates.convertMinor(-1525, "USD", "EGP", table))
    }

    @Test fun missingRateGivesNull() {
        assertNull(ExchangeRates.convertMinor(100, "XAF", "EGP", table))
    }

    @Test fun totalSkipsAndListsUnconvertibleCurrencies() {
        val total = ExchangeRates.total(listOf(1525L to "USD", 0L to "EUR", 500L to "XAF", 1000L to "EGP"), "EGP", table)
        assertEquals(83604L + 0L + 1000L, total.amountMinor)
        assertEquals(setOf("XAF"), total.missingCurrencies)
    }

    @Test fun withoutRatesOnlyTargetCurrencyCounts() {
        val total = ExchangeRates.total(listOf(1525L to "USD", 1000L to "EGP"), "EGP", null)
        assertEquals(1000L, total.amountMinor)
        assertTrue("USD" in total.missingCurrencies)
    }

    // --- Manual rates take priority over downloaded ones ---

    private val manualUsdEgp = ManualRate("USD", "EGP", BigDecimal("48.50"))

    @Test fun manualRateWinsOverDownloaded() {
        val c = ExchangeRates.convert(1525, "USD", "EGP", RateSources(listOf(manualUsdEgp), table))!!
        assertEquals(73962L, c.amountMinor) // 15.25 * 48.50 = 739.625 -> 739.62 (half-even)
        assertEquals(RateOrigin.MANUAL, c.origin)
    }

    @Test fun manualRateWorksInReverseDirection() {
        // EGP 970.00 / 48.50 = USD 20.00
        val c = ExchangeRates.convert(97000, "EGP", "USD", RateSources(listOf(manualUsdEgp), table))!!
        assertEquals(2000L, c.amountMinor)
        assertEquals(RateOrigin.MANUAL, c.origin)
    }

    @Test fun otherPairsStillUseDownloadedRates() {
        val c = ExchangeRates.convert(1000, "EUR", "EGP", RateSources(listOf(manualUsdEgp), table))!!
        assertEquals(60004L, c.amountMinor)
        assertEquals(RateOrigin.DOWNLOADED, c.origin)
    }

    @Test fun manualRateWorksOffline() {
        val c = ExchangeRates.convert(1525, "USD", "EGP", RateSources(listOf(manualUsdEgp), table = null))
        assertEquals(RateOrigin.MANUAL, c!!.origin)
        assertNull(ExchangeRates.convert(1000, "EUR", "EGP", RateSources(listOf(manualUsdEgp), table = null)))
    }

    @Test fun totalReportsWhichCurrenciesUsedManualRates() {
        val total = ExchangeRates.total(
            listOf(1525L to "USD", 1000L to "EUR", 500L to "EGP"),
            "EGP",
            RateSources(listOf(manualUsdEgp), table),
        )
        assertEquals(setOf("USD"), total.manualCurrencies)
        assertEquals(73962L + 60004L + 500L, total.amountMinor)
    }

    // --- Chaining two manual rates through a shared currency ---

    private val usdSar = ManualRate("USD", "SAR", BigDecimal("3.8"))
    private val eurSar = ManualRate("EUR", "SAR", BigDecimal("4.1"))

    @Test fun chainsManualRatesThroughSharedCurrency() {
        // $10.00 * 3.8 / 4.1 = 9.268... -> €9.27 (rounded once, at the end)
        val c = ExchangeRates.convert(1000, "USD", "EUR", RateSources(listOf(usdSar, eurSar), table))!!
        assertEquals(927L, c.amountMinor)
        assertEquals(RateOrigin.MANUAL, c.origin)
        // €10.00 * 4.1 / 3.8 = 10.789... -> $10.79
        assertEquals(1079L, ExchangeRates.convert(1000, "EUR", "USD", RateSources(listOf(usdSar, eurSar), table))!!.amountMinor)
    }

    @Test fun directManualRateBeatsChain() {
        val direct = ManualRate("USD", "EUR", BigDecimal("0.95"))
        val c = ExchangeRates.convert(1000, "USD", "EUR", RateSources(listOf(usdSar, eurSar, direct), table))!!
        assertEquals(950L, c.amountMinor)
    }

    @Test fun chainWorksWithReversedDirectionsAndOffline() {
        val sarUsd = ManualRate("SAR", "USD", BigDecimal("0.25")) // 1 SAR = 0.25 USD -> 1 USD = 4 SAR
        val c = ExchangeRates.convert(1000, "USD", "EUR", RateSources(listOf(sarUsd, eurSar), table = null))!!
        assertEquals(976L, c.amountMinor) // 10 * 4 / 4.1 = 9.756... -> 9.76
    }

    @Test fun withoutAChainDownloadedRatesAreUsed() {
        val c = ExchangeRates.convert(1000, "USD", "EUR", RateSources(listOf(usdSar), table))!!
        assertEquals(RateOrigin.DOWNLOADED, c.origin)
    }
}
