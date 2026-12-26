package bg.gerdjika.jarvis.brain

import bg.gerdjika.jarvis.core.Prefs
import bg.gerdjika.jarvis.core.Words
import bg.gerdjika.jarvis.tools.Lock
import bg.gerdjika.jarvis.tools.Music
import bg.gerdjika.jarvis.tools.People
import bg.gerdjika.jarvis.tools.Places
import bg.gerdjika.jarvis.tools.Store

/**
 * The names he uses. Nobody can tell from the sound alone that "фънк" is a list called Phonk, or who Рени is; whoever listens to him is
 * told beforehand. People are only those he has already written to or called through Jarvis, never the whole address book.
 */
object Familiar {
    private val apps = listOf("Waze", "YouTube Music", "Spotify", "YouTube", "Viber", "Instagram", "Messenger", "TikTok", "CapCut")

    /** What he has asked for by name before, and it was there. */
    private fun asked(tools: String, key: String): List<String> {
        val r = Regex("(?:^|; )(?:$tools)\\{[^}]*?\"$key\":\"([^\"]{2,40})\"")
        return Past.all().asReversed().flatMap { t -> r.findAll(t.did).map { it.groupValues[1] }.toList() }.distinctBy { Words.norm(it) }
    }

    /** His playlists: those that have been seen on his shelves; and as long as nobody has looked, those that he has asked for and got. */
    fun lists(): List<String> = Music.lists().ifEmpty {
        Past.all().asReversed().flatMap { t -> Regex("play_music(\\{[^}]*\\})").findAll(t.did).mapNotNull { m -> runCatching { org.json.JSONObject(m.groupValues[1]) }.getOrNull() }.toList() }
            .filter { it.optString("kind") == "my_playlist" }.map { Ears.listName(it.optString("query")) }.filter { it.length > 1 }.distinctBy { Words.norm(it) }
    }.take(40)

    private var people = emptyList<String>()
    private var at = 0L

    /** By the names under which they are in his phone. */
    @Synchronized
    fun people(): List<String> {
        if (Lock.shut) return emptyList()
        if (System.currentTimeMillis() - at > 5 * 60_000) {
            at = System.currentTimeMillis()
            val all = runCatching { People.all() }.getOrDefault(emptyList())
            val chosen = runCatching { org.json.JSONObject(Prefs.chosen).let { o -> o.keys().asSequence().map { k -> o.getString(k) }.toList() } }.getOrDefault(emptyList())
            people = (chosen + asked("call|send_message|reply_to_message|open_chat", "(?:who|to)")).mapNotNull { n -> People.among(n, all).map { it.name }.distinct().singleOrNull() }
                .map { n -> n.filter { it.isLetterOrDigit() || it in " .-" }.trim() }.filter { it.length in 2..40 }.distinct().take(20)
        }
        return people
    }

    fun places(): List<String> = (Places.names() + asked("navigate_to", "place")).filter { p -> p.any { it.isLetter() } }.distinctBy { Words.norm(it) }.take(12)

    /** For whoever only writes down what he says: names, not ordinary words. */
    fun words(): List<String> =
        (listOf("Джарвис") + lists() + people() + (if (Lock.shut) emptyList() else places()) + Store.protocols().map { it.local.ifEmpty { it.name } } + apps).map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(95)

    /** For the one who acts. */
    fun brief(shut: Boolean): String {
        val l = (listOf("Playlists" to lists()) + if (shut) emptyList() else listOf("People" to people(), "Places" to places())).filter { it.second.isNotEmpty() }
        return l.joinToString("\n") { "- ${it.first}: ${it.second.joinToString()}" }
    }
}
