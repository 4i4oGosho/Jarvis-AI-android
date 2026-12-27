package bg.gerdjika.jarvis.tools

import android.Manifest
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Phone
import bg.gerdjika.jarvis.brain.Ears
import bg.gerdjika.jarvis.core.Bus
import bg.gerdjika.jarvis.core.Card
import bg.gerdjika.jarvis.core.JLog
import bg.gerdjika.jarvis.core.Lines
import bg.gerdjika.jarvis.core.Prefs
import bg.gerdjika.jarvis.core.Words
import bg.gerdjika.jarvis.service.JarvisService
import kotlinx.coroutines.launch
import org.json.JSONObject

object People {
    class Person(val name: String, val number: String, val starred: Boolean, val primary: Boolean)

    fun all(): List<Person> {
        if (!Kit.may(Manifest.permission.READ_CONTACTS)) return emptyList()
        val out = ArrayList<Person>()
        Kit.ctx.contentResolver.query(
            Phone.CONTENT_URI,
            arrayOf(Phone.DISPLAY_NAME, Phone.NUMBER, ContactsContract.Contacts.STARRED, Phone.IS_SUPER_PRIMARY),
            null, null, null
        )?.use { c ->
            while (c.moveToNext()) {
                val n = c.getString(0) ?: continue
                val p = c.getString(1) ?: continue
                out += Person(n, p, c.getInt(2) == 1, c.getInt(3) == 1)
            }
        }
        return out.distinctBy { it.name + it.number.filter { d -> d.isDigit() }.takeLast(9) }
    }

    private val family = mapOf(
        "mum" to "мама майка мам mom mama mummy mother", "dad" to "татко баща тате tati dad papa father",
        "girlfriend" to "любов любима гаджето love girlfriend", "brother" to "брат братле bro brother", "sister" to "сестра кака sister"
    )

    /** Best matches first. More than one result means Jarvis should ask which one. */
    fun find(who: String): List<Person> {
        val digits = who.filter { it.isDigit() || it == '+' }
        if (digits.length >= 3 && digits.length >= who.count { it.isLetterOrDigit() } - 1) return listOf(Person(who, digits, false, true))
        return among(who, all())
    }

    internal fun among(who: String, people: List<Person>): List<Person> {
        val asks = LinkedHashSet<String>().apply {
            add(who)
            family.values.firstOrNull { v -> v.split(' ').any { Words.norm(it) == Words.norm(who) } }?.split(' ')?.let { addAll(it) }
        }
        // "Рени" is Рени and nobody else, however many people called Рени somebody there are
        for (names in listOf(setOf(Words.norm(who)), asks.map { Words.norm(it) }.toSet())) people.filter { Words.norm(it.name) in names }.let { if (it.isNotEmpty()) return same(it) }
        val scored = people.map { p -> p to asks.maxOf { Words.score(it, p.name) } }.filter { it.second >= 0.78 }
            .sortedWith(compareByDescending<Pair<Person, Double>> { it.second }.thenByDescending { it.first.starred }.thenByDescending { it.first.primary })
        if (scored.isEmpty()) return emptyList()
        val top = scored.first().second
        return same(scored.filter { it.second >= top - 0.04 }.map { it.first }).take(6)
    }

    /** Two entries with one number are one person, whatever Viber or the old phone has called the second. */
    private fun same(l: List<Person>): List<Person> {
        val names = HashMap<String, String>()
        return l.map { p ->
            val n = names.getOrPut(p.number.filter { it.isDigit() }.takeLast(9)) { p.name }
            if (n == p.name) p else Person(n, p.number, p.starred, p.primary)
        }.distinctBy { it.name + it.number.filter { d -> d.isDigit() }.takeLast(9) }
    }

    /** One person and no other, by a name that leaves nothing to guess. */
    fun surely(who: String): Boolean = runCatching {
        val l = find(who).distinctBy { it.name }
        l.size == 1 && (Words.score(who, l[0].name) > .95 || family.values.any { v -> v.split(' ').any { Words.norm(it) == Words.norm(who) } })
    }.getOrDefault(false)

    // ------------------------------------------------------------------ which of them

    /** The model writes a name down the way it has understood it; in his own words, written down by somebody who knows his people, it may still be there. */
    private fun named(heard: String): List<Person> {
        if (heard.isBlank()) return emptyList()
        val all = all()
        val n = Ears.among(heard, all.map { it.name }.distinct(), .88) { it }?.first ?: return emptyList()
        JLog.i("people", "the name was in his words, not in the model's")
        return same(all.filter { it.name == n })
    }

