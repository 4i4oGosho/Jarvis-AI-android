package bg.gerdjika.jarvis

import bg.gerdjika.jarvis.brain.Dialect
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** One conversation, two houses: what is kept for Gemini has to make sense to Claude, and his answers to everybody here. */
class DialectTest {
    private fun txt(t: String) = JSONObject().put("text", t)
    private fun turn(role: String, vararg p: JSONObject) = JSONObject().put("role", role).put("parts", JSONArray(p.toList()))
    private fun call(name: String, args: JSONObject = JSONObject(), id: String = "") = JSONObject().put("functionCall", JSONObject().put("name", name).put("args", args).apply { if (id.isNotEmpty()) put("id", id) }).put("thoughtSignature", "c2ln")
    private fun came(name: String, result: String, id: String = "", bad: Boolean = false) = JSONObject().put("functionResponse", JSONObject().put("name", name).put("response", JSONObject().put(if (bad) "error" else "result", result)).apply { if (id.isNotEmpty()) put("id", id) })
    private fun JSONArray.at(i: Int) = getJSONObject(i)
    private fun JSONObject.blocks() = getJSONArray("content")
    private fun messages(vararg t: JSONObject) = Dialect.messages(JSONArray(t.toList())).also(::proper)

    /** What the other house insists on, whatever has happened before. */
    private fun proper(m: JSONArray) {
        assertEquals("user", m.at(0).getString("role"))
        assertEquals("user", m.at(m.length() - 1).getString("role"))
        for (i in 0 until m.length()) {
            val b = m.at(i).blocks()
            assertTrue("nobody says nothing", b.length() > 0)
            if (i > 0) assertFalse("they take turns", m.at(i).getString("role") == m.at(i - 1).getString("role"))
            val calls = (0 until b.length()).map { b.at(it) }.filter { it.getString("type") == "tool_use" }.map { it.getString("id") }
            val next = if (i + 1 < m.length()) m.at(i + 1).blocks() else JSONArray()
            val back = (0 until next.length()).map { next.at(it) }.takeWhile { it.getString("type") == "tool_result" }.map { it.getString("tool_use_id") }
            assertEquals("every command is answered in the next turn, before anything else", calls.toSet(), back.toSet())
            assertEquals("and only once", calls.size, back.size)
            for (k in 0 until b.length()) if (b.at(k).getString("type") == "text") assertTrue(b.at(k).getString("text").isNotBlank())
        }
    }

    @Test fun anOrdinaryCommand() {
        val m = messages(
            turn("user", txt("Пусни фенерчето")),
            turn("model", txt("# Пусни фенерчето\nAt once, sir."), call("flashlight", JSONObject().put("on", true))),
            turn("user", came("flashlight", "On.")),
        )
        assertEquals(3, m.length())
        assertEquals("the line with his words was for me", "At once, sir.", m.at(1).blocks().at(0).getString("text"))
        val use = m.at(1).blocks().at(1)
        assertEquals("flashlight", use.getString("name"))
        assertTrue(use.getJSONObject("input").getBoolean("on"))
        val res = m.at(2).blocks().at(0)
        assertEquals("On.", res.getString("content"))
        assertFalse(res.has("is_error"))
    }

    @Test fun severalAtOnceAndOneThatFails() {
        val m = messages(
            turn("user", txt("Пусни музика и спри лампата")),
            turn("model", call("media", id = "toolu_01A"), call("media", id = "toolu_01B"), call("scroll")),
            turn("user", came("media", "second", "toolu_01B"), came("scroll", "There is nothing to scroll.", bad = true), came("media", "first", "toolu_01A"), txt("(And a picture.)"), JSONObject().put("inlineData", JSONObject().put("mimeType", "image/jpeg").put("data", "AAAA"))),
        )
        val b = m.at(2).blocks()
        val by = (0..2).associate { b.at(it).getString("tool_use_id") to b.at(it) }
        assertEquals("first", by["toolu_01A"]!!.getString("content"))
        assertEquals("second", by["toolu_01B"]!!.getString("content"))
        assertTrue(by.values.single { it.optBoolean("is_error") }.getString("content").startsWith("There is nothing"))
        assertEquals("text", b.at(3).getString("type"))
        assertEquals("image/jpeg", b.at(4).getJSONObject("source").getString("media_type"))
    }

    @Test fun whatNobodyHasAnswered() {
        val m = messages(
            turn("user", txt("Обади се на Мария")),
            turn("model", call("call", JSONObject().put("who", "Мария"))),
            turn("model", txt("Shall I call Мария, sir?")),
            turn("user", txt("Да")),
        )
        assertTrue(m.at(2).blocks().at(0).getBoolean("is_error"))
        assertEquals("Shall I call Мария, sir?", m.at(3).blocks().at(0).getString("text"))
    }

