package bg.gerdjika.jarvis.audio

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.os.Process
import bg.gerdjika.jarvis.core.Bus
import bg.gerdjika.jarvis.core.JLog
import bg.gerdjika.jarvis.core.Prefs
import bg.gerdjika.jarvis.service.Rooster
import bg.gerdjika.jarvis.voice.Voice
import kotlinx.coroutines.CompletableDeferred
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.concurrent.thread
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * The one and only owner of the microphone. The same uninterrupted stream feeds the wake word, the recorder of
 * commands and the live conversation, so nothing said right after "Джарвис" is ever lost.
 */
class Mic(private val ctx: Context, private val onWake: (score: Float) -> Unit) {

    /**
     * What the room was like before he was called, and how loud his own voice is here. [talk] is how much of that time
     * somebody was speaking: a television, usually. All levels are in decibels below the loudest possible.
     */
    class Room(val db: Float, val talk: Float, val voice: Float) {
        val noisy get() = talk > .2f && db > -60f
        /** Only somebody who is clearly louder than the television can be told from it. */
        val clear get() = noisy && (voice <= SILENCE || voice - db >= 4f)
    }

    /** A command being recorded. */
    class Capture(
        private val vad: (ShortArray) -> Float,
        internal val preMs: Int,
        private val waitMs: Int,
        private val endMs: Int,
        private val needMs: Int = 160,
        /** No longer than this, whoever goes on talking. */
        private val mostMs: Int = 45_000,
        /** Asked once, when the recording really begins. */
        private val round: () -> Room? = { null },
        /** Told as soon as he falls silent for a moment, long before it is certain that he has finished... */
        private val onPause: ((ShortArray) -> Unit)? = null,
        /** ...and when it turns out that he had only drawn breath. */
        private val onMore: (() -> Unit)? = null,
    ) {
        val result = CompletableDeferred<ShortArray?>()
        private var buf = ShortArray(16_000 * 8)
        private var n = 0
        private var spoke = 0
        private var silence = 0
        private var waited = 0
        private var total = 0
        private var paused = false
        private var room: Room? = null
        private var gate = false
        private var maxMs = mostMs
        /** How loud he is, from the way he said the name and from what has followed. */
        var loud = SILENCE
            private set
        private var before = SILENCE
        var started = false
            private set
        var begun = false
            private set

        fun look() {
            val r = round()
            room = r
            gate = r?.clear == true
            maxMs = if (r?.noisy == true) minOf(15_000, mostMs) else mostMs
            loud = r?.voice ?: SILENCE
        }

        /** The first piece: what was heard just before, so that nothing is lost between the name and the command. */
        fun begin(pre: ShortArray) {
            begun = true
            append(pre)
            for (i in 0..pre.size - WakeWord.HOP step WakeWord.HOP) vad(pre.copyOfRange(i, i + WakeWord.HOP))
        }

        /**
         * With a television on in the room somebody is always talking, and a recording that waits for silence would never end.
         * What counts then is only a voice as near as his: well above the room and not far below his own.
         */
        private fun near(f: ShortArray, p: Float): Boolean {
            val r = room
            if (!gate || r == null) return true
            val l = db(f)
            if (p > 0.5f && l > r.db + 6) loud = maxOf(loud - .1f, l)
            var bar = r.db + 3
            if (loud - r.db > 9) bar = maxOf(bar, loud - (loud - r.db) * .6f)
            val level = maxOf(l, before)
            before = l
            return level > bar
        }

        private fun append(a: ShortArray) {
            if (n + a.size > buf.size) buf = buf.copyOf(maxOf(buf.size * 2, n + a.size))
            System.arraycopy(a, 0, buf, n, a.size)
            n += a.size
        }

        fun feed(f: ShortArray) {
            if (result.isCompleted) return
            append(f)
            val ms = f.size / 16
            // the detector finds words even in the rustle of an empty microphone; nobody speaks to him as quietly as that
            val p = vad(f).let { if (db(f) < HUSH) minOf(it, .2f) else it }
            val his = near(f, p)
            if (p > 0.5f && his) {
                spoke += ms
                silence = 0
                if (spoke >= needMs) started = true
                if (paused) {                                       // even a single short word may turn the answer round
                    paused = false
                    onMore?.invoke()
                }
            } else if (p < 0.35f || !his) {
                silence += ms
                if (!started) spoke = 0
            }
            if (!started) {
                waited += ms
                if (waited >= waitMs && spoke == 0) result.complete(null)          // never in the middle of a first word
                else if (waited > 1500 && n > 16_000 * 2) {        // drop the empty beginning
                    val keep = 16_000
                    System.arraycopy(buf, n - keep, buf, 0, keep)
                    n = keep
                }
                return
            }
            total += ms
            if (silence >= PAUSE_MS && !paused && onPause != null) {
                paused = true
                onPause.invoke(clip())
            }
            if (silence >= endMs || total >= maxMs) result.complete(clip())
        }

        /** What he has said so far, without the silence after it. */
        private fun clip(): ShortArray = buf.copyOf(maxOf(1600, n - maxOf(0, silence - if (gate) 520 else 260) * 16))

        fun finishNow() {
            if (!result.isCompleted) result.complete(if (started || n > 16_000) buf.copyOf(n) else null)
        }

        fun cancel() {
            if (!result.isCompleted) result.complete(null)
        }
    }

