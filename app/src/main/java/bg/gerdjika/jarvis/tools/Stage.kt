package bg.gerdjika.jarvis.tools

import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTimestamp
import android.media.AudioTrack
import bg.gerdjika.jarvis.core.Bus
import bg.gerdjika.jarvis.core.Card
import bg.gerdjika.jarvis.core.JLog
import bg.gerdjika.jarvis.core.Prefs
import bg.gerdjika.jarvis.core.Words
import bg.gerdjika.jarvis.ui.SetActivity
import bg.gerdjika.jarvis.voice.Voice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/**
 * The clapperboard. Jarvis calls scene and take, then the screen flashes and the phone beeps in the same instant, so that
 * the picture from the camera and the sound from a separate recorder can be laid over each other. Every take is written down.
 */
object Takes {
    data class Take(val scene: String, val n: Int, val at: Long, val good: Boolean? = null, val note: String = "")
    data class Board(val title: String, val scene: String, val take: Int)

    val board = MutableStateFlow(Board("", "1", 1))
    val list = MutableStateFlow<List<Take>>(emptyList())
    /** On the clock of System.nanoTime(): when the beep can be heard, and so when the flash has to be seen. */
    val flash = MutableStateFlow(0L)
    val busy = MutableStateFlow(false)
    @Volatile private var read = false

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val one = Mutex()
    private val file get() = File(Kit.ctx.filesDir, "takes.json")
    private fun hour(t: Long) = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(t))

    @Synchronized
    fun load() {
        if (read) return
        read = true
        runCatching {
            val j = JSONObject(file.readText())
            val a = j.getJSONArray("takes")
            list.value = (0 until a.length()).map { a.getJSONObject(it) }.map { Take(it.getString("scene"), it.getInt("n"), it.getLong("at"), if (it.has("good")) it.getBoolean("good") else null, it.optString("note")) }
            board.value = Board(j.optString("title"), j.optString("scene", "1"), j.optInt("take", 1))
        }
    }

    @Synchronized
    private fun save() {
        val b = board.value
        val a = JSONArray()
        for (t in list.value) a.put(JSONObject().put("scene", t.scene).put("n", t.n).put("at", t.at).put("note", t.note).apply { t.good?.let { put("good", it) } })
        runCatching { file.writeText(JSONObject().put("title", b.title).put("scene", b.scene).put("take", b.take).put("takes", a).toString()) }.onFailure { JLog.w("slate", "save", it) }
    }

    fun set(title: String? = null, scene: String? = null, take: Int? = null) {
        load()
        val b = board.value
        val s = scene?.trim()?.uppercase()?.take(6)?.ifEmpty { null } ?: b.scene
        // a scene goes on where it was left
        val n = take ?: if (s == b.scene) b.take else (list.value.filter { it.scene == s }.maxOfOrNull { it.n } ?: 0) + 1
        board.value = Board(title ?: b.title, s, n.coerceIn(1, 999))
        save()
    }

    fun turnScene(by: Int) {
        load()
        val s = board.value.scene
        val n = s.takeWhile { it.isDigit() }.toIntOrNull() ?: 1
        set(scene = (n + by).coerceAtLeast(1).toString())
    }

    fun turnTake(by: Int) = set(take = board.value.take + by)

    fun mark(good: Boolean?, note: String? = null, n: Int = 0, scene: String = ""): Take? {
        load()
        val l = list.value
        val i = if (n > 0 || scene.isNotEmpty()) l.indexOfLast { (n == 0 || it.n == n) && (scene.isEmpty() || it.scene.equals(scene, true)) } else l.lastIndex
        if (i < 0) return null
        val t = l[i].copy(good = good, note = note ?: l[i].note)
        list.value = l.toMutableList().also { it[i] = t }
        save()
        return t
    }

    fun mark(t: Take, good: Boolean?) {
        list.value = list.value.map { if (it === t) it.copy(good = good) else it }
        save()
    }

    fun clear() {
        list.value = emptyList()
        board.value = board.value.copy(scene = "1", take = 1)
        save()
    }

    fun text(): String {
        load()
        val b = board.value
        return (if (b.title.isEmpty()) "Дубли" else b.title) + SimpleDateFormat(", d MMMM yyyy", Locale("bg")).format(Date(list.value.firstOrNull()?.at ?: System.currentTimeMillis())) + "\n\n" +
            list.value.joinToString("\n") { "Сцена ${it.scene}, дубъл ${it.n}   ${hour(it.at)}" + (if (it.good == true) "   ДОБЪР" else if (it.good == false) "   не става" else "") + if (it.note.isEmpty()) "" else "   ${it.note}" }
    }

    fun card(): Card.Rows {
        load()
        return Card.Rows(
            board.value.title.ifEmpty { "Дубли" },
            list.value.takeLast(6).map { Card.Row(hour(it.at), "Сцена ${it.scene}, дубъл ${it.n}", listOf(if (it.good == true) "добър" else if (it.good == false) "не става" else "", it.note).filter { s -> s.isNotEmpty() }.joinToString(", ")) }
        )
    }

    /** Scene and take aloud, a breath, then flash and beep together. */
    fun clap() = scope.launch {
        if (!one.tryLock()) return@launch
        try {
            load()
            busy.value = true
            val b = board.value
            if (Prefs.slateVoice && Prefs.replyLanguage == "en") Voice.say("Scene ${b.scene}, take ${b.take}.") else if (Prefs.slateVoice) Voice.say("Сцена ${b.scene}, дубъл ${b.take}.")
            delay(420)
            beep()
            list.value = (list.value + Take(b.scene, b.take, System.currentTimeMillis())).takeLast(400)
            JLog.i("slate", "scene ${b.scene} take ${b.take}")
            delay(1900)                                                  // the board has to stay in the picture for a moment
            if (board.value == b) board.value = b.copy(take = b.take + 1)
            save()
        } finally {
            busy.value = false
            one.unlock()
        }
    }

    /** Silence first: only from a sound that is already running does the phone know when the next sample will be heard. */
    private suspend fun beep() = withContext(Dispatchers.IO) {
        val am = Kit.ctx.getSystemService(AudioManager::class.java)
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val was = am.getStreamVolume(AudioManager.STREAM_MUSIC)
        val loud = maxOf(was, max * 7 / 10)
        if (loud != was) runCatching { am.setStreamVolume(AudioManager.STREAM_MUSIC, loud, 0) }
        val rate = 48_000
        val t = AudioTrack.Builder().setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setBufferSizeInBytes(maxOf(AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT), rate * 2 / 5 * 2))
            .setTransferMode(AudioTrack.MODE_STREAM).build()                 // a long buffer on purpose: the screen gets a third of a second to prepare
        try {
            t.play()
            var out = 0L
            val nothing = ShortArray(rate / 100)
            repeat(70) { out += t.write(nothing, 0, nothing.size).coerceAtLeast(0) }
            val ts = AudioTimestamp()
            val known = t.getTimestamp(ts) && ts.framePosition > 0
            val at = if (known) ts.nanoTime + (out - ts.framePosition) * 1_000_000_000L / rate
            else System.nanoTime() + (out - (t.playbackHeadPosition.toLong() and 0xffffffffL)) * 1_000_000_000L / rate + 30_000_000L
            flash.value = at
            val hit = clack(rate)
            t.write(hit, 0, hit.size)
            t.write(ShortArray(rate / 5), 0, rate / 5)
            JLog.i("slate", "beep in ${(at - System.nanoTime()) / 1_000_000} ms${if (known) "" else ", estimated"}")
            delay(420)
        } finally {
            runCatching { t.release() }
            if (loud != was) runCatching { am.setStreamVolume(AudioManager.STREAM_MUSIC, was, 0) }
        }
    }

    /** Wood on wood with a short tone behind it: a sharp edge in the waveform and something that is easy to find by ear. */
    private fun clack(rate: Int): ShortArray {
        val rnd = java.util.Random(7)
        return ShortArray(rate / 8) { i ->
            val s = i.toDouble() / rate
            val wood = rnd.nextGaussian() * .5 * exp(-s * 190) + sin(2 * PI * 1850 * s) * .5 * exp(-s * 90)
            val tone = if (s < .1) sin(2 * PI * 1000 * s) * .55 * minOf(1.0, (.1 - s) * 200) else 0.0
            ((wood + tone).coerceIn(-1.0, 1.0) * 31000).toInt().toShort()
        }
    }

    fun open(page: String): Boolean = Apps.start(Intent(Kit.ctx, SetActivity::class.java).putExtra("page", page))

    /** After the conversation, so that his own last words are not in the take. */
    fun clapWhenQuiet() = scope.launch {
        withTimeoutOrNull(8000) { Bus.panel.first { !it } }
        delay(500)
        clap()
    }

    fun run(action: String, scene: String, take: Int, title: String, note: String): Out {
        load()
        if (Apps.locked() && action in setOf("open", "clap")) return fail("The phone is locked. Ask the owner to unlock it.")
        when (action) {
            "open", "clap", "set", "next_scene" -> {
                if (action == "next_scene") turnScene(1)
                if (scene.isNotEmpty() || take > 0 || title.isNotEmpty()) set(title.ifEmpty { null }, scene.ifEmpty { null }, take.takeIf { it > 0 })
                if (action == "set" || action == "next_scene") return ok("The slate says scene ${board.value.scene}, take ${board.value.take}.", "Scene ${board.value.scene}, take ${board.value.take}. Ready, sir.")
                if (SetActivity.showing != "SLATE" && !open("SLATE")) return fail("The slate did not open.")
                if (action == "open") return Out(true, "The slate is open: scene ${board.value.scene}, take ${board.value.take}.", "The slate is ready, sir.", end = true)
                clapWhenQuiet()
                return Out(true, "Jarvis calls the scene and claps now.", "", end = true)
            }
            "good", "bad", "note" -> {
                val t = mark(if (action == "good") true else if (action == "bad") false else list.value.lastOrNull()?.good, note.ifEmpty { null }, take, scene) ?: return fail("There is no such take yet.")
                return ok("Noted for scene ${t.scene}, take ${t.n}.", if (action == "good") "Take ${t.n} it is, sir." else "Noted, sir.")
            }
            "clear" -> { clear(); return ok("The list of takes is empty.", "A clean slate, sir. Quite literally.") }
            else -> {
                if (list.value.isEmpty()) return ok("No takes yet.")
                Bus.card.value = card()
                return ok(list.value.takeLast(40).joinToString("\n") { "scene ${it.scene} take ${it.n} at ${hour(it.at)}${if (it.good == true) ", good" else if (it.good == false) ", no good" else ""}${if (it.note.isEmpty()) "" else ", ${it.note}"}" })
            }
        }
    }
}