    @Test fun oddBeginningsAndEnds() {
        messages(turn("model", txt("Good evening, sir.")), turn("user", txt("Здравей")))
        messages(turn("user", txt("Здравей")), turn("model", txt(" ")))
        messages(turn("user", txt(" ")), turn("user", txt("Колко е часът?")), turn("user", txt("И кой ден?")))
        messages(turn("user", came("weather", "Sunny.")), turn("model", txt("Sunny, sir.")), turn("user", txt("Благодаря")))
        messages(turn("user", txt("Здравей")), turn("model", call("wave", id = "not a good number!"), call("wave", id = "same"), call("wave", id = "same")), turn("user", came("wave", "1"), came("wave", "2"), came("wave", "3")))
        messages()
    }

    @Test fun thePageOfRules() {
        val how = "You are JARVIS.\n${Dialect.BY_EAR}\nACTING\n- Act.\n${Dialect.NOW}- Monday, 28 December 2026, 21:00\n- Battery 71 percent."
        val s = Dialect.system(how)
        assertEquals(2, s.length())
        assertTrue("the part that stays is remembered", s.at(0).has("cache_control"))
        assertFalse("the part that moves is not", s.at(1).has("cache_control"))
        assertTrue(s.at(1).getString("text").startsWith("NOW\n- Monday"))
        assertFalse("whoever reads needs no line for his ears", s.at(0).getString("text").contains("your first line is a #"))
        assertTrue(s.at(0).getString("text").contains("the way a dictation has written them down"))
        assertEquals(1, Dialect.system("You write down speech.").length())
    }

    @Test fun theTools() {
        val d = JSONArray().put(JSONObject().put("name", "set_alarm").put("description", "Sets an alarm.").put("parameters", JSONObject().put("type", "OBJECT").put("properties", JSONObject()
            .put("hour", JSONObject().put("type", "INTEGER").put("description", "0-23")).put("type", JSONObject().put("type", "STRING").put("enum", JSONArray(listOf("ONCE", "DAILY"))))).put("required", JSONArray(listOf("hour")))))
            .put(JSONObject().put("name", "where_am_i").put("description", "The place."))
        val t = Dialect.tools(d)
        val p = t.at(0).getJSONObject("input_schema")
        assertEquals("object", p.getString("type"))
        assertEquals("integer", p.getJSONObject("properties").getJSONObject("hour").getString("type"))
        assertEquals("a parameter may be called type", "string", p.getJSONObject("properties").getJSONObject("type").getString("type"))
        assertEquals("ONCE", p.getJSONObject("properties").getJSONObject("type").getJSONArray("enum").getString(0))
        assertEquals("[\"hour\"]", p.getJSONArray("required").toString())
        assertEquals("object", t.at(1).getJSONObject("input_schema").getString("type"))
        assertFalse(t.at(0).has("cache_control"))
        assertTrue("everything up to the last one is remembered", t.at(1).has("cache_control"))
        assertEquals("the original stays as it was", "OBJECT", d.at(0).getJSONObject("parameters").getString("type"))
    }

    @Test fun whoNeedsEars() {
        fun body(p: JSONObject) = JSONObject().put("contents", JSONArray().put(turn("user", txt("Listen"), p)))
        assertTrue(Dialect.forEars(body(JSONObject().put("inlineData", JSONObject().put("mimeType", "audio/wav").put("data", "AAAA")))))
        assertTrue(Dialect.forEars(body(JSONObject().put("fileData", JSONObject().put("fileUri", "https://www.youtube.com/watch?v=x")))))
        assertFalse(Dialect.forEars(body(JSONObject().put("inlineData", JSONObject().put("mimeType", "image/jpeg").put("data", "AAAA")))))
        assertFalse(Dialect.forEars(body(txt("Колко е часът?"))))
    }

    private fun read(vararg events: String): Triple<Dialect.Reader, String, Int> {
        val said = StringBuilder()
        var began = 0
        val r = Dialect.Reader("claude-haiku-5-5", { began++ }) { said.append(it) }
        for (e in events) r.take(JSONObject(e))
        return Triple(r, said.toString(), began)
    }

    private val opening = """{"type":"message_start","message":{"id":"msg_1","type":"message","role":"assistant","content":[],"model":"claude-haiku-5-5","stop_reason":null,"usage":{"input_tokens":900,"cache_creation_input_tokens":0,"cache_read_input_tokens":12000,"output_tokens":1}}}"""

