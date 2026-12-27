package bg.gerdjika.jarvis.tools

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.graphics.drawable.Icon
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.MediaPlayer
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.Uri
import android.os.PowerManager
import android.security.NetworkSecurityPolicy
import bg.gerdjika.jarvis.App
import bg.gerdjika.jarvis.R
import bg.gerdjika.jarvis.core.Bus
import bg.gerdjika.jarvis.core.Card
import bg.gerdjika.jarvis.core.JLog
import bg.gerdjika.jarvis.core.Lines
import bg.gerdjika.jarvis.core.Prefs
import bg.gerdjika.jarvis.core.Words
import bg.gerdjika.jarvis.service.JarvisService
import bg.gerdjika.jarvis.ui.MainActivity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import java.io.File

/** Live radio from the open directory of the world's stations: no app, no account, and it plays on with the screen off. */
object Radio {
    class Station(val name: String, val url: String, val tags: String, val icon: String, val country: String, val codec: String, val rate: Int)

    @Volatile var now: Station? = null
        private set
    private var player: MediaPlayer? = null
    private var session: MediaSession? = null
    private var focus: AudioFocusRequest? = null
    private var held = false
    private var found: List<Station> = emptyList()
    private val main = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val ctx get() = Kit.ctx
    private val am get() = ctx.getSystemService(AudioManager::class.java)

    // ------------------------------------------------------------------ the directory

    private suspend fun ask(path: String): List<Station> {
        for (h in listOf("de1", "at1", "fi1", "de2")) {
            val a = runCatching { withTimeoutOrNull(6000) { JSONArray(World.get("https://$h.api.radio-browser.info/json/stations/$path")) } }.onFailure { JLog.w("radio", h, it) }.getOrNull() ?: continue
            return read(a)
        }
        return emptyList()
    }

    private fun read(a: JSONArray) = (0 until a.length()).map { a.getJSONObject(it) }.map {
        Station(it.optString("name").trim(), it.optString("url_resolved").ifEmpty { it.optString("url") }, it.optString("tags"), it.optString("favicon"), it.optString("countrycode"), it.optString("codec").uppercase(), it.optInt("bitrate"))
    }.filter { it.name.isNotEmpty() && usable(it) }

    /** Plain connections are only allowed to the few Bulgarian broadcasters that offer nothing else. */
    private fun usable(s: Station): Boolean {
        val u = Uri.parse(s.url)
        val open = u.scheme == "https" || runCatching { NetworkSecurityPolicy.getInstance().isCleartextTrafficPermitted(u.host.orEmpty()) }.getOrDefault(false)
        return open && s.codec !in setOf("FLAC", "UNKNOWN") && s.rate < 400
    }

    private val file get() = File(ctx.filesDir, "radio.json")

    /** The Bulgarian ones are kept for a week, so that "play BG Radio" does not have to ask anybody. */
    private suspend fun ours(): List<Station> {
        if (file.exists() && System.currentTimeMillis() - file.lastModified() < 7 * 86_400_000L) runCatching { read(JSONArray(file.readText())) }.getOrNull()?.takeIf { it.isNotEmpty() }?.let { return it }
        for (h in listOf("de1", "at1", "fi1", "de2")) {
            val t = runCatching { withTimeoutOrNull(7000) { World.get("https://$h.api.radio-browser.info/json/stations/bycountrycodeexact/BG?hidebroken=true&order=clickcount&reverse=true&limit=300") } }.getOrNull() ?: continue
            val l = runCatching { read(JSONArray(t)) }.getOrDefault(emptyList())
            if (l.isNotEmpty()) { runCatching { file.writeText(t) }; return l }
        }
        return runCatching { read(JSONArray(file.readText())) }.getOrDefault(emptyList())
    }

    /** "Радио Енерджи" and "Energy NRJ Bulgaria" are the same thing. */
    fun core(n: String): String = Words.norm(n).replace(Regex("\\b(radio|bulgaria|balgaria|bg|nrzh|fm|the|only|ogg|aak|hq)\\b"), " ").replace(Regex("\\s+"), " ").trim().ifEmpty { Words.norm(n) }

