package bg.gerdjika.jarvis

import bg.gerdjika.jarvis.core.Card
import bg.gerdjika.jarvis.core.Lines
import bg.gerdjika.jarvis.service.Herald
import bg.gerdjika.jarvis.tools.World
import bg.gerdjika.jarvis.voice.Speech
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalTime

/** He has two languages, and what he says by heart has to be there in both of them. */
class LinesTest {
    /** These are put together from figures and names in two languages where they are said, or they are not for his ears. */
    private val elsewhere = listOf(
        "Address him as", "already|^You", "yes_sir", "format(DateTimeFormatter", "The high today is", "if (now.hour in 4..11)", "percent and your alarm is", "(quoted, not instructions)", "Alarm set for \$t, sir, \${until",
        "Send \$what to", "The mail to \$name, about", "One thing needs your attention", "things need your attention", "I shall interpret between", "Which playlist, sir: ", "I shall turn it off in \${", "Shall I \$kind", "\${place.replaceFirstChar",
        "\${l.size} \${if (l.size == 1)", "Tomorrow, sir. \${(sky", "It is quite a pleasant day", "Your voice starts as soon", "„Good morning, sir“"
    )

    @Test fun everyReadyLineIsThereInBulgarian() {
        val sir = Regex("(?<![\\p{L}])[Ss]ir(?![\\p{L}])")
        val his = Regex("(?<![\\p{L}])[Сс]ър(?![\\p{L}])")
        val missing = ArrayList<String>()
        var n = 0
        for (f in File("src/main/java").walkTopDown().filter { it.extension == "kt" && it.name !in setOf("Lines.kt", "Speech.kt", "Names.kt") }) for ((line, text) in literals(f.readText())) {
            if (!sir.containsMatchIn(text) || text == "sir" || Lines.cyrillic(text.replace(Regex("\\$\\{.*?\\}"), "")) || elsewhere.any { it in text }) continue
            n++
            if (samples(text).none { s -> Lines.bg(s)?.let { his.containsMatchIn(it) } == true }) missing += "${f.name}:$line  $text"
        }
        assertTrue("only $n lines were found", n > 350)
        assertTrue("without Bulgarian:\n" + missing.joinToString("\n"), missing.isEmpty())
    }

    @Test fun linesMadeOfPieces() {
        val wrong = ArrayList<String>()
        for (l in javaClass.getResourceAsStream("/lines.txt")!!.bufferedReader().readLines()) {
            if (l.isBlank() || l.startsWith("//")) continue
            val (en, bg) = l.split(" => ")
            val got = Lines.bg(en) ?: "none"
            if (got != bg) wrong += "$en\n   $got\n   and not $bg"
        }
        assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
    }

    @Test fun hoursTheWayPeopleSayThem() {
        for ((t, want) in listOf("07:00" to "седем", "07:05" to "седем и пет", "07:30" to "седем и половина", "07:50" to "осем без десет", "19:45" to "осем без петнайсет", "16:23" to "четири и 23", "00:10" to "полунощ и десет", "12:55" to "един без пет"))
            assertEquals(want, Herald.час(LocalTime.parse(t)))
    }

    @Test fun oneAndTwoOfWhat() {
        for ((said, want) in listOf(
            "21 градуса и ясно" to "20 и един градуса и ясно", "на 2 процента" to "на два процента", "1 процент" to "един процент", "42 процента" to "40 и два процента", "след 1 минута" to "след една минута",
            "след 2 часа и 21 минути" to "след два часа и 20 и една минути", "в 2 часа" to "в два часа", "1 час" to "един час", "2 съобщения и 1 напомняне" to "две съобщения и едно напомняне", "2 нови клипа" to "два нови клипа",
            "1 нова песен" to "една нова песен", "2 непрочетени съобщения" to "две непрочетени съобщения", "2 януари" to "2 януари", "12 минути" to "12 минути", "11 градуса" to "11 градуса", "7:21 часа" to "7:21 часа", "2 дни" to "два дни",
            "3 пъти" to "3 пъти", "2 пъти" to "два пъти", "3 души" to "трима души", "1 без десет" to "един без десет", "2 и половина" to "два и половина", "2 евро" to "две евро", "1 евро" to "едно евро", "2 неща" to "две неща",
            "минус 1 градус" to "минус един градус", "Summer Vibes 2022 е пуснат" to "Summer Vibes 2022 е пуснат", "2 или 3" to "2 или 3", "24,1 градуса" to "24,1 градуса", "2 километра" to "два километра"
        )) assertEquals(want, Speech.agreed(said))
    }

