package bg.gerdjika.jarvis.tools

import android.content.Intent
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import bg.gerdjika.jarvis.core.Bus
import bg.gerdjika.jarvis.core.JLog
import bg.gerdjika.jarvis.core.Words
import bg.gerdjika.jarvis.ui.JukeboxActivity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * A song on a locked phone, when no player behind the lock screen does as it is told. It is the player that YouTube itself gives to other
 * people's pages, in a window of his own above the lock screen. It stays theirs from edge to edge: nothing lies on top of it, nothing is taken
 * out of it, and it plays only for as long as it can be seen. When the screen goes dark or he goes somewhere else, it falls silent; that is
 * what YouTube asks of everybody who borrows it. Everything here happens on the main thread.
 */
object Jukebox {
    /** What is on: whether it can be heard, how far it has got and how long it is, in seconds, and whether another one follows. */
    class On(val track: Music.Track, val plays: Boolean, val at: Int, val long: Int, val next: Boolean)

    /** What the player says about itself, several times a second. [state] as YouTube numbers them: -1 not begun, 0 over, 1 plays, 2 waits, 3 loads, 5 ready. */
    class Word(val id: String, val ready: Boolean, val state: Int, val error: Int, val at: Int, val long: Int)

    val on = MutableStateFlow<On?>(null)
    @Volatile private var here: JukeboxActivity? = null
    /** Its window is in front of him. */
    val live: Boolean get() = here?.seen == true

    private var list: List<Music.Track> = emptyList()
    private var n = 0
    private var first: CompletableDeferred<Boolean>? = null
    private var spare: Deferred<List<Music.Track>>? = null
    /** He wants to hear it. */
    private var want = false
    /** The conversation in which he has asked for it is still going on; the music does not have to wait for that one, only for the next. */
    private var guest = false
    /** They are talking about something else, and it waits. */
    private var talking = false
    private var orderedAt = 0L
    private var since = 0L
    private var slips = 0
    /** The last thing the player has said, for the diary: when nothing is to be heard, it tells why. */
    private var word: Word? = null
    private var session: MediaSession? = null
    private var shown = ""
    private var shownAt = 0L
    private val ctx get() = Kit.ctx

    /**
     * Puts on the first of [l], and what it says is what is true: the song that can be heard, or null. [spare]: the same song from elsewhere,
     * for not every recording may be shown on other people's pages. [then]: what goes well after it, looked for while it plays.
     */
    suspend fun play(l: List<Music.Track>, spare: Deferred<List<Music.Track>>? = null, then: (suspend () -> List<Music.Track>)? = null): Music.Track? = withContext(Dispatchers.Main) {
        if (l.isEmpty()) return@withContext null
        Radio.stop()
        val w = CompletableDeferred<Boolean>()
        first?.complete(false)
        first = w
        list = l
        n = 0
        slips = 0
        this@Jukebox.spare = spare
        want = true
        talking = false
        guest = Bus.panel.value
        since = System.currentTimeMillis()
        orderedAt = since
        word = null
        val a = here
        if (a != null && a.seen) a.load(l[0].id)
        else runCatching { ctx.startActivity(Intent(ctx, JukeboxActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION).putExtra("id", l[0].id)) }
            .onFailure { JLog.w("jukebox", "opening", it); w.complete(false) }
        val ok = withTimeoutOrNull(16_000) { w.await() }
        if (first === w) first = null
        if (ok != true) {
            JLog.i("jukebox", if (ok == null) "nothing to be heard after 16 seconds, ${word?.let { if (it.ready) "the player is there, state ${it.state}" else "the player has not come" } ?: "the page has not come"}" else "it does not play here")
            if (first == null) close()
            return@withContext null
        }
        val got = list[n]
        list = if (l.size > 1) list else listOf(got).also { n = 0 }
        if (then != null) Kit.scope.launch(Dispatchers.Main) {
            val more = withContext(Dispatchers.IO) { runCatching { then() }.onFailure { JLog.w("jukebox", "what comes next", it) }.getOrDefault(emptyList()) }
            if (list.getOrNull(n) === got || got in list) { list = (list + more.filter { Words.norm(it.title) != Words.norm(got.title) }).distinctBy { it.id }; JLog.i("jukebox", "${list.size - n - 1} more to come") }
        }
        got
    }

    /** The window has come, or this phone has no such window. */
    internal fun came(a: JukeboxActivity?) {
        here = a
        if (a == null) first?.complete(false)
    }