/** Text that rolls over the screen while somebody speaks into the camera. */
object Prompter {
    val text = MutableStateFlow("")
    val rolling = MutableStateFlow(false)
    /** Raised to send it back to the first line. */
    val top = MutableStateFlow(0)
    val speed = MutableStateFlow(120)                                    // words a minute
    val size = MutableStateFlow(38)
    val mirror = MutableStateFlow(false)
    private val file get() = File(Kit.ctx.filesDir, "prompter.txt")

    fun load() {
        if (text.value.isEmpty()) text.value = runCatching { file.readText() }.getOrDefault("")
        speed.value = Prefs.promptSpeed
        size.value = Prefs.promptSize
        mirror.value = Prefs.promptMirror
    }

    fun put(t: String) {
        text.value = t.trim().take(20_000)
        rolling.value = false
        top.value++
        runCatching { file.writeText(text.value) }
    }

    fun pace(by: Int) { speed.value = (speed.value + by).coerceIn(50, 260); Prefs.promptSpeed = speed.value }
    fun grow(by: Int) { size.value = (size.value + by).coerceIn(22, 84); Prefs.promptSize = size.value }
    fun turn() { mirror.value = !mirror.value; Prefs.promptMirror = mirror.value }

    fun words(t: String) = t.split(Regex("\\s+")).count { w -> w.any { it.isLetterOrDigit() } }