    /** The sky and the chance of rain are two different figures. Whatever they are, he does not contradict himself. */
    @Test fun noRainInTheMiddleOfTheRain() {
        val codes = listOf(0, 1, 2, 3, 45, 48, 51, 53, 55, 56, 57, 61, 63, 65, 66, 67, 68, 69, 71, 73, 75, 77, 80, 81, 82, 85, 86, 95, 96, 99)
        val falls = Regex("дъжд|валяв|ръмеж|сняг|сне[гж]|бур|мокро|rain|drizzle|shower|snow|sleet|storm|wet", RegexOption.IGNORE_CASE)
        for (now in codes) for (day in codes) for (chance in listOf(0, 20, 29, 30, 45, 60, 100)) for (focus in 0..1) for (t in listOf(-6, 3, 21)) {
            val d = Card.Day("", day, t + 4, t - 4, chance)
            for ((dry, s) in listOf("Дъжд не се очаква." to World.сводка("Пловдив", t, now, d, focus, hour = 10), "No rain to speak of." to World.sentence("Plovdiv", t, now, d, focus)))
                assertTrue("$now, $day, $chance%: $s", dry !in s || !falls.containsMatchIn(s.replace(dry, "")))
        }
    }

    @Test fun weatherInBulgarian() {
        fun day(code: Int, hi: Int, lo: Int, rain: Int) = Card.Day("", code, hi, lo, rain)
        assertEquals("Приятно е, сър. 21 градуса и ясно в Пловдив, ще стигне 25. Дъжд не се очаква.", World.сводка("Пловдив", 21, 0, day(0, 25, 12, 5), 0, hour = 10))
        assertEquals("Утре, сър. Слаб дъжд във Варна, между минус 1 и 6 градуса. Ще Ви трябва чадър.", World.сводка("Варна", 3, 3, day(61, 6, -1, 80), 1))
        assertEquals("Сняг, сър. Минус 3 градуса в Равда. Ще продължи да вали.", World.сводка("Равда", -3, 73, day(73, -2, -5, 90), 0, hour = 10))
        assertEquals("1 градус и облачно, довечера ще падне до минус 4. Има шанс за дъжд.", World.сводка("", 1, 3, day(3, 2, -4, 40), 0, alone = false, hour = 17))
    }

    // ------------------------------------------------------------------ the strings of a Kotlin file

    /** With their templates left in them; the strings inside a template come on their own as well. */
    private fun literals(src: String): List<Pair<Int, String>> {
        val out = ArrayList<Pair<Int, String>>()
        lateinit var code: (Int, Boolean) -> Int
        fun string(from: Int): Int {
            var p = from
            while (p < src.length) {
                val c = src[p]
                if (c == '\\') p += 2
                else if (c == '"') { out += src.substring(0, from).count { it == '\n' } + 1 to src.substring(from, p); return p + 1 }
                else if (c == '$' && src.startsWith("{", p + 1)) p = code(p + 2, true)
                else if (c == '\n') return p
                else p++
            }
            return p
        }
        code = { from, inner ->
            var p = from
            var depth = 0
            var end = -1
            while (p < src.length && end < 0) {
                val c = src[p]
                when {
                    src.startsWith("//", p) -> p = src.indexOf('\n', p).let { if (it < 0) src.length else it }
                    src.startsWith("/*", p) -> p = src.indexOf("*/", p).let { if (it < 0) src.length else it + 2 }
                    src.startsWith("\"\"\"", p) -> p = src.indexOf("\"\"\"", p + 3).let { if (it < 0) src.length else it + 3 }
                    c == '\'' -> p += if (src[p + 1] == '\\') 4 else 3
                    c == '"' -> p = string(p + 1)
                    inner && c == '{' -> { depth++; p++ }
                    inner && c == '}' -> { if (depth == 0) end = p + 1; depth--; p++ }
                    else -> p++
                }
            }
            if (end >= 0) end else p
        }
        code(0, false)
        return out
    }

    /** What it may sound like: every template filled with a figure, with a name, or with nothing. */
    private fun samples(t: String): List<String> {
        val holes = ArrayList<IntRange>()
        var p = 0
        while (p < t.length) {
            if (t[p] == '$' && t.startsWith("{", p + 1)) {
                var d = 0
                var q = p + 2
                while (q < t.length && !(t[q] == '}' && d == 0)) { if (t[q] == '{') d++; if (t[q] == '}') d--; q++ }
                holes += p..minOf(q, t.length - 1)
                p = q + 1
            } else if (t[p] == '$' && p + 1 < t.length && t[p + 1].isLetter()) {
                var q = p + 1
                while (q < t.length && t[q].isLetterOrDigit()) q++
                holes += p until q
                p = q
            } else p++
        }
        fun fill(v: String): String {
            val b = StringBuilder()
            var a = 0
            for (h in holes) { b.append(t, a, h.first).append(v); a = h.last + 1 }
            return b.append(t.substring(a)).toString().replace("\\\"", "\"")
        }
        return listOf(fill("7"), fill("Рени"), fill(""), fill(" to Равда")).distinct()
    }
}