    /** One opening of the microphone. A slow old one can never come back to life next to a new one. */
    private class Ear { @Volatile var on = true }

    @Volatile private var ear: Ear? = null
    @Volatile private var capture: Capture? = null
    @Volatile var wakeOn = true
    @Volatile var liveSink: ((ShortArray) -> Unit)? = null
    /** A lecture or a meeting being recorded, for as long as it takes. */
    @Volatile var tape: ((ShortArray) -> Unit)? = null
    /** Told when somebody whom he does not know calls and calls. */
    @Volatile var onStranger: ((List<Who.Look>) -> Unit)? = null
    /** Told of two claps, if they are to mean anything. */
    @Volatile var onClaps: (() -> Unit)? = null
    /** Told of the first of them already, or of anything that could be it. */
    @Volatile var onKnock: (() -> Unit)? = null
    /** The page where he tries out his clapping hears of everything that is loud, and of what the everyday ear has against it; and nobody comes. */
    @Volatile var clapTest: ((Claps.Heard) -> Unit)? = null
    private val hands by lazy { Hands(ctx.assets.open("wake/hands.bin").use { it.readBytes() }) }
    /** What he has shown of his clapping; it is kept from one day to the next. */
    val clapLesson by lazy { Lesson.of(hands, runCatching { clapFile.readText() }.getOrDefault("")).also { Prefs.clapKnown = it.done } }
    private val clapFile get() = File(ctx.filesDir, "claps.json")
    private val claps by lazy { Claps(hands) { strictly(); onKnock?.invoke() }.also { asTaught(it) } }
    private var keen: Claps? = null

    private fun strictly() { claps.strict = room?.noisy == true || talkAround() > .12f }
    private fun asTaught(c: Claps) { c.floor = clapLesson.floor; c.fade = clapLesson.fade }

    /** Another two of his from the page, and he is judged by them as well from now on; null: all that he has shown is forgotten. */
    @Synchronized
    fun learnClaps(t: Two?) {
        if (t == null) clapLesson.forget() else clapLesson.add(t)
        Prefs.clapKnown = clapLesson.done
        asTaught(claps)
        if (t == null) JLog.i("claps", "all that he has shown is forgotten")
        runCatching { if (t == null) clapFile.delete() else clapFile.writeText(clapLesson.json()) }.onFailure { JLog.w("claps", "the lesson could not be kept", it) }
    }