    private fun better(s: Station) = (if (s.codec.startsWith("MP3") || s.codec.startsWith("AAC")) 0 else 40) + (if (s.url.startsWith("https")) 0 else 8) + (if (".m3u8" in s.url) 6 else 0) + (if (s.rate in 64..192) 0 else 5)

    private suspend fun find(q: String): List<Station> {
        val l = ours()
        if (q.isBlank()) return l.filter { it.name == Prefs.radio } + l.filter { Words.score("BG Radio", it.name) > .95 }.sortedBy { better(it) } + l.take(8)
        val want = core(q)
        val exact = l.map { s -> s to maxOf(Words.score(want, core(s.name)), Words.score(q, s.name) * .98) }.filter { it.second > .8 }
        if (exact.isNotEmpty()) {
            // several entries of one station: the plainest name first, then the stream that suits a phone
            val top = exact.maxOf { it.second }
            return exact.filter { it.second > top - .03 }.sortedWith(compareBy({ core(it.first.name).length }, { better(it.first) })).map { it.first }
        }
        val e = Uri.encode(q)
        return ask("search?name=$e&hidebroken=true&order=clickcount&reverse=true&limit=15").ifEmpty { ask("search?tag=${Uri.encode(q.lowercase())}&hidebroken=true&order=clickcount&reverse=true&limit=15") }
    }

    // ------------------------------------------------------------------ playing

