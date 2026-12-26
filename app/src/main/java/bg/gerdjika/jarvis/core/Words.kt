package bg.gerdjika.jarvis.core

import java.text.Normalizer
import java.util.Locale

/** Name matching that does not care whether something was heard in Cyrillic or in Latin letters. */
object Words {
    private val bg = mapOf(
        'а' to "a", 'б' to "b", 'в' to "v", 'г' to "g", 'д' to "d", 'е' to "e", 'ж' to "zh", 'з' to "z", 'и' to "i",
        'й' to "y", 'к' to "k", 'л' to "l", 'м' to "m", 'н' to "n", 'о' to "o", 'п' to "p", 'р' to "r", 'с' to "s",
        'т' to "t", 'у' to "u", 'ф' to "f", 'х' to "h", 'ц' to "ts", 'ч' to "ch", 'ш' to "sh", 'щ' to "sht", 'ъ' to "a",
        'ь' to "y", 'ю' to "yu", 'я' to "ya", 'ы' to "y", 'э' to "e", 'ё' to "yo"
    )

    fun latin(s: String): String {
        val sb = StringBuilder(s.length + 8)
        for (ch in s) {
            val lower = ch.lowercaseChar()
            val r = bg[lower]
            when {
                r == null -> sb.append(ch)
                ch.isUpperCase() -> sb.append(r.replaceFirstChar { it.uppercaseChar() })
                else -> sb.append(r)
            }
        }
        return sb.toString()
    }

    fun hasCyrillic(s: String) = s.any { it in 'А'..'я' || it == 'ё' || it == 'ѝ' }

    /** Canonical form: Latin, lower case, no accents, and the spellings Bulgarians mix up made equal. */
    fun norm(s: String): String = canon(s, "k")

    /** Latin "c" is k in Discord, s in Cinema and ts in Cvetan, so names that contain it are tried both ways. */
    private fun norms(s: String): List<String> {
        val a = canon(s, "k")
        val b = canon(s, "ts")
        return if (a == b) listOf(a) else listOf(a, b)
    }

    private fun canon(s: String, c: String): String {
        val l = latin(s).lowercase(Locale.ROOT)
        val d = Normalizer.normalize(l, Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "")
        return d.replace("chr", "hr").replace("ch", "\u0001").replace("ck", "k").replace(Regex("c(?=[eiy])"), if (c == "k") "s" else c).replace("c", c).replace("\u0001", "ch")
            .replace("w", "v").replace("ph", "f").replace("q", "k").replace("x", "ks")
            .replace("tz", "ts").replace("j", "zh").replace("dzh", "zh").replace("y", "i").replace("ou", "u").replace("ee", "i").replace("oo", "u")
            .replace(Regex("[^a-z0-9]+"), " ").replace(Regex("([a-z])\\1+"), "$1").trim()
    }

    private fun lev(a: String, b: String): Int {
        if (a == b) return 0
        var p = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val c = IntArray(b.length + 1)
            c[0] = i
            for (j in 1..b.length) c[j] = minOf(p[j] + 1, c[j - 1] + 1, p[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            p = c
        }
        return p[b.length]
    }

    /** Without stress e sounds like i and o like u: nobody can hear whether it was Рени or Рене. */
    private fun soft(s: String) = s.replace('e', 'i').replace('o', 'u')

    private fun near(a: String, b: String): Double {
        if (a == b) return 1.0
        val m = maxOf(a.length, b.length)
        if (m == 0) return 0.0
        val shorter = minOf(a.length, b.length)
        if (shorter >= 3 && a.length == b.length && soft(a) == soft(b)) return 0.93
        if (shorter >= 3 && (a.startsWith(b) || b.startsWith(a))) return 0.86 + 0.12 * shorter / m
        return 1.0 - lev(a, b).toDouble() / m
    }

    /** 0..1 how well [query] names [candidate]. */
    fun score(query: String, candidate: String): Double {
        val qs = norms(query)
        val cs = norms(candidate)
        return qs.maxOf { q -> cs.maxOf { c -> match(q, c) } }
    }

    private fun match(q: String, c: String): Double {
        if (q.isEmpty() || c.isEmpty()) return 0.0
        if (q == c) return 1.0
        val flatQ = q.replace(" ", "")
        val flatC = c.replace(" ", "")
        if (flatQ == flatC) return 0.99
        val qt = q.split(' ')
        val ct = c.split(' ')
        var sum = 0.0
        for (t in qt) sum += ct.maxOf { near(t, it) }
        val tokens = sum / qt.size
        val whole = near(flatQ, flatC)
        // a query that covers more of the candidate wins over one that matches a single word of a long name
        val cover = 0.94 + 0.06 * minOf(1.0, qt.size.toDouble() / ct.size)
        return maxOf(tokens * cover, whole)
    }

    fun <T> best(query: String, items: Iterable<T>, min: Double = 0.72, name: (T) -> List<String>): List<Pair<T, Double>> =
        items.map { it to (name(it).maxOfOrNull { n -> score(query, n) } ?: 0.0) }
            .filter { it.second >= min }
            .sortedByDescending { it.second }
}
