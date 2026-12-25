package bg.gerdjika.jarvis.tools

import bg.gerdjika.jarvis.brain.Gemini
import bg.gerdjika.jarvis.core.JLog
import bg.gerdjika.jarvis.core.Words
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Playlists he has shared with Jarvis: with the exact address nothing has to be searched for any more. */
object Links {
    class Link(val name: String, val url: String, val app: String)

    private val file get() = File(Kit.ctx.filesDir, "links.json")

    @Synchronized
    fun all(): List<Link> = runCatching {
        val a = JSONArray(file.readText())
        (0 until a.length()).map { a.getJSONObject(it) }.map { Link(it.getString("name"), it.getString("url"), it.getString("app")) }
    }.getOrDefault(emptyList())

    @Synchronized
    private fun save(l: List<Link>) = file.writeText(JSONArray().apply { l.forEach { put(JSONObject().put("name", it.name).put("url", it.url).put("app", it.app)) } }.toString())

    fun find(name: String): Link? = all().map { it to Music.sameName(name, it.name) }.filter { it.second > .75 }.maxByOrNull { it.second }?.first

    fun forget(l: Link) = save(all().filter { it.url != l.url })

    /** The address inside a shared text, when it is one of a playlist or an album. */
    fun parse(text: String): Pair<String, String>? {
        val id = Regex("open\\.spotify\\.com/(?:intl-\\w+/)?(playlist|album)/([A-Za-z0-9]{10,})").find(text)
        if (id != null) return "spotify:${id.groupValues[1]}:${id.groupValues[2]}" to Music.SPOTIFY
        val yt = Regex("(?:music\\.|www\\.)?youtube\\.com/playlist\\?[^\\s\"]*list=([\\w-]{8,})").find(text) ?: return null
        return "https://music.youtube.com/watch?list=${yt.groupValues[1]}" to Music.YTM
    }

    private val short = Regex("https?://(?:spotify\\.link|spotify\\.app\\.link)/\\S+")
    fun isList(text: String) = parse(text) != null || short.containsMatchIn(text)

    /** Spotify sometimes hides the address behind a shorter one. */
    private suspend fun resolve(text: String): Pair<String, String>? = parse(text) ?: short.find(text)?.value?.let { u ->
        runCatching {
            Gemini.cancellable(Gemini.http.newCall(Request.Builder().url(u).header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) Chrome/140.0").build())) { it.request.url.toString() + " " + it.body!!.string().take(300_000) }
        }.onFailure { JLog.w("links", "short", it) }.getOrNull()?.let { parse(it) }
    }

    /** Asks the service itself what the list is called. */
    private suspend fun nameOf(uri: String, app: String): String? = runCatching {
        val page = if (app == Music.SPOTIFY) uri.split(':').let { "https://open.spotify.com/${it[1]}/${it[2]}" } else "https://www.youtube.com/playlist?list=" + uri.substringAfter("list=")
        val j = JSONObject(World.get((if (app == Music.SPOTIFY) "https://open.spotify.com/oembed?url=" else "https://www.youtube.com/oembed?format=json&url=") + android.net.Uri.encode(page)))
        j.optString("title").trim().ifEmpty { null }
    }.onFailure { JLog.w("links", "name", it) }.getOrNull()

    /** Returns the name under which it can now be asked for. */
    suspend fun keep(text: String): String? {
        val (uri, app) = resolve(text) ?: return null
        val said = text.replace(Regex("https?://\\S+"), "").trim().trim('-', ':', '"', '„', '“').trim()
        val name = nameOf(uri, app) ?: said.lines().firstOrNull { it.length in 2..80 } ?: return null
        save(listOf(Link(name, uri, app)) + all().filter { it.url != uri && Words.norm(it.name) != Words.norm(name) }.take(80))
        JLog.i("links", "kept one of ${Music.names[app]}")
        return name
    }
}
