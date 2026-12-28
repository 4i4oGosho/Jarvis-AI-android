package bg.gerdjika.jarvis.brain

import org.json.JSONArray
import org.json.JSONObject

/**
 * The same conversation in the dialect of the other house. What has been said is kept the way Gemini wants it; Claude gets it translated, and
 * his answer is translated back, so that either of them can go on where the other has stopped. Nothing in this file needs the network or the phone.
 */
object Dialect {
    /** Two lines of the instructions are for whoever is given the sound ... */
    const val BY_EAR = "- When he spoke, your first line is a # and his exact words, in the language he used, like this: # Пусни нещо спокойно. Your reply starts on the next line. For typed text leave that line out.\n" +
        "- If the sound holds no words for you - silence, a television, him talking to somebody else - write the # line with what was said and under it only the word IGNORE.\n"

    /** ... and these are for whoever only gets to read it. */
    const val IN_WRITING = "- You read his words the way a dictation has written them down: a name may be misspelt and a word misheard, so go by the sense and by the names he uses. Begin at once with your reply and never repeat what he has said.\n" +
        "- If they are plainly not meant for you - a television, him talking to somebody else, a scrap without any sense - answer with the single word IGNORE.\n"

    /** Here the part of the instructions begins that is different every minute. */
    const val NOW = "\nNOW\n"

    /** What stands where Gemini wants to see a signature of its own under a command that somebody else has given. */
    const val UNSIGNED = "skip_thought_signature_validator"

    private val ID = Regex("^[a-zA-Z0-9_-]{1,64}$")
    private val said = Regex("^\\s*(#[^\\n]*(\\n|$)|<heard>.*?</heard>)", RegexOption.DOT_MATCHES_ALL)

    private fun JSONArray.objects(): List<JSONObject> = (0 until length()).mapNotNull { optJSONObject(it) }
    private fun words(t: String) = JSONObject().put("type", "text").put("text", t)
    private fun kept() = JSONObject().put("type", "ephemeral")

    /** Is there something in it that cannot be read: a recording, or a film? */
    fun forEars(body: JSONObject): Boolean = body.optJSONArray("contents")?.objects().orEmpty().any { c ->
        c.optJSONArray("parts")?.objects().orEmpty().any { p -> p.has("fileData") || p.optJSONObject("inlineData")?.optString("mimeType").orEmpty().let { it.isNotEmpty() && !it.startsWith("image/") } }
    }

    /** The whole question, ready to be sent. [effort]: how hard he should think about it, low, medium or high. */
    fun request(body: JSONObject, model: String, effort: String, max: Int = 8192): JSONObject {
        val o = JSONObject().put("model", model).put("max_tokens", max).put("stream", true).put("output_config", JSONObject().put("effort", effort))
        val how = body.optJSONObject("systemInstruction")?.optJSONArray("parts")?.objects().orEmpty().joinToString("\n") { it.optString("text") }
        if (how.isNotBlank()) o.put("system", system(how))
        body.optJSONArray("tools")?.objects().orEmpty().firstNotNullOfOrNull { it.optJSONArray("functionDeclarations") }?.takeIf { it.length() > 0 }?.let { o.put("tools", tools(it)) }
        return o.put("messages", messages(body.getJSONArray("contents")))
    }

    /**
     * The long page of rules is the same every time. Marked like this it is remembered over there for a few minutes and costs a tenth when it is read
     * again; the time of day and everything else that moves comes behind the mark.
     */
    internal fun system(how: String): JSONArray {
        val t = how.replace(BY_EAR, IN_WRITING)
        val at = t.indexOf(NOW)
        if (at <= 0) return JSONArray().put(words(t))
        return JSONArray().put(words(t.substring(0, at)).put("cache_control", kept())).put(words(t.substring(at).trimStart('\n')))
    }

    internal fun tools(d: JSONArray): JSONArray {
        val out = JSONArray()
        for (t in d.objects()) out.put(
            JSONObject().put("name", t.getString("name")).put("description", t.optString("description"))
                .put("input_schema", t.optJSONObject("parameters")?.let(::schema) ?: JSONObject().put("type", "object").put("properties", JSONObject()))
        )
        out.optJSONObject(out.length() - 1)?.put("cache_control", kept())
        return out
    }

