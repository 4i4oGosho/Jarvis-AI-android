package bg.gerdjika.jarvis.tools

import bg.gerdjika.jarvis.core.JLog
import bg.gerdjika.jarvis.core.Words
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** What Jarvis knows about the owner, his lists and his protocols. Plain files that stay on the phone. */
object Store {
    private fun f(n: String) = File(Kit.ctx.filesDir, n)

    @Synchronized
    private fun read(n: String): JSONArray = runCatching { JSONArray(f(n).readText()) }.getOrDefault(JSONArray())

    @Synchronized
    private fun write(n: String, a: JSONArray) {
        val t = f("$n.tmp")
        t.writeText(a.toString())
        if (!t.renameTo(f(n))) JLog.w("store", "could not save $n")
    }

    private fun strings(a: JSONArray) = (0 until a.length()).map { a.getString(it) }

    // memory ---------------------------------------------------------------
    fun facts(): List<String> = strings(read("memory.json"))

    fun remember(fact: String) {
        val l = facts().filter { Words.score(fact, it) < 0.93 }.toMutableList()
        l += fact.take(300)
        write("memory.json", JSONArray(l.takeLast(120)))
    }

    fun forget(what: String): List<String> {
        val all = facts()
        val hit = Words.best(what, all, 0.62) { listOf(it) }.map { it.first }
            .ifEmpty { all.filter { f -> Words.norm(f).contains(Words.norm(what)) } }.take(3)
        if (hit.isNotEmpty()) write("memory.json", JSONArray(all - hit.toSet()))
        return hit
    }

    fun forgetExact(fact: String) = write("memory.json", JSONArray(facts() - fact))
    fun forgetAll() = write("memory.json", JSONArray())

    // lists ----------------------------------------------------------------
    fun lists(): Map<String, List<String>> {
        val a = read("lists.json")
        val out = LinkedHashMap<String, List<String>>()
        for (i in 0 until a.length()) {
            val o = a.getJSONObject(i)
            out[o.getString("name")] = strings(o.getJSONArray("items"))
        }
        return out
    }

    fun setList(name: String, items: List<String>) {
        val m = LinkedHashMap(lists())
        val k = m.keys.firstOrNull { Words.score(name, it) > 0.85 } ?: name
        if (items.isEmpty()) m.remove(k) else m[k] = items
        val a = JSONArray()
        m.forEach { (n, l) -> a.put(JSONObject().put("name", n).put("items", JSONArray(l))) }
        write("lists.json", a)
    }

    fun list(name: String): Pair<String, List<String>> {
        val m = lists()
        val k = m.keys.maxByOrNull { Words.score(name, it) }?.takeIf { Words.score(name, it) > 0.8 }
        return (k ?: name) to (k?.let { m[it] } ?: emptyList())
    }

    // protocols ------------------------------------------------------------
    /** [local] is the Bulgarian name and [about] the Bulgarian description of the ones he comes with. */
    class Protocol(val name: String, val steps: String, val local: String = "", val about: String = "")

    fun protocols(): List<Protocol> {
        val a = read("protocols.json")
        val own = (0 until a.length()).map { a.getJSONObject(it).let { o -> Protocol(o.getString("name"), o.getString("steps")) } }
        return own + presets.filter { p -> own.none { it.name.equals(p.name, true) } }
    }

    /** He has arranged for himself what is to happen when he says that he is driving, and that counts for more than what comes with the app. */
    fun ownDriving(): Boolean = read("protocols.json").let { a -> (0 until a.length()).any { i -> a.getJSONObject(i).optString("name").let { bg.gerdjika.jarvis.brain.Ears.driving(it) == true || it.equals("Drive", true) } } }

    val presets = listOf(
        Protocol("Good morning", "Greet the owner, then give the daily briefing in at most five short sentences: weather, calendar, reminders, battery.", "Добро утро", "Поздрав, времето, графикът, напомнянията и батерията в няколко изречения."),
        Protocol("Home", "Welcome the owner home with one short dry sentence. Only if the phone is unlocked, say in one or two more what he has missed: who has written or called (read_notifications) and what is still on his calendar today; on a locked phone leave that out and do not mention it. Last of all play Back in Black AC/DC with play_music.", "Прибрах се", "Посреща Ви, казва кой Ви е търсил и пуска Back in Black."),
        Protocol("Good night", "Turn on do not disturb, set the brightness to 10 percent, set media volume to 20 percent, say which alarm or first event is tomorrow, tell him to plug the phone in if the battery is below 30 percent and not charging, and wish a good night.", "Лека нощ", "„Не безпокойте“, тъмен екран, тиха медия и кога звъни алармата."),
        Protocol("Clean slate", "Clear the notifications, pause the music, set the ringer to vibrate and go to the home screen.", "Начисто", "Маха известията, спира музиката, минава на вибрация и отваря началния екран."),
        Protocol("Drive", "Turn on driving mode (mode with which=driving). It opens the navigation and makes the sound loud enough by itself; if he has named a place, give it along.", "Шофиране", "Чете съобщенията на глас и отговаря вместо Вас, усилва звука и пуска навигацията."),
        Protocol("Study", "Start focus mode for 50 minutes for what he is studying, set the media volume to 25 percent and play the playlist deep focus study.", "Учене", "50 минути без Instagram и игри, „Не безпокойте“ и тиха музика за концентрация."),
        Protocol("On set", "Turn on do not disturb, turn the media volume to zero, set the brightness to 100 percent, open the slate and say the battery level and the free storage.", "Снимачна площадка", "„Не безпокойте“, без звук, пълна яркост, отваря клапата и казва колко батерия и място за запис има."),
    )

    fun saveProtocol(name: String, steps: String) {
        val a = read("protocols.json")
        val out = JSONArray()
        for (i in 0 until a.length()) a.getJSONObject(i).let { if (Words.score(name, it.getString("name")) < 0.92) out.put(it) }
        out.put(JSONObject().put("name", name).put("steps", steps))
        write("protocols.json", out)
    }

    fun findProtocol(name: String) = Words.best(name, protocols(), 0.66) { listOf(it.name, it.local).filter { n -> n.isNotEmpty() } }.firstOrNull()?.first

    fun deleteProtocol(name: String): Boolean {
        val a = read("protocols.json")
        val out = JSONArray()
        for (i in 0 until a.length()) a.getJSONObject(i).let { if (it.getString("name") != name) out.put(it) }
        write("protocols.json", out)
        return out.length() < a.length()
    }
}
