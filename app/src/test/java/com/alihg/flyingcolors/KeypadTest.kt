package com.alihg.flyingcolors

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KeypadTest {
    private fun type(keys: String, decimals: Int = 2, start: String = "") =
        keys.fold(Keypad.startingWith(start, decimals)) { pad, key -> pad.press(key) }

    private fun value(keys: String, decimals: Int = 2) =
        (type(keys, decimals).result() as KeypadResult.Value).text

    @Test
    fun calculatesWithTheUsualPrecedence() {
        assertEquals("20", value("10+5*2"))
        assertEquals("15", value("10+5"))
        assertEquals("7", value("10-6/2"))
    }

    @Test
    fun roundsHalfEvenOnceToTheFieldsDecimals() {
        assertEquals("33.33", value("100/3"))
        assertEquals("33", value("100/3", decimals = 0))
        assertEquals("33.333", value("100/3", decimals = 3))
        assertEquals("100", value("100/3*3")) // rounded only at the end
        assertEquals("0.12", value("0.25/2"))
    }

    @Test
    fun limitsDecimalsWhileTyping() {
        assertEquals("1.23", type("1.2345").expression)
        assertEquals("15", type("1.5", decimals = 0).expression)
        assertEquals("1.12345678", type("1.123456789", decimals = 8).expression)
    }

    @Test
    fun tidiesPointsZerosAndOperators() {
        assertEquals("0.5", type(".5").expression)
        assertEquals("7", type("07").expression)
        assertEquals("5*", type("5+*").expression)
        assertEquals("", type("+").expression)
        assertEquals("1.5", type("1.5.").expression.trimEnd('.'))
        assertEquals("5", value("5+"))
    }

    @Test
    fun firstDigitReplacesTheStartingValueButOperatorsBuildOnIt() {
        assertEquals("7", type("7", start = "100").expression)
        assertEquals("100+7", type("+7", start = "100").expression)
        assertEquals("", type("<", start = "100").expression)
    }

    @Test
    fun equalsReplacesTheCalculationWithItsResult() {
        assertEquals("15", type("10+5=").expression)
        assertEquals("2", type("10+5=2").expression)
    }

    @Test
    fun rejectsResultsThatCannotBeAmounts() {
        assertTrue(type("5/0").result() is KeypadResult.Error)
        assertTrue(type("5-5").result() is KeypadResult.Error)
        assertTrue(type("1-9").result() is KeypadResult.Error)
        assertTrue(type("0.01/1000").result() is KeypadResult.Error) // rounds to zero
        assertTrue(type("999999999999999999*999999").result() is KeypadResult.Error)
        assertEquals(KeypadResult.Empty, type("").result())
    }

    @Test
    fun leavingAnUntouchedKeypadChangesNothing() {
        val values = FormValues("100", TransferBasis.DefaultRate)
        val commit = commitKeypad(values, AmountField.RATE, Keypad.startingWith("54.69", 8), false)
        assertEquals(KeypadCommit.Applied(values), commit)
    }

    @Test
    fun theTypedValueIsUsedNeverTheOneFromBefore() {
        val values = FormValues("100")
        val commit = commitKeypad(values, AmountField.SENT, type("150", start = "100"), false)
        assertEquals(KeypadCommit.Applied(values.copy(amount = "150")), commit)
    }

    @Test
    fun anUnusableEntryBlocksInsteadOfFallingBack() {
        val values = FormValues("100")
        for (keys in listOf("0", "5/0", "<")) {
            val commit = commitKeypad(values, AmountField.SENT, type(keys, start = "100"), false)
            assertTrue(keys, commit is KeypadCommit.Blocked)
            assertEquals(keys, "", previewKeypad(values, AmountField.SENT, type(keys, start = "100"), false).amount)
        }
        val hugeRate = commitKeypad(values, AmountField.RATE, type("2000000000", decimals = 8), false)
        assertTrue(hugeRate is KeypadCommit.Blocked)
    }

    @Test
    fun editingTheRateOrReceivedNeverTouchesTheAmountSent() {
        val values = FormValues("10")
        val rate = commitKeypad(values, AmountField.RATE, type("1.1", decimals = 8), true) as KeypadCommit.Applied
        assertEquals(FormValues("10", TransferBasis.CustomRate("1.1", inverted = true)), rate.values)
        val received = commitKeypad(values, AmountField.RECEIVED, type("9.5"), true) as KeypadCommit.Applied
        assertEquals(FormValues("10", TransferBasis.CustomReceived("9.5")), received.values)
    }
}
