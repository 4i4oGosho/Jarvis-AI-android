package bg.gerdjika.jarvis.tools

import android.Manifest
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Phone
import bg.gerdjika.jarvis.core.Words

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
        val people = all()
        val asks = LinkedHashSet<String>().apply {
            add(who)
            family.values.firstOrNull { v -> v.split(' ').any { Words.norm(it) == Words.norm(who) } }?.split(' ')?.let { addAll(it) }
        }
        val scored = people.map { p -> p to asks.maxOf { Words.score(it, p.name) } }.filter { it.second >= 0.78 }
            .sortedWith(compareByDescending<Pair<Person, Double>> { it.second }.thenByDescending { it.first.starred }.thenByDescending { it.first.primary })
        if (scored.isEmpty()) return emptyList()
        val top = scored.first().second
        return scored.filter { it.second >= top - 0.04 }.map { it.first }.take(6)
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
