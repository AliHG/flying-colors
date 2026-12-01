package com.alihg.flyingcolors

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode

/** What the keypad currently adds up to. */
sealed interface KeypadResult {
    /** A positive value as plain text, already rounded to the field's decimal places. */
    data class Value(val text: String) : KeypadResult
    data class Error(val message: String) : KeypadResult
    data object Empty : KeypadResult
}

private const val MAX_EXPRESSION_LENGTH = 40
private const val OPERATORS = "+-*/"

/**
 * A small calculator for typing an amount or a rate. Keys: digits, '.', '+', '-', '*', '/', '=' and
 * [BACKSPACE]. Multiplication and division come before addition and subtraction. Uses exact decimals
 * and rounds half-even once, at the end.
 *
 * [decimals] limits each typed number and the result. While [fresh], the first digit replaces the
 * starting value. [touched] stays false until a key changes something, so opening and closing the
 * keypad never changes a field.
 */
data class Keypad(
    val expression: String,
    val decimals: Int,
    val fresh: Boolean = true,
    val touched: Boolean = false,
) {
    fun press(key: Char): Keypad = when {
        key.isDigit() -> digit(key)
        key == '.' -> point()
        key in OPERATORS -> operator(key)
        key == BACKSPACE -> changed(if (fresh) "" else expression.dropLast(1))
        key == '=' -> (result() as? KeypadResult.Value)?.let { changed(it.text).copy(fresh = true) } ?: this
        else -> this
    }

    private fun changed(next: String) = copy(expression = next, fresh = false, touched = true)

    private val lastNumber: String get() = expression.takeLastWhile { it.isDigit() || it == '.' }

    private fun digit(key: Char): Keypad {
        if (fresh) return changed(key.toString())
        val number = lastNumber
        if ('.' in number && number.length - number.indexOf('.') - 1 >= decimals) return this
        if (number == "0") return changed(expression.dropLast(1) + key)
        return if (expression.length >= MAX_EXPRESSION_LENGTH) this else changed(expression + key)
    }

    private fun point(): Keypad {
        if (decimals == 0) return this
        if (fresh) return changed("0.")
        val number = lastNumber
        if ('.' in number || expression.length >= MAX_EXPRESSION_LENGTH) return this
        return changed(expression + if (number.isEmpty()) "0." else ".")
    }

    private fun operator(key: Char): Keypad {
        val base = expression.trimEnd { it == '.' || it in OPERATORS }
        if (base.isEmpty() || base.length >= MAX_EXPRESSION_LENGTH) return this
        return changed(base + key)
    }

    /** A trailing operator or point is ignored, so "5+" counts as 5. */
    fun result(): KeypadResult {
        val clean = expression.trim().replace(',', '.').trimEnd { it == '.' || it in OPERATORS }
        if (clean.isEmpty()) return KeypadResult.Empty
        val numbers = clean.split('+', '-', '*', '/').map {
            it.toBigDecimalOrNull() ?: return KeypadResult.Error("That calculation isn't complete.")
        }
        val operators = clean.filter { it in OPERATORS }

        // First × and ÷, collecting the terms that + and − then join.
        val terms = mutableListOf(numbers.first())
        val joins = mutableListOf<Char>()
        operators.forEachIndexed { index, op ->
            val next = numbers[index + 1]
            when (op) {
                '*' -> terms[terms.lastIndex] = terms.last().multiply(next, MathContext.DECIMAL128)
                '/' -> {
                    if (next.signum() == 0) return KeypadResult.Error("Can't divide by zero.")
                    terms[terms.lastIndex] = terms.last().divide(next, MathContext.DECIMAL128)
                }
                else -> {
                    joins += op
                    terms += next
                }
            }
        }
        var total = terms.first()
        joins.forEachIndexed { index, op ->
            total = if (op == '+') total.add(terms[index + 1]) else total.subtract(terms[index + 1])
        }

        val rounded = total.setScale(decimals, RoundingMode.HALF_EVEN)
        if (rounded.signum() <= 0) return KeypadResult.Error("The result must be above zero.")
        if (rounded.unscaledValue().bitLength() > 63) return KeypadResult.Error("That number is too large.")
        // A plain number stays as typed; a calculation shows the rounded result.
        return KeypadResult.Value(if (operators.isEmpty()) clean else rounded.stripTrailingZeros().toPlainString())
    }

    /** The expression with the usual maths signs. */
    val display: String get() = expression.replace('*', '×').replace('/', '÷').replace('-', '−')

    companion object {
        const val BACKSPACE = '<'

        /** A keypad starting from the field's current text. */
        fun startingWith(text: String, decimals: Int) = Keypad(text, decimals)
    }
}
