package bg.gerdjika.jarvis.tools

import bg.gerdjika.jarvis.core.JLog
import bg.gerdjika.jarvis.core.Words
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

    fun find(name: String): Link? = all().map { it to Music.sameName(name, it.name) }.filter { it.second > .82 }.maxByOrNull { it.second }?.first

    fun forget(l: Link) = save(all().filter { it.url != l.url })

    /** The address inside a shared text, when it is one of a playlist or an album. */
    fun parse(text: String): Pair<String, String>? {
        val u = Regex("https?://\\S+").find(text)?.value ?: return null
        val id = Regex("open\\.spotify\\.com/(?:intl-\\w+/)?(playlist|album)/([A-Za-z0-9]+)").find(u)
        if (id != null) return "spotify:${id.groupValues[1]}:${id.groupValues[2]}" to Music.SPOTIFY
        val yt = Regex("(?:music\\.)?youtube\\.com/.*[?&]list=([\\w-]+)").find(u)
        if (yt != null) return "https://music.youtube.com/watch?list=${yt.groupValues[1]}" to Music.YTM
        return null
    }

    /** Asks the service itself what the list is called. */
    private suspend fun nameOf(uri: String, app: String): String? = runCatching {
        val page = if (app == Music.SPOTIFY) uri.split(':').let { "https://open.spotify.com/${it[1]}/${it[2]}" } else "https://www.youtube.com/playlist?list=" + uri.substringAfter("list=")
        val j = JSONObject(World.get((if (app == Music.SPOTIFY) "https://open.spotify.com/oembed?url=" else "https://www.youtube.com/oembed?format=json&url=") + android.net.Uri.encode(page)))
        j.optString("title").trim().ifEmpty { null }
    }.onFailure { JLog.w("links", "name", it) }.getOrNull()

    /** Returns the name under which it can now be asked for. */
    suspend fun keep(text: String): String? {
        val (uri, app) = parse(text) ?: return null
        val said = text.replace(Regex("https?://\\S+"), "").trim().trim('-', ':', '"', '„', '“').trim()
        val name = nameOf(uri, app) ?: said.lines().firstOrNull { it.length in 2..80 } ?: return null
        save(listOf(Link(name, uri, app)) + all().filter { it.url != uri && Words.norm(it.name) != Words.norm(name) }.take(80))
        JLog.i("links", "kept one of ${Music.names[app]}")
        return name
    }
}
