package bg.gerdjika.jarvis.tools

import bg.gerdjika.jarvis.brain.Wit
import bg.gerdjika.jarvis.core.Bus
import bg.gerdjika.jarvis.core.Card
import bg.gerdjika.jarvis.core.JLog
import bg.gerdjika.jarvis.core.Lines
import bg.gerdjika.jarvis.core.Prefs
import bg.gerdjika.jarvis.core.Words
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** "The keys are in the blue jacket", for the day on which he asks where they are. */
object Things {
    class Thing(val name: String, val where: String, val english: String, val at: Long)

    private val file get() = File(Kit.ctx.filesDir, "things.json")

    @Synchronized
    fun all(): List<Thing> = runCatching {
        val a = JSONArray(file.readText())
        (0 until a.length()).map { a.getJSONObject(it).let { o -> Thing(o.getString("name"), o.getString("where"), o.optString("english"), o.getLong("at")) } }
    }.getOrDefault(emptyList())

    @Synchronized
    private fun save(l: List<Thing>) = file.writeText(JSONArray().apply { l.forEach { put(JSONObject().put("name", it.name).put("where", it.where).put("english", it.english).put("at", it.at)) } }.toString())

    private val small = setOf("ми", "си", "мои", "моите", "моя", "моята", "моят", "my", "the", "на", "за", "от")

    /** "ключовете ми" and "ключ" are the same thing; so are "ключовете от колата" and "ключовете за колата". */
    internal fun core(s: String): List<String> = s.lowercase().split(Regex("[^\\p{L}\\d]+")).filter { it.isNotEmpty() && it !in small }.map { w ->
        val t = w.removeSuffix("ът").removeSuffix("ят").let { x -> if (x.length > 5) x.replace(Regex("(овете|евете|ите|ата|ята|ето|та|то|те)$"), "") else x }
        if (t.length > 3) t.replace(Regex("(ове|еве|ци|[аяоеиъьу])$"), "") else t
    }

    internal fun like(a: String, b: String): Double {
        val x = core(a)
        val y = core(b)
        if (x.isEmpty() || y.isEmpty()) return 0.0
        fun hits(p: List<String>, q: List<String>) = p.sumOf { u -> q.maxOf { v -> if (u == v || u.length > 3 && v.length > 3 && (u.startsWith(v) || v.startsWith(u))) 1.0 else Words.score(u, v).let { if (it > .84) it else 0.0 } } }
        return minOf(hits(x, y) / x.size, 1.0) * .8 + minOf(hits(y, x) / y.size, 1.0) * .2
    }

    fun put(name: String, where: String, english: String): Out {
        if (name.isBlank() || where.isBlank()) return fail("What is it, and where is it? Ask him.")
        save((all().filter { core(it.name) != core(name) } + Thing(name.trim(), where.trim(), english.trim().trimEnd('.'), System.currentTimeMillis())).takeLast(200))
        Bus.card.value = Card.Figure(name.replaceFirstChar { it.uppercase() }, where, "Запомних. Питайте ме кога да е.")
        JLog.i("things", "one more, ${all().size} in all")
        return ok("Noted: $name, $where.", Wit.line("Noted, sir.", "Noted, sir. I shall act surprised when you ask.", "Noted. One of us has to know, sir.", "Filed under things you will ask me again, sir."))
    }

    private fun day(at: Long): Pair<String, String> {
        val t = LocalDateTime.ofInstant(Instant.ofEpochMilli(at), ZoneId.systemDefault())
        val d = LocalDate.now().toEpochDay() - t.toLocalDate().toEpochDay()
        val part = when (t.hour) { in 5..11 -> "morning"; in 12..17 -> "afternoon"; else -> "evening" }
        val hm = t.format(DateTimeFormatter.ofPattern("HH:mm"))
        return when {
            System.currentTimeMillis() - at < 3600_000 -> "a moment ago" to "преди малко"
            d == 0L -> "this $part" to "днес в $hm"
            d == 1L -> "yesterday $part" to "вчера в $hm"
            d < 7 -> "last ${t.format(DateTimeFormatter.ofPattern("EEEE", Locale.ENGLISH))}" to t.format(DateTimeFormatter.ofPattern("EEEE, HH:mm", Locale("bg")))
            else -> t.format(DateTimeFormatter.ofPattern("'on the' d'th of' MMMM", Locale.ENGLISH)) to t.format(DateTimeFormatter.ofPattern("d MMMM", Locale("bg")))
        }
    }

    fun find(name: String): Out {
        val l = all().map { it to like(name, it.name) }.filter { it.second > .6 }.sortedWith(compareByDescending<Pair<Thing, Double>> { it.second }.thenByDescending { it.first.at })
        val t = l.firstOrNull()?.first ?: return ok("He has never said where that is. If it lies about in the notes about him, use that; otherwise say so.", Wit.line("You have not told me, sir.", "You have not told me, sir. My talents end at the wall of your pocket.", "A mystery, sir. You never said."))
        val (en, bg) = day(t.at)
        Bus.card.value = Card.Figure(t.name.replaceFirstChar { it.uppercase() }, t.where, "Казахте ми $bg")
        val place = t.english.ifEmpty { t.where }
        val line = if (Lines.bulgarian) "${t.where.replaceFirstChar { it.uppercase() }}, сър. " + Wit.line("Казахте ми $bg.", "Казахте ми $bg, а ето ни пак тук.", "Казахте ми $bg. Аз слушах. Един от нас слушаше.")
        else "${place.replaceFirstChar { it.uppercase() }}, sir. " + Wit.line("You told me $en.", "You told me $en, and yet here we are.", "As established $en.", "You told me $en. I was listening; one of us was.")
        return ok("${t.name}: $place. He said so $en.", line)
    }

    fun list(): Out {
        val l = all().sortedByDescending { it.at }
        if (l.isEmpty()) return ok("Nothing has been noted yet.", "You have not entrusted me with anything yet, sir.")
        Bus.card.value = Card.Rows("Къде какво е", l.take(8).map { Card.Row("", it.name.replaceFirstChar { c -> c.uppercase() }, it.where) })
        return ok(l.take(30).joinToString("\n") { "${it.name}: ${it.english.ifEmpty { it.where }}" }, "${l.size} ${if (l.size == 1) "thing" else "things"}, sir. They are on the screen.")
    }

    fun forget(name: String): Out {
        val gone = all().filter { like(name, it.name) > .75 }
        if (gone.isEmpty()) return fail("Nothing like that has been noted.")
        save(all().filter { x -> gone.none { it === x || it.name == x.name && it.at == x.at } })
        return ok("Forgotten: ${gone.joinToString { it.name }}.", "Forgotten, sir.")
    }
}

val thingTools = listOf(
    Tool(
        "things", "Where he has left his things: the keys, the charger, the passport. He says where something is (Ключовете са в синьото яке): put, at once, without asking. He asks where something is: find. Not for the car (places) and not for the phone itself (find_phone).",
        schema(
            str("action", "What to do", true, listOf("put", "find", "list", "forget")), str("thing", "The thing in his own words, without where it is"),
            str("where", "put: the place in his own words, with its preposition: в синьото яке"), str("where_english", "put: the same in English, with its preposition: in the blue jacket")
        )
    ) { a ->
        when (a.s("action")) {
            "put" -> Things.put(a.s("thing"), a.s("where"), a.s("where_english"))
            "find" -> Things.find(a.s("thing"))
            "forget" -> Things.forget(a.s("thing"))
            else -> Things.list()
        }
    },
)
