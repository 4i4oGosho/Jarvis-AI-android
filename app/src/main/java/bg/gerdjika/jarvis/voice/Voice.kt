package bg.gerdjika.jarvis.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Process
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import bg.gerdjika.jarvis.BuildConfig
import bg.gerdjika.jarvis.audio.Mic
import bg.gerdjika.jarvis.brain.Wit
import bg.gerdjika.jarvis.core.Bus
import bg.gerdjika.jarvis.core.JLog
import bg.gerdjika.jarvis.core.Lines
import bg.gerdjika.jarvis.core.Prefs
import bg.gerdjika.jarvis.tools.Lock
import bg.gerdjika.jarvis.tools.Road
import bg.gerdjika.jarvis.tools.PhoneTools
import bg.gerdjika.jarvis.tools.World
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
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/** The voice. Speaks offline with a British male voice; clause by clause, so the first words come at once. */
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
    /** The two men of the Bulgarian voice, by the names its author has given them. */
    val bulgarians = listOf(Triple("man", "Симеон", "естествен, най-нисък"), Triple("man2", "Симеон 2", "естествен, малко по-жив"))

    /** Work nobody has asked for just now, on a silenced phone: his answers are only shown. */
    @Volatile var hushed = false

    private lateinit var ctx: Context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    /** One thread owns the model; the model's own helpers carry its name. */
    private val studio = Executors.newSingleThreadExecutor { r -> Thread(r, "jarvis-voice") }.asCoroutineDispatcher()
    private var tts: OfflineTts? = null
    private var loaded = ""
    private var home: Bulgarian? = null
    @Volatile private var homeless = false                                // it did not load on this phone
    @Volatile private var strain = 0.3f
    @Volatile private var ease = 0.15f
    /** How long one second of speech takes to prepare; well below 1 on any recent phone. */
    val effort get() = if (wanted() == "bulgarian") ease else strain
    /** From the first written words of the last answer to the first sound, for the settings page and the log. */
    @Volatile var lastGap = 0L
        private set
    private val cache = ConcurrentHashMap<String, Pcm>()
    private var job: Job? = null
    private var warming: Job? = null
    @Volatile private var generation = 0
    private var lastGapOf = -1
    private const val TUNED = 3                                          // raised when the model or the engine changes and has to be measured again
    private var resting: Job? = null
    private const val FIRST_MS = 340f                                    // how long the first piece may take to prepare
    private const val MS_PER_LETTER = 62f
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

    /** Something of the phone's own is ringing, an alarm or a call: he speaks over it, as loud as the alarm is, however low the media volume. */
    @Volatile var over = false
    /** How much of it, for when the alarms are louder than what it is about. */
    @Volatile var gain = 1f
    private val overAttrs = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    /** Under his words the song goes on softly; Android itself turns it down and up again, also if he should fall over in the middle. */
    private val overFocus by lazy {
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK).setAudioAttributes(overAttrs).setOnAudioFocusChangeListener { }.build()
    }

    /** Said while he is fetching something, so that nobody has to wonder whether he has heard. */
    val fillers = listOf("Let me check, sir.", "Checking now, sir.", "Let me see.", "Looking into it, sir.")

    /** Heard so often that they are prepared in advance and start without any delay. */
    val stock = listOf(
        "Yes, sir?", "At your service, sir.", "Sir?", "One moment, sir.", "Let me see, sir.", "Done, sir.", "Cancelled, sir.", "I'm afraid I didn't catch that, sir.",
    ) + fillers

    /** The lines of his tools that never change. The natural voice learns them by heart when nobody needs it, one at a time. */
    private val byHeart by lazy { listOf(
        "Noted, sir.", "Here you are, sir.", "Here it is, sir.", "Here they are, sir.", "Here are the results, sir.", "Here is the code, sir.", "Nothing new, sir.", "All clear, sir.", "Copied, sir.",
        "Peace and quiet, sir.", "The world may reach you again, sir.", "Let there be light, sir.", "Lights out, sir.", "One tap is all yours, sir.", "It is in your calendar, sir.", "Plotting a course, sir.", "Let me look for it, sir.", "That list would not start, sir.",
        "I shall remember that, sir.", "Forgotten, sir.", "Added, sir.", "Crossed off, sir.", "Cleared, sir.", "Gone, sir.", "Captured, sir. It is in your gallery.", "Muted, sir.", "Counting down, sir.",
        "Very good, sir. I shall see to it.", "None of them is switched on.", "The television is on, sir.", "The television is off, sir.", "Got it, sir. I am writing up the notes.", "Choose where, sir.", "Typed, sir.",
        "Some music, sir.", "Music it is, sir.", "Let us see what there is, sir.", "Your favourites, sir.", "Let us see what they have for you today, sir.", "Something to watch, sir.", "Leave it to me, sir.",
        "Running a diagnostic, sir.", "Measuring the connection, sir. Ten seconds.", "Declined, sir.", "Message sent, sir.", "Shall I send it, sir?", "Shall I send it?", "The mail is on its way, sir.", "On its way, sir.", "Good morning, sir.", "Tomorrow, sir.", "There you are, sir.",
    ) + Lock.pleas + Road.lines + World.airs + (1..10).map { "${it * 10} percent, sir." } }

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

    /** The voice made for Bulgarian, as long as he has not chosen the one of the phone. */
    private fun atHome() = Prefs.bgVoice != "android" && !homeless

    private fun wanted(): String = when {
        !english() -> if (atHome()) "bulgarian" else "android"
        Prefs.voiceEngine == "premium" && hasPremium() -> "premium"
        Prefs.voiceEngine == "android" -> "android"
        else -> "local"
    }

    private fun voiceKey() = when (wanted()) {
        "premium" -> "p${Prefs.premiumId}"
        "local" -> "l${Prefs.voiceId}"
        "bulgarian" -> "b${Prefs.bgVoice}"
        else -> "a${Prefs.replyLanguage}"
    } + "/${Prefs.voiceSpeed}/${Prefs.hologram}"

    suspend fun warmUp() {
        delay(250)                                                       // the first picture on the screen goes first
        runCatching {
            Bus.voiceReady.value = false
            synth(Lines.his("Yes, sir?"), shelve = true)
            Bus.voiceReady.value = true
            Bus.voiceError.value = ""
            val ready = (stock.map { Lines.his(it) } + Wit.greetings() + Wit.acks() + Wit.waits()).distinct()
            for (s in ready) synth(s, shelve = true)
            JLog.i("voice", "${ready.size + 1} lines at hand${if (if (wanted() == "bulgarian") home == null else tts == null) ", all of them from the shelf" else ""}")
            if (Bus.screenOpen.value) stir()                              // somebody is looking at him already
            scope.launch { runCatching { if (!atHome()) speaks("bg") } }                 // so that the first Bulgarian sentence does not have to wait for it
            tune()
            learn()
        }.onFailure {
            if (it is CancellationException) throw it
            JLog.w("voice", "warm up failed", it)
            Bus.voiceError.value = it.message ?: "?"
        }
    }

    // ------------------------------------------------------------------ what he knows by heart

    /** Raised when the same letters begin to sound different: what has been prepared before is then worth nothing. */
    private const val SOUNDS = 1
    private const val SHELF = 360                                        // both languages, so that changing over does not mean learning everything again

    private fun shelf() = File(ctx.filesDir, "said")
    private fun slot(key: String) = File(shelf(), MessageDigest.getInstance("SHA-1").digest("$SOUNDS|$key".toByteArray()).joinToString("") { "%02x".format(it) }.take(24))

    private fun fetch(key: String): Pcm? = runCatching {
        val f = slot(key)
        if (!f.exists()) return null
        val b = ByteBuffer.wrap(f.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        val rate = b.int
        val d = ShortArray(b.remaining() / 2)
        b.asShortBuffer().get(d)
        f.setLastModified(System.currentTimeMillis())
        Pcm(d, rate).takeIf { d.size > 1000 && rate in 8000..48000 }
    }.getOrNull()

    private fun put(key: String, p: Pcm) = runCatching {
        shelf().mkdirs()
        val f = slot(key)
        val b = ByteBuffer.allocate(4 + p.data.size * 2).order(ByteOrder.LITTLE_ENDIAN).putInt(p.rate)
        b.asShortBuffer().put(p.data)
        val t = File(f.path + ".new")
        t.writeBytes(b.array())
        t.renameTo(f)
        val l = shelf().listFiles().orEmpty()
        if (l.size > SHELF) l.sortedBy { it.lastModified() }.take(l.size - SHELF * 3 / 4).forEach { it.delete() }
    }.onFailure { JLog.w("voice", "shelf", it) }

    /** Only what says nothing about anybody is written down: a number of percent, the name of an app. */
    private val plain = Regex("^(\\d{1,3} (percent|процента)|(Opening|Отварям) [A-Za-z0-9 .+&-]{2,30}), (sir|сър)\\.$")

    private fun clean(raw: String, kind: String, en: Boolean = kind != "bulgarian") = if (kind == "bulgarian") Speech.agreed(Speech.clean(raw, false)) else Speech.clean(raw, en, names = kind != "android")

    /** The way an answer is cut before it is spoken. */
    private fun pieces(line: String): List<String> {
        val b = StringBuilder(line)
        var limit = first()
        return generateSequence { Speech.next(b, true, limit)?.also { limit = after(it) } }.toList()
    }

    private suspend fun learn() {
        val kind = wanted()
        if (kind != "premium" && kind != "bulgarian") return                 // the small voice is quick enough as it is
        val key = voiceKey()
        var n = 0
        for (s in byHeart.flatMap { pieces(Lines.his(it)) }.distinct()) {
            if (slot("$key|${clean(s, kind)}").exists()) continue
            while (Bus.panel.value || isSpeaking || PhoneTools.battery().let { it.first < 35 && !it.second }) delay(4000)
            if (voiceKey() != key) return
            synth(s, shelve = true, keep = false)
            n++
            delay(300)
        }
        if (n > 0) JLog.i("voice", "has learnt $n lines by heart")
    }

    /** He knows already what he will say in a moment: by then it is prepared. */
    fun ready(line: String) = scope.launch {
        runCatching {
            var open = false
            for (s in pieces(line)) {
                val (parts, still) = if (english()) Speech.tongues(s, open) else listOf(Speech.Part(s, false)) to false
                open = still
                for (p in parts) synth(p.text, if (p.bulgarian) "bg" else null, long = true)
            }
        }.onFailure { JLog.w("voice", "preparing", it) }
    }

    /** For how long he would be silent before this line, in milliseconds. */
    fun cost(line: String): Int {
        val kind = wanted()
        if (kind == "android") return 0
        val s = pieces(line).firstOrNull() ?: return 0
        val text = clean(s, kind)
        val key = "${voiceKey()}|$text"
        return if (cache.containsKey(key) || slot(key).exists()) 0 else (effort * MS_PER_LETTER * text.length).toInt() + if (kind == "bulgarian") (if (home == null) 1500 else 60) else if (tts == null) 1000 else 0
    }

    /** With a voice that takes its time, the first sentence should be a short one. */
    fun slow() = wanted() == "premium" && english() && effort > .2f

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

    /** Loading may take its time and must not hold up the screen; speaking may not be held up by anything. */
    private fun rank(p: Int) {
        for (id in File("/proc/self/task").list().orEmpty()) runCatching {
            if (File("/proc/self/task/$id/comm").readText().trim() == "jarvis-voice") Process.setThreadPriority(id.toInt(), p)
        }
    }

    /** [helpers] is only given while measuring; otherwise whatever is loaded will do. */
    private fun engine(kind: String, helpers: Int = 0): OfflineTts {
        tts?.let { if (loaded == kind && helpers == 0) return it }
        tts?.release()
        tts = null
        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_DEFAULT) }
        val t0 = System.currentTimeMillis()
        val cores = Runtime.getRuntime().availableProcessors()
        val threads = if (helpers > 0) helpers else Prefs.sp.getInt("threads_$kind", 0).takeIf { it in 1..cores } ?: (cores / 2).coerceIn(2, 4)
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
        rank(Process.THREAD_PRIORITY_URGENT_DISPLAY)
        JLog.i("voice", "$kind loaded in ${System.currentTimeMillis() - t0} ms, ${t.numSpeakers()} speakers, ${t.sampleRate()} Hz, $threads threads")
        return t
    }

    private fun id(kind: String): Actor =
        if (kind == "premium") premium.firstOrNull { it.id == Prefs.premiumId } ?: premium[0] else actors.firstOrNull { it.id == Prefs.voiceId } ?: actors[0]

    /**
     * Phones differ in how many of their cores are fast, and one helper too many on a slow core holds everybody up.
     * So the best number is measured once, on this very phone, when nobody is talking to him.
     */
    private suspend fun tune() {
        val kind = wanted()
        if (kind == "android") return
        if (kind == "bulgarian") { ease = Prefs.sp.getFloat("effort_$kind", ease); return }
        strain = Prefs.sp.getFloat("effort_$kind", strain)
        if (Prefs.sp.getInt("tuned_$kind", 0) == TUNED || BuildConfig.QA && Prefs.qaCalm) return
        delay(5000)
        val cores = Runtime.getRuntime().availableProcessors()
        var best = 0
        var quickest = Double.MAX_VALUE
        for (n in listOf(4, 3, 2, 5).filter { it < cores || it <= 2 }) {
            while (Bus.panel.value || isSpeaking) delay(700)
            val r = withContext(studio) {
                val t = engine(kind, n)
                val a = id(kind)
                var q = Double.MAX_VALUE
                repeat(4) {
                    val t0 = System.nanoTime()
                    val g = t.generate("It is quite a pleasant day outside, sir.", a.id.coerceIn(0, maxOf(0, t.numSpeakers() - 1)), a.pace)
                    if (it > 0) q = minOf(q, (System.nanoTime() - t0) / 1e9 / (g.samples.size.toDouble() / g.sampleRate))
                }
                q
            }
            JLog.i("voice", "$kind with $n threads: ${"%.3f".format(Locale.US, r)} s of work for a second of speech")
            if (r < quickest) { quickest = r; best = n }
            if (kind != wanted()) return
        }
        while (Bus.panel.value || isSpeaking) delay(700)
        withContext(studio) { engine(kind, best) }
        strain = quickest.toFloat()
        Prefs.sp.edit().putInt("threads_$kind", best).putFloat("effort_$kind", effort).putInt("tuned_$kind", TUNED).apply()
        JLog.i("voice", "settled on $best threads")
        // it would leave him silent for seconds before every answer; but whoever takes it back after having been told knows what he wants
        if (kind == "premium" && effort > 0.75f && !Prefs.sp.getBoolean("warned_premium", false)) {
            Prefs.sp.edit().putBoolean("warned_premium", true).apply()
            Prefs.voiceEngine = "local"
            Bus.voiceError.value = "по-естественият глас е твърде бавен за този телефон, затова върнах бързия"
            JLog.i("voice", "the natural voice is too slow here")
            refresh()
        }
    }

    /** The moment he is wanted: brings the model back from wherever Android has put it and wakes the fast cores, while the owner is still talking or typing. */
    fun stir() {
        if (idling) scope.launch { rank(Process.THREAD_PRIORITY_URGENT_DISPLAY) }          // what he is learning at the moment has to be out of the way soon
        if (!Bus.voiceReady.value || isSpeaking || wanted() == "android" || System.currentTimeMillis() - lastWork < 20_000) return
        lastWork = System.currentTimeMillis()
        scope.launch { runCatching { if (wanted() == "bulgarian") native("Много добре.", quiet = true) else neural(wanted(), "Very well then.", quiet = true) } }
    }
    @Volatile private var lastWork = 0L
    @Volatile private var idling = false


    /** [shelve]: worth keeping beyond today. [keep]: worth having at hand right now, even if it is [long]. */
    private suspend fun synth(raw: String, language: String? = null, shelve: Boolean = false, keep: Boolean = true, long: Boolean = false): Pcm? {
        val own = language.isNullOrEmpty() || language == Prefs.replyLanguage
        val en = if (own) english() else language == "en"
        val kind = if (own) wanted() else if (en) "local" else if (language == "bg" && atHome()) "bulgarian" else "android"
        val text = clean(raw, kind, en)
        if (text.none { it.isLetterOrDigit() }) return null
        val key = "${if (own) voiceKey() else if (kind == "bulgarian") "b${Prefs.bgVoice}" else language}|$text"
        cache[key]?.let {
            if (shelve && own && kind != "android" && !slot(key).exists()) scope.launch(Dispatchers.IO) { put(key, it) }          // he has said it before anybody thought of keeping it
            return it
        }
        if (own && kind != "android") fetch(key)?.let { if (keep) hold(key, it); return it }
        /** The phone's own voice, and when it has none for that language, whoever comes closest. */
        suspend fun phone() = droid(text, if (en) Locale.UK else if (own) Locale("bg", "BG") else Locale.forLanguageTag(language!!))
            ?: if (en) neural("local", text) else if (language == "bg" && english()) neural(wanted().takeIf { it != "android" } ?: "local", Speech.clean(raw, true, names = true)) else null
        val pcm = when (kind) {
            "bulgarian" -> native(text, calm = !keep) ?: phone()
            "android" -> phone()
            else -> neural(kind, text, calm = !keep)
        }
        if (pcm != null && keep && (long || text.length < 60)) hold(key, pcm)
        if (pcm != null && own && kind != "android" && (shelve || kind in listOf("premium", "bulgarian") && plain.matches(raw.trim()))) scope.launch(Dispatchers.IO) { put(key, pcm) }
        return pcm
    }

    private fun hold(key: String, p: Pcm) {
        if (cache.size > 120) cache.clear()
        cache[key] = p
    }

    /** [calm]: nobody is waiting for it, so whatever is moving on the screen goes first. */
    private suspend fun neural(kind: String, text: String, quiet: Boolean = false, calm: Boolean = false): Pcm? = withContext(studio) {
        val t = engine(kind)
        val a = id(kind)
        if (calm) { idling = true; rank(Process.THREAD_PRIORITY_BACKGROUND) }
        val t0 = System.currentTimeMillis()
        val g = try {
            t.generate(text, a.id.coerceIn(0, maxOf(0, t.numSpeakers() - 1)), a.pace * Prefs.voiceSpeed)
        } finally {
            if (calm) { idling = false; rank(Process.THREAD_PRIORITY_URGENT_DISPLAY) }
        }
        if (g.samples.isEmpty()) return@withContext null
        val ms = g.samples.size * 1000L / g.sampleRate
        val took = System.currentTimeMillis() - t0
        if (ms > 900 && !calm) strain = strain * .7f + took.toFloat() / ms * .3f
        lastWork = System.currentTimeMillis()
        val p = Pcm(Hologram.apply(g.samples, g.sampleRate, Prefs.hologram), g.sampleRate)
        if (!quiet) JLog.i("voice", "${text.length} letters, $ms ms of speech in $took ms and ${System.currentTimeMillis() - t0 - took} ms of polish")
        if (kind == "premium") rest()
        p
    }

    /** The same for the Bulgarian voice, which has an engine of its own. Null when this phone cannot run it; then its own voice has to do. */
    private suspend fun native(text: String, quiet: Boolean = false, calm: Boolean = false): Pcm? = withContext(studio) {
        if (homeless) return@withContext null
        val b = home ?: runCatching { Bulgarian.load(ctx, (Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 4)) }
            .onFailure { homeless = true; JLog.w("voice", "the Bulgarian voice does not load, the one of the phone has to do", it) }.getOrNull()?.also { home = it; rank(Process.THREAD_PRIORITY_URGENT_DISPLAY) } ?: return@withContext null
        if (calm) { idling = true; rank(Process.THREAD_PRIORITY_BACKGROUND) }
        val t0 = System.currentTimeMillis()
        val s = try {
            b.say(text, Prefs.bgVoice.takeIf { v -> bulgarians.any { it.first == v } } ?: "man", Prefs.voiceSpeed)
        } finally {
            if (calm) { idling = false; rank(Process.THREAD_PRIORITY_URGENT_DISPLAY) }
        }
        rest()
        if (s.pcm.isEmpty()) return@withContext null
        val ms = s.pcm.size * 1000L / Bulgarian.RATE
        val took = System.currentTimeMillis() - t0
        if (ms > 900 && !calm) { ease = ease * .7f + took.toFloat() / ms * .3f; Prefs.sp.edit().putFloat("effort_bulgarian", ease).apply() }
        lastWork = System.currentTimeMillis()
        val p = Pcm(Hologram.apply(s.pcm, Bulgarian.RATE, Prefs.hologram), Bulgarian.RATE)
        if (!quiet) JLog.i("voice", "${text.length} letters in Bulgarian, $ms ms of speech in $took ms and ${System.currentTimeMillis() - t0 - took} ms of polish")
        p
    }

    /** The large voices take a few hundred megabytes. After a while of silence they go back to the phone; they return while he is being spoken to. */
    private fun rest() {
        resting?.cancel()
        resting = scope.launch {
            do delay(5 * 60_000L) while (Bus.panel.value || isSpeaking)
            withContext(studio) {
                if (isSpeaking) return@withContext
                if (loaded == "premium") {
                    tts?.release()
                    tts = null
                    loaded = ""
                    JLog.i("voice", "the large voice rests")
                }
                home?.let {
                    it.close()
                    home = null
                    JLog.i("voice", "the Bulgarian voice rests")
                }
            }
        }
    }

    private val tongues = ConcurrentHashMap<String, TextToSpeech>()
    private val mute = ConcurrentHashMap<String, Long>()

    private suspend fun wake(engine: String?): TextToSpeech? {
        val up = CompletableDeferred<Boolean>()
        val t = withContext(Dispatchers.Main) { TextToSpeech(ctx, { ok -> up.complete(ok == TextToSpeech.SUCCESS) }, engine) }
        return if (withTimeoutOrNull(6000) { up.await() } == true) t else null.also { runCatching { t.shutdown() } }
    }

    /** The phone's own voice for that language: the one that is set, or Google's when that one has never learnt it. */
    private suspend fun tongue(loc: Locale): TextToSpeech? {
        tongues[loc.language]?.let { return it }
        if (System.currentTimeMillis() < (mute[loc.language] ?: 0)) return null
        for (engine in listOf(null, "com.google.android.tts")) {
            val t = (if (engine == null) tongues.values.firstOrNull() else null) ?: wake(engine) ?: continue
            if (runCatching { t.isLanguageAvailable(loc) }.getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED) >= TextToSpeech.LANG_AVAILABLE) {
                tongues[loc.language] = t
                JLog.i("voice", "for ${loc.language} the phone has ${engine ?: t.defaultEngine}")
                return t
            }
            if (t !in tongues.values) runCatching { t.shutdown() }
        }
        mute[loc.language] = System.currentTimeMillis() + 10 * 60_000
        JLog.w("voice", "the phone has no voice for ${loc.language}")
        return null
    }

    /** The owner may have fetched it meanwhile. */
    fun lookAgain(language: String) { mute.remove(language) }

    /** Whether the phone itself can speak that language; the answer may take a moment the first time. */
    suspend fun speaks(language: String): Boolean = language == "en" || language == "bg" && atHome() || tongue(Locale.forLanguageTag(language)) != null

    private suspend fun droid(text: String, loc: Locale): Pcm? {
        val en = loc.language == "en"
        val t = tongue(loc) ?: return null
        if (t.setLanguage(loc) < TextToSpeech.LANG_AVAILABLE) return null
        if (en) {
            val men = listOf("rjs", "gbb", "gbd")
            runCatching { t.voices }.getOrNull()?.filter { v -> v.locale == Locale.UK && men.any { "-x-$it-" in v.name } }
                ?.minByOrNull { v -> men.indexOfFirst { "-x-$it-" in v.name } * 10 + if (v.isNetworkConnectionRequired) 1 else 0 }
                ?.let { t.voice = it }
            t.setPitch(0.86f)
        } else t.setPitch(0.92f)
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

    // ---------------------------------------------------------------- speaking

    class Piece(val text: String, val language: String?)

    /**
     * An answer that is still being written. The first clause is spoken as soon as it is there, the rest sentence by
     * sentence: while one is heard, the next is being prepared.
     */
    class Stream internal constructor(private val gen: Int) {
        private val buf = StringBuilder()
        internal val pieces = Channel<Piece>(Channel.UNLIMITED)
        /** Two letters when what follows is not in his own language: a translation, or a message being read out. */
        @Volatile var language: String? = null
        internal val finished = CompletableDeferred<Unit>()
        /** When the first words of the real answer arrived, and when there was something to hear. */
        internal var written = 0L
        internal var heard = 0L
        val firstWordsAt get() = written
        val firstSoundAt get() = heard
        var saidAnything = false
            private set
        /** Each piece may be as long as the one before it gives time for. */
        private var limit = first()
        /** He has already said that he will do it; a second "sir" in the same breath would be one too many. */
        var led = false

        @Synchronized
        fun feed(delta: String) {
            if (written == 0L && delta.any { it.isLetterOrDigit() }) written = System.currentTimeMillis()
            buf.append(delta)
            cut(false)
        }

        /** Something to hear while the real answer is on its way; it does not count as the answer. */
        @Synchronized
        fun filler(s: String) {
            if (buf.isNotBlank()) return
            push(s)
            limit = after(s)
            led = s.contains("sir") || s.contains("сър")
        }

        /** He has asked after his answer already, and has been told that it is on its way. */
        @Volatile var comforted = false
        @Volatile internal var skip = false
        /** What is only being said to pass the time stops in the middle of the word; the real answer is still to come. */
        fun hush() { if (written == 0L && isSpeaking) skip = true }

        @Synchronized
        fun end() {
            cut(true)
            pieces.close()
        }

        private fun cut(flush: Boolean) {
            while (true) {
                val s = Speech.next(buf, flush, limit) ?: break
                limit = after(s)
                push(s)
            }
        }

        private var quoting = false

        private fun push(s: String) {
            saidAnything = true
            if (language != null) return send(Piece(s, language))
            if (!english()) return send(Piece(s, if (Lines.foreign(s)) "en" else null))
            val (parts, open) = Speech.tongues(s, quoting)
            quoting = open
            for (p in parts) send(Piece(p.text, if (p.bulgarian) "bg" else null))
        }

        /** How many pieces he has not come to yet. */
        internal val owed = java.util.concurrent.atomic.AtomicInteger()
        private fun send(p: Piece) { if (pieces.trySend(p).isSuccess) owed.incrementAndGet() }

        suspend fun await() = finished.await()

        /** Until everything that there is to say so far has been heard, but no longer than [ms]: for the song that comes after his words. */
        suspend fun caughtUp(ms: Long) {
            feed("\n")
            withTimeoutOrNull(ms) { while (alive && !finished.isCompleted && (owed.get() > 0 || isSpeaking)) delay(40) }
        }
        val alive get() = gen == generation
    }

    /** Letters that fit into the time he may stay silent. */
    private fun first() = (FIRST_MS / (effort * MS_PER_LETTER)).toInt().coerceIn(18, 64)
    private fun after(s: String) = (s.length / effort * .8f).toInt().coerceIn(18, Speech.LONG)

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
        s.feed(Lines.his(text))
        s.end()
        s.await()
    }

    fun stop() {
        generation++
        job?.cancel()
        job = null
        isSpeaking = false
    }

    private fun speaker(rate: Int): AudioTrack = AudioTrack.Builder().setAudioAttributes(if (over) overAttrs else attrs)
        .setAudioFormat(
            AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build()
        )
        .setBufferSizeInBytes(maxOf(AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT), rate / 5 * 2))
        .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)          // otherwise media goes through the deep, slow buffer
        .setTransferMode(AudioTrack.MODE_STREAM).build().also { if (over && gain < 1f) it.setVolume(gain) }

    private val ownName = Regex("jarvis|джарвис", RegexOption.IGNORE_CASE)

    private suspend fun play(st: Stream, gen: Int) {
        val am = ctx.getSystemService(AudioManager::class.java)
        val ready = Channel<Pair<Pcm, Boolean>>(4)
        val maker = scope.launch {
            try {
                for (p in st.pieces) {
                    if (gen != generation) break
                    val a = if (hushed) null else runCatching { synth(p.text, p.language) }.onFailure { if (it is CancellationException) throw it; JLog.w("voice", "synth", it) }.getOrNull()
                    if (a != null) ready.send(a to ownName.containsMatchIn(p.text)) else st.owed.decrementAndGet()
                }
            } finally {
                ready.close()
            }
        }
        var rate = if (wanted() in listOf("premium", "bulgarian")) 24_000 else 22_050
        var track: AudioTrack? = runCatching { speaker(rate) }.getOrNull()      // opened while the first words are still being prepared
        var written = 0L
        /** Breaks off what is being heard. The next piece begins as if nothing had been said. */
        fun breakOff() {
            st.skip = false
            track?.runCatching { pause(); flush() }
            written = 0L
            isSpeaking = false
            Bus.level = 0f
        }
        /** The next piece. If it is not there by the time the last one has been heard, he is silent until it comes, and everybody may know it. */
        suspend fun following(): Pair<Pcm, Boolean>? {
            var over = 0L
            while (gen == generation) {
                val r = ready.tryReceive()
                r.getOrNull()?.let { return it }
                if (r.isClosed) return null
                if (st.skip) breakOff()
                val t = track
                if (isSpeaking && t != null && (t.playbackHeadPosition.toLong() and 0xffffffffL) >= written - 32) {
                    if (over == 0L) over = System.currentTimeMillis()
                    Bus.level = 0f
                    if (System.currentTimeMillis() - over > 300) isSpeaking = false              // not between two sentences
                }
                if (!isSpeaking || t == null) return ready.receiveCatching().getOrNull()
                delay(15)
            }
            return null
        }
        try {
            while (true) {
                val (pcm, own) = following() ?: break
                if (gen != generation) break
                if (own) deafUntil = System.currentTimeMillis() + pcm.data.size * 1000L / pcm.rate + 1500
                if (track == null || rate != pcm.rate) {
                    track?.let { if (written > 0) drain(it, written, gen) }
                    track?.release()
                    rate = pcm.rate
                    written = 0
                    track = speaker(rate)
                }
                if (written == 0L) {
                    if (!isSpeaking && over) am.requestAudioFocus(overFocus)
                    else if (!isSpeaking && !Bus.far && am.isMusicActive) am.requestAudioFocus(focus)          // with nothing to be heard here there is nobody to ask
                    track.play()
                }
                isSpeaking = true
                val chunk = rate / 40
                var i = 0
                while (i < pcm.data.size && gen == generation && !st.skip) {
                    val n = minOf(chunk, pcm.data.size - i)
                    val w = track.write(pcm.data, i, n)
                    if (w <= 0) break
                    if (st.heard == 0L) st.heard = System.currentTimeMillis()
                    Bus.level = Mic.loud(pcm.data.copyOfRange(i, i + n))
                    i += w
                    written += w
                }
                st.owed.decrementAndGet()
                if (st.skip) breakOff()
                if (st.written > 0 && st.heard > 0 && lastGapOf != gen) {
                    lastGapOf = gen
                    lastGap = maxOf(0, st.heard - st.written)
                    JLog.i("speed", "first sound $lastGap ms after the first words")
                }
            }
            track?.let { if (written > 0 && isSpeaking) drain(it, written, gen) }
        } finally {
            maker.cancel()
            track?.runCatching { pause(); flush(); release() }
            am.abandonAudioFocusRequest(focus)
            am.abandonAudioFocusRequest(overFocus)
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
