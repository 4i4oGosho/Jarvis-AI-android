package bg.gerdjika.jarvis.tools

import android.app.SearchManager
import android.content.ComponentName
import android.content.Intent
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
import bg.gerdjika.jarvis.brain.Gemini
import bg.gerdjika.jarvis.core.Bus
import bg.gerdjika.jarvis.core.Card
import bg.gerdjika.jarvis.core.JLog
import bg.gerdjika.jarvis.core.Prefs
import bg.gerdjika.jarvis.core.Words
import bg.gerdjika.jarvis.service.JarvisAccessibility
import bg.gerdjika.jarvis.service.JarvisNotifications
import kotlinx.coroutines.delay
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

    class Track(val id: String, val title: String, val artist: String, val art: String, val list: String = "")

    private val ctx get() = Kit.ctx
    private val am get() = ctx.getSystemService(AudioManager::class.java)

    /** The test phone has no Google account, so there a stand-in takes the place of the real player. */
    private fun real(p: String) = if (BuildConfig.QA && Prefs.qaStub && p == YTM) "bg.gerdjika.stub.music" else p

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
    fun parse(j: JSONObject): List<Track> = dig(j, "musicResponsiveListItemRenderer").mapNotNull { x ->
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
    }.take(10).toList()

    private suspend fun search(q: String, filter: String) = parse(music("search", JSONObject().put("query", q).put("params", filters[filter])))

    private suspend fun first(list: String): String? =
        dig(music("next", JSONObject().put("playlistId", list)), "playlistPanelVideoRenderer").map { (it as JSONObject).optString("videoId") }.firstOrNull { it.isNotEmpty() }

    /** The search is usually right about what comes first; it is overruled only when another result fits the words far better. */
    fun choose(q: String, l: List<Track>): Track? {
        val a = l.firstOrNull() ?: return null
        fun fit(t: Track) = maxOf(Words.score(q, "${t.title} ${t.artist}"), Words.score(q, t.title))
        if (fit(a) >= .6) return a
        return l.take(5).maxBy { fit(it) }.takeIf { fit(it) > .82 } ?: a
    }

    suspend fun find(q: String, kind: String): Track? = when (kind) {
        "album", "playlist" -> {
            val l = search(q, kind).ifEmpty { if (kind == "playlist") search(q, "shared") else emptyList() }
            choose(q, l)?.let { t -> first(t.list)?.let { Track(it, t.title, t.artist, t.art, t.list) } } ?: choose(q, search(q, "song"))
        }
        "video" -> video(q)
        else -> choose(q, search(q, "song")) ?: choose(q, search(q, "video"))
    }

    /** Anything on YouTube, not only music. */
    private suspend fun video(q: String): Track? {
        val j = post("www.youtube.com", "search", "WEB", "2.DAY.00.00", JSONObject().put("query", q).put("params", "EgIQAQ%3D%3D"))
        val r = dig(j, "videoRenderer").firstOrNull() as? JSONObject ?: return null
        val id = r.optString("videoId")
        return if (id.isEmpty()) null else Track(id, runs(r.optJSONObject("title")), runs(r.optJSONObject("ownerText")), "https://i.ytimg.com/vi/$id/hqdefault.jpg")
    }

    // ------------------------------------------------------------------ what is playing

    fun sessions(): List<MediaController> = runCatching {
        ctx.getSystemService(MediaSessionManager::class.java).getActiveSessions(ComponentName(ctx, JarvisNotifications::class.java))
    }.getOrDefault(emptyList())

    private fun title(c: MediaController?): String = c?.metadata?.let { it.getString(MediaMetadata.METADATA_KEY_TITLE) ?: it.description?.title?.toString() }.orEmpty()
    private fun artist(c: MediaController?): String = c?.metadata?.let { it.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: it.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST) }.orEmpty()

    /** Music from anybody but Jarvis himself, for phones where he may not look at the players. */
    private fun audible() = am.activePlaybackConfigurations.any { it.audioAttributes.contentType != AudioAttributes.CONTENT_TYPE_SPEECH && it.audioAttributes.usage in setOf(AudioAttributes.USAGE_MEDIA, AudioAttributes.USAGE_UNKNOWN) }

    /** Waits until [pkg] can really be heard. A player that has the song but waits is told to go on. */
    private suspend fun sounding(pkg: String, ms: Long, before: String, want: Track?): Boolean {
        val end = System.currentTimeMillis() + ms
        var idle = 0L
        var nudged = 0L
        while (System.currentTimeMillis() < end) {
            val now = System.currentTimeMillis()
            if (JarvisNotifications.self == null) {
                if (audible()) return true
            } else {
                val c = sessions().firstOrNull { it.packageName == pkg }
                val t = title(c)
                val right = t.isNotEmpty() && (t != before || want != null && Words.score(want.title, t) > .55) || t.isEmpty() && audible()
                when (c?.playbackState?.state) {
                    PlaybackState.STATE_PLAYING -> if (right) return true
                    PlaybackState.STATE_PAUSED, PlaybackState.STATE_STOPPED, PlaybackState.STATE_NONE -> {
                        if (idle == 0L) idle = now
                        if (right && now - idle > 1400 && now - nudged > 2500) {
                            nudged = now
                            JLog.i("music", "has the song but is waiting, pressing play")
                            c.transportControls.play()
                        }
                    }
                    else -> idle = 0
                }
            }
            delay(200)
        }
        return false
    }

    private val playWords = listOf("Play", "Пусни", "Пускане", "Възпроизвеждане", "Възпроизвеждай", "Възпроизведи", "Play video", "Play music", "Shuffle play", "Пускане на видеоклипа")

    private suspend fun pressPlay(): Boolean {
        val h = JarvisAccessibility.self ?: return false
        val b = h.scan(170).firstOrNull { i -> i.kind != "text" && playWords.any { w -> i.label.equals(w, true) || i.label.startsWith("$w,", true) || i.label.startsWith("$w ", true) && i.label.length < 60 } } ?: return false
        JLog.i("music", "pressing \"${b.label.take(30)}\"")
        return h.tap(b)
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
        val a = Words.latin(t.artist)
        val n = Words.latin(t.title.replace(Regex("\\s*[(\\[][^)\\]]*[)\\]]"), "").trim().ifEmpty { t.title }).take(60)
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
            "playlist" -> "$n, sir."
            "album" -> "The album $n by $a, sir."
            else -> if (a.isEmpty()) "$n, sir." else listOf("$n by $a, sir.", "$n, $a. Coming right up, sir.", "$n by $a. A fine choice, sir.").random()
        }
    }

    /** "Play some music": first whatever was playing last, then a mix that the player makes for him. */
    private suspend fun anything(app: String): Out {
        val order = order(app)
        val told = Kit.tell(listOf("Some music, sir.", "Certainly, sir. Let us see what there is.", "Music it is, sir.").random())
        for (c in sessions().filter { c -> title(c).isNotEmpty() && (order.any { real(it) == c.packageName }) }.sortedBy { c -> order.indexOfFirst { real(it) == c.packageName } }) {
            c.transportControls.play()
            if (sounding(c.packageName, 3500, "", null)) return done(c.packageName, title(c), told)
        }
        for (p in order) {
            val was = title(sessions().firstOrNull { it.packageName == real(p) })
            val opened = when (p) {
                SPOTIFY -> Apps.start(Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).setPackage(SPOTIFY).putExtra(SearchManager.QUERY, "").putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*"))
                YTM -> Apps.view("https://music.youtube.com/watch?list=RDTMAK5uy_kset8DisdE7LSD4TNjEVvrKRTmG7a56sY", real(YTM))        // "My Supermix"
                else -> false
            }
            if (!opened) continue
            unlocked()
            if (sounding(real(p), 8000, was, null) || pressPlay() && sounding(real(p), 5000, was, null)) return done(p, title(sessions().firstOrNull { it.packageName == real(p) }).ifEmpty { "a mix" }, told)
        }
        return play("top hits playlist", "playlist", app)
    }

    suspend fun play(q: String, kind: String, app: String): Out {
        if (q.isBlank()) return anything(app)
        val t0 = System.currentTimeMillis()
        val order = if (kind == "video" && app == "auto") listOf(YT, YTM).filter { Apps.has(real(it)) } else order(app)
        val t = withTimeoutOrNull(7000) { runCatching { find(q, kind) }.onFailure { JLog.w("music", "search", it) }.getOrNull() }
        JLog.i("music", "${if (t == null) "nothing found" else "found it"} in ${System.currentTimeMillis() - t0} ms, players: ${order.joinToString { names[it] ?: it }}")
        if (t != null) Bus.card.value = Card.Tune(t.title, t.artist, t.art, names[order.firstOrNull()] ?: "")
        val told = Kit.tell(if (t != null) line(t, kind) else "One moment, sir.")
        val what = if (t == null) q else listOf(t.title, t.artist).filter { it.isNotEmpty() }.joinToString(" by ")

        if (Apps.locked()) {
            // a player that is already awake can be told without unlocking anything
            for (c in sessions().filter { c -> order.any { real(it) == c.packageName } }) {
                val was = title(c)
                c.transportControls.playFromSearch(if (t != null) "${t.title} ${t.artist}" else q, Bundle())
                if (sounding(c.packageName, 4000, was, t)) return done(c.packageName, what, told)
            }
            Kit.tell("You will have to unlock the phone for that, sir.")
        }
        for ((n, p) in order.withIndex()) {
            val was = title(sessions().firstOrNull { it.packageName == real(p) })
            val ok = when (p) {
                SPOTIFY -> spotify(q, t, kind, was)
                YT -> youtube(q, t, kind, was)
                else -> youtubeMusic(t, q, was)
            }
            if (ok) {
                val other = if (p == SPOTIFY && t != null && kind == "song") substitute(t) else null
                if (other == null) return done(p, what, told)
                JLog.i("music", "Spotify has put on something else")
                if (app != "auto" || n + 1 >= order.size) return done(p, other, false).let { Out(true, "${it.data} It is not the song he asked for: Spotify chose it. Free accounts cannot always pick.", "Spotify insists on ${Words.latin(other)} instead, sir.", end = true) }
                sessions().firstOrNull { it.packageName == p }?.transportControls?.pause()
            }
            JLog.i("music", "${names[p]} did not start")
            if (n + 1 < order.size) {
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

    /** Spotify sometimes plays what it likes. Null when it is the right song, or an advertisement before it. */
    private suspend fun substitute(t: Track): String? {
        delay(600)
        val c = sessions().firstOrNull { it.packageName == SPOTIFY } ?: return null
        val n = title(c)
        if (n.isEmpty() || Regex("advert|spotify|реклам", RegexOption.IGNORE_CASE).containsMatchIn("$n ${artist(c)}")) return null
        return if (maxOf(Words.score(t.title, n), Words.score(n, t.title)) < .5) listOf(n, artist(c)).filter { it.isNotEmpty() }.joinToString(" by ") else null
    }

    private fun done(pkg: String, what: String, told: Boolean): Out {
        Prefs.lastMusicApp = names.keys.firstOrNull { real(it) == pkg } ?: pkg
        JLog.i("music", "playing")
        return Out(true, "Now playing: $what (${names[pkg] ?: pkg}).", if (told) "" else "Playing, sir.", end = true)
    }

    private suspend fun youtubeMusic(t: Track?, q: String, was: String): Boolean {
        val p = real(YTM)
        val u = if (t == null) "https://music.youtube.com/search?q=" + Uri.encode(q)
        else "https://music.youtube.com/watch?v=${t.id}" + if (t.list.isEmpty()) "" else "&list=${t.list}"
        if (!Apps.view(u, p)) return false
        unlocked()
        if (sounding(p, if (t == null) 3500 else 9000, was, t)) return true
        return pressPlay() && sounding(p, 5000, was, t)
    }

    private suspend fun youtube(q: String, t: Track?, kind: String, was: String): Boolean {
        // a song found on YouTube Music has a still picture there; on YouTube itself people expect the video
        val v = if (kind == "video") t else withTimeoutOrNull(5000) { runCatching { video(if (t == null) q else "${t.artist} ${t.title}") }.getOrNull() } ?: t
        if (v == null) return false
        if (!Apps.view("https://www.youtube.com/watch?v=${v.id}" + if (v.list.isEmpty()) "" else "&list=${v.list}", YT)) return false
        unlocked()
        if (sounding(YT, 9000, was, v)) return true
        return pressPlay() && sounding(YT, 5000, was, v)
    }

    private suspend fun spotify(q: String, t: Track?, kind: String, was: String): Boolean {
        val words = if (t != null && kind != "playlist") "${t.title} ${t.artist}".trim() else q
        sessions().firstOrNull { it.packageName == SPOTIFY }?.let {
            it.transportControls.playFromSearch(words, Bundle())
            if (sounding(SPOTIFY, 3000, was, t)) return true
        }
        val i = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).setPackage(SPOTIFY).putExtra(SearchManager.QUERY, words)
            .putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*")
        if (!Apps.start(i) && !Apps.view("spotify:search:" + Uri.encode(words), SPOTIFY)) return false
        unlocked()
        if (sounding(SPOTIFY, 3500, was, t)) return true
        // it has only searched: pick the right line and press it
        val h = JarvisAccessibility.self ?: return false
        repeat(2) { n ->
            if (n == 1) {
                if (!Apps.view("spotify:search:" + Uri.encode(words), SPOTIFY)) return false
                delay(2500)
            }
            val hit = pick(h, words, t)
            if (hit != null) {
                JLog.i("music", "pressing a search result")
                h.tap(hit)
                if (sounding(SPOTIFY, 5000, was, t)) return true
                if (pressPlay() && sounding(SPOTIFY, 5000, was, t)) return true
            }
        }
        return false
    }

    private val songWords = listOf("song", "песен", "песня", "track")
    private val otherWords = listOf("album", "албум", "playlist", "плейлист", "artist", "изпълнител", "podcast", "подкаст", "single", "сингъл", "radio", "радио", "video", "видео", "episode", "епизод", "profile", "профил")

    /** The search result that is the song itself and not an album, an artist or a playlist with the same name. */
    private fun pick(h: JarvisAccessibility, words: String, t: Track?): JarvisAccessibility.Item? =
        h.scan(170).filter { it.kind == "button" && it.label.length in 3..160 }.map { i ->
            val l = i.label.lowercase()
            val s = maxOf(Words.score(words, i.label), if (t == null) 0.0 else Words.score(t.title, i.label) * .9) +
                (if (songWords.any { it in l }) .25 else 0.0) - (if (otherWords.any { it in l }) .3 else 0.0)
            i to s
        }.filter { it.second > .62 }.maxByOrNull { it.second }?.first

    /** Gives him the time to put his finger on the sensor. */
    private suspend fun unlocked() {
        for (i in 0 until 60) {
            if (!Apps.locked()) return
            delay(300)
        }
    }

    // ------------------------------------------------------------------ the buttons on the player

    private fun key(code: Int) {
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
    }

    private fun player() = sessions().let { l -> l.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING } ?: l.firstOrNull { it.metadata != null } }

    fun control(action: String, seconds: Int): Out {
        val c = player()
        val pos = c?.playbackState?.position ?: 0L
        // while the conversation lasts the player is held back, so these end it at once
        when (action) {
            "whats_playing" -> return playing()
            "play" -> key(KeyEvent.KEYCODE_MEDIA_PLAY)
            "pause" -> { c?.transportControls?.pause(); key(KeyEvent.KEYCODE_MEDIA_PAUSE); return ok("Paused.", "") }
            "stop" -> { c?.transportControls?.pause(); key(KeyEvent.KEYCODE_MEDIA_STOP); return ok("Stopped.", "") }
            "next" -> key(KeyEvent.KEYCODE_MEDIA_NEXT)
            "previous" -> key(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
            "restart" -> c?.transportControls?.seekTo(0) ?: key(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
            "forward" -> c?.transportControls?.seekTo(pos + seconds * 1000L) ?: key(KeyEvent.KEYCODE_MEDIA_FAST_FORWARD)
            else -> c?.transportControls?.seekTo(maxOf(0, pos - seconds * 1000L)) ?: key(KeyEvent.KEYCODE_MEDIA_REWIND)
        }
        return Out(true, "Done.", "", end = true)
    }

    private fun playing(): Out {
        val c = player() ?: return ok(if (JarvisNotifications.self == null) "Access to notifications is off, so Jarvis cannot see the player." else "Nothing is playing.")
        val app = Apps.byPackage(c.packageName)?.label ?: c.packageName
        val pic = runCatching { c.metadata?.let { it.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) ?: it.getBitmap(MediaMetadata.METADATA_KEY_ART) } }.getOrNull()
        Bus.card.value = Card.Tune(title(c), artist(c), "", names[c.packageName] ?: app, pic)
        val line = "This is ${Words.latin(title(c))}${artist(c).let { if (it.isEmpty()) "" else " by ${Words.latin(it)}" }}, sir."
        return if (title(c).isEmpty()) ok("$app is playing something without a name.") else ok(now().orEmpty(), line)
    }

    fun now(): String? = player()?.takeIf { title(it).isNotEmpty() }?.let {
        "${title(it)} by ${artist(it).ifEmpty { "unknown" }} (${if (it.playbackState?.state == PlaybackState.STATE_PLAYING || Bus.musicWasOn) "playing" else "paused"})"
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