    fun run(action: String, words: String): Out {
        load()
        val open = SetActivity.showing == "PROMPTER"
        when (action) {
            "open" -> {
                if (words.isNotBlank()) put(words)
                if (text.value.isEmpty()) return fail("There is no text for the prompter yet. Ask him for it, or write one and pass it in text.")
                if (Apps.locked()) return fail("The phone is locked. Ask the owner to unlock it.")
                if (!open && !Takes.open("PROMPTER")) return fail("The prompter did not open.")
                val n = words(text.value)
                return Out(true, "The prompter shows the text: $n words, about ${n * 60 / speed.value} seconds at this speed.", "The prompter is ready, sir. Tap the screen and it rolls.", end = true)
            }
            "start" -> { if (!open) return fail("The prompter is not open."); rolling.value = true }
            "stop" -> rolling.value = false
            "restart" -> { rolling.value = false; top.value++ }
            "faster" -> pace(15)
            "slower" -> pace(-15)
            "bigger" -> grow(6)
            "smaller" -> grow(-6)
            "mirror" -> turn()
        }
        return Out(true, "Done.", if (action == "start") "" else "Done, sir.", end = true)
    }
}

val stageTools = listOf(
    Tool(
        "slate", "The clapperboard for filming (клапа, сцена, дубъл). clap calls out scene and take, flashes and beeps for syncing sound, and writes the take down. Also marks takes as good or bad and lists them.",
        schema(
            str("action", "What", true, listOf("open", "clap", "set", "next_scene", "good", "bad", "note", "list", "clear")), str("scene", "Scene, such as 3 or 3A, only if he says it"),
            int("take", "Take number, only if he says it"), str("title", "Name of the project, only if he says it"), str("note", "What to write next to the take, in his language"), ALSO
        )
    ) { a -> Takes.run(a.s("action"), a.s("scene"), a.i("take", 0), a.s("title"), a.s("note")) },
    Tool(
        "prompter", "Teleprompter (суфльор): rolls a text over the screen for somebody who speaks into the camera. If he asks you to write the text, write all of it, in the language of the video, as it will be spoken, with no stage directions; 130 words are a minute.",
        schema(str("action", "What", true, listOf("open", "start", "stop", "restart", "faster", "slower", "bigger", "smaller", "mirror")), str("text", "open: the whole text; empty for the one from last time"), ALSO)
    ) { a -> Prompter.run(a.s("action"), a.s("text")) },
)
