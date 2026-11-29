package com.alihg.flyingcolors

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MoneyTest {
    @Test fun dotAndCommaDecimals() {
        assertEquals(2550L, parseAmount("25.50", "USD").minor)
        assertEquals(2550L, parseAmount("25,50", "USD").minor)
        assertEquals(1000L, parseAmount(" 10 ", "USD").minor)
    }

    @Test fun emptyIsNeitherValidNorError() {
        val r = parseAmount("  ", "USD")
        assertNull(r.minor)
        assertNull(r.error)
    }

    @Test fun tooManyDecimalsHasSpecificMessage() {
        assertEquals("USD allows at most 2 decimal places.", parseAmount("1.234", "USD").error)
        assertEquals(1230L, parseAmount("12.300", "USD").minor) // trailing zeros are fine
    }

    @Test fun zeroDecimalCurrency() {
        assertEquals(1050L, parseAmount("1050", "JPY").minor)
        assertEquals("JPY amounts can't have decimals.", parseAmount("10.5", "JPY").error)
    }

    @Test fun threeDecimalCurrency() {
        assertEquals(1234L, parseAmount("1.234", "KWD").minor)
    }

    @Test fun rejectsZeroNegativeGarbageAndOverflow() {
        assertEquals("Enter an amount above zero.", parseAmount("0", "USD").error)
        assertEquals("Enter an amount above zero.", parseAmount("-5", "USD").error)
        assertEquals("Enter a number, e.g. 12.50", parseAmount("abc", "USD").error)
        assertEquals("Amount is too large.", parseAmount("999999999999999999999", "USD").error)
    }

    @Test fun signedFormattingCarriesSign() {
        assert(formatSignedMoney(2550, "USD").startsWith("+"))
        assert(formatSignedMoney(-1025, "USD").startsWith("−"))
    }

    @Test fun currencyCodeIsNeverGluedToDigits() {
        for (code in listOf("EGP", "SAR", "AED", "USD", "EUR")) {
            val text = formatMoney(83604, code)
            assert(!Regex("""[A-Z]{3}[0-9]""").containsMatchIn(text)) { "Glued: $text" }
        }
    }
}
