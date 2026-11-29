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
}
