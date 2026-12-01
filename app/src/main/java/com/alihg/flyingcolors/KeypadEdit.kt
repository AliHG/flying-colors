package com.alihg.flyingcolors

import com.alihg.flyingcolors.data.parseManualRate

/** The three numbers on the form that the keypad can edit. */
enum class AmountField { SENT, RATE, RECEIVED }

/** What the form holds for its amounts. [amount] is the amount sent (or just the amount). */
data class FormValues(val amount: String = "", val basis: TransferBasis = TransferBasis.DefaultRate)

/** Puts [text] into [field]. A typed rate remembers the direction it was typed in. Never changes other fields' text. */
fun FormValues.with(field: AmountField, text: String, rateInverted: Boolean): FormValues = when (field) {
    AmountField.SENT -> copy(amount = text)
    AmountField.RATE -> copy(basis = TransferBasis.CustomRate(text, rateInverted))
    AmountField.RECEIVED -> copy(basis = TransferBasis.CustomReceived(text))
}

sealed interface KeypadCommit {
    data class Applied(val values: FormValues) : KeypadCommit

    /** The keypad can't be left like this; the old value must not be used in its place. */
    data class Blocked(val message: String) : KeypadCommit
}

/** Leaving the keypad any way except Cancel or Back goes through this. */
fun commitKeypad(values: FormValues, field: AmountField, keypad: Keypad, rateInverted: Boolean): KeypadCommit {
    if (!keypad.touched) return KeypadCommit.Applied(values)
    return when (val result = keypad.result()) {
        is KeypadResult.Value -> {
            val rateProblem = if (field == AmountField.RATE) {
                runCatching { parseManualRate(result.text) }.exceptionOrNull()?.message
            } else {
                null
            }
            if (rateProblem != null) {
                KeypadCommit.Blocked(rateProblem)
            } else {
                KeypadCommit.Applied(values.with(field, result.text, rateInverted))
            }
        }
        is KeypadResult.Error -> KeypadCommit.Blocked(result.message)
        KeypadResult.Empty -> KeypadCommit.Blocked("Enter a number, or tap Cancel.")
    }
}

/** What the other fields should show while the keypad is open. */
fun previewKeypad(values: FormValues, field: AmountField, keypad: Keypad, rateInverted: Boolean): FormValues {
    if (!keypad.touched) return values
    val text = (keypad.result() as? KeypadResult.Value)?.text ?: ""
    return values.with(field, text, rateInverted)
}