    /** One writes STRING where the other writes string. */
    private fun schema(s: JSONObject): JSONObject {
        fun walk(x: JSONObject) {
            (x.opt("type") as? String)?.let { x.put("type", it.lowercase()) }
            x.optJSONObject("properties")?.let { p -> for (k in p.keys().asSequence().toList()) p.optJSONObject(k)?.let(::walk) }
            x.optJSONObject("items")?.let(::walk)
        }
        return JSONObject(s.toString()).also(::walk)
    }

    /**
     * Turn by turn. Over there every command carries a number and has to be answered in the very next turn, results before anything else; the two
     * speak strictly in turn, and nobody ever says nothing.
     */
    internal fun messages(contents: JSONArray): JSONArray {
        val out = ArrayList<Pair<String, ArrayList<JSONObject>>>()
        var open = ArrayList<Pair<String, String>>()                      // number and name of commands that nobody has answered yet
        fun add(who: String, l: List<JSONObject>) {
            if (l.isEmpty()) return
            if (out.lastOrNull()?.first == who) out.last().second += l else out += who to ArrayList(l)
        }
        fun result(id: String, what: String, ok: Boolean) = JSONObject().put("type", "tool_result").put("tool_use_id", id).put("content", what.ifBlank { "Done." }).apply { if (!ok) put("is_error", true) }
        fun unanswered() = open.map { result(it.first, "Nothing came of it.", false) }.also { open = ArrayList() }

        for ((i, c) in contents.objects().withIndex()) {
            val parts = c.optJSONArray("parts")?.objects().orEmpty()
            if (c.optString("role") == "model") {
                add("user", unanswered())
                val l = ArrayList<JSONObject>()
                val calls = ArrayList<JSONObject>()
                val used = HashSet<String>()
                for ((k, p) in parts.withIndex()) {
                    val f = p.optJSONObject("functionCall")
                    if (f != null) {
                        val id = f.optString("id").takeIf { ID.matches(it) && used.add(it) } ?: "call_${i}_$k"
                        calls += JSONObject().put("type", "tool_use").put("id", id).put("name", f.getString("name")).put("input", f.optJSONObject("args") ?: JSONObject())
                        open += id to f.getString("name")
                    } else if (!p.optBoolean("thought")) {
                        val t = p.optString("text").let { if (l.isEmpty()) it.replaceFirst(said, "") else it }           // the line with his words was for me
                        if (t.isNotBlank()) l += words(t.trim())
                    }
                }
                l += calls
                add("assistant", l.ifEmpty { arrayListOf(words("…")) })
            } else {
                val results = ArrayList<JSONObject>()
                val rest = ArrayList<JSONObject>()
                for (p in parts) {
                    val r = p.optJSONObject("functionResponse")
                    val d = p.optJSONObject("inlineData")
                    if (r != null) {
                        val a = r.optJSONObject("response") ?: JSONObject()
                        val ok = !a.has("error")
                        val what = (if (ok) a.opt("result") else a.opt("error"))?.toString() ?: a.toString()
                        val n = open.indexOfFirst { it.first == r.optString("id") }.takeIf { it >= 0 } ?: open.indexOfFirst { it.second == r.optString("name") }.takeIf { it >= 0 } ?: if (open.isEmpty()) -1 else 0
                        if (n < 0) rest += words("(What came of ${r.optString("name")}: $what)") else results += result(open.removeAt(n).first, what, ok)
                    } else if (d != null) {
                        if (d.optString("mimeType").startsWith("image/"))
                            rest += JSONObject().put("type", "image").put("source", JSONObject().put("type", "base64").put("media_type", d.getString("mimeType")).put("data", d.getString("data")))
                    } else p.optString("text").takeIf { it.isNotBlank() && it != Ears.NOTE }?.let { rest += words(it) }
                }
                add("user", results + unanswered() + rest)
            }
        }
        add("user", unanswered())
        if (out.firstOrNull()?.first == "assistant") out.add(0, "user" to arrayListOf(words("(Something was said before this.)")))
        if (out.isEmpty() || out.last().first == "assistant") add("user", listOf(words("Go on.")))
        return JSONArray().apply { for ((who, l) in out) put(JSONObject().put("role", who).put("content", JSONArray(l))) }
    }

