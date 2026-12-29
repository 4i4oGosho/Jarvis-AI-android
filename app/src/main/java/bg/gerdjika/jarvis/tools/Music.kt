package bg.gerdjika.jarvis.tools

import android.app.SearchManager
import android.content.ComponentName
import android.content.Intent
import android.media.browse.MediaBrowser
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.view.KeyEvent
import bg.gerdjika.jarvis.BuildConfig
import bg.gerdjika.jarvis.brain.Ears
import bg.gerdjika.jarvis.brain.Gemini
import bg.gerdjika.jarvis.core.Bus
import bg.gerdjika.jarvis.core.Card
import bg.gerdjika.jarvis.core.JLog
import bg.gerdjika.jarvis.core.Lines
import bg.gerdjika.jarvis.core.Prefs
import bg.gerdjika.jarvis.core.Words
import bg.gerdjika.jarvis.service.JarvisAccessibility
import bg.gerdjika.jarvis.service.JarvisNotifications
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/**
 * "Play Back in Black" has to end with the song playing, not with its name in a search box. So Jarvis finds the exact
 * recording first, hands it to the player, then checks that it can be heard, and presses play himself if it cannot.
 */
object Music {
    const val YTM = "com.google.android.apps.youtube.music"
    const val YT = "com.google.android.youtube"
    const val SPOTIFY = "com.spotify.music"
    val names = mapOf(YTM to "YouTube Music", YT to "YouTube", SPOTIFY to "Spotify")

    /** [seconds] and [views] are only known for videos; 0 seconds is something that is going on at this moment. */
    class Track(val id: String, val title: String, val artist: String, val art: String, val list: String = "", val seconds: Int = -1, val views: Long = -1)

    private val ctx get() = Kit.ctx
    private val am get() = ctx.getSystemService(AudioManager::class.java)

    /** The test phone has no Google account, so there a stand-in takes the place of the real player. */
    private fun real(p: String) = if (!BuildConfig.QA || !Prefs.qaStub) p else if (p == YTM) "bg.gerdjika.stub.music" else if (p == YT) "bg.gerdjika.stub.tube" else p
    private fun nice(pkg: String) = names.entries.firstOrNull { it.key == pkg || real(it.key) == pkg }?.value ?: pkg

    // ------------------------------------------------------------------ finding the recording

    private val filters = mapOf(
        "song" to "EgWKAQIIAWoMEA4QChADEAQQCRAF", "video" to "EgWKAQIQAWoMEA4QChADEAQQCRAF", "album" to "EgWKAQIYAWoMEA4QChADEAQQCRAF",
        "playlist" to "EgeKAQQoADgBagwQDhAKEAMQBBAJEAU%3D", "shared" to "EgeKAQQoAEABagwQDhAKEAMQBBAJEAU%3D"
    )

    private suspend fun post(host: String, path: String, client: String, version: String, extra: JSONObject): JSONObject {
        val day = LocalDate.now().minusDays(1).format(DateTimeFormatter.BASIC_ISO_DATE)
        extra.put("context", JSONObject().put("client", JSONObject().put("clientName", client).put("clientVersion", version.replace("DAY", day)).put("hl", "en").put("gl", "BG")))
        val r = Request.Builder().url("https://$host/youtubei/v1/$path?prettyPrint=false").header("Origin", "https://$host")
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Mobile Safari/537.36")
            .post(extra.toString().toRequestBody("application/json".toMediaType())).build()
        return Gemini.cancellable(Gemini.http.newCall(r)) { if (it.isSuccessful) JSONObject(it.body!!.string()) else error("HTTP ${it.code}") }
    }

    private suspend fun music(path: String, extra: JSONObject) = post("music.youtube.com", path, "WEB_REMIX", "1.DAY.01.00", extra)

    /** Every value stored under [key], however deep; the answers are deep and their shape changes from month to month. */
    fun dig(o: Any?, key: String): Sequence<Any> = sequence {
        when (o) {
            is JSONObject -> for (k in o.keys()) {
                val v = o.get(k)
                if (k == key) yield(v) else yieldAll(dig(v, key))
            }
            is JSONArray -> for (i in 0 until o.length()) yieldAll(dig(o.get(i), key))
        }
    }

    private fun runs(o: JSONObject?): String {
        val a = o?.optJSONArray("runs") ?: return ""
        return (0 until a.length()).joinToString("") { a.getJSONObject(it).optString("text") }
    }

    /** Reads the songs, albums or playlists out of an answer from YouTube Music. */
    fun parse(j: JSONObject, most: Int = 10): List<Track> = dig(j, "musicResponsiveListItemRenderer").mapNotNull { x ->
        val r = x as? JSONObject ?: return@mapNotNull null
        val cols = r.optJSONArray("flexColumns") ?: return@mapNotNull null
        fun col(i: Int) = cols.optJSONObject(i)?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")?.optJSONObject("text")
        val title = runs(col(0))
        val about = runs(col(1)).split(" • ")
        val id = (dig(cols, "videoId").firstOrNull() ?: dig(r.opt("playlistItemData"), "videoId").firstOrNull() ?: dig(r.opt("overlay"), "videoId").firstOrNull())?.toString().orEmpty()
        val list = dig(r.opt("overlay"), "playlistId").firstOrNull()?.toString().orEmpty()
        val pics = dig(r.opt("thumbnail"), "thumbnails").firstOrNull() as? JSONArray
        val art = pics?.optJSONObject(pics.length() - 1)?.optString("url").orEmpty().replace(Regex("=w\\d+-h\\d+"), "=w544-h544")
        val who = about.firstOrNull { it.isNotBlank() && it !in setOf("Song", "Video", "Album", "Single", "EP", "Playlist", "Artist") }.orEmpty()
        if (title.isBlank() || id.isEmpty() && list.isEmpty()) null else Track(id, title, who, art, if (id.isEmpty()) list else "")
    }.take(most).toList()

    private suspend fun search(q: String, filter: String) = parse(music("search", JSONObject().put("query", q).put("params", filters[filter])))

    /** The songs that stand in the queue when something is put on, in their order. */
    internal fun queue(j: JSONObject): List<Track> = dig(j, "playlistPanelVideoRenderer").mapNotNull { x ->
        val o = x as? JSONObject ?: return@mapNotNull null
        val id = o.optString("videoId")
        val title = runs(o.optJSONObject("title"))
        if (id.length != 11 || title.isBlank()) null else Track(id, title, runs(o.optJSONObject("longBylineText")).split(" • ").first().trim(), "")
    }.distinctBy { it.id }.distinctBy { "${it.title} ${it.artist}" }.take(60).toList()

    /** Everything on a list or an album that anybody may see. */
    private suspend fun tracks(list: String): List<Track> =
        runCatching { queue(music("next", JSONObject().put("playlistId", list))) }.onFailure { JLog.w("music", "a list: ${it.message}") }.getOrDefault(emptyList())
            .ifEmpty { parse(music("browse", JSONObject().put("browseId", "VL$list")), 60).filter { it.id.isNotEmpty() } }
    private suspend fun first(list: String): String? = tracks(list).firstOrNull()?.id

    /** What YouTube Music would go on with after this song; it stands at the head of the list itself. When it keeps that to itself, more of the same singer. */
    private suspend fun like(id: String, by: String = ""): List<Track> {
        val l = runCatching { queue(music("next", JSONObject().put("videoId", id).put("playlistId", "RDAMVM$id"))) }.onFailure { JLog.w("music", "a mix: ${it.message}") }.getOrDefault(emptyList())
        return if (l.size > 1 || by.isBlank()) l else search(by, "song").shuffled()
    }

    private suspend fun clips(q: String): List<Track> = videos(post("www.youtube.com", "search", "WEB", "2.DAY.00.00", JSONObject().put("query", q).put("params", "EgIQAQ%3D%3D")))

    /** The same song in other people's hands: not every recording may be shown outside YouTube. */
    private suspend fun twins(t: Track): List<Track> = clips("${t.artist} ${t.title}").filter { it.seconds != 0 && it.id != t.id && sameSong(t, it.title.replace(t.artist, "", ignoreCase = true).trim(' ', '-', '–', '—', ':', '|'), "") }.take(4).map { Track(it.id, t.title, t.artist, t.art) }

    /** The search is usually right about what comes first; it is overruled only when another result fits the words far better. */
    fun choose(q: String, l: List<Track>): Track? {
        val a = l.firstOrNull() ?: return null
        fun fit(t: Track) = maxOf(Words.score(q, "${t.title} ${t.artist}"), Words.score(q, t.title))
        if (fit(a) >= .6) return a
        return l.take(5).maxBy { fit(it) }.takeIf { fit(it) > .82 } ?: a
    }

    /** [any]: he has named a subject and not one particular video. */
    suspend fun find(q: String, kind: String, any: Boolean = false): Track? = when (kind) {
        "album", "playlist" -> {
            val l = search(q, kind).ifEmpty { if (kind == "playlist") search(q, "shared") else emptyList() }
            choose(q, l)?.let { t -> first(t.list)?.let { Track(it, t.title, t.artist, t.art, t.list) } } ?: choose(q, search(q, "song"))
        }
        "video" -> video(q, any)
        else -> choose(q, search(q, "song")) ?: choose(q, search(q, "video"))
    }

    private fun length(s: String): Int = s.split(':').mapNotNull { it.trim().toIntOrNull() }.takeIf { it.size in 2..3 }?.fold(0) { t, x -> t * 60 + x } ?: -1

    /** Reads the videos out of an answer from YouTube, in the shape it has now and in the one it is changing to. */
    internal fun videos(j: JSONObject): List<Track> {
        val old = dig(j, "videoRenderer").mapNotNull { x ->
            val r = x as? JSONObject ?: return@mapNotNull null
            val live = r.optJSONArray("badges")?.toString().orEmpty().contains("LIVE") || dig(r.opt("thumbnailOverlays"), "style").any { it == "LIVE" }
            val by = runs(r.optJSONObject("ownerText")).ifEmpty { runs(r.optJSONObject("longBylineText")) }
            val many = r.optJSONObject("viewCountText")?.optString("simpleText").orEmpty()
            Track(r.optString("videoId"), runs(r.optJSONObject("title")), by, "", "", if (live) 0 else length(r.optJSONObject("lengthText")?.optString("simpleText").orEmpty()), if (many.isEmpty()) -1 else many.filter { it.isDigit() }.toLongOrNull() ?: 0)
        }
        val new = dig(j, "lockupViewModel").mapNotNull { x ->
            val r = x as? JSONObject ?: return@mapNotNull null
            if (!r.optString("contentType").endsWith("VIDEO")) return@mapNotNull null
            val m = dig(r, "lockupMetadataViewModel").firstOrNull() as? JSONObject
            val marks = dig(r.opt("contentImage"), "text").map { it.toString() }.toList()
            Track(r.optString("contentId"), m?.optJSONObject("title")?.optString("content").orEmpty(), (dig(m?.opt("metadata"), "content").firstOrNull() ?: "").toString(), "", "", if (marks.any { it.equals("LIVE", true) }) 0 else marks.maxOfOrNull { length(it) } ?: -1)
        }
        return (old + new).filter { it.id.length == 11 && it.title.isNotBlank() }.distinctBy { it.id }.map { Track(it.id, it.title, it.artist, "https://i.ytimg.com/vi/${it.id}/hqdefault.jpg", "", it.seconds, it.views) }.toList()
    }

