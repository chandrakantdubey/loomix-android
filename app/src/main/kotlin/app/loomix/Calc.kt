package app.loomix

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode

/** Evaluates a typed arithmetic expression on the phone: + - * / ^, brackets, percent and sqrt. */
internal object Calc {
    private val context = MathContext(20, RoundingMode.HALF_EVEN)

    fun evaluate(expression: String): BigDecimal {
        val text = expression.replace("×", "*").replace("÷", "/").replace("−", "-").replace(",", "").replace(" ", "")
        if (text.isEmpty() || text.length > 200) throw ReplyFailure("I need a short arithmetic expression.")
        val parser = Parser(text)
        val value = parser.expression()
        if (parser.index != text.length) throw ReplyFailure("I couldn't read that expression.")
        return value
    }

    /** Newton's method, so it works on every Android version the app supports. */
    private fun squareRoot(x: BigDecimal): BigDecimal {
        if (x.signum() == 0) return BigDecimal.ZERO
        val start = Math.sqrt(x.toDouble())
        var guess = if (start.isFinite() && start > 0) BigDecimal(start) else BigDecimal.ONE
        repeat(40) { guess = guess.add(x.divide(guess, context), context).divide(BigDecimal(2), context) }
        return guess
    }

    fun show(value: BigDecimal): String = value.round(MathContext(15, RoundingMode.HALF_EVEN)).stripTrailingZeros().toPlainString()

    private class Parser(val text: String) {
        var index = 0
        var depth = 0

        private fun peek() = text.getOrNull(index)
        private fun take(c: Char): Boolean = if (peek() == c) { index++; true } else false

        fun expression(): BigDecimal {
            var value = term()
            while (true) {
                value = when {
                    take('+') -> value + term()
                    take('-') -> value - term()
                    else -> return value
                }
            }
        }

        private fun term(): BigDecimal {
            var value = power()
            while (true) {
                value = when {
                    take('*') -> value * power()
                    take('/') -> {
                        val divisor = power()
                        if (divisor.signum() == 0) throw ReplyFailure("Division by zero is undefined.")
                        value.divide(divisor, context)
                    }
                    else -> return value
                }
            }
        }

        private fun power(): BigDecimal {
            val base = unary()
            if (!take('^')) return base
            val exponent = power()
            if (exponent.stripTrailingZeros().scale() > 0 || exponent.abs() > BigDecimal(100)) {
                throw ReplyFailure("I can only raise to whole powers up to 100.")
            }
            val n = exponent.toInt()
            return if (n >= 0) base.pow(n, context) else BigDecimal.ONE.divide(base.pow(-n, context), context)
        }

        private fun unary(): BigDecimal = when {
            take('-') -> unary().negate()
            take('+') -> unary()
            else -> postfix()
        }

        private fun postfix(): BigDecimal {
            var value = atom()
            while (take('%')) value = value.divide(BigDecimal(100), context)
            return value
        }

        private fun atom(): BigDecimal {
            if (++depth > 40) throw ReplyFailure("That expression is too deeply nested.")
            try {
                if (take('(')) {
                    val inner = expression()
                    if (!take(')')) throw ReplyFailure("A bracket is not closed.")
                    return inner
                }
                if (text.startsWith("sqrt(", index)) {
                    index += 5
                    val inner = expression()
                    if (!take(')')) throw ReplyFailure("A bracket is not closed.")
                    if (inner.signum() < 0) throw ReplyFailure("There is no real square root of a negative number.")
                    return squareRoot(inner)
                }
                val start = index
                while (peek()?.let { it.isDigit() || it == '.' } == true) index++
                if (start == index) throw ReplyFailure("I couldn't read that expression.")
                return text.substring(start, index).toBigDecimalOrNull() ?: throw ReplyFailure("I couldn't read that number.")
            } finally {
                depth--
            }
        }
    }
}

/** Common conversions done on the phone, so the answer never depends on the model's memory. */
internal object Units {
    private data class Unit(val kind: String, val toBase: Double)

    private val table: Map<String, Unit> = buildMap {
        fun add(kind: String, base: Double, vararg names: String) = names.forEach { put(it, Unit(kind, base)) }
        add("length", 1.0, "m", "meter", "meters", "metre", "metres")
        add("length", 1000.0, "km", "kilometer", "kilometers", "kilometre", "kilometres")
        add("length", 0.01, "cm", "centimeter", "centimeters")
        add("length", 0.001, "mm", "millimeter", "millimeters")
        add("length", 1609.344, "mi", "mile", "miles")
        add("length", 0.9144, "yd", "yard", "yards")
        add("length", 0.3048, "ft", "foot", "feet")
        add("length", 0.0254, "in", "inch", "inches")
        add("mass", 1.0, "kg", "kilogram", "kilograms")
        add("mass", 0.001, "g", "gram", "grams")
        add("mass", 0.000001, "mg", "milligram", "milligrams")
        add("mass", 0.45359237, "lb", "lbs", "pound", "pounds")
        add("mass", 0.028349523125, "oz", "ounce", "ounces")
        add("mass", 100.0, "quintal", "quintals")
        add("volume", 1.0, "l", "liter", "liters", "litre", "litres")
        add("volume", 0.001, "ml", "milliliter", "milliliters", "millilitre", "millilitres")
        add("volume", 3.785411784, "gal", "gallon", "gallons")
        add("volume", 0.2365882365, "cup", "cups")
        add("speed", 1.0, "kmh", "km/h", "kph")
        add("speed", 1.609344, "mph")
        add("speed", 3.6, "m/s", "ms")
        add("time", 1.0, "s", "sec", "second", "seconds")
        add("time", 60.0, "min", "minute", "minutes")
        add("time", 3600.0, "h", "hr", "hour", "hours")
        add("time", 86400.0, "day", "days")
        add("temperature", 0.0, "c", "°c", "celsius")
        add("temperature", 0.0, "f", "°f", "fahrenheit")
        add("temperature", 0.0, "k", "kelvin")
    }

    fun convert(value: Double, from: String, to: String): Double {
        val a = table[from.trim().lowercase()] ?: throw ReplyFailure("I don't know the unit \"$from\".")
        val b = table[to.trim().lowercase()] ?: throw ReplyFailure("I don't know the unit \"$to\".")
        if (a.kind != b.kind) throw ReplyFailure("I can't convert ${a.kind} to ${b.kind}.")
        if (a.kind == "temperature") {
            val celsius = when (from.trim().lowercase()) { "f", "°f", "fahrenheit" -> (value - 32) * 5 / 9; "k", "kelvin" -> value - 273.15; else -> value }
            return when (to.trim().lowercase()) { "f", "°f", "fahrenheit" -> celsius * 9 / 5 + 32; "k", "kelvin" -> celsius + 273.15; else -> celsius }
        }
        return value * a.toBase / b.toBase
    }

    fun format(value: Double): String = BigDecimal(value).round(MathContext(8, RoundingMode.HALF_EVEN)).stripTrailingZeros().toPlainString()
}
