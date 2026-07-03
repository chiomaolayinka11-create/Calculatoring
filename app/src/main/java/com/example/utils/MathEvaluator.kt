package com.example.utils

class MathEvaluator {
    companion object {
        fun evaluate(str: String): Double {
            val cleanStr = str.replace("×", "*")
                .replace("÷", "/")
                .replace(" ", "")
            if (cleanStr.isEmpty()) return 0.0

            return object : Any() {
                var pos = -1
                var ch = 0

                fun nextChar() {
                    ch = if (++pos < cleanStr.length) cleanStr[pos].code else -1
                }

                fun eat(charToEat: Int): Boolean {
                    while (ch == ' '.code) nextChar()
                    if (ch == charToEat) {
                        nextChar()
                        return true
                    }
                    return false
                }

                fun parse(): Double {
                    nextChar()
                    val x = parseExpression()
                    if (pos < cleanStr.length) throw RuntimeException("Unexpected character: " + ch.toChar())
                    return x
                }

                fun parseExpression(): Double {
                    var x = parseTerm()
                    while (true) {
                        if (eat('+'.code)) x += parseTerm()
                        else if (eat('-'.code)) x -= parseTerm()
                        else return x
                    }
                }

                fun parseTerm(): Double {
                    var x = parseFactor()
                    while (true) {
                        if (eat('*'.code)) x *= parseFactor()
                        else if (eat('/'.code)) {
                            val divisor = parseFactor()
                            if (divisor == 0.0) throw ArithmeticException("Division by zero")
                            x /= divisor
                        } else return x
                    }
                }

                fun parseFactor(): Double {
                    if (eat('+'.code)) return parseFactor()
                    if (eat('-'.code)) return -parseFactor()

                    var x: Double
                    val startPos = pos
                    if (eat('('.code)) {
                        x = parseExpression()
                        eat(')'.code)
                    } else if ((ch >= '0'.code && ch <= '9'.code) || ch == '.'.code) {
                        while ((ch >= '0'.code && ch <= '9'.code) || ch == '.'.code) nextChar()
                        x = cleanStr.substring(startPos, pos).toDouble()
                    } else {
                        throw RuntimeException("Unexpected token: " + ch.toChar())
                    }

                    return x
                }
            }.parse()
        }

        fun formatResult(value: Double): String {
            if (value.isInfinite() || value.isNaN()) return "Error"
            return if (value % 1.0 == 0.0) {
                value.toLong().toString()
            } else {
                // Return up to 6 decimal places, removing trailing zeros
                val str = String.format("%.6f", value).replace(",", ".")
                if (str.contains(".")) {
                    str.replace("0+$".toRegex(), "").replace("\\.$".toRegex(), "")
                } else {
                    str
                }
            }
        }
    }
}