    /**
     * Which of them. The search knows best which one he has named. When any good one will do, it is one of the first few that he has
     * not been shown lately, that others have found worth watching, and that is neither over in a minute nor as long as an evening.
     * [luck] is a number from 0 to 1.
     */
    internal fun choice(l: List<Track>, any: Boolean, seen: List<String>, luck: Double): Track? {
        if (!any) return l.firstOrNull { it.seconds != 0 } ?: l.firstOrNull()
        val fit = l.filter { it.seconds == -1 || it.seconds in 75..4500 }
        val liked = fit.filter { it.views == -1L || it.views >= 20_000 }.ifEmpty { fit }
        val fresh = liked.filter { it.id !in seen }.ifEmpty { liked }.ifEmpty { l }.take(6)
        return if (fresh.isEmpty()) null else fresh[(luck * luck * fresh.size).toInt().coerceIn(0, fresh.size - 1)]
    }

    private val shown get() = Prefs.seen.split(',').filter { it.isNotEmpty() }

    /** Anything on YouTube, not only music. */
    private suspend fun video(q: String, any: Boolean = false): Track? {
        val l = clips(q)
        return choice(l, any, shown, Math.random())?.also { Prefs.seen = (shown.filter { x -> x != it.id } + it.id).takeLast(80).joinToString(",") }
    }

    /** When neither he nor his own YouTube has an idea. */
    private val subjects = listOf(
        "short documentary", "how it is made", "travel film 4k", "behind the scenes of a film", "space documentary", "funny moments", "car restoration", "street food", "engineering marvels", "wild animals", "true stories", "science explained", "история документален", "България отвисоко", "смешни клипове"
    )

    // ------------------------------------------------------------------ what is playing

    fun sessions(): List<MediaController> = runCatching {
        ctx.getSystemService(MediaSessionManager::class.java).getActiveSessions(ComponentName(ctx, JarvisNotifications::class.java))
    }.getOrDefault(emptyList())