    /** "Which one, sir?" waits for an answer; [go] is what will be done with the one he means. */
    private class Asked(val who: String, val names: List<String>, val at: Long, val go: suspend (List<Person>) -> Out)

    @Volatile private var asked: Asked? = null
    private val waiting get() = asked?.takeIf { System.currentTimeMillis() - it.at < 180_000 }

    private fun stem(s: String) = "$s(и|ия|ият|а|ата|о|ото)"
    /** In this order, because "the second one" is not the first. */
    private val counted = listOf(
        listOf("${stem("първ")}|first", "${stem("втор")}|second", "${stem("трет")}|third", "${stem("четвърт")}|fourth", "${stem("пет")}|fifth", "${stem("шест")}|sixth"),
        listOf("1", "2", "3", "4", "5", "6"), listOf("едно|one", "две|two", "три|three", "четири|four", "пет|five", "шест|six")
    ).map { l -> l.map { Regex(" ($it) ") } }
    private val last = Regex(" (последн(ия|ият|ата|ото)|last) ")

    /** "първата", "the second one", "номер 3": which of [n] that is. */
    internal fun ordinal(s: String, n: Int): Int? {
        val l = " " + s.lowercase().replace(Regex("[^\\p{L}\\d]+"), " ").trim() + " "
        if (last.containsMatchIn(l)) return n
        return counted.firstNotNullOfOrNull { k -> (k.indexOfFirst { it.containsMatchIn(l) } + 1).takeIf { it > 0 } }?.takeIf { it <= n }
    }

    /** What he has answered: a number, or any part of the name that only one of them has. */
    internal fun answer(names: List<String>, said: String): String? {
        val words = said.trim().split(Regex("[^\\p{L}\\d]+")).filter { it.isNotEmpty() }
        if (words.isEmpty() || words.size > 9) return null
        names.firstOrNull { Words.norm(it) == Words.norm(said) }?.let { return it }
        if (words.size <= 5) ordinal(said, names.size)?.let { return names[it - 1] }
        // the word they have in common says nothing
        val telling = words.filter { w -> w.length > 2 && names.minOf { Words.score(w, it) } < .8 }
        val l = names.map { n -> n to (telling.maxOfOrNull { Words.score(it, n) } ?: 0.0) }.sortedByDescending { it.second }
        return l.firstOrNull()?.takeIf { it.second > .8 && (l.size < 2 || it.second - l[1].second > .07) }?.first
    }

    private fun chosen() = runCatching { JSONObject(Prefs.chosen) }.getOrDefault(JSONObject())

    /** He has said no: next time he is asked again. */
    fun forget(who: String) {
        Prefs.chosen = chosen().apply { remove(Words.norm(who)) }.toString()
        asked = null
    }

    private suspend fun take(q: Asked, name: String, go: suspend (List<Person>) -> Out = q.go): Out {
        asked = null
        val p = all().filter { it.name == name }
        if (p.isEmpty()) return fail("$name is not among the contacts any more.")
        JLog.i("people", "he means number ${q.names.indexOf(name) + 1} of ${q.names.size}")
        Prefs.chosen = chosen().put(Words.norm(q.who), name).toString()
        return go(p)
    }

    /** What he has said to "which one?", for when there is no model to make sense of it. */
    suspend fun reply(said: String): Out? = waiting?.takeIf { System.currentTimeMillis() - it.at < 45_000 }?.let { q -> answer(q.names, said)?.let { take(q, it) } }