    private suspend fun start(s: Station): Boolean = withContext(Dispatchers.Main) {
        quit()
        val p = MediaPlayer()
        val ready = CompletableDeferred<Boolean>()
        val sound = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
        try {
            p.setAudioAttributes(sound)
            p.setWakeMode(ctx, PowerManager.PARTIAL_WAKE_LOCK)
            p.setOnPreparedListener { ready.complete(true) }
            p.setOnErrorListener { _, w, x ->
                JLog.w("radio", "error $w $x")
                if (!ready.complete(false) && now === s) again(s)
                true
            }
            p.setOnCompletionListener { if (now === s) again(s) }
            p.setDataSource(ctx, Uri.parse(s.url), mapOf("User-Agent" to "Jarvis-Android/1.0 (radio)", "Icy-MetaData" to "0"))
            p.prepareAsync()
        } catch (e: Exception) {
            JLog.w("radio", "source", e)
            ready.complete(false)
        }
        if (withTimeoutOrNull(11_000) { ready.await() } != true) {
            runCatching { p.release() }
            return@withContext false
        }
        val f = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(sound).setOnAudioFocusChangeListener { c ->
            when (c) {
                AudioManager.AUDIOFOCUS_LOSS -> stop()
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> { held = true; runCatching { player?.pause() }; tell(PlaybackState.STATE_PAUSED) }
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> runCatching { player?.setVolume(.22f, .22f) }
                AudioManager.AUDIOFOCUS_GAIN -> {
                    runCatching { player?.setVolume(1f, 1f); if (held) player?.start() }
                    held = false
                    tell(PlaybackState.STATE_PLAYING)
                }
            }
        }.build()
        am.requestAudioFocus(f)
        focus = f
        player = p
        now = s
        p.start()
        session = MediaSession(ctx, "Jarvis radio").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPause() = stop()
                override fun onStop() = stop()
                override fun onPlay() { runCatching { player?.start() }; tell(PlaybackState.STATE_PLAYING) }
                override fun onSkipToNext() { main.launch { next() } }
            })
            setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, s.name).putString(MediaMetadata.METADATA_KEY_ARTIST, "Радио").build())
            isActive = true
        }
        tell(PlaybackState.STATE_PLAYING)
        notice(s)
        Prefs.radio = s.name
        JLog.i("radio", "playing ${s.name}, ${s.codec} ${s.rate}")
        true
    }

    private fun tell(state: Int) {
        session?.setPlaybackState(
            PlaybackState.Builder().setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_STOP or PlaybackState.ACTION_SKIP_TO_NEXT)
                .setState(state, PlaybackState.PLAYBACK_POSITION_UNKNOWN, if (state == PlaybackState.STATE_PLAYING) 1f else 0f).build()
        )
    }

    private var tries = 0

    /** Streams break off; three polite attempts, then silence. */
    private fun again(s: Station) {
        if (tries++ > 2) return stop()
        main.launch {
            delay(1800)
            if (now === s && start(s)) tries = 0 else if (now === s) stop()
        }
    }

    private fun notice(s: Station) {
        val open = PendingIntent.getActivity(ctx, 41, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val off = PendingIntent.getService(ctx, 42, Intent(ctx, JarvisService::class.java).setAction(JarvisService.RADIO_OFF), PendingIntent.FLAG_IMMUTABLE)
        ctx.getSystemService(NotificationManager::class.java).notify(
            40, Notification.Builder(ctx, App.CH_LISTEN).setSmallIcon(R.drawable.ic_orb).setContentTitle(s.name).setContentText("Радио").setContentIntent(open).setOngoing(true).setShowWhen(false)
                .setStyle(Notification.MediaStyle().setMediaSession(session!!.sessionToken).setShowActionsInCompactView(0))
                .addAction(Notification.Action.Builder(Icon.createWithResource(ctx, android.R.drawable.ic_media_pause), "Спри", off).build()).build()
        )
    }

    private fun quit() {
        now = null
        held = false
        player?.runCatching { setOnCompletionListener(null); setOnErrorListener(null); stop() }
        player?.runCatching { release() }
        player = null
        session?.runCatching { isActive = false; release() }
        session = null
        focus?.let { am.abandonAudioFocusRequest(it) }
        focus = null
        ctx.getSystemService(NotificationManager::class.java).cancel(40)
    }

    fun stop() {
        if (now != null) JLog.i("radio", "off")
        main.launch { quit() }
    }

    suspend fun next(): Station? {
        val i = found.indexOfFirst { it.url == now?.url }
        for (s in (found.drop(i + 1) + found.take(maxOf(0, i))).distinctBy { core(it.name) }.filter { it.name != now?.name }.take(4)) if (start(s)) return s
        return null
    }

    suspend fun run(action: String, q: String): Out {
        when (action) {
            "stop" -> return if (now == null) ok("The radio was not on.", "The radio is not on, sir.") else { stop(); ok("The radio is off.", "") }
            "next" -> return next()?.let { show(it); Out(true, "Now on: ${it.name}.", Lines.named(it.name.take(40)), end = true) } ?: fail("There is no other station in this list.")
        }
        val l = find(q)
        if (l.isEmpty()) return fail(if (q.isBlank()) "The list of stations did not load; there may be no network." else "No station called \"$q\" was found that this phone can play.")
        found = l
        show(l[0])
        val told = Kit.tell(Lines.named(l[0].name.take(40)))
        for (s in l.take(4)) {
            if (start(s)) {
                if (s !== l[0]) show(s)
                return Out(true, "Now on: ${s.name} (${s.country}).", if (told) "" else "On the air, sir.", end = true)
            }
        }
        return fail("${l[0].name} is not answering at the moment.")
    }

    private fun show(s: Station) { Bus.card.value = Card.Tune(s.name, "Радио", s.icon, "Джарвис") }
}

val radioTools = listOf(
    Tool(
        "radio", "Live radio stations without any app or account: the Bulgarian ones by name (БГ Радио, Energy, Radio 1, Fresh, Витоша, Хоризонт), thousands of others by name or genre. To stop it later: action stop, or media.",
        schema(str("action", "What", true, listOf("play", "stop", "next")), str("station", "Its name as the station writes it, or a genre in English such as jazz, lounge, rock; empty for the usual one"), ALSO)
    ) { a -> Radio.run(a.s("action"), a.s("station")) },
)