    /** What an answer has cost, in billionths of a dollar: ten cents for a million words read, fifty for a million written, and very long questions at five times that. */
    fun cost(fresh: Long, stored: Long, kept: Long, written: Long): Long = (fresh * 100 + stored * 125 + kept * 10 + written * 500) * if (fresh + stored + kept > 100_000) 5 else 1

    /** The same for a question that was called back before anybody could say how long it was. */
    fun guess(chars: Int): Long = cost((chars / 3.6).toLong(), 0, 0, 0)

    /** Puts an answer together from the crumbs in which it arrives. [begin] is told once that it has started, [say] gets the words as they come. */
    class Reader(private val model: String, private val begin: () -> Unit = {}, private val say: (String) -> Unit = {}) {
        private class Block(val kind: String, val id: String = "", val name: String = "") { val text = StringBuilder() }

        private val blocks = java.util.TreeMap<Int, Block>()
        private var fresh = 0L
        private var stored = 0L
        private var written = 0L
        private var stop = ""

        /** Of what he was given to read, so much he still knew by heart. */
        var knew = 0L
            private set
        val read get() = fresh + stored + knew
        /** Somebody over there has begun to read, so it costs something. */
        var opened = false
            private set
        var started = false
            private set
        var done = false
            private set
        val bill: Long get() = cost(fresh, stored, knew, written)

        fun take(j: JSONObject) {
            val i = j.optInt("index")
            when (j.optString("type")) {
                "message_start" -> {
                    opened = true
                    j.optJSONObject("message")?.optJSONObject("usage")?.let(::count)
                }
                "content_block_start" -> {
                    val b = j.getJSONObject("content_block")
                    blocks[i] = Block(b.optString("type"), b.optString("id"), b.optString("name")).also { it.text.append(b.optString("text")) }
                    if (!started) { started = true; begin() }
                    if (b.optString("type") == "text" && b.optString("text").isNotEmpty()) say(b.getString("text"))
                }
                "content_block_delta" -> {
                    val d = j.getJSONObject("delta")
                    when (d.optString("type")) {
                        "text_delta" -> d.optString("text").let { if (it.isNotEmpty()) { blocks[i]?.text?.append(it); say(it) } }
                        "input_json_delta" -> blocks[i]?.text?.append(d.optString("partial_json"))
                    }
                }
                "message_delta" -> {
                    j.optJSONObject("delta")?.optString("stop_reason")?.takeIf { it.isNotEmpty() && it != "null" }?.let { stop = it }
                    j.optJSONObject("usage")?.let(::count)
                }
                "message_stop" -> done = true
            }
        }

        /** The numbers only ever grow, and the last ones are the right ones. */
        private fun count(u: JSONObject) {
            fresh = maxOf(fresh, u.optLong("input_tokens"))
            stored = maxOf(stored, u.optLong("cache_creation_input_tokens"))
            knew = maxOf(knew, u.optLong("cache_read_input_tokens"))
            written = maxOf(written, u.optLong("output_tokens"))
        }

        fun reply(by: String): Gemini.Reply {
            val parts = JSONArray()
            val calls = ArrayList<JSONObject>()
            val words = StringBuilder()
            var broken = false
            for (b in blocks.values) when (b.kind) {
                "text" -> if (b.text.isNotBlank()) { parts.put(JSONObject().put("text", b.text.toString())); words.append(b.text) }
                "tool_use" -> {
                    val a = runCatching { JSONObject(b.text.toString().ifBlank { "{}" }) }.getOrNull()
                    if (a == null) broken = true
                    else {
                        val c = JSONObject().put("id", b.id).put("name", b.name).put("args", a)
                        calls += c
                        parts.put(JSONObject().put("functionCall", c).put("thoughtSignature", UNSIGNED))
                    }
                }
            }
            if (parts.length() == 0) parts.put(JSONObject().put("text", " "))
            val finish = if (broken) "MALFORMED_FUNCTION_CALL" else when (stop) { "refusal" -> "SAFETY"; "max_tokens", "model_context_window_exceeded" -> "MAX_TOKENS"; else -> "STOP" }
            return Gemini.Reply(JSONObject().put("role", "model").put("parts", parts).put(by, model), words.toString(), calls, finish, model)
        }
    }
}