    @Test fun anAnswerInCrumbs() {
        val (r, said, began) = read(
            opening, """{"type":"ping"}""",
            """{"type":"content_block_start","index":0,"content_block":{"type":"thinking","thinking":"","signature":""}}""",
            """{"type":"content_block_delta","index":0,"delta":{"type":"thinking_delta","thinking":"He wants light."}}""",
            """{"type":"content_block_delta","index":0,"delta":{"type":"signature_delta","signature":"EqQB"}}""", """{"type":"content_block_stop","index":0}""",
            """{"type":"content_block_start","index":1,"content_block":{"type":"text","text":""}}""",
            """{"type":"content_block_delta","index":1,"delta":{"type":"text_delta","text":"At once"}}""", """{"type":"content_block_delta","index":1,"delta":{"type":"text_delta","text":", sir."}}""", """{"type":"content_block_stop","index":1}""",
            """{"type":"content_block_start","index":2,"content_block":{"type":"tool_use","id":"toolu_01T1x","name":"flashlight","input":{}}}""",
            """{"type":"content_block_delta","index":2,"delta":{"type":"input_json_delta","partial_json":""}}""", """{"type":"content_block_delta","index":2,"delta":{"type":"input_json_delta","partial_json":"{\"on\":"}}""",
            """{"type":"content_block_delta","index":2,"delta":{"type":"input_json_delta","partial_json":" true}"}}""", """{"type":"content_block_stop","index":2}""",
            """{"type":"message_delta","delta":{"stop_reason":"tool_use","stop_sequence":null},"usage":{"output_tokens":89}}""", """{"type":"message_stop"}""",
        )
        assertTrue(r.done)
        assertEquals("At once, sir.", said)
        assertEquals(1, began)
        val a = r.reply("_by")
        assertEquals("STOP", a.finish)
        assertEquals("At once, sir.", a.text)
        assertEquals("flashlight", a.calls.single().getString("name"))
        assertTrue(a.calls.single().getJSONObject("args").getBoolean("on"))
        assertEquals("what he was thinking stays with him", 2, a.content.getJSONArray("parts").length())
        assertEquals(12_900, r.read)
        assertEquals("900 fresh, 12000 remembered, 89 written", 900L * 100 + 12_000 * 10 + 89 * 500, r.bill)
        val again = Dialect.messages(JSONArray(listOf(turn("user", txt("Светни")), a.content, turn("user", came("flashlight", "On.", "toolu_01T1x")))))
        assertEquals("he is given back his own number", "toolu_01T1x", again.at(1).blocks().at(1).getString("id"))
        proper(again)
    }

    @Test fun answersThatAreNone() {
        assertEquals("SAFETY", read(opening, """{"type":"message_delta","delta":{"stop_reason":"refusal"},"usage":{"output_tokens":3}}""", """{"type":"message_stop"}""").first.reply("_by").finish)
        val half = read(
            opening, """{"type":"content_block_start","index":0,"content_block":{"type":"tool_use","id":"toolu_1","name":"send_message","input":{}}}""",
            """{"type":"content_block_delta","index":0,"delta":{"type":"input_json_delta","partial_json":"{\"to\":\"Ре"}}""", """{"type":"message_delta","delta":{"stop_reason":"max_tokens"},"usage":{"output_tokens":8192}}""", """{"type":"message_stop"}""",
        ).first.reply("_by")
        assertEquals("MALFORMED_FUNCTION_CALL", half.finish)
        assertTrue("a command of which a half is missing is none", half.calls.isEmpty())
        assertEquals(" ", half.content.getJSONArray("parts").at(0).getString("text"))
        assertFalse(read(opening).first.done)
        assertNull(read(opening).first.reply("_by").calls.firstOrNull())
    }

    @Test fun whatItCosts() {
        assertEquals("thirteen thousand read for the first time and a short answer: a fifth of a cent", 0.0017, Dialect.cost(600, 13_000, 0, 60) / 1e9, 0.0001)
        assertEquals("and once more a minute later", 0.0002, Dialect.cost(700, 0, 13_000, 60) / 1e9, 0.0001)
        assertEquals("very long questions cost five times as much", 5 * Dialect.cost(100_000, 0, 0, 0) + 500, Dialect.cost(100_001, 0, 0, 0))
    }

    @Test fun theWholeQuestion() {
        val body = JSONObject().put("systemInstruction", JSONObject().put("parts", JSONArray().put(txt("You are JARVIS.${Dialect.NOW}- 21:00"))))
            .put("contents", JSONArray().put(turn("user", txt("Колко е часът?")))).put("tools", JSONArray().put(JSONObject().put("functionDeclarations", JSONArray().put(JSONObject().put("name", "clock").put("description", "x")))))
            .put("generationConfig", JSONObject().put("maxOutputTokens", 8192))
        val r = Dialect.request(body, "claude-haiku-5-5", "low")
        assertEquals(setOf("model", "max_tokens", "stream", "output_config", "system", "tools", "messages"), r.keySet())
        assertEquals("low", r.getJSONObject("output_config").getString("effort"))
        val plain = Dialect.request(JSONObject().put("contents", JSONArray().put(turn("user", txt("Hi")))), "claude-haiku-5-5", "low")
        assertFalse(plain.has("tools"))
        assertFalse(plain.has("system"))
    }
}