    /**
     * The same noise for two ears: the one that works every day, and one that misses nothing. What counts is what the first one says; the second
     * one knows why, and it has worked out what a lesson needs.
     */
    private fun tryOut(f: ShortArray, tell: (Claps.Heard) -> Unit) {
        val k = keen ?: Claps.keen(hands).also { keen = it }
        var yes: Claps.Heard? = null
        val all = ArrayList<Claps.Heard>(2)
        claps.told = { if (it.kind == Claps.Kind.TWO) yes = it }
        claps.rest = Claps.HASTE
        k.told = { all += it }
        claps.feed(f)
        k.feed(f)
        claps.told = null
        claps.rest = Claps.REST
        if (yes != null) return tell(all.firstOrNull { it.kind == Claps.Kind.TWO } ?: yes!!)
        for (h in all) tell(if (h.kind != Claps.Kind.TWO) h else h.but(claps.objection(h) ?: Claps.Kind.NOISE))
    }
    /** While Jarvis talks the bar is higher, so that his own voice cannot call him. */
    @Volatile var speaking = false
    @Volatile var silenced = false

    private val am by lazy { ctx.getSystemService(AudioManager::class.java) }
    private var worker: Thread? = null
    private var wake: WakeWord? = null
    private val vad by lazy { Vad(ctx) }
    private val history = ShortArray(16_000 * 4)
    private var hp = 0
    private val injected = ConcurrentLinkedQueue<ShortArray>()
    private val holders = HashSet<String>()

    val isRunning get() = ear != null
    @Volatile private var room: Room? = null
    private var roomAt = 0L
    private var ownVoiceAt = 0L

    /** Several features can need the microphone; it stays open while at least one of them does. */
    @Synchronized
    fun hold(who: String) {
        holders += who
        if (ear == null) start()
    }

    @Synchronized
    fun release(who: String) {
        holders -= who
        if (holders.isEmpty()) stop()
    }

    private fun start() {
        if (ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            JLog.w("mic", "no permission")
            holders.clear()
            return
        }
        val before = worker
        val e = Ear()
        ear = e
        worker = thread(name = "jarvis-mic") {
            before?.join()
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
            loop(e)
        }
    }

    private fun stop() {
        ear?.on = false
        ear = null
        capture?.cancel()
        worker?.join(1200)
    }

    fun shutdown() {
        val t = synchronized(this) {
            holders.clear()
            stop()
            worker
        }
        t?.join()
        wake?.close()
        wake = null
    }

