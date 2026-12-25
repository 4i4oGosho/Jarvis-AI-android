package bg.gerdjika.jarvis.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import bg.gerdjika.jarvis.BuildConfig
import bg.gerdjika.jarvis.audio.Mic
import bg.gerdjika.jarvis.core.Bus
import bg.gerdjika.jarvis.core.JLog
import bg.gerdjika.jarvis.core.Prefs
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/** The voice. Speaks offline with a British male voice; sentence by sentence, so the first words come at once. */
object Voice {
    class Pcm(val data: ShortArray, val rate: Int)
    class Actor(val id: Int, val name: String, val about: String, val pace: Float)

    /** Speakers inside the bundled model, ordered by how close they are to a calm, low butler. */
    val actors = listOf(
        Actor(7, "Едуард", "нисък, равен, спокоен", 0.93f),
        Actor(0, "Чарлз", "най-дълбок", 0.98f),
        Actor(3, "Уилям", "дълбок, по-жив", 0.94f),
        Actor(1, "Хенри", "нисък, по-бърз", 0.90f),
        Actor(4, "Оливър", "среден, ясен", 0.92f),
        Actor(5, "Томас", "най-отчетлив", 0.93f),
    )
    val premium = listOf(Actor(9, "Джордж", "естествен, топъл", 0.98f), Actor(10, "Люис", "естествен, много дълбок", 0.98f))

    private lateinit var ctx: Context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lock = Mutex()
    private var tts: OfflineTts? = null
    private var loaded = ""
    private var droid: TextToSpeech? = null
    private var droidReady = CompletableDeferred<Boolean>()
    private val cache = ConcurrentHashMap<String, Pcm>()
    private var job: Job? = null
    private var warming: Job? = null
    @Volatile private var generation = 0
    @Volatile var isSpeaking = false
        private set
    /** Until then the name that the microphone hears is the one he has just said himself. */
    @Volatile var deafUntil = 0L
        private set

    private val focus by lazy {
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(attrs).setOnAudioFocusChangeListener { }.build()
    }
    /** On the media volume, the one everybody knows how to change; some makers hide a separate one for assistants. */
    private val attrs = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()

    /** Heard so often that they are prepared in advance and start without any delay. */
    val stock = listOf(
        "Yes, sir?", "At your service, sir.", "Sir?", "For you, always.", "One moment, sir.", "Right away, sir.", "Done, sir.",
        "As you wish, sir.", "Very well, sir.", "Cancelled, sir.", "I'm afraid I didn't catch that, sir.",
    )

    /** Cheap: only remembers where the files are. The model itself loads in [prepare]. */
    fun init(c: Context) {
        ctx = c.applicationContext
    }

    /** Asked for by whichever of the screen and the service wakes first; done once. */
    fun prepare() = synchronized(this) {
        if (!Bus.voiceReady.value && warming?.isActive != true) warming = scope.launch { warmUp() }
    }

    fun premiumDir() = File(ctx.filesDir, "premium")
    fun hasPremium() = File(premiumDir(), "model.int8.onnx").exists() && File(premiumDir(), "voices.bin").exists()

    private fun english() = Prefs.replyLanguage != "bg"

    private fun wanted(): String = when {
        !english() -> "android"
        Prefs.voiceEngine == "premium" && hasPremium() -> "premium"
        Prefs.voiceEngine == "android" -> "android"
        else -> "local"
    }

    private fun voiceKey() = when (wanted()) {
        "premium" -> "p${Prefs.premiumId}"
        "local" -> "l${Prefs.voiceId}"
        else -> "a${Prefs.replyLanguage}"
    } + "/${Prefs.voiceSpeed}/${Prefs.hologram}"

    suspend fun warmUp() {
        runCatching {
            Bus.voiceReady.value = false
            synth("Yes, sir?")
            Bus.voiceReady.value = true
            Bus.voiceError.value = ""
            for (s in stock) phrase(s)
        }.onFailure {
            if (it is CancellationException) throw it
            JLog.w("voice", "warm up failed", it)
            Bus.voiceError.value = it.message ?: "?"
        }
    }

    /** Voice, speed or effect changed in the settings. */
    fun refresh() = synchronized(this) {
        cache.clear()
        warming?.cancel()
        warming = scope.launch { warmUp() }
    }

    private fun dataDir(): File {
        val dir = File(ctx.filesDir, "espeak-ng-data")
        val mark = File(dir, ".v${BuildConfig.VERSION_CODE}")
        if (!mark.exists()) {
            dir.deleteRecursively()
            copyAssets("voice/espeak-ng-data", dir)
            mark.createNewFile()
        }
        return dir
    }

    private fun copyAssets(path: String, to: File) {
        val kids = ctx.assets.list(path) ?: return
        if (kids.isEmpty()) {
            to.parentFile?.mkdirs()
            ctx.assets.open(path).use { i -> to.outputStream().use { i.copyTo(it) } }
        } else {
            to.mkdirs()
            for (k in kids) copyAssets("$path/$k", File(to, k))
        }
    }