    private fun title(c: MediaController?): String = c?.metadata?.let { it.getString(MediaMetadata.METADATA_KEY_TITLE) ?: it.description?.title?.toString() }.orEmpty()
    private fun artist(c: MediaController?): String = c?.metadata?.let { it.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: it.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST) }.orEmpty()

    /** Music from anybody but Jarvis himself, for phones where he may not look at the players. */
    private fun audible() = am.activePlaybackConfigurations.any { it.audioAttributes.contentType != AudioAttributes.CONTENT_TYPE_SPEECH && it.audioAttributes.usage in setOf(AudioAttributes.USAGE_MEDIA, AudioAttributes.USAGE_UNKNOWN) }

    private fun busy(c: MediaController?) = c?.playbackState?.state in setOf(PlaybackState.STATE_PLAYING, PlaybackState.STATE_BUFFERING, PlaybackState.STATE_FAST_FORWARDING, PlaybackState.STATE_REWINDING)

    private val browsers = setOf("com.android.chrome", "com.sec.android.app.sbrowser", "org.mozilla.firefox", "com.opera.browser", "com.brave.browser", "com.microsoft.emmx", "com.google.android.googlequicksearchbox")
    private val songApps get() = setOf(real(YTM), SPOTIFY, "com.sec.android.app.music", "com.soundcloud.android", "deezer.android.app", "com.apple.android.music", "com.aspiro.tidal", "com.maxmpz.audioplayer", "com.shazam.android", ctx.packageName)

    /** Who was sounding at the moment he was called, before everything fell silent for him. */
    @Volatile private var stage: List<String> = emptyList()

    /** There is something that "next" or "pause" could be about. */
    fun any() = Bus.musicWasOn || Bus.far || stage.isNotEmpty() || clip() || sessions().any { busy(it) || title(it).isNotEmpty() }

    /**
     * Looks round before a conversation begins. True when what is playing comes out somewhere else, such as a film sent
     * from this phone to the television: that is left alone, because stopping it only looks like a fault.
     */
    fun elsewhere(): Boolean {
        val l = sessions().filter { busy(it) }
        stage = l.map { it.packageName }
        if (l.isEmpty()) return false
        val here = am.isMusicActive && !screenElsewhere() && l.any { !remote(it) }
        val far = !here
        if (far) JLog.i("music", "playing on another screen, leaving it alone")
        return far
    }

    /** The whole screen is being shown on the television, sound included. */
    fun screenElsewhere() = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type == android.media.AudioDeviceInfo.TYPE_REMOTE_SUBMIX || it.type == android.media.AudioDeviceInfo.TYPE_HDMI }

    private val extras = Regex("\\s*[(\\[][^)\\]]*[)\\]]")
    private val version = Regex("\\s+[-–|]\\s+[^-–|]*(remaster|version|edit|live|mix|official|video|audio|lyrics|from |feat|версия|на живо|на живо).*$", RegexOption.IGNORE_CASE)
    private fun bare(t: String) = t.replace(extras, "").replace(version, "").trim().ifEmpty { t }

    /** Is that the song he wants, whatever has been added to its name? */
    internal fun sameSong(want: Track, title: String, by: String): Boolean {
        if (title.isBlank()) return false
        val a = bare(want.title)
        val b = bare(title)
        if (Words.norm(a) == Words.norm(b)) return true
        val how = maxOf(Words.score(a, b), Words.score(b, a))
        return how > .66 && (by.isBlank() || want.artist.isBlank() || maxOf(Words.score(want.artist, by), Words.score(by, want.artist)) > .5)
    }

    /** A free account hears an advertisement now and then before the song. */
    private fun ad(c: MediaController?): Boolean {
        val m = c?.metadata ?: return false
        return (m.getString(MediaMetadata.METADATA_KEY_MEDIA_ID) ?: m.description?.mediaId).orEmpty().contains(":ad:") || Regex("^(advert|реклам|spotify$)", RegexOption.IGNORE_CASE).containsMatchIn(title(c))
    }

    /**
     * Listens for [pkg] until it can really be heard. A player that has the song but waits is told to go on, twice at most. That must be
     * the right song, though: "play" said to a player that is still fetching the new one brings back the old. [exact]: nothing but [want]
     * will do.
     */
    private class Ear(val pkg: String, val before: String, val want: Track?, val exact: Boolean = false) {
        private var idle = 0L
        private var nudged = 0L
        private var nudges = 0
        /** What has come on instead of the song he wants. */
        var other = ""

        /** Something has just been pressed: give it time before anybody presses anything else. */
        fun again() {
            idle = 0
            nudged = System.currentTimeMillis() + 1500
            other = ""
        }

        fun plays(): Boolean {
            if (JarvisNotifications.self == null) return audible()
            val now = System.currentTimeMillis()
            val all = sessions()
            val c = all.firstOrNull { it.packageName == pkg }
            val t = title(c)
            val fits = want != null && sameSong(want, t, artist(c))
            val right = if (exact && want != null) fits || ad(c) else t.isNotEmpty() && (t != before || fits) || t.isEmpty() && audible()
            when (c?.playbackState?.state) {
                PlaybackState.STATE_PLAYING -> if (right) return true else if (t.isNotEmpty() && t != before) other = t
                PlaybackState.STATE_PAUSED, PlaybackState.STATE_STOPPED, PlaybackState.STATE_NONE -> {
                    if (idle == 0L) idle = now
                    // he may have started something else himself in the meantime; then nobody argues with him
                    val taken = all.any { it.packageName != pkg && it.packageName !in stage && busy(it) }
                    val may = if (want == null) right else fits || !exact && right && now - idle > 3500
                    if (may && !taken && nudges < 2 && now - idle > 1400 && now - nudged > 2500) {
                        nudged = now
                        nudges++
                        JLog.i("music", "has the song but is waiting, pressing play")
                        c.transportControls.play()
                    }
                }
                else -> idle = 0
            }
            return false
        }

        suspend fun wait(ms: Long): Boolean {
            val end = System.currentTimeMillis() + ms
            do {
                if (plays()) return true
                delay(200)
            } while (System.currentTimeMillis() < end)
            return false
        }
    }

    private suspend fun sounding(pkg: String, ms: Long, before: String, want: Track?): Boolean = Ear(pkg, before, want).wait(ms)

    private val playStems = listOf("play", "пусн", "пуск", "възпроизв", "shuffle play")
    private val notPlay = listOf("playlist", "playing", "playback", "плейлист")

    private fun isPlay(l: String): Boolean {
        val w = l.trim().lowercase()
        if (w.trimEnd('\uFE0F') in setOf("▶", "►", "⏵")) return true
        return w.length < 70 && playStems.any { w.startsWith(it) } && notPlay.none { w.startsWith(it) }
    }

    /**
     * The large play button of the page. The small one at the very bottom belongs to whatever was playing before, and pressing
     * that is how one ends up with the wrong song.
     */
    private suspend fun pressPlay(whole: Boolean = false): Boolean {
        val h = JarvisAccessibility.self ?: return false
        val floor = ctx.resources.displayMetrics.heightPixels * (if (whole) .80f else 1f)
        val b = h.scan(170).filter { i -> i.kind != "text" && isPlay(i.label) && i.box.centerY() < floor }.let { l -> if (whole) l.maxByOrNull { it.box.width() * it.box.height() } else l.firstOrNull() }
            ?: h.named("button_play_and_pause", "play_button", "play_pause_button", "playlist_play_button")
        if (b != null) {
            JLog.i("music", "pressing \"${b.label.take(30)}\"")
            return h.tap(b)
        }
        // a button without any name can still be seen
        val (x, y) = (if (whole && !Apps.locked()) point(h, "the large round play button of this playlist or album, not the small one in the bar at the bottom") else null) ?: return false
        if (y > ctx.resources.displayMetrics.heightPixels * .84f) return false
        JLog.i("music", "pressing play where it is seen")
        return h.touch(x, y, 60)
    }

    private fun pauses(l: String) = l.trim().lowercase().let { x -> x == "pause" || x.startsWith("pause ") || x.startsWith("пауза") || x.startsWith("паузир") }

    /**
     * On the open page of a list: presses its large play button and sees to it that something is heard. When that button
     * says "pause", this very list is on already, and pressing it would only stop the music.
     */
    private suspend fun startPage(h: JarvisAccessibility, pkg: String, was: String): Boolean {
        val high = ctx.resources.displayMetrics.heightPixels
        for (i in 0 until 16) {                                            // the page needs a moment
            delay(350)
            val l = h.scan(190).filter { it.kind != "text" && it.box.centerY() < high * .8f }
            if (l.any { pauses(it.label) }) {
                JLog.i("music", "it is on already")
                sessions().firstOrNull { it.packageName == pkg }?.transportControls?.play()
                return true
            }
            if (l.any { isPlay(it.label) } || h.named("button_play_and_pause", "play_button", "play_pause_button") != null) break
        }
        for (i in 0 until 2) if (pressPlay(whole = true) && (sounding(pkg, 5500, was, null) || busy(sessions().firstOrNull { it.packageName == pkg }))) return true
        return false
    }

    // ------------------------------------------------------------------ playing

    private fun order(app: String): List<String> {
        val said = (if (app == "auto") Prefs.musicApp else app).lowercase()
        val want = when {
            "spot" in said -> SPOTIFY
            "music" in said -> YTM
            "tube" in said -> YT
            else -> Prefs.lastMusicApp.ifEmpty { YTM }
        }
        return listOf(want, YTM, YT, SPOTIFY).distinct().filter { Apps.has(real(it)) }
    }

    /** Small courtesies for those who know the films. */
    private fun line(t: Track, kind: String): String {
        val a = t.artist
        val n = t.title.replace(Regex("\\s*[(\\[][^)\\]]*[)\\]]"), "").trim().ifEmpty { t.title }.take(60)
        val k = Words.norm("${t.title} ${t.artist}")
        val own = when {
            "bak in blak" in k && "ak dk" in k -> "Back in Black, sir. Mr Stark would approve."
            "iron man" in k && "sabath" in k -> "Iron Man, sir. How very fitting."
            "shut to thril" in k -> "Shoot to Thrill, sir. Shall I prepare the suit?"
            "highvai to hel" in k -> "Highway to Hell. Do mind the speed limit, sir."
            else -> null
        }
        if (own != null) return own
        return when (kind) {
            "video" -> "Here it is, sir."
            "playlist" -> Lines.named(n)
            "album" -> "The album $n by $a, sir."
            else -> if (a.isEmpty()) Lines.named(n) else listOf("$n by $a, sir.", "$n, $a. Coming right up, sir.", "$n by $a. A fine choice, sir.").random()
        }
    }

    /** "Play some music": first whatever was playing last, then a station made from the last song he asked for. */
    private suspend fun anything(app: String): Out {
        val order = order(app)
        val told = Kit.tell(listOf("Some music, sir.", "Let us see what there is, sir.", "Music it is, sir.").random())
        for (c in sessions().filter { c -> title(c).isNotEmpty() && order.any { real(it) == c.packageName } }.sortedBy { c -> order.indexOfFirst { real(it) == c.packageName } }) {
            c.transportControls.play()
            if (sounding(c.packageName, 3500, "", null)) return done(c.packageName, title(c), told)
        }
        if (Lock.up) {
            for (p in order.filter { it != YT && !(Prefs.jukebox && Lock.firm && (known(real(it)) ?: DEAF) == DEAF) }) wake(real(p))?.let { c ->
                c.transportControls.play()
                if (sounding(c.packageName, 4500, "", null)) return done(c.packageName, title(sessions().firstOrNull { it.packageName == c.packageName }).ifEmpty { "whatever was on last" }, told)
            }
            if (Lock.firm && Prefs.jukebox) {
                Radio.shuffled()?.let { return Out(true, "Now playing, from the songs that lie in this phone: $it.", if (told) "" else "Some music, sir.", end = true) }
                val v = Prefs.lastSong.ifEmpty { "9vWNauaZAgg" }
                val l = withTimeoutOrNull(6000) { runCatching { like(v).ifEmpty { search("top hits", "song").shuffled() } }.onFailure { JLog.w("music", "a mix", it) }.getOrNull() }.orEmpty()
                Jukebox.play(l)?.let { return onJukebox(listOf(it.title, it.artist).filter { x -> x.isNotEmpty() }.joinToString(" by "), told) }
                val o = Radio.run("play", "")
                if (o.ok) return Out(true, o.data, if (told) "" else o.speak, end = true)
            }
            Lock.need()
        }
        for (p in order) {
            val was = title(sessions().firstOrNull { it.packageName == real(p) })
            val opened = when (p) {
                SPOTIFY -> Apps.start(Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).setPackage(SPOTIFY).putExtra(SearchManager.QUERY, "").putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*"))
                YTM -> { val v = Prefs.lastSong.ifEmpty { "9vWNauaZAgg" }; Apps.view("https://music.youtube.com/watch?v=$v&list=RDAMVM$v", real(YTM)) }
                else -> false
            }
            if (!opened) continue
            if (sounding(real(p), 8000, was, null) || pressPlay() && sounding(real(p), 5000, was, null)) return done(p, title(sessions().firstOrNull { it.packageName == real(p) }).ifEmpty { "a mix" }, told)
        }
        return play("top hits", "playlist", app)
    }

    // ------------------------------------------------------------------ his own playlists

    const val SAME = .71

    /** One of his lists and the app it lives in. */
    class Kept(val name: String, val pkg: String)

    /** What has been seen of his libraries on the way through them; "all" when somebody has got to the end. */
    private fun shelf(): JSONObject = runCatching { JSONObject(Prefs.shelf) }.getOrDefault(JSONObject())
    private fun names(p: String): List<String> = shelf().optJSONObject(p)?.optJSONArray("names")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
    private fun wholeShelf(p: String) = shelf().optJSONObject(p)?.let { it.optBoolean("all") && System.currentTimeMillis() - it.optLong("at") < 3 * 24 * 3600_000L } == true

    /** How a list introduces itself in a library: its name, then that it is a playlist, whose, or how many songs it has. */
    private val listRow = Regex("^(.{2,60}?)\\s*[,•·|]\\s*(?:(?:плейлист|playlist)(?![\\p{L}])|.*\\d\\s*(?:песни|песен|songs?|tracks?|видеоклип|videos?)(?![\\p{L}]))", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val notList = Regex("^(liked|любим|харесан|нов плейлист|new playlist|create|създа|episodes|епизоди|recent|скорошн|downloads|изтегл|add |добав)", RegexOption.IGNORE_CASE)
    internal fun listIn(label: String): String? = listRow.find(label.trim())?.groupValues?.get(1)?.trim()?.takeIf { n -> n.any { it.isLetterOrDigit() } && !notList.containsMatchIn(n) }

    @Synchronized
    private fun note(p: String, seen: Collection<String>, all: Boolean) {
        if (seen.isEmpty()) return
        val l = (seen + if (all) emptyList() else names(p)).distinctBy { Words.norm(it) }.take(60)
        val whole = all || wholeShelf(p)
        Prefs.shelf = shelf().put(p, JSONObject().put("names", JSONArray(l)).put("all", whole).put("at", if (all) System.currentTimeMillis() else shelf().optJSONObject(p)?.optLong("at") ?: 0L)).toString()
        JLog.i("music", "${l.size} lists known in ${names[p]}${if (whole) ", that is all of them" else ""}")
    }

    private fun shelves() = Links.all().map { Kept(it.name, it.app) } + listOf(YTM, SPOTIFY).flatMap { p -> names(p).map { Kept(it, p) } }

    /** Every list he is known to have, the one he listened to last first. */
    fun lists(): List<String> = (listOf(Prefs.lastList) + shelves().map { it.name }).filter { it.isNotBlank() }.distinctBy { Words.norm(it) }

    /** Those of his lists that [name] could mean, the likeliest first: Summer Vibes may be the one of 2022 or the one of 2023. */
    private fun alike(name: String, only: String? = null): List<Kept> {
        if (name.isBlank()) return emptyList()
        val l = shelves().filter { only == null || it.pkg == only }.map { it to sameName(name, it.name) }.filter { it.second > SAME }
        val top = l.maxOfOrNull { it.second } ?: return emptyList()
        return l.filter { it.second > top - .04 }.sortedWith(compareBy({ -it.second }, { if (it.first.pkg == Prefs.lastMusicApp) 0 else 1 })).map { it.first }
    }

    /** The list of his that is called something like [name], and where it is; [only]: he has named the app as well. Null when it could be several. */
    fun kept(name: String, only: String? = null): Kept? = alike(name, only).takeIf { l -> l.distinctBy { Words.norm(it.name) }.size == 1 }?.first()

    /** Numbers have to be the same ones: Summer Vibes 2023 is not Summer Vibes 2022. */
    fun sameName(name: String, label: String): Double {
        val parts = label.split(Regex("\\s*[,•·|]\\s*|\\s+-\\s+")).filter { it.isNotBlank() }
        val nums = Regex("\\d+").findAll(name).map { it.value }.toList()
        val words = Words.norm(name).split(' ').filter { w -> w.length > 1 && w.any { it.isLetter() } }
        fun fit(x: String): Double {
            val have = Regex("\\d+").findAll(x).map { it.value }.toList()
            if (nums.any { n -> have.none { it == n || it.endsWith(n) && n.length == 2 } }) return 0.0
            if (words.any { w -> Words.score(w, x) < .55 }) return 0.0      // every word of it has to be there: Summer alone is another list
            return minOf(Words.score(name, x), Words.score(x, name) + .25)
        }
        return maxOf(parts.take(4).maxOfOrNull { fit(it) } ?: 0.0, fit(label) * .96)
    }

    private val shelfWords = listOf("your library", "library", "вашата библиотека", "твоята библиотека", "моята библиотека", "библиотека")

    /** [name]: what the list that was found is really called there. */
    private class Shelf(val ok: Boolean, val why: String, val name: String = "")

    /** Walks into the library of [p] the way he would himself, finds the list with that name and presses its play button. */
    private suspend fun fromLibrary(p: String, name: String?): Shelf {
        val h = JarvisAccessibility.self ?: return Shelf(false, "Jarvis may not touch the screen, so he cannot look through the library of ${names[p]}.")
        Lock.need()
        val pkg = real(p)
        val high = ctx.resources.displayMetrics.heightPixels
        val was = title(sessions().firstOrNull { it.packageName == pkg })
        val seen = LinkedHashSet<String>()
        val lists = LinkedHashSet<String>()
        Bus.mini.value = true
        val doors = if (p == SPOTIFY) listOf("spotify:collection:playlists", "spotify:collection") else listOf("https://music.youtube.com/library/playlists")
        if (doors.none { Apps.view(it, pkg) } && !(Apps.byPackage(pkg)?.let { Apps.launch(it) } ?: false)) return Shelf(false, "${names[p]} did not open.")
        val t0 = System.currentTimeMillis()
        while (h.app() != pkg && System.currentTimeMillis() - t0 < 6000) delay(200)
        delay(900)

        fun row(): JarvisAccessibility.Item? {
            if (h.app() != pkg) return null                                 // whatever is on the screen now, it is not his library
            val l = h.scan(190).filter { it.kind != "field" && it.box.top > high * .08f && it.box.centerY() < high * .84f && it.label.length in 2..160 }
            l.filter { it.kind == "button" }.forEach { i -> seen += i.label.substringBefore(",").take(50); listIn(i.label)?.let { lists += it } }
            if (name == null) return null
            return l.map { it to sameName(name, it.label) }.filter { it.second > SAME }.sortedByDescending { it.second + if (it.first.kind == "button") .05 else 0.0 }.firstOrNull()?.first
        }
        fun tab() = h.scan(190).filter { i -> i.kind != "text" && i.box.centerY() > high * .8f && shelfWords.any { w -> i.label.lowercase().startsWith(w) } }.firstOrNull()

        var hit = row()
        if (hit == null) {                                                 // the door led somewhere else
            tab()?.let { h.tap(it); delay(1300) }
            hit = row()
        }
        if (hit == null && name != null) {                                 // most libraries have a search of their own
            val glass = h.scan(190).firstOrNull { i ->
                val l = i.label.lowercase()
                i.kind != "text" && listOf("search", "find", "търс", "намер").any { it in l } && ("library" in l || "библиотек" in l || p == SPOTIFY && i.box.centerY() < high * .2f)
            }
            if (glass != null) {
                h.tap(glass)
                delay(900)
                if (h.type(name, null) == "typed") {
                    delay(1500)
                    hit = row()
                }
                if (hit == null) {                                         // back to the whole list. The way in is surer than the way back, which now and then leads out of the app
                    if (doors.none { Apps.view(it, pkg) }) h.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
                    delay(1300)
                    hit = row()
                }
            }
        }
        var still = 0
        var last = ""
        var end = false
        for (i in 0 until if (name == null) 24 else 14) {
            if (hit != null || h.app() != pkg) break
            h.swipe("down")
            delay(520)
            hit = row()
            val now = h.scan(60).joinToString("|") { it.label }
            if (now == last) { if (++still >= 2) { end = h.app() == pkg; break } } else still = 0
            last = now
        }
        // the one that has been found is on the shelf from now on, however its row may be built
        val called = hit?.let { h1 -> listIn(h1.label) ?: h1.label.split(Regex("\\s*[,•·|\\n]\\s*")).firstOrNull { x -> name != null && x.length in 2..60 && sameName(name, x) > SAME } ?: name }
        called?.let { lists += it }
        note(p, lists, all = hit == null && end)
        // how the rows are built, without a word of what is in them: enough to see in the diary why nothing was recognised
        if (lists.isEmpty()) JLog.i("music", "no lists recognised in ${names[p]}; its rows: " + h.scan(120).filter { it.kind == "button" && it.label.length > 8 }.take(5).joinToString(" | ") { it.label.take(60).map { c -> if (c.isLetter()) 'x' else if (c.isDigit()) '9' else c }.joinToString("") })
        if (name == null) return Shelf(lists.isNotEmpty(), "")
        val near = seen.filter { it.length > 2 }.map { it to Words.score(name, it) }.filter { it.second > .55 }.sortedByDescending { it.second }.take(3).joinToString { it.first }
        hit ?: return Shelf(false, "There is no playlist called \"$name\" in his ${names[p]} library.${if (near.isEmpty()) "" else " The nearest names there: $near."}${if (seen.size < 3) " The library itself could not be read; the screen shows:\n${h.describe().take(1500)}\nIf something is in the way, close it and look for the playlist with tap, scroll and type_text." else ""}")

        JLog.i("music", "found his list, opening it")
        h.tap(hit)
        if (startPage(h, pkg, was)) return Shelf(true, "", called ?: name)
        return Shelf(false, "The playlist is open in ${names[p]}, but its play button did not answer. ${h.describe().take(1800)}\nIf the button is there under another name, tap it.")
    }

    /** Leafs through his libraries once, so that afterwards every list is known by its name and nothing has to be looked for on the road. */
    suspend fun browse(app: String = "auto"): Out {
        if (JarvisAccessibility.self == null) return fail("Jarvis may not touch the screen, so he cannot look through the libraries.")
        val order = order(app).filter { it != YT }
        if (order.isEmpty()) return fail("Neither YouTube Music nor Spotify is installed.")
        Kit.tell("Let me have a look at your shelves, sir.")
        for (p in order) fromLibrary(p, null)
        val l = lists()
        if (l.isEmpty()) return fail("No playlists could be recognised in ${order.joinToString { names[it].orEmpty() }}.")
        Bus.card.value = Card.Rows("Вашите плейлисти", l.take(6).map { Card.Row("", it, kept(it)?.let { k -> names[k.pkg] }.orEmpty()) })
        return Out(true, "Now known by name: ${l.joinToString()}.", "I know ${if (l.size == 1) "one of your playlists" else "${l.size} of your playlists"} by name now, sir.", end = true)
    }

    /** The last name that was on none of his shelves; asked for once more, it is looked for once more, for he may have made it a minute ago. */
    @Volatile private var missing = "" to 0L

    /** He has several, and it is not clear which one he means: better a question than a walk through every library. */
    private fun which(said: String): Out {
        val several = alike(said).distinctBy { Words.norm(it.name) }.map { it.name }.takeIf { it.size > 1 }
        val l = several ?: lists().let { l -> if (said.isEmpty()) l else l.sortedByDescending { Words.score(said, it) } }
        if (l.isEmpty()) return fail("${if (said.isEmpty()) "He has not said which playlist." else "There is no playlist called \"$said\"."} Ask him for its name. He can also open the playlist, tap Share and choose Jarvis; then it always starts at once.")
        missing = said to System.currentTimeMillis()
        Bus.card.value = Card.Rows("Кой плейлист?", l.take(6).map { n -> Card.Row("", n, kept(n)?.let { names[it.pkg] }.orEmpty()) { Kit.scope.launch { bg.gerdjika.jarvis.service.JarvisService.live?.stopTalking(); Kit.heard = ""; play(n, "my_playlist", "auto") } } })
        val few = l.take(3)
        return Out(
            true, "NOT PLAYED: ${if (said.isEmpty()) "he has not said which playlist" else if (several != null) "\"$said\" may be any of these" else "none of his playlists is called \"$said\""}. He has: ${l.take(30).joinToString()}. He has just been asked which one. When he answers, call play_music with kind=my_playlist and exactly that name.",
            (if (said.isEmpty() || several != null) "Which playlist, sir: " else "I have no list by that name, sir. ") + (if (few.size == 1) (if (said.isEmpty()) "${few[0]}?" else "Did you mean ${few[0]}?") else (if (said.isEmpty() || several != null) "" else "Is it ") + "${few.dropLast(1).joinToString(", ")} or ${few.last()}?")
        )
    }

    /** Null when there is nothing of his with that name and the search may go on in public. */
    private suspend fun mine(q: String, app: String, sure: Boolean): Out? {
        val only = if ("spot" in app) SPOTIFY else if ("music" in app) YTM else null
        if (only == SPOTIFY && !Apps.has(SPOTIFY)) return if (sure) fail("Spotify is not installed on this phone.") else null
        // the model hands over "Posne playlist funk" as readily as "funk"; his own words come first
        val asked = listOf(Ears.listIn(Kit.heard), Ears.listName(q)).filter { it.isNotBlank() }.distinctBy { Words.norm(it) }
        var list = asked.firstNotNullOfOrNull { kept(it, only) }
        if (list == null) asked.firstOrNull { alike(it, only).size > 1 }?.let { return which(it) }
        // "плейлиста ми фънк, ама по-силно": the name is in there, among other things
        if (list == null) list = Ears.listAmong(Kit.heard, lists(), if (sure) SAME else .86)?.let { kept(it, only) }
        if (list == null && !sure) return null
        if (list == null && asked.isEmpty()) list = kept(Prefs.lastList, only) ?: return which("")
        val name = list?.name ?: asked.first()
        val again = missing.let { (n, at) -> Words.score(name, n) > .8 && System.currentTimeMillis() - at < 5 * 60_000 }
        val places = (if (list != null) listOf(list.pkg) else order(app).filter { it != YT && (only == null || it == only) && (again || !wholeShelf(it)) }).filter { Apps.has(real(it)) }
        // with the navigation in front of him he would rather answer a question than watch somebody leaf through his library
        if (list == null && (places.isEmpty() || !again && lists().isNotEmpty() && Road.busy())) return which(name)

        val link = Links.find(name)?.takeIf { only == null || it.app == only }
        Bus.card.value = Card.Tune(name, "Вашият плейлист", "", names[link?.app ?: places.firstOrNull()] ?: "")
        val told = (list != null || link != null) && Kit.tell(Lines.named(name.take(60)))
        fun played(p: String, called: String = name): Out { Prefs.lastList = called; missing = "" to 0L; return done(p, "his playlist $called", told) }
        if (link != null && Apps.has(link.app)) {
            if (Lock.firm && Prefs.jukebox && link.app == YTM && known(real(YTM)).let { it == null || it == DEAF }) {
                val l = withTimeoutOrNull(5000) { runCatching { Uri.parse(link.url).getQueryParameter("list")?.let { tracks(it) } }.onFailure { JLog.w("music", "his list", it) }.getOrNull() }.orEmpty()
                if (Jukebox.play(l) != null) { Prefs.lastList = name; missing = "" to 0L; return onJukebox("his playlist $name", told) }
            }
            if (Lock.up) wake(link.app)
            val was = title(sessions().firstOrNull { it.packageName == link.app })
            val direct = sessions().firstOrNull { it.packageName == link.app && (it.playbackState?.actions ?: 0L) and PlaybackState.ACTION_PLAY_FROM_URI != 0L }
            if (direct != null) {
                direct.transportControls.playFromUri(Uri.parse(link.url), Bundle())
                if (sounding(link.app, 3500, was, null)) return played(link.app)
            }
            Lock.need()
            Bus.mini.value = true
            if (Apps.view(link.url, link.app)) {
                if (sounding(link.app, if (JarvisAccessibility.self == null) 6000 else 2500, was, null)) return played(link.app)
                if (JarvisAccessibility.self?.let { startPage(it, link.app, was) } == true) return played(link.app)
            }
        }
        if (JarvisAccessibility.self == null) {
            Lock.need()
            // without hands Spotify can only be asked for a playlist by that name; it usually looks among his own first
            val p = order(app).firstOrNull { it != YT } ?: return fail("No music app is installed.")
            val was = title(sessions().firstOrNull { it.packageName == real(p) })
            val x = Bundle().apply { putString(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/playlist"); putString("android.intent.extra.playlist", name); putString(SearchManager.QUERY, name) }
            sessions().firstOrNull { it.packageName == real(p) }?.transportControls?.playFromSearch(name, x)
            if (sounding(real(p), 3500, was, null) || Apps.start(Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).setPackage(real(p)).putExtras(x)) && sounding(real(p), 6000, was, null))
                return Out(true, "${names[p]} was asked for the playlist $name and is playing something. Jarvis cannot check that it is the right one, because screen control is off.", if (told) "" else "I have asked ${names[p]} for it, sir.", end = true)
        }
        if (list == null) Kit.tell("Let me look for it, sir.")
        var why = ""
        for (p in places) {
            val r = fromLibrary(p, name)
            if (r.ok) return played(p, r.name)
            JLog.i("music", "not in the library of ${names[p]}")
            why += r.why + " "
            // on the way through he has read what there is, and one of them may well be what it sounded like
            if (list == null) asked.firstNotNullOfOrNull { kept(it, p) }?.let { k -> if (Words.norm(k.name) != Words.norm(name) && fromLibrary(p, k.name).ok) { Prefs.lastList = k.name; return done(p, "his playlist ${k.name}", false) } }
        }
        if (lists().isNotEmpty() && list == null) return which(name)
        return fail("$why Nothing else was put on instead. He can also open the playlist, tap Share and choose Jarvis; then it always starts at once.")
    }

    /** The songs he has given a heart to. */
    private suspend fun liked(app: String): Out {
        val told = Kit.tell("Your favourites, sir.")
        Lock.need()
        for (p in order(app).filter { it != YT }) {
            val pkg = real(p)
            val was = title(sessions().firstOrNull { it.packageName == pkg })
            Bus.mini.value = true
            if (!Apps.view(if (p == SPOTIFY) "spotify:collection:tracks" else "https://music.youtube.com/watch?list=LM", pkg)) continue
            if (sounding(pkg, if (p == SPOTIFY && JarvisAccessibility.self != null) 1200 else 4000, was, null) || JarvisAccessibility.self?.let { startPage(it, pkg, was) } == true) return done(p, "his liked songs", told)
        }
        return fail("The liked songs did not start. ${if (JarvisAccessibility.self == null) "Jarvis may not press play, because screen control is off." else ""}")
    }

    private val putOn = Regex("(^|[^\\p{L}])(пусн|пуск|пускай|изгледа|гледам|послуша|слушам|play|watch|put on|listen)", RegexOption.IGNORE_CASE)

    /** He wants something played, so nobody has to go and look for it with his fingers. */
    fun wanted(heard: String) = putOn.containsMatchIn(heard)
    fun isPlayer(pkg: String) = names.keys.any { it == pkg || real(it) == pkg }

    /** The answer to a model that has set out on foot. */
    fun instead(pkg: String): Out {
        val app = when (nice(pkg)) { "Spotify" -> "spotify"; "YouTube Music" -> "youtube_music"; else -> "youtube" }
        return fail("Not this way: nothing is played by walking through an app. Call play_music now with app=$app${if (app == "youtube") ", kind=video, query = the subject or the title in his words (empty if he has named none), any=true unless he means one particular video" else ", query = what he has named"}. It opens ${nice(pkg)} and starts it.")
    }

    suspend fun play(q: String, kind: String, app: String, any: Boolean = false): Out {
        if (kind == "liked") return liked(app)
        if (kind == "names_only") return browse(app)
        if (kind == "audition") return audition()
        if (kind == "video" && (q.isBlank() || app == "youtube" && Regex("^(нещо|клип|клипче|видео|video|something|anything|random)$", RegexOption.IGNORE_CASE).matches(q.trim()))) return something()
        // "my playlist" is his own, whatever the brain has made of it
        val own = kind == "my_playlist" || kind != "video" && Regex("(^|\\s)(моя|моят|мой|моята|моите|мое|моето|my)\\s", RegexOption.IGNORE_CASE).containsMatchIn(Kit.heard) && Regex("плейлист|playlist|плей лист|списък", RegexOption.IGNORE_CASE).containsMatchIn(Kit.heard)
        if (q.isBlank() && !own) return anything(app)
        if (own || kind != "video" && Ears.listIn(Kit.heard).isNotEmpty() || kind == "playlist") mine(q, app, own)?.let { return it }
        val t0 = System.currentTimeMillis()
        val order = if (kind == "video" && app == "auto") listOf(YT, YTM).filter { Apps.has(real(it)) } else order(app)
        val t = withTimeoutOrNull(7000) { runCatching { find(q, kind, any) }.onFailure { JLog.w("music", "search", it) }.getOrNull() }
        JLog.i("music", "${if (t == null) "nothing found" else "found it"} in ${System.currentTimeMillis() - t0} ms, players: ${order.joinToString { names[it] ?: it }}")
        if (t != null) Bus.card.value = Card.Tune(t.title, t.artist, t.art, names[order.firstOrNull()] ?: "")
        val told = Kit.tell(if (t != null) line(t, kind) else "One moment, sir.")
        if (t != null && kind == "song") Prefs.lastSong = t.id
        val what = if (t == null) q else listOf(t.title, t.artist).filter { it.isNotEmpty() }.joinToString(" by ")

        if (Lock.up) {
            backstage(order, t, q, kind, named = app != "auto")?.let { return done(it, what, told) }
            if (Lock.firm) himself(t, q, kind, what, told)?.let { return it }
            Lock.need()
        }
        for ((n, p) in order.withIndex()) {
            val was = title(sessions().firstOrNull { it.packageName == real(p) })
            val ok = when (p) {
                SPOTIFY -> spotify(q, t, kind, was, named = app != "auto")
                YT -> youtube(q, t, kind, was)
                else -> youtubeMusic(t, q, was)
            }
            if (ok) return done(real(p), what, told)
            val other = if (p == SPOTIFY && t != null && kind == "song") substitute(t) else null
            if (other != null) {
                JLog.i("music", "Spotify has put on something else")
                if (n + 1 >= order.size) return done(p, other, false).let { Out(true, "${it.data} It is not the song he asked for: Spotify chose it. Free accounts cannot always pick.", "Spotify insists on $other instead, sir.", end = true) }
                sessions().firstOrNull { it.packageName == p }?.transportControls?.pause()
            }
            JLog.i("music", "${names[p]} did not start")
            if (n + 1 < order.size) {
                if (n == 0 && app != "auto") Kit.tell("${names[p]} is being stubborn, sir. ${names[order[n + 1]]} it is.")
                Bus.note.value = "${names[p]} мълчи, пробвам ${names[order[n + 1]]}"
                if (t != null) Bus.card.value = Card.Tune(t.title, t.artist, t.art, names[order[n + 1]] ?: "")
            }
        }
        if (order.isEmpty()) {
            val u = if (t != null) "https://www.youtube.com/watch?v=${t.id}" else "https://www.youtube.com/results?search_query=" + Uri.encode(q)
            return if (Apps.view(u)) Out(true, "No music app is installed; opened $what in the browser.", if (told) "" else "Here it is, sir.", end = true) else fail("No music app is installed.")
        }
        return fail("$what is open in ${names[order.last()]}, but it did not start playing. ${if (JarvisAccessibility.self == null) "Jarvis could not press play because screen control is off." else "The app may want an account, an update or a network connection."} Say so plainly.")
    }

    /** Spotify sometimes plays what it likes. Null when it is silent, plays the right song, or an advertisement before it. */
    private fun substitute(t: Track): String? {
        val c = sessions().firstOrNull { it.packageName == SPOTIFY }?.takeIf { busy(it) } ?: return null
        val n = title(c)
        return if (n.isEmpty() || ad(c) || sameSong(t, n, artist(c))) null else listOf(n, artist(c)).filter { it.isNotEmpty() }.joinToString(" by ")
    }

    private fun done(pkg: String, what: String, told: Boolean): Out {
        Prefs.lastMusicApp = names.keys.firstOrNull { real(it) == pkg } ?: pkg
        JLog.i("music", "playing")
        return Out(true, "Now playing: $what (${nice(pkg)}).", if (told) "" else "Playing, sir.", end = true)
    }

    private suspend fun youtubeMusic(t: Track?, q: String, was: String): Boolean {
        val p = real(YTM)
        val u = if (t == null) "https://music.youtube.com/search?q=" + Uri.encode(q)
        else "https://music.youtube.com/watch?v=${t.id}" + if (t.list.isEmpty()) "" else "&list=${t.list}"
        if (!Apps.view(u, p)) return false
        if (sounding(p, if (t == null) 3500 else 9000, was, t)) return true
        return pressPlay() && sounding(p, 5000, was, t)
    }

    private suspend fun youtube(q: String, t: Track?, kind: String, was: String): Boolean {
        // a song found on YouTube Music has a still picture there; on YouTube itself people expect the video
        val v = if (kind == "video") t else withTimeoutOrNull(5000) { runCatching { video(if (t == null) q else "${t.artist} ${t.title}") }.getOrNull() } ?: t
        if (v == null) return false
        val p = real(YT)
        if (!Apps.view("https://www.youtube.com/watch?v=${v.id}" + if (v.list.isEmpty()) "" else "&list=${v.list}", p)) return false
        if (watching(p, 9000, was, v)) return true
        return pressPlay() && watching(p, 5000, was, v)
    }

    /** YouTube does not always tell the phone what it is playing. When it is in front and there is sound, that is it. */
    private suspend fun watching(p: String, ms: Long, was: String, v: Track?): Boolean {
        val ear = Ear(p, was, v)
        val t0 = System.currentTimeMillis()
        while (System.currentTimeMillis() - t0 < ms) {
            if (ear.wait(300)) return true
            if (System.currentTimeMillis() - t0 > 3500 && JarvisAccessibility.self?.app() == p && audible() && sessions().none { it.packageName != p && busy(it) }) return true
        }
        return false
    }

    /** How the app describes a video to those who cannot see it: what it is called, how long it is, whose it is. */
    private val card = Regex("(\\d+|една|an?) ?(second|minute|hour|секунд|минут|час).*(view|показван|гледан|play video|пускане на видео|възпроизв)", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val notCard = Regex("sponsored|спонсорир|advertis|реклам|(^|\\W)ad(\\W|$)|(^|\\W)shorts(\\W|$)|(play|пускане на|възпроизвеждане на)( \\p{L}+)? short|live now|на живо|playlist|плейлист|premiere|премиера", RegexOption.IGNORE_CASE)
    internal fun isVideoCard(label: String) = card.containsMatchIn(label) && !notCard.containsMatchIn(label)

    /** "Put something on": nobody knows his taste better than the first page of his own YouTube. */
    private suspend fun something(): Out {
        val p = real(YT)
        val h = JarvisAccessibility.self
        val told = Kit.tell(listOf("Let us see what they have for you today, sir.", "Something to watch, sir.", "Leave it to me, sir.").random())
        if (Lock.firm && Prefs.jukebox) return play(subjects.random(), "video", "youtube", any = true).let { o -> if (o.ok && told) Out(true, o.data, "", end = true) else o }
        Lock.need()
        if (h != null && Apps.has(p)) {
            val was = title(sessions().firstOrNull { it.packageName == p })
            Bus.mini.value = true
            if (Apps.view("https://www.youtube.com/", p) || Apps.byPackage(p)?.let { Apps.launch(it) } == true) {
                for (i in 0 until 5) {
                    delay(if (i == 0) 1800 else 900)
                    if (h.app() != p) continue
                    val l = h.scan(170).filter { it.kind != "text" && isVideoCard(it.label) && it.label.take(60) !in shown }
                    val v = l.take(3).randomOrNull()
                    if (v == null) { if (i in 1..3) h.swipe("down"); continue }
                    JLog.i("music", "one of ${l.size} on his first page")
                    Prefs.seen = (shown + v.label.take(60).replace(',', ' ')).takeLast(80).joinToString(",")
                    h.tap(v)
                    if (watching(p, 8000, was, null)) {
                        delay(500)
                        val t = title(sessions().firstOrNull { it.packageName == p }).ifEmpty { v.label.split(Regex(" [-–] ")).first() }.take(90)
                        return Out(true, "Now playing, from the first page of his own YouTube: $t.", if (told) "" else "Here you are, sir.", end = true)
                    }
                    break
                }
                JLog.i("music", "nothing usable on his first page")
            }
        }
        val o = play(subjects.random(), "video", "youtube", any = true)
        return if (o.ok && told) Out(true, o.data, "", end = true) else o
    }

    /** A mood or an occasion: any list that Spotify itself finds under those words. */
    private suspend fun spotifyList(q: String, was: String): Boolean {
        val i = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).setPackage(SPOTIFY).putExtra(SearchManager.QUERY, q)
            .putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/playlist").putExtra("android.intent.extra.playlist", q)
        if (Apps.start(i) && sounding(SPOTIFY, 4000, was, null)) return true
        val h = JarvisAccessibility.self ?: return false
        Bus.mini.value = true
        if (!Apps.view("spotify:search:" + Uri.encode(q), SPOTIFY)) return false
        delay(2600)
        val lists = listOf("playlist", "плейлист")
        h.scan(170).firstOrNull { i -> i.kind != "text" && i.label.trim().lowercase().let { l -> l.length < 14 && lists.any { l.startsWith(it) } } }?.let { h.tap(it); delay(1400) }
        val row = h.scan(170).filter { i -> i.kind == "button" && i.label.length > 14 && lists.any { it in i.label.lowercase() } }.maxByOrNull { Words.score(q, it.label) } ?: return false
        h.tap(row)
        delay(2200)
        return pressPlay(whole = true) && sounding(SPOTIFY, 6000, was, null)
    }

    /**
     * Spotify starts a song from outside only when it feels like it. More often it just shows what it has found, and on a cold start
     * even that takes seconds; so he keeps an ear on the player and an eye on the screen, and presses the song as soon as it is there.
     * [named]: he has asked for Spotify himself, so it is worth some patience.
     */
    private suspend fun spotify(q: String, t: Track?, kind: String, was: String, named: Boolean): Boolean {
        if (kind == "playlist") return spotifyList(q, was)
        val words = if (t != null) "${t.title} ${t.artist}".trim() else q
        val ear = Ear(SPOTIFY, was, t.takeIf { kind == "song" }, exact = kind == "song")
        sessions().firstOrNull { it.packageName == SPOTIFY }?.let {
            it.transportControls.playFromSearch(words, Bundle())
            if (ear.wait(2600)) return true
        }
        val i = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).setPackage(SPOTIFY).putExtra(SearchManager.QUERY, words)
            .putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*")
        val search = "spotify:search:" + Uri.encode(words)
        if (!Apps.start(i) && !Apps.view(search, SPOTIFY)) return false
        val h = JarvisAccessibility.self ?: return ear.wait(9000)
        Bus.mini.value = true
        val t0 = System.currentTimeMillis()
        val tried = HashSet<String>()
        var here = 0L                                                      // since when it has been in front
        var doors = 0
        while (System.currentTimeMillis() - t0 < if (named) 17_000 else 11_000) {
            if (ear.wait(300)) return true
            if (h.app() != SPOTIFY) { here = 0; continue }
            val now = System.currentTimeMillis()
            if (here == 0L) here = now
            if (now - here < 900) continue                                 // the page is still sliding in
            val hit = if (tried.size < 3) pick(h, words, t, if (doors == 0 && now - here < 3500) 0 else 1) else null
            if (hit != null && tried.add(hit.label)) {
                JLog.i("music", "pressing a search result")
                if (press(h, hit, ear)) return true
                here = System.currentTimeMillis() - 1000
            } else if (now - here > 4000 && doors == 0) {
                doors = 1
                JLog.i("music", "nothing to press yet, opening its own search")
                if (!Apps.view(search, SPOTIFY)) return false
                here = 0
            } else if (now - here > 4000 && doors == 1) {
                doors = 2
                JLog.i("music", "Spotify shows: " + h.scan(60).take(14).joinToString(" | ") { "${it.kind.take(1)} ${it.label.replace('\n', ' ').take(26)}" })
                pick(h, words, t, 2)?.takeIf { it.label !in tried }?.let {
                    JLog.i("music", "pressing the nearest thing there is")
                    if (press(h, it, ear)) return true
                }
                val (x, y) = point(h, "the row of the song \"${t?.title ?: q}\"${if (t != null && t.artist.isNotEmpty()) " by ${t.artist}" else ""} in the list of results; the song itself, not an album, an artist or a playlist") ?: break
                if (y > ctx.resources.displayMetrics.heightPixels * .84f) break
                JLog.i("music", "pressing the song where it is seen")
                ear.again()
                h.touch(x, y, 60)
                if (ear.wait(6000)) return true
            }
        }
        return false
    }

    /**
     * Presses one result and waits for that song. When a page has opened instead, its large button is pressed; never the small one in
     * the bar at the bottom, because that belongs to whatever was playing before.
     */
    private suspend fun press(h: JarvisAccessibility, hit: JarvisAccessibility.Item, ear: Ear): Boolean {
        ear.again()
        h.tap(hit)
        if (ear.wait(5500)) return true
        if (ear.other.isNotEmpty()) JLog.i("music", "something else came on")
        val high = ctx.resources.displayMetrics.heightPixels
        val large = h.named("button_play_and_pause", "play_button", "play_pause_button") ?: h.scan(170).filter { it.kind != "text" && isPlay(it.label) && it.box.centerY() < high * .8f }.maxByOrNull { it.box.width() * it.box.height() } ?: return false
        JLog.i("music", "a page has opened, pressing its play button")
        ear.again()
        h.tap(large)
        return ear.wait(5500)
    }

    private val songWords = listOf("song", "песен", "песня", "track")
    private val otherWords = listOf("album", "албум", "playlist", "плейлист", "artist", "изпълнител", "podcast", "подкаст", "single", "сингъл", "radio", "радио", "video", "видео", "episode", "епизод", "profile", "профил")

    /**
     * The search result that is the song itself and not an album, an artist or a playlist with the same name. While the page may still
     * be filling ([ease] 0) only a line that leaves no doubt will do; when there is nothing else (2) the album has to.
     */
    private fun pick(h: JarvisAccessibility, words: String, t: Track?, ease: Int): JarvisAccessibility.Item? =
        h.scan(170).filter { it.kind == "button" && it.label.length in 3..160 }.map { i ->
            val l = i.label.lowercase()
            val song = songWords.any { it in l }
            val other = otherWords.any { it in l }
            val s = maxOf(Words.score(words, i.label), if (t == null) 0.0 else Words.score(t.title, i.label) * .9) +
                (if (song) .25 else 0.0) - (if (other) .3 else 0.0)
            Triple(i, s, if (song) 0 else if (other) 2 else 1)
        }.filter { it.second > .62 && it.third <= ease && (ease > 0 || it.second > .9) }.maxByOrNull { it.second }?.first

    // ------------------------------------------------------------------ behind the lock screen

    /** The ways to a player that nobody sees: one that is up already is told; the door for cars and watches; it is got out of bed; or it is given the song's own address. */
    private enum class Way { AWAKE, DOOR, BED, LINK }
    private const val DEAF = "deaf"

    private fun version(pkg: String) = runCatching { ctx.packageManager.getPackageInfo(pkg, 0).longVersionCode }.getOrDefault(0L)

    /** Which way [pkg] listens behind the lock screen, [DEAF] when it does not, null when nobody has tried yet. What is known of another version of it counts for nothing. */
    private fun known(pkg: String): String? = runCatching { JSONObject(Prefs.behind).optJSONObject(pkg)?.takeIf { it.optLong("v") == version(pkg) }?.optString("way")?.ifEmpty { null } }.getOrNull()

    private fun learnt(pkg: String, way: String) {
        if (known(pkg) == way) return
        JLog.i("music", "${nice(pkg)} behind the lock screen: ${way.lowercase()}")
        Prefs.behind = runCatching { JSONObject(Prefs.behind) }.getOrDefault(JSONObject()).put(pkg, JSONObject().put("way", way).put("v", version(pkg))).toString()
    }

    /** For the exam: his players do not listen behind the lock screen, or nobody has tried them yet. */
    internal fun pretend(deaf: Boolean) { Prefs.behind = "{}"; if (deaf) for (p in listOf(YTM, SPOTIFY)) learnt(real(p), DEAF) }

    /** What is known of his players, for the page. */
    fun behindLock(): String {
        val l = listOf(YTM, SPOTIFY).filter { Apps.has(real(it)) }
        val tried = l.filter { known(real(it)) != null }
        return if (l.isEmpty()) "Няма YouTube Music или Spotify" else if (tried.isEmpty()) "Още не съм ги пробвал" else tried.joinToString(", ") { "${names[it]} ${if (known(real(it)) == DEAF) "не ме слуша" else "ме слуша"}" }
    }

    /** A player that had a way in and has not come by it this time; twice, and the way is no more. */
    private val lapses = HashMap<String, Int>()

    /**
     * Gets a sleeping player out of bed without showing it to anybody. Behind the lock screen it comes up as it does when he opens it
     * himself, and from then on one can speak to it. If that is not enough, there is the button on the headphones, which Android passes
     * on to whoever played last, asleep or not.
     */
    private suspend fun wake(pkg: String): MediaController? {
        fun up() = sessions().firstOrNull { it.packageName == pkg }
        up()?.let { return it }
        if (JarvisNotifications.self == null) return null                  // without that right nobody could speak to it afterwards
        val i = ctx.packageManager.getLaunchIntentForPackage(pkg) ?: return null
        val t0 = System.currentTimeMillis()
        if (Apps.behind(i)) for (k in 0 until 24) { up()?.let { JLog.i("music", "${nice(pkg)} has woken up behind the lock screen, ${System.currentTimeMillis() - t0} ms"); return it }; delay(150) }
        if (real(Prefs.lastMusicApp) == pkg) {
            key(KeyEvent.KEYCODE_MEDIA_PLAY)
            for (k in 0 until 16) { up()?.let { JLog.i("music", "${nice(pkg)} has woken up from the button, ${System.currentTimeMillis() - t0} ms"); return it }; delay(150) }
        }
        JLog.i("music", "${nice(pkg)} does not wake up behind the lock screen")
        return null
    }

    @Volatile private var door: MediaBrowser? = null

    /** Some players keep a door open for cars and watches, and a few of them for everybody; through it they can be told what to play without being shown at all. */
    private suspend fun through(pkg: String): MediaController? = withContext(Dispatchers.Main) {
        val s = ctx.packageManager.queryIntentServices(Intent("android.media.browse.MediaBrowserService").setPackage(pkg), 0).firstOrNull()?.serviceInfo ?: return@withContext null
        val got = CompletableDeferred<MediaController?>()
        var b: MediaBrowser? = null
        b = MediaBrowser(ctx, ComponentName(s.packageName, s.name), object : MediaBrowser.ConnectionCallback() {
            override fun onConnected() { got.complete(runCatching { MediaController(ctx, b!!.sessionToken) }.getOrNull()) }
            override fun onConnectionFailed() { got.complete(null) }
            override fun onConnectionSuspended() { got.complete(null) }
        }, null)
        runCatching { b.connect() }.onFailure { got.complete(null) }
        val c = withTimeoutOrNull(4000) { got.await() }
        JLog.i("music", "${nice(pkg)}: its door for cars ${if (c == null) "stays shut" else "is open"}")
        if (c == null) runCatching { b.disconnect() } else { door?.runCatching { disconnect() }; door = b }
        c
    }

    /** What a player is told, in the words that Android has for it. */
    private fun order(words: String, t: Track?, q: String, kind: String) = Bundle().apply {
        putString(SearchManager.QUERY, words)
        putString(MediaStore.EXTRA_MEDIA_FOCUS, when { t == null -> "vnd.android.cursor.item/*"; kind == "album" -> "vnd.android.cursor.item/album"; kind == "playlist" -> "vnd.android.cursor.item/playlist"; else -> "vnd.android.cursor.item/audio" })
        if (t != null && kind == "song") { putString(MediaStore.EXTRA_MEDIA_TITLE, t.title); if (t.artist.isNotEmpty()) putString(MediaStore.EXTRA_MEDIA_ARTIST, t.artist) }
        if (t != null && kind == "album") { putString(MediaStore.EXTRA_MEDIA_ALBUM, t.title); if (t.artist.isNotEmpty()) putString(MediaStore.EXTRA_MEDIA_ARTIST, t.artist) }
        if (kind == "playlist") putString("android.intent.extra.playlist", q)
    }

    /** One player, one way. It has to be that song; whoever puts on something else is stopped. */
    private suspend fun coax(pkg: String, way: Way, t: Track?, q: String, kind: String): Boolean {
        val words = if (t != null) "${t.title} ${t.artist}".trim() else q
        val x = order(words, t, q, kind)
        val asleep = sessions().none { it.packageName == pkg }
        val was = title(sessions().firstOrNull { it.packageName == pkg })
        fun ear() = Ear(pkg, was, t.takeIf { kind == "song" }, exact = kind == "song" && t != null)
        var ear = ear()
        suspend fun told(c: MediaController?, times: Int): Boolean {
            c ?: return false
            for (round in 1..times) {                                           // one that has only just woken up may not have been listening yet
                c.transportControls.playFromSearch(words, x)
                if (ear.wait(if (round < times) 4500 else 6000)) return true
                if (ear.other.isNotEmpty()) break
            }
            return false
        }
        val ok = when (way) {
            Way.AWAKE -> !asleep && told(sessions().firstOrNull { it.packageName == pkg }, 1)
            Way.DOOR -> told(through(pkg), 1)
            Way.BED -> told(wake(pkg), if (asleep) 2 else 1)
            Way.LINK -> {
                val i = if (pkg == real(YTM) && t != null && kind == "song") Intent(Intent.ACTION_VIEW, Uri.parse("https://music.youtube.com/watch?v=${t.id}")) else Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).putExtras(x)
                ear = ear()
                Apps.behind(i.setPackage(pkg)) && ear.wait(6500)
            }
        }
        if (ok) return true
        JLog.i("music", "${nice(pkg)}, ${way.name.lowercase()}: ${if (ear.other.isEmpty()) "did nothing" else "put on something else"}")
        if (ear.other.isNotEmpty()) sessions().firstOrNull { it.packageName == pkg }?.transportControls?.pause()
        return false
    }

    /**
     * A song on a locked phone, without unlocking it: the player is told what to put on, the way a car tells it. Whoever is known not to
     * listen there is not asked again, and nobody waits for one that has never been tried, unless he has asked for that very one. Videos stay
     * out of it, for nobody would see them. Null when none of them has done it.
     */
    private suspend fun backstage(order: List<String>, t: Track?, q: String, kind: String, named: Boolean): String? {
        if (kind == "video" || JarvisNotifications.self == null) return null
        for (pkg in order.filter { it != YT }.take(if (named) 1 else 2).map { real(it) }) {
            val k = known(pkg)
            val ways = when {
                k == DEAF -> emptyList()
                k != null -> listOf(Way.valueOf(k))
                named || !Prefs.jukebox || !Lock.firm -> Way.entries.toList()
                sessions().any { it.packageName == pkg } -> listOf(Way.AWAKE)
                else -> emptyList()
            }
            for (w in ways) if (coax(pkg, w, t, q, kind)) { lapses.remove(pkg); learnt(pkg, w.name); return pkg }
            if (ways.isNotEmpty() && (k == null || lapses.merge(pkg, 1, Int::plus)!! >= 2)) { lapses.remove(pkg); learnt(pkg, DEAF) }
        }
        return null
    }

    private fun onJukebox(what: String, told: Boolean): Out {
        JLog.i("music", "playing above the lock screen")
        return Out(true, "Now playing on the lock screen: $what, in YouTube's own player. It plays for as long as the screen is lit; next, pause and stop work as always.", if (told) "" else "Playing, sir.", end = true)
    }

    /**
     * Nobody behind the lock screen has done it, so he does it himself: with the song that lies in this phone, for which not even the screen has to
     * be lit, or on his stage above the lock screen. Null when neither is possible; then it takes a finger.
     */
    private suspend fun himself(t: Track?, q: String, kind: String, what: String, told: Boolean): Out? {
        if (!Prefs.jukebox) return null
        if (kind == "song") Radio.kept(t, q)?.let { return Out(true, "Now playing: $it, the file in this phone.", if (told) "" else "Playing, sir.", end = true) }
        t ?: return null
        val l = if (t.list.isEmpty()) listOf(t) else withTimeoutOrNull(5000) { runCatching { tracks(t.list) }.getOrNull() }.orEmpty().ifEmpty { listOf(t) }
        val song = kind == "song"
        if (Jukebox.play(l, if (song) scope.async { twins(t) } else null, if (song) ({ like(t.id, t.artist) }) else null) == null) return null
        return onJukebox(what, told)
    }

    /**
     * Which of his players do as they are told while the phone is locked? Every one is asked for the same song in every way there is, and what
     * comes of it is known from then on: one that listens goes on playing when the screen is dark, and that is better than any stage.
     */
    private suspend fun audition(): Out {
        val l = listOf(YTM, SPOTIFY).map { real(it) }.filter { Apps.has(it) }
        if (l.isEmpty()) return fail("Neither YouTube Music nor Spotify is installed.")
        if (JarvisNotifications.self == null) return Out(false, "Access to notifications is off, and without it Jarvis cannot speak to any player.", "I may not speak to your players, sir. The access to notifications is off.")
        if (!Lock.firm) return Out(false, "The phone is not locked, so there is nothing to try. He should lock it and say the same again.", "Lock the phone first, sir, and then ask me again.", end = true)
        Kit.tell("Half a minute, sir. I am trying them one by one.")
        val t = withTimeoutOrNull(7000) { runCatching { find("Back in Black AC/DC", "song") }.getOrNull() }
        val good = ArrayList<String>()
        for (pkg in l) {
            var way: Way? = null
            for (w in Way.entries) {
                Bus.note.value = "Пробвам ${nice(pkg)}, ${w.ordinal + 1} от ${Way.entries.size}"
                if (coax(pkg, w, t, "Back in Black AC/DC", "song")) { way = w; break }
            }
            if (way != null) { good += nice(pkg); delay(1500); sessions().firstOrNull { it.packageName == pkg }?.transportControls?.pause(); delay(600) }
            learnt(pkg, way?.name ?: DEAF)
        }
        Bus.note.value = ""
        val bad = l.map { nice(it) } - good.toSet()
        return Out(
            true, "Behind the lock screen these do as they are told: ${good.joinToString().ifEmpty { "none" }}. These do not: ${bad.joinToString().ifEmpty { "none" }}. Songs for which no player listens are played by Jarvis himself, above the lock screen.",
            if (good.isEmpty()) "None of them listens behind the lock, sir. I shall play it myself." else "${good.joinToString(" and ")} will do as I say, sir, even in the dark.", end = true
        )
    }

    // ------------------------------------------------------------------ the buttons on the player

    private fun key(code: Int) {
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
    }

    private fun remote(c: MediaController) = c.playbackInfo?.playbackType == MediaController.PlaybackInfo.PLAYBACK_TYPE_REMOTE

    /** The player he means. Without a word from him: what was sounding when he called, and a song before a film. */
    private fun player(what: String = ""): MediaController? {
        // what is sent to the television from here is a film, whichever app sends it
        fun film(c: MediaController) = c.packageName !in songApps || remote(c)
        fun rank(c: MediaController): Int {
            val song = c.packageName in songApps
            return (if (what == "music" && song || what == "video" && film(c)) 100 else 0) + (if (c.packageName in stage) 60 else 0) + (if (busy(c)) 30 else 0) +
                (if (what == "video" && remote(c)) 20 else 0) +
                (if (what.isEmpty() && song) 45 else 0) + (if (real(Prefs.lastMusicApp) == c.packageName) 6 else 0) + (if (title(c).isNotEmpty()) 4 else 0)
        }
        return sessions().filter { busy(it) || it.metadata != null && (what != "video" || film(it) && (title(it).isNotEmpty() || it.packageName in stage)) }
            .filter { if (what == "video") film(it) else what != "music" || it.packageName in songApps || !remote(it) }       // "wind the song on" must never wind the film
            .maxByOrNull { rank(it) }
    }

    /** Where the song is now; players report it only when something changes. */
    private fun position(c: MediaController): Long {
        val s = c.playbackState ?: return 0
        val ran = if (s.state == PlaybackState.STATE_PLAYING) ((android.os.SystemClock.elapsedRealtime() - s.lastPositionUpdateTime) * s.playbackSpeed).toLong() else 0L
        return maxOf(0L, s.position + ran)
    }

    private fun clock(ms: Long) = "%d:%02d".format(ms / 60_000, ms / 1000 % 60)

    private val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default)

    /** While the conversation lasts the player is only held back. When he said stop, it must not go on by itself afterwards. */
    private fun keepQuiet(pkg: String) {
        scope.launch {
            for (i in 0 until 40) { if (!Bus.panel.value) break; delay(200) }
            repeat(4) {
                delay(500)
                sessions().firstOrNull { it.packageName == pkg }?.let { if (busy(it)) it.transportControls.pause() }
            }
        }
    }

    /** Repeat, shuffle and the heart are buttons that every player names in its own way. */
    private suspend fun extra(c: MediaController, action: String): Out {
        val yes: List<String>
        val no: List<String>
        when (action) {
            "like" -> { yes = listOf("like", "thumb_up", "thumbs_up", "thumbs up", "heart", "favorite", "favourite", "collection", "харес", "любим"); no = listOf("unlike", "dislike", "remove", "down", "премах") }
            "shuffle_on", "shuffle_off" -> { yes = listOf("shuffle", "разбърк", "случаен"); no = emptyList() }
            else -> { yes = listOf("repeat", "loop", "повтар", "повтор"); no = emptyList() }
        }
        fun all() = c.playbackState?.customActions.orEmpty().map { it.action to "${it.action} ${it.name}".lowercase() }
        fun mine() = all().firstOrNull { (_, n) -> yes.any { it in n } && no.none { it in n } }
        val had = mine()
        // most players also understand the standard request behind the scenes
        when (action) {
            "shuffle_on", "shuffle_off" -> c.transportControls.sendCustomAction("android.support.v4.media.session.action.SET_SHUFFLE_MODE", Bundle().apply { putInt("android.support.v4.media.session.action.ARGUMENT_SHUFFLE_MODE", if (action == "shuffle_on") 1 else 0) })
            "repeat_song", "repeat_all", "repeat_off" -> c.transportControls.sendCustomAction("android.support.v4.media.session.action.SET_REPEAT_MODE", Bundle().apply { putInt("android.support.v4.media.session.action.ARGUMENT_REPEAT_MODE", if (action == "repeat_song") 1 else if (action == "repeat_all") 2 else 0) })
        }
        delay(500)
        if (had != null && mine()?.second == had.second) {                  // nothing has moved: press the button itself
            c.transportControls.sendCustomAction(had.first, Bundle())
            delay(500)
        }
        JLog.i("music", "$action: ${had?.second ?: "no such button"} -> ${mine()?.second}; ${all().joinToString { it.first }}")
        val name = names[c.packageName] ?: Apps.byPackage(c.packageName)?.label ?: "the player"
        val line = when (action) { "like" -> "Saved to your favourites, sir."; "shuffle_on" -> "Shuffled, sir."; "shuffle_off" -> "In order again, sir."; "repeat_song" -> "Over and over again, sir."; "repeat_all" -> "On repeat, sir."; else -> "No more repeats, sir." }
        return if (had != null || action != "like") Out(true, "Asked $name for $action.${if (had == null) " It did not confirm; if he says it did not work, open the player and tap the button on its screen." else ""}", line, end = true)
        else fail("$name does not offer that from outside. Open it with open_app more=true, tap the song at the bottom, then tap the button on its page.")
    }

    private val aSong = Regex("песен|песн|музик|парче|плейлист|албум|song|track|music|tune", RegexOption.IGNORE_CASE)
    private val aFilm = Regex("филм|сериал|епизод|видео|клип|серия|movie|film|video|clip|episode|series", RegexOption.IGNORE_CASE)

    /** Which of the two he means, going by his own words. */
    internal fun about(words: String) = if (aSong.containsMatchIn(words)) "music" else if (aFilm.containsMatchIn(words)) "video" else ""

    suspend fun control(action: String, seconds: Int, which: String, minutes: Int, times: Int = 1): Out {
        if (action == "stop_after") return sleepAfter(minutes)
        val what = which.ifEmpty { about(Kit.heard) }                          // the song is wound and not the film that is running on the television
        if (action == "whats_playing") return playing(what)
        // "stop" with a clip in front of him means the clip, not the song that has been waiting since this morning
        val c = player(what)?.takeUnless { what.isEmpty() && clip() && it.packageName !in stage && !busy(it) }
        if (c == null) {
            if (clip()) return onClip(action)
            if (what == "video" && JarvisNotifications.self != null) return fail("No video is playing on this phone. If it is on the television, use the tv tool.")
            // without a look at the players only the buttons of a headset are left
            key(
                when (action) {
                    "play" -> KeyEvent.KEYCODE_MEDIA_PLAY; "pause" -> KeyEvent.KEYCODE_MEDIA_PAUSE; "stop" -> KeyEvent.KEYCODE_MEDIA_STOP; "next" -> KeyEvent.KEYCODE_MEDIA_NEXT
                    "previous", "restart" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS; "forward" -> KeyEvent.KEYCODE_MEDIA_FAST_FORWARD; "rewind" -> KeyEvent.KEYCODE_MEDIA_REWIND
                    else -> return fail("No player is open, or Jarvis may not see it because access to notifications is off.")
                }
            )
            return if (action == "pause" || action == "stop") ok("Done.", "") else Out(true, "Done.", "", end = true)
        }
        val t = c.transportControls
        val pos = position(c)
        val long = c.metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L
        val on = c.packageName in stage || busy(c)
        fun jump(to: Long): Out {
            if ((c.playbackState?.actions ?: 0L) and PlaybackState.ACTION_SEEK_TO == 0L) {
                if (to > 0) return fail("${names[c.packageName] ?: "This player"} does not let anybody wind this one; free accounts and advertisements are often locked.")
                if (pos > 3000) t.skipToPrevious()                          // which in the middle of a song means its beginning
                if (!on) t.play()
                return Out(true, "From the beginning.", "", end = true)
            }
            val x = maxOf(0L, if (long > 1000) minOf(to, long - 1000) else to)
            t.seekTo(x)
            if (!on) t.play()
            JLog.i("music", "${names[c.packageName] ?: c.packageName}: from ${clock(pos)} to ${clock(x)}")
            return Out(true, "Now at ${clock(x)}${if (long > 0) " of ${clock(long)}" else ""}: ${title(c)}.", "", end = true)
        }
        return when (action) {
            "play" -> { t.play(); Out(true, "Playing ${title(c)}.", "", end = true) }
            "pause", "stop" -> { t.pause(); keepQuiet(c.packageName); ok("Paused ${title(c).ifEmpty { names[c.packageName] ?: "it" }}.", "") }
            "next" -> { repeat(times) { if (it > 0) delay(450); t.skipToNext() }; if (!on) t.play(); Out(true, if (times == 1) "Next one." else "Skipped $times.", "", end = true) }
            "previous" -> {
                if (pos > 3000) { t.seekTo(0); delay(350) }                 // otherwise it would only go back to the beginning of this one
                repeat(times) { if (it > 0) delay(450); t.skipToPrevious() }
                if (!on) t.play()
                Out(true, "The one before.", "", end = true)
            }
            "restart" -> jump(0)
            "seek_to" -> jump(seconds * 1000L)
            "forward" -> jump(pos + seconds * 1000L)
            "rewind" -> jump(pos - seconds * 1000L)
            else -> extra(c, action)
        }
    }

    // ------------------------------------------------------------------ clips that show nobody a player

    private val clipApps get() = setOf(real(YT), "com.zhiliaoapp.musically", "com.instagram.android", "com.facebook.katana", "com.google.android.apps.photos", "com.sec.android.gallery3d") + browsers

    /** Something of that kind is in front of him, and nobody has told the phone that it is playing. */
    private fun clip(): Boolean {
        val a = JarvisAccessibility.self?.app() ?: return false
        return a in clipApps && sessions().none { it.packageName == a } && (a == real(YT) || Bus.musicWasOn)
    }

    /**
     * YouTube often shows the phone no player that one could speak to. But like everybody else it gives way to whoever takes over the sound
     * for good, and whoever has given way for good does not begin again by himself.
     */
    private suspend fun takeOver(): Boolean {
        val f = android.media.AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setOnAudioFocusChangeListener { }
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()).build()
        val ok = am.requestAudioFocus(f) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        delay(300)
        am.abandonAudioFocusRequest(f)
        return ok
    }

    private suspend fun onClip(action: String): Out {
        val h = JarvisAccessibility.self ?: return fail("The clip shows no player, and screen control is off.")
        val app = nice(h.app())
        if (action == "pause" || action == "stop") {
            val ok = takeOver()
            JLog.i("music", "a clip in $app without a player, ${if (ok) "taking over the sound" else "the phone will not let go of the sound"}")
            return if (ok) Out(true, "The clip in $app is paused.", "", end = action == "stop") else fail("The clip in $app would not stop. Its own button is on the screen.")
        }
        val want = when (action) {
            "play" -> listOf("play video", "play", "пускане", "пусни", "възпроизв", "resume", "продълж")
            "next" -> listOf("next video", "next", "следващ")
            "previous" -> listOf("previous", "предишн")
            else -> return fail("The clip in $app takes no such orders from outside. On its screen a double tap on the right or left side of the picture winds it ten seconds.")
        }
        fun button() = h.scan(170).firstOrNull { i -> i.kind == "button" && i.label.length < 60 && notPlay.none { i.label.lowercase().startsWith(it) } && want.any { i.label.lowercase().startsWith(it) } }
        Bus.mini.value = true
        val b = button() ?: run {                                            // its buttons only show themselves when the picture is touched
            val m = ctx.resources.displayMetrics
            val wide = m.widthPixels > m.heightPixels
            h.touch(m.widthPixels * .5f, m.heightPixels * (if (wide) .35f else .13f), 60)
            delay(450)
            button()
        } ?: return fail("The clip in $app is there, but its button is not to be seen. Look with read_screen.")
        h.tap(b)
        JLog.i("music", "pressed \"${b.label.take(24)}\" on the clip")
        return Out(true, "Done in $app.", "", end = true)
    }

    // ------------------------------------------------------------------ falling asleep to it

    const val NAP = "#music-off"

    fun sleepAfter(minutes: Int): Out {
        Reminders.all().filter { it.text == NAP }.forEach { Reminders.remove(it.id) }
        if (minutes <= 0) return ok("The timer is off; it plays until he stops it.", "It will play on, sir.")
        val end = java.time.LocalDateTime.now().plusMinutes(minutes.toLong())
        Reminders.add(NAP, end, "none", true)
        val at = end.format(DateTimeFormatter.ofPattern("HH:mm"))
        Bus.card.value = Card.Figure("Музиката спира сама", at, "след $minutes мин, с постепенно затихване")
        return Out(true, "Everything that is playing will fade out at $at.", "I shall turn it off in ${if (minutes == 60) "an hour" else "$minutes minutes"}, sir. Sleep well.", end = true)
    }

    /** Softer and softer, then silence; in the morning the volume is where it was. */
    suspend fun fade() {
        val l = sessions().filter { busy(it) }
        JLog.i("music", "time to be quiet, ${l.size} playing")
        if (l.isEmpty()) return
        val was = am.getStreamVolume(AudioManager.STREAM_MUSIC)
        if (am.isMusicActive) for (v in was - 1 downTo 1) { runCatching { am.setStreamVolume(AudioManager.STREAM_MUSIC, v, 0) }; delay(1500) }
        sessions().filter { busy(it) }.forEach { it.transportControls.pause() }
        delay(1200)
        runCatching { am.setStreamVolume(AudioManager.STREAM_MUSIC, was, 0) }
    }

    private fun playing(what: String): Out {
        val c = player(what) ?: return ok(if (JarvisNotifications.self == null) "Access to notifications is off, so Jarvis cannot see the player." else "Nothing is playing.")
        val app = Apps.byPackage(c.packageName)?.label ?: c.packageName
        val pic = runCatching { c.metadata?.let { it.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) ?: it.getBitmap(MediaMetadata.METADATA_KEY_ART) } }.getOrNull()
        Bus.card.value = Card.Tune(title(c), artist(c), "", names[c.packageName] ?: app, pic)
        val line = "This is ${title(c)}${artist(c).let { if (it.isEmpty()) "" else " by $it" }}, sir."
        return if (title(c).isEmpty()) ok("$app is playing something without a name.") else ok(now().orEmpty(), line)
    }

    fun now(): String? = player()?.takeIf { title(it).isNotEmpty() }?.let {
        "${title(it)} by ${artist(it).ifEmpty { "unknown" }} (${if (busy(it) || it.packageName in stage) "playing" else "paused"})"
    }

    /** A player that fell silent when its screen was put away is told to go on. */
    fun goOn() {
        val c = sessions().firstOrNull { it.packageName == real(Prefs.lastMusicApp) } ?: return
        if (!busy(c)) { JLog.i("music", "it stopped when its screen went away, going on"); c.transportControls.play() }
    }

    /** Remembers which player he uses himself, so that "play something" goes to the right one. */
    fun learn() {
        val p = sessions().firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING }?.packageName ?: return
        if (p in setOf(YTM, SPOTIFY) && p != Prefs.lastMusicApp) {
            Prefs.lastMusicApp = p
            JLog.i("music", "he listens on ${names[p]}")
        }
    }

    /** "What is this song?" about whatever is sounding in the room. */
    fun listenToRoom(): Out {
        val google = Intent("com.google.android.googlequicksearchbox.MUSIC_SEARCH").setPackage("com.google.android.googlequicksearchbox")
        if (google.resolveActivity(ctx.packageManager) != null && Apps.start(google)) return Out(true, "Google is listening to the room.", "Let us have a listen, sir.", end = true)
        val shazam = Apps.find("Shazam").firstOrNull { it.second > .9 }?.first
        if (shazam != null && Apps.launch(shazam)) return Out(true, "Shazam is open.", "Shazam will know, sir.", end = true)
        return fail("Neither the Google app's song search nor Shazam is available on this phone.")
    }
}