    /**
     * Finds the one person he means and goes on with [go], or asks him which one. His answer is remembered, so that the
     * same question is not put to him tomorrow. A finger on the list is an answer too, and with [touch] also his yes.
     */
    suspend fun meant(who: String, pick: Int, title: String, touch: Boolean = false, go: suspend (List<Person>) -> Out): Out {
        val l = find(who).ifEmpty { named(Kit.heard) }
        val names = l.map { it.name }.distinct()
        val q = waiting
        val again = q != null && Words.norm(q.who) == Words.norm(who)
        if (q != null) {
            // the number the model has made of his answer, then his own words; but he may mean somebody else altogether by now
            val n = q.names.getOrNull(pick - 1)?.takeIf { again || names.isEmpty() || it in names }
                ?: if (again) answer(q.names, Kit.heard) else if (names.size == 1) names[0].takeIf { it in q.names } else answer(q.names, who)
            if (n != null) return take(q, n, go)
        }
        if (l.isEmpty()) return fail(if (Ears.soundsLikeDriving(who)) "No contact resembling \"$who\". Most likely he has said that he is driving: call mode with which=driving, on=true." else "No contact resembling \"$who\". Ask for the exact name or number.")
        if (names.size == 1) {
            asked = null
            return go(l)
        }
        // whom he has meant before; and when he has not made himself clear, a name he can turn down gets further than the same question
        val known = chosen().optString(Words.norm(who)).takeIf { it in names }
        val guess = known ?: names[0].takeIf { again }
        JLog.i("people", "${names.size} of that name, " + if (known != null) "he has chosen before" else if (guess != null) "proposing the first" else "asking which one")
        val ask = Asked(who, names, System.currentTimeMillis(), go)
        asked = ask
        if (guess != null) return go(l.filter { it.name == guess })
        val people = all()
        Bus.card.value = Card.Rows(title, names.mapIndexed { i, n ->
            Card.Row("${i + 1}", n, people.filter { it.name == n }.joinToString { it.number }.take(40)) {
                Kit.scope.launch {
                    val him = JarvisService.live
                    him?.stopTalking()
                    Bus.card.value = null
                    val o = runCatching { take(ask, n) }.getOrElse { fail(it.message.orEmpty()) }
                    val p = Bus.pending.value
                    if (!o.ok) Bus.say(false, "Не стана: ${o.data}")
                    else if (p != null && touch) Kit.byHand(p.id, true)
                    else if (p != null) him?.askAloud()
                }
            }
        })
        val plain = names.map { it.filter { c -> c.isLetterOrDigit() || c in " .-'" }.trim().ifEmpty { Lines.either("one without a name", "някой без име") } }
        val said = plain.mapIndexed { i, n -> if (plain.count { it.equals(n, true) } < 2) n else "$n ${Lines.either("ending in", "на")} ${l.first { it.name == names[i] }.number.filter { d -> d.isDigit() }.takeLast(2)}" }.take(4)
        return ok(
            "NOT DONE YET, several contacts match: ${names.mapIndexed { i, n -> "${i + 1} $n" }.joinToString()}. He sees this list and has just been asked which one. When he answers, call this again with pick = the number of the one he means.",
            "Which one, sir: ${said.dropLast(1).joinToString(", ")} or ${said.last()}?"
        )
    }

    class Line(val id: Long, val mime: String)

    /**
     * Viber, WhatsApp, Telegram and Signal put their own call buttons into the phone's contacts; the Contacts app shows the same
     * ones. Buttons of paid services ("Viber Out") are left alone.
     */
    fun line(p: Person, app: String, video: Boolean): Line? {
        val mark = mapOf("whatsapp" to "whatsapp", "viber" to "viber", "telegram" to "telegram", "signal" to "securesms")[app] ?: return null
        val tail = p.number.filter { it.isDigit() }.takeLast(8)
        val found = ArrayList<Pair<Line, Boolean>>()
        Kit.ctx.contentResolver.query(
            ContactsContract.Data.CONTENT_URI, arrayOf(ContactsContract.Data._ID, ContactsContract.Data.MIMETYPE, ContactsContract.Data.DISPLAY_NAME, ContactsContract.Data.DATA1),
            ContactsContract.Data.MIMETYPE + " LIKE ?", arrayOf("%$mark%call%"), null
        )?.use { c ->
            while (c.moveToNext()) {
                val mime = c.getString(1) ?: continue
                if ("out" in mime.substringAfter(mark)) continue
                val same = tail.length >= 8 && c.getString(3).orEmpty().filter { it.isDigit() }.contains(tail)
                if (same || c.getString(2) == p.name) found += Line(c.getLong(0), mime) to same
            }
        }
        return found.filter { ("video" in it.first.mime) == video }.maxByOrNull { it.second }?.first
    }

    /** International form for wa.me and friends; local Bulgarian numbers get their country code. */
    fun e164(n: String): String {
        val d = n.filter { it.isDigit() || it == '+' }
        return when {
            d.startsWith("+") -> d.drop(1)
            d.startsWith("00") -> d.drop(2)
            d.startsWith("0") -> "359" + d.drop(1)
            else -> d
        }
    }
}