    private fun engine(kind: String): OfflineTts {
        tts?.let { if (loaded == kind) return it }
        tts?.release()
        tts = null
        val t0 = System.currentTimeMillis()
        val threads = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 4)
        val data = dataDir().absolutePath
        val t = if (kind == "premium") {
            val d = premiumDir().absolutePath
            OfflineTts(
                assetManager = null,
                config = OfflineTtsConfig(
                    model = OfflineTtsModelConfig(
                        kokoro = OfflineTtsKokoroModelConfig(
                            model = "$d/model.int8.onnx", voices = "$d/voices.bin", tokens = "$d/tokens.txt", dataDir = data
                        ),
                        numThreads = threads, debug = false, provider = "cpu"
                    )
                )
            )
        } else {
            OfflineTts(
                assetManager = ctx.assets,
                config = OfflineTtsConfig(
                    model = OfflineTtsModelConfig(
                        vits = OfflineTtsVitsModelConfig(
                            model = "voice/en_GB.onnx", tokens = "voice/tokens.txt", dataDir = data,
                            noiseScale = 0.5f, noiseScaleW = 0.6f, lengthScale = 1.0f
                        ),
                        numThreads = threads, debug = false, provider = "cpu"
                    )
                )
            )
        }
        tts = t
        loaded = kind
        JLog.i("voice", "$kind loaded in ${System.currentTimeMillis() - t0} ms, ${t.numSpeakers()} speakers, ${t.sampleRate()} Hz")
        return t
    }

    private suspend fun synth(raw: String): Pcm? {
        val en = english()
        val text = Speech.clean(raw, en)
        if (text.none { it.isLetterOrDigit() }) return null
        val key = "${voiceKey()}|$text"
        cache[key]?.let { return it }
        val kind = wanted()
        val pcm = if (kind == "android") droid(text, en) ?: (if (en) neural("local", text) else null) else neural(kind, text)
        if (pcm != null && text.length < 60) {
            if (cache.size > 120) cache.clear()
            cache[key] = pcm
        }
        return pcm
    }

    private suspend fun neural(kind: String, text: String): Pcm? = lock.withLock {
        withContext(Dispatchers.Default) {
            val t = engine(kind)
            val a = if (kind == "premium") premium.firstOrNull { it.id == Prefs.premiumId } ?: premium[0]
            else actors.firstOrNull { it.id == Prefs.voiceId } ?: actors[0]
            val t0 = System.currentTimeMillis()
            val g = t.generate(text, a.id.coerceIn(0, maxOf(0, t.numSpeakers() - 1)), a.pace * Prefs.voiceSpeed)
            if (g.samples.isEmpty()) return@withContext null
            val ms = g.samples.size * 1000L / g.sampleRate
            JLog.i("voice", "${text.length} letters, $ms ms of speech in ${System.currentTimeMillis() - t0} ms")
            Pcm(Hologram.apply(g.samples, g.sampleRate, Prefs.hologram), g.sampleRate)
        }
    }

    private suspend fun droid(text: String, en: Boolean): Pcm? {
        val t = droid ?: withContext(Dispatchers.Main) {
            droidReady = CompletableDeferred()
            TextToSpeech(ctx) { ok -> droidReady.complete(ok == TextToSpeech.SUCCESS) }.also { droid = it }
        }
        if (withTimeoutOrNull(6000) { droidReady.await() } != true) return null
        val loc = if (en) Locale.UK else Locale("bg", "BG")
        if (t.setLanguage(loc) < TextToSpeech.LANG_AVAILABLE) {
            JLog.w("voice", "system voice has no $loc")
            return null
        }
        if (en) {
            val men = listOf("rjs", "gbb", "gbd")
            runCatching { t.voices }.getOrNull()?.filter { v -> v.locale == Locale.UK && men.any { "-x-$it-" in v.name } }
                ?.minByOrNull { v -> men.indexOfFirst { "-x-$it-" in v.name } * 10 + if (v.isNetworkConnectionRequired) 1 else 0 }
                ?.let { t.voice = it }
            t.setPitch(0.86f)
        } else t.setPitch(0.9f)
        t.setSpeechRate(0.98f * Prefs.voiceSpeed)
        val f = File.createTempFile("tts", ".wav", ctx.cacheDir)
        val done = CompletableDeferred<Boolean>()
        t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) = Unit
            override fun onDone(id: String?) { done.complete(true) }
            @Deprecated("old api") override fun onError(id: String?) { done.complete(false) }
            override fun onError(id: String?, code: Int) { done.complete(false) }
        })
        if (t.synthesizeToFile(text, null, f, "j${System.nanoTime()}") != TextToSpeech.SUCCESS) return null
        val ok = withTimeoutOrNull(15_000) { done.await() } == true
        val pcm = if (ok) readWav(f) else null
        f.delete()
        return pcm
    }

    private fun readWav(f: File): Pcm? = runCatching {
        val b = ByteBuffer.wrap(f.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        val rate = b.getInt(24)
        val ch = b.getShort(22).toInt()
        var p = 12
        while (p + 8 < b.capacity()) {
            val id = String(byteArrayOf(b.get(p), b.get(p + 1), b.get(p + 2), b.get(p + 3)))
            val len = b.getInt(p + 4)
            if (id == "data") {
                val n = minOf(len.toLong().and(0xffffffffL), (b.capacity() - p - 8).toLong()).toInt() / 2
                val x = FloatArray(n / ch) { b.getShort(p + 8 + it * ch * 2) / 32768f }
                return Pcm(Hologram.apply(x, rate, Prefs.hologram), rate)
            }
            p += 8 + len
        }
        null
    }.getOrNull()

    private suspend fun phrase(s: String) = synth(s)

    // ---------------------------------------------------------------- speaking

    /** An answer that is still being written. Whole sentences are spoken as soon as they are complete. */
    class Stream internal constructor(private val gen: Int) {
        private val buf = StringBuilder()
        internal val pieces = Channel<String>(Channel.UNLIMITED)
        internal val finished = CompletableDeferred<Unit>()
        var saidAnything = false
            private set

        fun feed(delta: String) {
            buf.append(delta)
            for (s in Speech.sentences(buf, false)) push(s)
        }

        fun end() {
            for (s in Speech.sentences(buf, true)) push(s)
            pieces.close()
        }

        private fun push(s: String) {
            saidAnything = true
            pieces.trySend(s)
        }

        suspend fun await() = finished.await()
        val alive get() = gen == generation
    }

    fun open(): Stream {
        stop()
        val gen = generation
        val st = Stream(gen)
        job = scope.launch {
            try {
                play(st, gen)
            } catch (e: Throwable) {
                if (e !is CancellationException) JLog.w("voice", "speaking failed", e)
            } finally {
                st.finished.complete(Unit)
                if (gen == generation) {
                    isSpeaking = false
                    Bus.level = 0f
                }
            }
        }
        return st
    }

    /** Says one thing and returns when it has been heard to the end (or interrupted). */
    suspend fun say(text: String) {
        val s = open()
        s.feed(text)
        s.end()
        s.await()
    }

    fun stop() {
        generation++
        job?.cancel()
        job = null
        isSpeaking = false
    }

    private suspend fun play(st: Stream, gen: Int) {
        val am = ctx.getSystemService(AudioManager::class.java)
        val ready = Channel<Pair<Pcm, Boolean>>(4)
        val maker = scope.launch {
            try {
                for (p in st.pieces) {
                    if (gen != generation) break
                    val a = runCatching { synth(p) }.onFailure { if (it is CancellationException) throw it; JLog.w("voice", "synth", it) }.getOrNull()
                    if (a != null) ready.send(a to p.contains("jarvis", true))
                }
            } finally {
                ready.close()
            }
        }
        var track: AudioTrack? = null
        var rate = 0
        var written = 0L
        try {
            for ((pcm, own) in ready) {
                if (gen != generation) break
                if (own) deafUntil = System.currentTimeMillis() + pcm.data.size * 1000L / pcm.rate + 1500
                if (track == null || rate != pcm.rate) {
                    track?.let { drain(it, written, gen) }
                    track?.release()
                    rate = pcm.rate
                    written = 0
                    if (!isSpeaking) am.requestAudioFocus(focus)
                    track = AudioTrack.Builder().setAudioAttributes(attrs)
                        .setAudioFormat(
                            AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build()
                        )
                        .setBufferSizeInBytes(
                            maxOf(AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT), rate / 5 * 2)
                        )
                        .setTransferMode(AudioTrack.MODE_STREAM).build()
                    track.play()
                    isSpeaking = true
                }
                val chunk = rate / 40
                var i = 0
                while (i < pcm.data.size && gen == generation) {
                    val n = minOf(chunk, pcm.data.size - i)
                    val w = track.write(pcm.data, i, n)
                    if (w <= 0) break
                    Bus.level = Mic.loud(pcm.data.copyOfRange(i, i + n))
                    i += w
                    written += w
                }
            }
            track?.let { drain(it, written, gen) }
        } finally {
            maker.cancel()
            track?.runCatching { pause(); flush(); release() }
            am.abandonAudioFocusRequest(focus)
        }
    }

    private suspend fun drain(t: AudioTrack, written: Long, gen: Int) {
        val end = System.currentTimeMillis() + 1500
        while (gen == generation && System.currentTimeMillis() < end) {
            val head = t.playbackHeadPosition.toLong() and 0xffffffffL
            if (head >= written - 32) break
            delay(15)
        }
        Bus.level = 0f
    }

    suspend fun preview(text: String) = withContext(Dispatchers.Default) { say(text) }
}