    @Suppress("MissingPermission")
    private fun open(): AudioRecord? {
        val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        for (src in intArrayOf(MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.MIC)) {
            val r = runCatching {
                AudioRecord(src, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min * 2, RATE))
            }.getOrNull() ?: continue
            if (r.state == AudioRecord.STATE_INITIALIZED) {
                runCatching { r.startRecording() }
                if (r.recordingState == AudioRecord.RECORDSTATE_RECORDING) return r
            }
            r.release()
        }
        return null
    }

    /**
     * While music comes out of the phone's own loudspeaker the microphone hears little else. Most phones can subtract
     * what they are playing themselves; it is switched on only for those moments, because in silence it costs clarity.
     */
    private inner class Echo(session: Int) {
        private val fx = if (Prefs.sp.getBoolean("noEcho", false)) null else runCatching { if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(session) else null }.getOrNull()
        private var on = false
        private var ticks = 0
        private var dead = 0
        private var refused = 0

        private fun loudspeaker() = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).none {
            it.type in setOf(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_BLE_HEADSET)
        }

        fun tick(f: ShortArray) {
            fx ?: return
            if (on) {
                dead = if (f.all { it.toInt() == 0 }) dead + 1 else 0
                if (dead > 40) {                                               // this phone answers with silence: never again
                    Prefs.sp.edit().putBoolean("noEcho", true).apply()
                    JLog.w("mic", "echo cancelling makes this microphone deaf, leaving it off")
                    set(false)
                    dead = 0
                    return
                }
            }
            if (++ticks % 12 != 0 || refused >= 2 || capture != null || Voice.isSpeaking) return       // never in the middle of a command
            val want = am.isMusicActive && !Prefs.sp.getBoolean("noEcho", false) && loudspeaker()
            if (want != on) set(want)
        }

        private fun set(v: Boolean) {
            val r = runCatching { fx?.setEnabled(v) }.getOrNull()
            on = v && fx?.enabled == true
            if (v && !on) refused++                                            // asking again and again would only disturb what is playing
            JLog.i("mic", "echo cancelling ${if (on) "on" else "off"}${if (r == android.media.audiofx.AudioEffect.SUCCESS) "" else " ($r)"}")
        }

        fun close() = runCatching { fx?.release() }
    }

    private fun loop(ear: Ear) {
        if (wake == null) {
            wake = runCatching { WakeWord(ctx) }.onFailure { JLog.w("wake", "model did not load", it) }.getOrNull()
        }
        wake?.reset()
        var rec: AudioRecord? = null
        var echo: Echo? = null
        val f = ShortArray(WakeWord.HOP)
        var cool = 0
        var p1 = 0f
        var q1 = 0f
        var p2 = 0f
        var q2 = 0f
        var fails = 0
        var slips = 0
        /** Everything that is done with what has just been heard. */
        fun frame() {
            remember(f)
            if (speaking || Voice.isSpeaking) ownVoiceAt = System.currentTimeMillis()
            val trial = clapTest
            val tell = onClaps
            if (trial == null && tell == null) Unit
            else if (capture != null || tape != null || System.currentTimeMillis() - ownVoiceAt < 900) { claps.reset(); keen?.reset() }
            else if (trial != null) { Bus.level = loud(f); tryOut(f, trial) }
            else {
                keen = null
                when (claps.feed(f)) {
                    1 -> tell?.invoke()
                    -1 -> claps.last?.let { h ->
                        val why = when (h.kind) { Claps.Kind.FAINT -> "too soft"; Claps.Kind.ECHO -> "they hang in the air"; else -> "not hands" }
                        JLog.i("claps", "two of something, but $why: ${"%.2f".format(h.hands)} of ${"%.2f".format(hands.sure)}, ${h.loud.toInt()} dB, ${h.gap} ms apart${if (claps.strict) ", while somebody is talking" else ""}: ${h.figures()}")
                    }
                    else -> Unit
                }
            }
            val c = capture
            if (c != null) {
                Bus.level = loud(f)
                if (c.begun) c.feed(f) else {
                    c.look()
                    vad.reset()
                    c.begin(if (c.preMs > 0) lastMs(c.preMs) else f)
                }
                if (c.result.isCompleted) {
                    room?.let { if (c.started && c.loud > SILENCE) room = Room(it.db, it.talk, c.loud) }
                    if (capture === c) capture = null
                }
            }
            liveSink?.invoke(f.copyOf())
            tape?.invoke(f.copyOf())

            if (wakeOn) {
                val p = runCatching { wake?.process(f) ?: 0f }.getOrElse {
                    JLog.w("wake", "process", it)
                    0f
                }
                val q = wake?.calm ?: 0f
                Bus.wakeScore.value = maxOf(p, q)
                lesson?.let { attempt(maxOf(p, q), it) }
                if (cool > 0) cool--
                val last = at(0)
                if (wake?.awake == true) spoken[last] = roomVad.feed(f) > .5f && levels[last] > HUSH else { if (spoken[last]) roomVad.reset(); spoken[last] = false }
                val need = if (System.currentTimeMillis() < Voice.deafUntil) 2f else if (speaking || Voice.isSpeaking) maxOf(0.8f, Prefs.wakeThreshold) else Prefs.wakeThreshold
                // two frames in a row, so that a single slip does not count
                val best = maxOf(p, q)
                val asBefore = maxOf(p1, q1)
                // a voice that is certainly his does not have to say the word quite so clearly
                val low = if (need < 1f && Who.on) need - .08f else need
                if (best < low) { looks = 0; look = null }                       // the next word is another one, and maybe another man's
                if (best >= low && asBefore >= low * 0.7f && cool == 0) {
                    val out = standsOut()
                    if (capture == null) lookRound(called = true)
                    val strict = minOf(.95f, need + .17f)
                    fun new(x: Float) = p >= x && p1 >= x * 0.7f
                    fun old(x: Float) = q >= x && q1 >= x * 0.7f
                    // In front of a talking television only the ear that was trained there counts, and nearness: a word on the
                    // screen is as loud as the screen has been all along, while he sits closer. Over twelve hours of speech
                    // from a loudspeaker across the room this took the false calls from twelve an hour to less than one.
                    val tv = (room?.noisy == true || talkAround() > .12f) && !am.isMusicActive
                    val own = Prefs.hisLevel != 0f && nameLevel() >= Prefs.hisLevel - 4f            // people next to him may be just as loud as he is
                    // Both ears agree: in a car that is good enough (a wrong call in half an hour of uninterrupted talk), and so it is for a
                    // voice as near as his.
                    val both = minOf(p, q) >= .85f && best >= .93f && asBefore >= .6f
                    // Whoever is not heard says it once more. No film says a word like his name twice in ten seconds.
                    val now = System.currentTimeMillis()
                    if (now - missedAt > 900) missedBefore = missedAt
                    val twice = now - missedBefore < 12_000 && (new(.85f) || old(.9f))
                    val road = bg.gerdjika.jarvis.tools.Road.on
                    val near = both && (road || own && minOf(p, q) >= .95f)
                    // Whose voice is it? Looked at up to three times, because the word may not have been finished the first time.
                    if (looks < 3 && Who.on) {
                        looks++
                        val l = Who.word(lastMs(2000))
                        if (l != null && (looks == 1 || look == null || l.score > look!!.score)) look = l
                    }
                    val l = if (looks == 0) null else look
                    // Where something else sounds as well, less of him is left in it. And even in a quiet room he is not quite the man of the lesson:
                    // tried with voices as they are on another day, this halved the calls that he had to repeat.
                    val din = speaking || Voice.isSpeaking || Voice.over || am.isMusicActive
                    val ease = if (road) .24f else if (din) .20f else if (tv) .15f else if (Who.early) .07f else .03f
                    // An alarm or a call of this very phone: a voice still half asleep, a song on top of it, and nobody to be kept waiting.
                    val strange = l != null && l.strange(if (twice) ease + (if (ease < .1f) .09f else .06f) else ease) && Bus.ringing.value.isEmpty() && !Rooster.ringing()
                    // One ear alone is taken in by plates, doors and other people's words: in two days of real life that was two false calls out of
                    // three. So the other one has to agree at least a little within the same quarter of a second; and from somebody much softer than
                    // he usually is, more than a little. Of a hundred real calls across a room this costs one or two, and the second time he is heard.
                    val p3 = maxOf(p, p1, p2)
                    val q3 = maxOf(q, q1, q2)
                    val hint = q3 >= .1f || p >= .95f
                    val soft = Prefs.hisLevel != 0f && nameLevel() < Prefs.hisLevel - 9f
                    val sound = if (tv) near || twice || hint && (out >= FAR && new(need) || out >= NEARER && new(strict) || out >= FAINT && new(if (own) .95f else SURE))
                    else if (din) new(need) && hint || old(strict) && p3 >= .1f
                    else (new(need) && q3 >= .2f || old(strict) && p3 >= .2f) && (!soft || minOf(p3, q3) >= .3f && maxOf(p3, q3) >= .9f)
                    if (l?.his == true && (new(low) || old(need)) || sound && !strange) {
                        missedAt = 0L
                        cool = 18
                        callLevel = nameLevel()
                        callAt = System.currentTimeMillis()
                        caller = l
                        sure = !tv || own || out >= 10f || twice || near || l?.his == true
                        l?.let { Who.note(it, true) }
                        Who.shown.value = l?.takeIf { it.his }?.percent
                        JLog.i("wake", "heard, score ${"%.2f".format(p)} and ${"%.2f".format(q)}, ${out.toInt()} dB above the room${if (tv) ", where somebody is talking" else ""}, at ${callLevel.toInt()} dB${if (own) ", as usual" else ""}${if (tv && twice) ", for the second time" else ""}${if (l == null) "" else ", ${if (l.his) "his voice" else "perhaps his voice"}: $l"}")
                        Bus.wakeHits.value++
                        onWake(best)
                    } else {
                        if (best >= .85f) missedAt = now
                        if (strange && sound) {
                            if (now - strangeAt > 1500) {
                                Who.note(l!!, false)
                                if (talkAround() < .3f && !din && !road) Who.insists(l)?.let { onStranger?.invoke(it) }
                            }
                            strangeAt = now
                            turnedAway = l
                        }
                        if (l != null && looks == 3 && l.strange() && !din && !road) { looks = 4; Who.alien(l, sentence = false) }
                        val why = if (strange && sound) 1 else if (tv) 2 else 3
                        if (why != whyLast || now - whyAt > 700) JLog.i("wake", "taken for ${if (strange && sound) "somebody else ($l)" else if (tv) "the television" else "another word"}: ${"%.2f".format(p)} and ${"%.2f".format(q)}, ${"%.1f".format(out)} dB above the rest of it")
                        whyLast = why
                        whyAt = now
                    }
                }
                q2 = q1
                p2 = p1
                q1 = q
                p1 = p
            }
        }
        JLog.i("mic", "open")
        while (ear.on) {
            val inj = injected.poll()
            if (inj != null) {                                       // test audio replaces the microphone
                System.arraycopy(inj, 0, f, 0, f.size)
                Thread.sleep(78)
            } else {
                if (rec == null) {
                    rec = open()
                    if (rec == null) {
                        if (fails++ % 20 == 0) JLog.w("mic", "cannot open, try ${fails}")
                        Thread.sleep(500)
                        if (injected.isEmpty()) continue
                    } else {
                        echo?.close()
                        echo = Echo(rec.audioSessionId)
                    }
                }
                var got = 0
                val r = rec
                while (r != null && got < f.size && ear.on) {
                    val n = r.read(f, got, f.size - got)
                    if (n <= 0) {
                        JLog.w("mic", "read $n, reopening")
                        r.release()
                        rec = null
                        break
                    }
                    got += n
                }
                if (got < f.size) continue
                fails = 0
                echo?.tick(f)
            }

            try {
                frame()
            } catch (e: Exception) {                                     // whatever has gone wrong with these 80 ms, he goes on listening
                if (slips++ % 100 == 0) JLog.w("mic", "a slip, the ${slips}th", e)
            }
        }
        echo?.close()
        rec?.runCatching { stop(); release() }
        Bus.level = 0f
        JLog.i("mic", "closed")
    }

    /** The loudness of the last half minute, one number for every 80 ms, and which of them were part of a conversation with him. */
    private val levels = FloatArray(HALF_MINUTE + NAME)
    private val ours = BooleanArray(HALF_MINUTE + NAME)
    private val spoken = BooleanArray(HALF_MINUTE + NAME)
    private val roomVad by lazy { Vad(ctx) }
    private var lp = 0
    private var ln = 0

    /** By how much the last second was louder than nearly everything in the half minute before it. */
    private fun standsOut(): Float {
        val before = (NAME until ln).map { at(it) }.filter { !ours[it] }.map { levels[it] }.sorted()
        return if (before.size < 40) 99f else nameLevel() - before[(before.size - 1) * 95 / 100]        // has only just begun to listen
    }

    /** Where the frame [i] frames ago is kept; 0 is the newest. */
    private fun at(i: Int) = (lp - 1 - i + 2 * levels.size) % levels.size

    /** The loudest moment of the last second and a half. */
    private fun nameLevel(): Float = (0 until minOf(NAME, ln)).maxOfOrNull { levels[at(it)] } ?: SILENCE

    /** The last moment at which something sounded like his name and was not believed, and the same one utterance earlier. */
    private var missedAt = 0L
    private var missedBefore = 0L
    @Volatile private var callLevel = SILENCE
    @Volatile private var callAt = 0L
    /** The last call can hardly have come out of a television. */
    @Volatile var sure = true
        private set

    /** The last call was followed by something sensible, so it was his voice and not an actor's. [vouched]: and what followed sounded like him beyond doubt. */
    fun itWasHim(vouched: Boolean = false) {
        if (callLevel <= SILENCE || System.currentTimeMillis() - callAt > 45_000) return
        Prefs.hisLevel = if (Prefs.hisLevel == 0f) callLevel else Prefs.hisLevel * .75f + callLevel * .25f
        callLevel = SILENCE
        if (!noisy) caller?.let { Who.learn(it, sentence = false, vouched = vouched) }
        caller = null
    }

    /** How much the one who called sounded like him; null when nobody has looked or could tell. */
    @Volatile var caller: Who.Look? = null
        private set
    private var look: Who.Look? = null
    private var looks = 0
    private var strangeAt = 0L
    private var whyLast = 0
    private var whyAt = 0L
    /** Somebody has been taken for a stranger a moment ago. Should the owner then have to press the button, it was he after all. */
    @Volatile private var turnedAway: Who.Look? = null
    fun turnedAway(): Who.Look? = turnedAway.takeIf { System.currentTimeMillis() - strangeAt < 25_000 }.also { turnedAway = null }

    /** Told of every attempt at the name while he is being taught: how clear it was, and what it sounded like. */
    @Volatile var lesson: ((Float, ShortArray) -> Unit)? = null
    private val tries = ArrayList<Float>()
    private var hushed = 0

    /** The word lies just before the moment at which it is recognised, however long the page takes to notice. */
    private fun attempt(s: Float, tell: (Float, ShortArray) -> Unit) {
        if (tries.isEmpty() && s <= .10f) return
        tries += s
        hushed = if (s < .06f) hushed + 1 else 0
        if (hushed < 8 && tries.size < 28) return
        val top = tries.max()
        val ago = tries.size - 1 - tries.indexOfFirst { it >= top * .9f }
        tries.clear()
        hushed = 0
        tell(top, back(maxOf(0, ago - 2) * 80, 1700))
    }

    /** What was heard for [ms] until [ago] ms ago. */
    private fun back(ago: Int, ms: Int): ShortArray = lastMs(minOf(4000, ago + ms)).let { it.copyOf(maxOf(0, it.size - ago * 16)) }

    /** How loud it is in the room without him, as far as that is known. */
    val still: Float get() = room?.takeIf { it.noisy && System.currentTimeMillis() - roomAt < 60_000 }?.db ?: SILENCE

    /** How much of the last half minute somebody else was talking, here or on a screen. A film falls silent now and then; it is still a film. */
    private fun talkAround(): Float {
        var n = 0
        var t = 0
        for (i in NAME until ln) {
            val k = at(i)
            if (ours[k]) continue
            n++
            if (spoken[k]) t++
        }
        return if (n < 40) 0f else t.toFloat() / n
    }

    private fun remember(f: ShortArray) {
        levels[lp] = db(f)
        spoken[lp] = false
        ours[lp] = capture != null || speaking || Voice.isSpeaking || System.currentTimeMillis() - ownVoiceAt < 600
        lp = (lp + 1) % levels.size
        if (ln < levels.size) ln++
        synchronized(history) {
            for (v in f) {
                history[hp] = v
                hp = (hp + 1) % history.size
            }
        }
    }

    /** Listens back over the last four seconds; when he has just been called, the end of that is his voice and the rest is the room. */
    private fun lookRound(called: Boolean) {
        val now = System.currentTimeMillis()
        if (now - ownVoiceAt < 4300) {                                         // that would only be Jarvis himself
            if (now - roomAt > 10 * 60_000) {
                room = null
                noisy = false
            }
            return
        }
        val all = lastMs(4000)
        val cut = if (called) all.size - 1400 * 16 else all.size
        vad.reset()
        val levels = ArrayList<Float>()
        var talk = 0
        for (i in 0..cut - WakeWord.HOP step WakeWord.HOP) {
            val f = all.copyOfRange(i, i + WakeWord.HOP)
            if (vad.feed(f) > .5f) talk++
            levels += db(f)
        }
        var voice = SILENCE
        for (i in cut..all.size - WakeWord.HOP step WakeWord.HOP) voice = maxOf(voice, db(all.copyOfRange(i, i + WakeWord.HOP)))
        room = Room(levels.sorted().let { it[(it.size - 1) * 8 / 10] }, talk.toFloat() / levels.size, voice)
        roomAt = now
        noisy = room?.noisy == true
    }

    fun lastMs(ms: Int): ShortArray = synchronized(history) {
        val n = minOf(ms * 16, history.size)
        ShortArray(n) { history[(hp - n + it + history.size * 2) % history.size] }
    }

    /**
     * Record one utterance. [preMs] of already heard sound is put in front of it. [open]: everything that sounds like speech counts, however
     * quiet; in a lesson the names that he has just said would otherwise pass for a television, and the quieter half of his sentence with it.
     * With the radio on in the car that would never end, so a quarter of a minute has to do.
     */
    fun record(preMs: Int, waitMs: Int, endMs: Int, needMs: Int = 160, open: Boolean = false, onPause: ((ShortArray) -> Unit)? = null, onMore: (() -> Unit)? = null): Capture {
        capture?.cancel()
        val c = Capture({ vad.feed(it) }, preMs, waitMs, endMs, needMs, if (open) 15_000 else 45_000, round = {
            // music from this very phone has just been stopped, so the room is quieter than it was
            if (open || Bus.musicWasOn && !Bus.far) null else {
                if (System.currentTimeMillis() - roomAt > 25_000) lookRound(called = false)
                room
            }
        }, onPause = onPause, onMore = onMore)
        capture = c
        return c
    }

    fun stopRecording(send: Boolean) {
        capture?.let { if (send) it.finishNow() else it.cancel() }
        capture = null
    }

    val isRecording get() = capture != null

    fun inject(pcm: ShortArray) {
        var i = 0
        while (i < pcm.size) {
            val a = ShortArray(WakeWord.HOP)
            System.arraycopy(pcm, i, a, 0, minOf(a.size, pcm.size - i))
            injected.add(a)
            i += a.size
        }
    }

    companion object {
        const val RATE = 16_000
        /** Somebody else is talking in the room, most likely a television. */
        @Volatile var noisy = false
            private set
        const val SILENCE = -90f
        private const val HUSH = -72f              // about 40 dB in the room: quieter than a whisper across the table
        private const val HALF_MINUTE = 375
        private const val NAME = 18                // frames in which his "Джарвис" lies when it is recognised
        private const val NEARER = 4f
        private const val FAR = 10f
        private const val FAINT = -3f              // below this it came from further away than whoever has been talking
        private const val SURE = .99f
        private const val PAUSE_MS = 340

        fun db(f: ShortArray): Float {
            var s = 0.0
            for (v in f) s += v.toDouble() * v
            return (20 * log10(sqrt(s / f.size) / 32768 + 1e-6)).toFloat()
        }

        fun loud(f: ShortArray): Float {
            var s = 0.0
            for (v in f) s += v.toDouble() * v
            val db = 20 * log10(sqrt(s / f.size) / 32768 + 1e-6)
            return ((db + 52) / 40).toFloat().coerceIn(0f, 1f)
        }

        fun wav(pcm: ShortArray, rate: Int = RATE): ByteArray {
            val b = java.nio.ByteBuffer.allocate(44 + pcm.size * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            b.put("RIFF".toByteArray()).putInt(36 + pcm.size * 2).put("WAVEfmt ".toByteArray()).putInt(16)
                .putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
                .put("data".toByteArray()).putInt(pcm.size * 2)
            b.asShortBuffer().put(pcm)
            return b.array()
        }
    }
}
