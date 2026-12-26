package bg.gerdjika.jarvis.brain

import bg.gerdjika.jarvis.core.Bus
import bg.gerdjika.jarvis.core.JLog
import bg.gerdjika.jarvis.core.Line
import bg.gerdjika.jarvis.tools.Kit
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * What the two of them have said and done, for when he comes back hours later with "do that again" or "no, the other one". It stays on
 * the phone; only the last few exchanges go along with the next question.
 */
object Past {
    class Turn(val at: Long, val he: String, val me: String, val did: String)

    private const val KEPT = 150
    private const val SHOWN = 14
    private val file get() = File(Kit.ctx.filesDir, "talk.json")
    private var cached: List<Turn>? = null
    /** The words with which he has had it wiped are not the beginning of the next one. */
    @Volatile private var mute = -1

    @Synchronized
    fun all(): List<Turn> = cached ?: runCatching {
        val a = JSONArray(file.readText())
        // turns in which a note of mine has been taken for his words are not worth remembering; they would only be believed once more
        (0 until a.length()).map { a.getJSONObject(it).let { o -> Turn(o.getLong("at"), o.optString("he"), o.optString("me"), o.optString("did")) } }.filter { !Ears.echo(it.he) }
    }.getOrDefault(emptyList()).also { cached = it }

    @Synchronized
    private fun save(l: List<Turn>) {
        cached = l
        runCatching {
            val t = File(Kit.ctx.filesDir, "talk.tmp")
            t.writeText(JSONArray().apply { l.forEach { put(JSONObject().put("at", it.at).put("he", it.he).put("me", it.me).put("did", it.did)) } }.toString())
            t.renameTo(file)
        }.onFailure { JLog.w("past", "not kept", it) }
    }

    fun keep(he: String, me: String, did: List<String>) {
        if (he.isBlank() && me.isBlank() || Kit.turn == mute) return
        save((all() + Turn(System.currentTimeMillis(), he.take(400), me.take(400), did.takeLast(6).joinToString("; ").take(400))).takeLast(KEPT))
    }

    fun forget() {
        mute = Kit.turn
        save(emptyList())
        Bus.lines.value = emptyList()
    }

    private fun ago(ms: Long): String {
        val m = ms / 60_000
        return if (m < 60) "$m min ago" else if (m < 48 * 60) "${m / 60} h ago" else "${m / 1440} days ago"
    }

    /** The last few exchanges from before [until], in as few words as possible; null when there is nothing to tell. */
    fun brief(until: Long, now: Long = System.currentTimeMillis()): String? = brief(all(), until, now)

    internal fun brief(l: List<Turn>, until: Long, now: Long): String? = l.filter { !Ears.echo(it.he) && it.at < until && now - it.at < 7 * 24 * 3600_000L }.takeLast(SHOWN).joinToString("\n") { t ->
        "- ${ago(now - t.at)}, he: ${t.he.ifEmpty { "(something unclear)" }.take(160)}" + (if (t.did.isNotEmpty()) " | you did: ${t.did.take(220)}" else "") + (if (t.me.isNotEmpty()) " | you said: ${t.me.take(140)}" else "")
    }.ifEmpty { null }

    /** After a restart the page with the conversation is not empty. */
    fun show() {
        if (Bus.lines.value.isNotEmpty()) return
        Bus.lines.value = all().takeLast(30).flatMap { t -> listOf(Line(true, t.he, t.at), Line(false, t.me, t.at)) }.filter { it.text.isNotBlank() }
    }
}