    /** What the player has just said; and what follows from that. */
    internal fun tick(w: Word) {
        val t = list.getOrNull(n) ?: return
        val now = System.currentTimeMillis()
        word = w
        if (w.id != t.id) return
        // whoever speaks takes the sound for himself, and the player does not always come back by itself
        if (guest && !Bus.panel.value) { guest = false; orderedAt = now; if (want && w.state == 2) here?.go() }
        if (w.error != 0) return stumble(t, w.error)
        val begins = first?.isCompleted == false
        val plays = w.state == 1
        if (w.state == 0 && !begins) return follow()
        if (begins && plays) { JLog.i("jukebox", "it plays after ${now - since} ms"); slips = 0; first?.complete(true) }
        else if (begins && w.ready && w.state in setOf(-1, 2, 5) && now - orderedAt > 3500) { orderedAt = now; here?.go() }          // it is there and only has to be told once more
        when {
            Bus.panel.value && !guest -> { talking = true; if (plays) here?.pause() }
            talking -> { talking = false; orderedAt = now; if (want) here?.go() }
            begins || guest -> Unit
            !want && plays && now - orderedAt < 1500 -> here?.pause()
            now - orderedAt > 1500 && w.state in 1..2 -> want = plays         // his finger on the player itself counts as well
        }
        val x = On(t, plays || w.state == 3 && want, w.at, if (w.long > 0) w.long else on.value?.takeIf { it.track === t }?.long ?: 0, n + 1 < list.size)
        on.value = x
        tell(x)
    }

    /** Not every song may be shown on the pages of others, and now and then one has been taken away. */
    private fun stumble(t: Music.Track, e: Int) {
        JLog.i("jukebox", "error $e for number ${n + 1} of ${list.size}")
        val begins = first?.isCompleted == false
        if (e == NO_NET) { first?.complete(false); if (!begins) close(); return }
        if (n + 1 < list.size && slips++ < 5) return step(1)
        val s = spare
        spare = null
        if (!begins) return close()
        if (s == null) { first?.complete(false); return }
        Kit.scope.launch(Dispatchers.Main) {
            val more = withTimeoutOrNull(4000) { runCatching { s.await() }.getOrNull() }.orEmpty().filter { x -> list.none { it.id == x.id } }.take(4)
            if (list.getOrNull(n) !== t) return@launch
            if (more.isEmpty()) first?.complete(false) else { list = list + more; step(1) }
        }
    }

    private fun step(d: Int) {
        n = (n + d).coerceIn(0, list.size - 1)
        orderedAt = System.currentTimeMillis()
        want = true
        here?.load(list[n].id)
    }

    /** This one is over. */
    private fun follow() {
        if (n + 1 < list.size) { JLog.i("jukebox", "the next one"); step(1) } else { JLog.i("jukebox", "that was the last one"); close() }
    }

    fun next(): Boolean {
        if (n + 1 >= list.size) return false
        slips = 0
        step(1)
        return true
    }

    fun back() {
        if ((on.value?.at ?: 0) > 4 || n == 0) here?.seek(0) else step(-1)
    }

    fun pause() {
        want = false
        orderedAt = System.currentTimeMillis()
        here?.pause()
    }

    fun go() {
        val t = list.getOrNull(n) ?: return
        want = true
        orderedAt = System.currentTimeMillis()
        if (live) here?.go()
        else runCatching { ctx.startActivity(Intent(ctx, JukeboxActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION).apply { if (here == null) putExtra("id", t.id) }) }.onFailure { JLog.w("jukebox", "coming back", it) }
    }

    /** Its window is out of sight, and so is the right to be heard. */
    internal fun hidden() {
        if (want) JLog.i("jukebox", "out of sight, so it falls silent")
        want = false
        talking = false
        here?.pause()
        on.value?.let { x -> On(x.track, false, x.at, x.long, x.next).let { on.value = it; tell(it) } }
    }

    internal fun left(a: JukeboxActivity) {
        if (here !== a) return
        here = null
        first?.complete(false)
        rest()
    }

    fun close() {
        here?.shut()
        rest()
    }

    private fun rest() {
        if (on.value != null) JLog.i("jukebox", "off")
        want = false
        on.value = null
        list = emptyList()
        n = 0
        spare = null
        session?.runCatching { isActive = false; release() }
        session = null
        shown = ""
    }

    /** The phone and everybody who asks it hear of the song as they do of any other player's. */
    private fun tell(x: On) {
        val s = session ?: MediaSession(ctx, "Jarvis jukebox").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = go()
                override fun onPause() = pause()
                override fun onStop() = close()
                override fun onSkipToNext() { next() }
                override fun onSkipToPrevious() = back()
                override fun onSeekTo(ms: Long) { here?.seek((ms / 1000).toInt()) }
            }, android.os.Handler(android.os.Looper.getMainLooper()))
            isActive = true
            session = this
        }
        val sign = "${x.track.id} ${x.long} ${x.plays}"
        val now = System.currentTimeMillis()
        if (sign == shown && now - shownAt < 4000) return
        if (sign.substringBeforeLast(' ') != shown.substringBeforeLast(' ')) s.setMetadata(
            MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, x.track.title).putString(MediaMetadata.METADATA_KEY_ARTIST, x.track.artist).putLong(MediaMetadata.METADATA_KEY_DURATION, x.long * 1000L).build()
        )
        shown = sign
        shownAt = now
        s.setPlaybackState(
            PlaybackState.Builder().setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_STOP or PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_SEEK_TO)
                .setState(if (x.plays) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED, x.at * 1000L, if (x.plays) 1f else 0f).build()
        )
    }

    /** The page could not even fetch the player. */
    const val NO_NET = -2
}
