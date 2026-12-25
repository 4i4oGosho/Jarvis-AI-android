package bg.gerdjika.jarvis.tools

import java.util.Locale
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sqrt

/** Exact arithmetic, because a language model that adds in its head is sometimes wrong and always sure. */
class Sums private constructor(private val s: String) {
    private var i = 0

    private fun skip() { while (i < s.length && s[i] == ' ') i++ }
    private fun eat(c: Char): Boolean {
        skip()
        if (i < s.length && s[i] == c) { i++; return true }
        return false
    }

    private fun sum(): Double {
        var a = product()
        while (true) a = if (eat('+')) a + product() else if (eat('-')) a - product() else return a
    }

    private fun product(): Double {
        var a = power()
        while (true) {
            a = if (eat('*')) a * power() else if (eat('/')) {
                val d = power()
                if (d == 0.0) throw ArithmeticException("division by zero")
                a / d
            } else return a
        }
    }

    private fun power(): Double {
        val minus = eat('-')
        if (!minus) eat('+')
        val a = post(atom())
        val r = if (eat('^')) a.pow(power()) else a
        return if (minus) -r else r
    }

    private fun post(a: Double): Double {
        var r = a
        while (true) {
            skip()
            if (i < s.length && s[i] == '%') { i++; r /= 100 }
            else if (i < s.length && s[i] == '!') {
                i++
                if (r < 0 || r > 170 || r != Math.floor(r)) throw ArithmeticException("factorial of $r")
                var f = 1.0
                for (k in 2..r.toInt()) f *= k
                r = f
            } else return r
        }
    }

    private fun atom(): Double {
        skip()
        if (eat('(')) return sum().also { if (!eat(')')) throw IllegalArgumentException("a bracket is not closed") }
        val from = i
        if (i < s.length && (s[i].isDigit() || s[i] == '.')) {
            while (i < s.length && (s[i].isDigit() || s[i] == '.')) i++
            if (i < s.length && (s[i] == 'e' || s[i] == 'E') && i + 1 < s.length && (s[i + 1].isDigit() || s[i + 1] in "+-")) {
                i += 2
                while (i < s.length && s[i].isDigit()) i++
            }
            return s.substring(from, i).toDouble()
        }
        while (i < s.length && s[i].isLetter()) i++
        val w = s.substring(from, i).lowercase()
        when (w) {
            "pi" -> return Math.PI
            "e" -> return Math.E
            "" -> throw IllegalArgumentException("something is missing at the end or after \"${s.take(from)}\"")
        }
        if (!eat('(')) throw IllegalArgumentException("unknown word $w")
        val a = ArrayList<Double>()
        do a += sum() while (eat(','))
        if (!eat(')')) throw IllegalArgumentException("a bracket is not closed")
        val x = a[0]
        return when (w) {
            "sqrt" -> if (x < 0) throw ArithmeticException("square root of a negative number") else sqrt(x)
            "sin" -> kotlin.math.sin(Math.toRadians(x)); "cos" -> kotlin.math.cos(Math.toRadians(x)); "tan" -> kotlin.math.tan(Math.toRadians(x))
            "ln" -> ln(x); "log" -> log10(x); "abs" -> abs(x); "round" -> if (a.size > 1) Math.round(x * 10.0.pow(a[1])) / 10.0.pow(a[1]) else Math.round(x).toDouble()
            "floor" -> Math.floor(x); "ceil" -> Math.ceil(x); "min" -> a.min(); "max" -> a.max(); "avg", "mean" -> a.average(); "sum" -> a.sum()
            else -> throw IllegalArgumentException("unknown function $w")
        }
    }

    companion object {
        /** Percent means a hundredth: 20% of 150 is written 150*20%. Angles are in degrees. */
        fun of(expression: String): Double {
            var e = expression.replace('×', '*').replace('·', '*').replace('÷', '/').replace('−', '-').replace("**", "^").replace("√", "sqrt")
            if (!Regex("[a-z]\\s*\\(", RegexOption.IGNORE_CASE).containsMatchIn(e)) e = e.replace(Regex("(?<=\\d),(?=\\d{3}(\\D|$))"), "")      // 1,250 is a number; in max(100,200) the comma means something
            val p = Sums(e)
            val r = p.sum()
            p.skip()
            if (p.i < p.s.length) throw IllegalArgumentException("cannot read \"${p.s.substring(p.i)}\"")
            if (r.isNaN() || r.isInfinite()) throw ArithmeticException("the result is not a number")
            return r
        }

        fun text(v: Double): String {
            if (abs(v) >= 1e15 || v != 0.0 && abs(v) < 1e-6) return "%.6g".format(Locale.US, v)
            return "%.6f".format(Locale.US, v).trimEnd('0').trimEnd('.').let { if (it == "-0") "0" else it }
        }
    }
}
