package bg.gerdjika.jarvis.audio

import android.util.Base64
import bg.gerdjika.jarvis.core.JLog
import bg.gerdjika.jarvis.core.Prefs
import bg.gerdjika.jarvis.core.Vault
import bg.gerdjika.jarvis.tools.Kit
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Knows his voice from other people's and from those on the television, entirely on the phone. Nothing that is said is kept, only the
 * numbers it comes down to, and they are locked with a key that never leaves the phone's secure hardware.
 *
 * It is good manners and not a lock: a recording of him would pass. What is behind the lock screen stays there whoever asks.
 */
object Who {
    /** How much a piece of speech sounds like him and how much of that it takes. [ms]: for how long somebody has spoken in it. */
    class Look internal constructor(val score: Float, val bar: Float, val ms: Int, internal val print: FloatArray, internal val first: Float, private val took: Long, val mixed: Boolean = false) {
        /** Clearly him: hardly one stranger in a hundred comes as near as this. */
        val his get() = score >= bar + SURE
        /** Somebody else. [ease]: how much is to be forgiven, because there is noise around him. */
        fun strange(ease: Float = 0f) = score < bar - ease
        /** For people: 100 is he himself. */
        val percent get() = ((score + .05f) / .8f * 100).toInt().coerceIn(0, 100)
        override fun toString() = "${"%.2f".format(score)} of ${"%.2f".format(bar)}, $ms ms of speech${if (mixed) " among others" else ""} weighed in $took"
    }

    /** What has been learnt about him: his name for Jarvis from near and from further away, a sentence, and what his real calls have added since. */
    internal class Person(val near: FloatArray, val far: FloatArray, val talk: FloatArray?, val start: Float = WORD) {
        @Volatile var livedWord: FloatArray? = null
        @Volatile var livedTalk: FloatArray? = null
        // never changed, only replaced: the ear reads them at the same moment at which somebody else adds to them
        @Volatile var words = emptyList<Float>()                         // how much his last calls sounded like him
        @Volatile var talks = emptyList<Float>()
        @Volatile var alienWords = emptyList<Float>()                    // and how much those of everybody else
        @Volatile var alienTalks = emptyList<Float>()

        fun first(p: FloatArray) = maxOf(Timbre.dot(p, near), Timbre.dot(p, far), talk?.let { Timbre.dot(p, it) } ?: -1f)
        fun score(p: FloatArray) = maxOf(first(p), livedWord?.let { Timbre.dot(p, it) } ?: -1f, livedTalk?.let { Timbre.dot(p, it) } ?: -1f)

        fun bar(ms: Int): Float {
            val t = ((ms - 900) / 900f).coerceIn(0f, 1f)
            return line(words, alienWords, start) * (1 - t) + line(talks, alienTalks, start + TALK - WORD) * t
        }
    }

    /**
     * Where he ends and the others begin. Every voice, phone and room is different, so it starts from what was true for fifty people and then
     * goes by what is heard here: well above the usual stranger, and always at a safe distance from his own calls.
     */
    internal fun line(his: Collection<Float>, others: Collection<Float>, start: Float): Float {
        var b = if (others.size < 6) start else others.sorted()[others.size / 2] + .27f
        if (his.size >= 8) {
            val low = his.sorted()[his.size / 10]
            b = if (others.size < 6) maxOf(b, low - .20f) else b
            b = minOf(b, low - .10f)
        }
        return b.coerceIn(start - .06f, start + .16f)
    }

    /** One of the last calls, for whoever wants to see how well he is known. */
    class Seen(val percent: Int, val his: Boolean, val at: Long = System.currentTimeMillis())
    val seen = MutableStateFlow<List<Seen>>(emptyList())
    fun note(l: Look, let: Boolean) { seen.value = (listOf(Seen(l.percent, let)) + seen.value).take(6) }

    /** Whom he is talking to, for the screen: how much of a hundred that is his owner. Nothing while that is not certain. */
    val shown = MutableStateFlow<Int?>(null)

    private const val WORD = .30f
    private const val TALK = .37f
    private const val SURE = .16f
    private const val FILE = "wake/who.onnx"

    private var net: SpeakerEmbeddingExtractor? = null
    private var failed = false
    private var word = FloatArray(0)
    private var talk = FloatArray(0)
    @Volatile private var him: Person? = null
    @Volatile private var read = false

    private fun him(): Person? {
        if (!read) synchronized(this) {
            if (!read) {
                him = runCatching { Vault.get("voice").takeIf { it.isNotEmpty() }?.let { open(it) } }.onFailure { JLog.w("who", "what was known cannot be read", it) }.getOrNull()
                read = true
            }
        }
        return him
    }

    val taught get() = him() != null
    /** Only he is listened to: he has been learnt, and he wants it so. */
    val on get() = Prefs.onlyHim && taught

    /** Before ten in the morning a voice is lower and hoarser than the one he was learnt from. */
    val early get() = java.time.LocalTime.now().hour in 4..9

    /** So that the first call does not have to wait for it. */
    fun warm() { if (on && net == null && !failed) Kit.scope.launch(Dispatchers.Default) { ready() } }

    @Synchronized
    private fun ready(): SpeakerEmbeddingExtractor? {
        net?.let { return it }
        if (failed) return null
        val t = System.currentTimeMillis()
        return runCatching {
            val b = ByteBuffer.wrap(Kit.ctx.assets.open("wake/who_mean.bin").use { it.readBytes() }).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
            val n = b.remaining() / 2
            word = FloatArray(n).also { b.get(it) }
            talk = FloatArray(n).also { b.get(it) }
            SpeakerEmbeddingExtractor(Kit.ctx.assets, SpeakerEmbeddingExtractorConfig(FILE, 2, false, "cpu")).also {
                check(it.dim() == n) { "${it.dim()} numbers instead of $n" }
                net = it
                JLog.i("who", "ready in ${System.currentTimeMillis() - t} ms")
            }
        }.onFailure { failed = true; JLog.w("who", "the model did not load", it) }.getOrNull()
    }

    /** Gives the memory back when nobody needs it. */
    @Synchronized
    fun rest() {
        net?.runCatching { release() }
        net = null
    }

    @Synchronized
    private fun print(s: Timbre.Speech): FloatArray? {
        val n = ready() ?: return null
        return runCatching {
            val top = s.pcm.maxOf { kotlin.math.abs(it.toInt()) }.coerceAtLeast(60)
            val x = FloatArray(s.pcm.size) { s.pcm[it] * .5f / top }
            val st = n.createStream()
            try {
                st.acceptWaveform(x, Mic.RATE)
                st.inputFinished()
                Timbre.own(n.compute(st), word, talk, s.ms)
            } finally { st.release() }
        }.onFailure { JLog.w("who", "listening", it) }.getOrNull()
    }

    private fun look(s: Timbre.Speech?): Look? {
        val h = him() ?: return null
        val t = System.currentTimeMillis()
        val p = print(s ?: return null) ?: return null
        return Look(h.score(p), h.bar(s.ms), s.ms, p, h.first(p), System.currentTimeMillis() - t, s.mixed)
    }

    /** The word at the end of [pcm]: who has said it? Null when nobody can tell. */
    fun word(pcm: ShortArray): Look? = if (!on) null else look(Timbre.word(pcm))

    /** The same about a whole sentence, which says much more about a voice. [room]: how loud it is there anyway. */
    fun talk(pcm: ShortArray, room: Float = Mic.SILENCE): Look? = if (!on) null else look(Timbre.talk(pcm, room))

    /** For how long somebody speaks in it. */
    fun long(pcm: ShortArray): Int = Timbre.talk(pcm)?.ms ?: 0

    /** The words that are being answered at this moment are certainly his, whatever else is talking in the room. */
    @Volatile var sure = false
    /** What the last thing said to him sounded like; null when it was written. */
    @Volatile var last: Look? = null

    /** "Do you know who I am?" */
    fun verdict(): String {
        val l = last
        return when {
            !taught -> "Not yet, sir. Teach me your voice, and I shall never mistake you for anybody else."
            !Prefs.onlyHim -> "I listen to everybody at the moment, sir. Say \"only me\", and I shall look closer."
            l == null -> "In writing everybody sounds the same, sir."
            l.his -> "${l.percent} percent you, sir. The rest is the microphone."
            l.strange() -> "I do not believe that we have been introduced."
            else -> "You sound almost like yourself, sir. Have you caught a cold?"
        }
    }

    // ------------------------------------------------------------------ learning

    /** What has come of a lesson: how many of the takes were of use, how much they sound alike, and whether the sentence sounds like somebody else. */
    class Lesson(val good: Int, val alike: Float, val apart: Boolean = false) { val ok get() = good >= 3 && alike >= .30f && !apart }

    /**
     * He has said the name a few times and perhaps read a sentence. Each take is also heard as it would sound from across the room,
     * so that he does not have to walk about while he is being learnt.
     */
    fun teach(names: List<ShortArray>, sentence: ShortArray?): Lesson {
        val t = System.currentTimeMillis()
        val cut = names.mapNotNull { Timbre.word(it) }.filter { !it.mixed }
        val prints = cut.mapNotNull { s -> print(s)?.let { s to it } }
        if (prints.size < 3) return Lesson(prints.size, 0f)
        fun alike(p: FloatArray, all: List<FloatArray>) = all.filter { it !== p }.let { Timbre.dot(p, Timbre.mean(it)) }
        var good = prints
        while (good.size > 3) {                                          // a cough, or somebody else has said it for him
            val worst = good.minBy { alike(it.second, good.map { g -> g.second }) }
            if (alike(worst.second, good.map { it.second }) >= .38f) break
            good = good - worst
        }
        val all = good.map { it.second }
        val mean = all.map { alike(it, all) }.average().toFloat()
        val lesson = Lesson(good.size, mean)
        JLog.i("who", "learnt from ${good.size} of ${names.size}, alike ${"%.2f".format(mean)}")
        if (!lesson.ok) return lesson
        fun around(s: Timbre.Speech, n: Int) = (0..2).mapNotNull { k -> print(Timbre.Speech(Timbre.away(s.pcm, k, n), s.ms)) }
        val away = good.mapIndexed { i, (s, _) -> around(s, i) }
        val far = away.flatten()
        val start = first(all, away)
        val said = sentence?.let { Timbre.talk(it) }?.takeIf { it.ms >= 1200 }
        val own = said?.let { print(it) }
        if (own != null) Timbre.dot(own, Timbre.mean(all)).let { a ->
            JLog.i("who", "the sentence is ${"%.2f".format(a)} like the names")
            if (a < .12f) return Lesson(good.size, mean, apart = true)    // two people, or something else was heard in the place of the names
        }
        val talked = own?.let { listOf(it) + around(said, 77) }
        val h = Person(Timbre.mean(all), Timbre.mean(far.ifEmpty { all }), talked?.let { Timbre.mean(it) }, start)
        him = h
        read = true
        save(h)
        JLog.i("who", "that is his voice now${if (h.talk != null) ", sentence and all" else ""}, the line at ${"%.2f".format(start)}, after ${System.currentTimeMillis() - t} ms")
        return lesson
    }

    /**
     * The lesson itself says where the line belongs to begin with: each take, as it would sound from across the room, is judged by what was
     * learnt from the others. With fifty people, two thirds of the strangers whom one line for everybody had let in stayed out this way.
     */
    internal fun first(near: List<FloatArray>, away: List<List<FloatArray>>): Float {
        val s = ArrayList<Float>()
        for (i in near.indices) {
            val a = Timbre.mean(near.filterIndexed { j, _ -> j != i })
            val b = away.filterIndexed { j, _ -> j != i }.flatten().takeIf { it.isNotEmpty() }?.let { Timbre.mean(it) } ?: a
            for (v in away[i]) s += maxOf(Timbre.dot(v, a), Timbre.dot(v, b))
        }
        if (s.size < 6) return WORD
        return (s.sorted()[s.size / 5] - .24f).coerceIn(.27f, .42f)
    }

    /** What he has said has turned out to be meant for him, so it was his voice: with every call it is known a little better. */
    fun learn(l: Look, sentence: Boolean, vouched: Boolean = false) {
        val h = him() ?: return
        // only what the lesson itself vouches for, or what comes with a long sentence that was his beyond doubt; or he would drift away to whoever talks most
        if (l.mixed || l.first < l.bar + if (vouched) -.22f else .04f) return
        if (sentence) {
            if (l.ms < 1200) return
            h.livedTalk = mix(h.livedTalk, l.print)
            h.talks = (h.talks + l.score).takeLast(40)
        } else {
            h.livedWord = mix(h.livedWord, l.print)
            h.words = (h.words + l.score).takeLast(40)
        }
        Kit.scope.launch(Dispatchers.IO) { save(h) }
    }

    /** That was not he. What strangers sound like on this phone is worth knowing too; only the figure is kept, nothing of the voice. */
    fun alien(l: Look, sentence: Boolean) {
        val h = him() ?: return
        if (sentence) h.alienTalks = (h.alienTalks + l.score).takeLast(30) else h.alienWords = (h.alienWords + l.score).takeLast(30)
        if (++aliens % 5 == 0) Kit.scope.launch(Dispatchers.IO) { save(h) }
    }

    private var aliens = 0
    private val calls = ArrayDeque<Pair<Long, Look>>()

    /**
     * Somebody has been turned away. Three times within a good minute, and always the same voice: nobody on a screen does that. Then it is
     * either a guest or the owner with a cold, and only the owner can tell.
     */
    @Synchronized
    fun insists(l: Look): List<Look>? {
        val now = System.currentTimeMillis()
        calls.addLast(now to l)
        while (now - calls.first().first > 75_000) calls.removeFirst()
        if (calls.size < 3) return null
        val all = calls.map { it.second }
        val same = Timbre.mean(all.map { it.print })
        if (all.any { Timbre.dot(it.print, same) < .5f }) return null
        calls.clear()
        return all
    }

    /** He says that it was he. So that is what he sounds like today, and he is known by it from now on. */
    fun thatWasHe(l: List<Look>) {
        val h = him() ?: return
        h.livedWord = Timbre.mean(l.map { it.print })
        h.words = emptyList()
        h.alienWords = emptyList()
        Kit.scope.launch(Dispatchers.IO) { save(h) }
        JLog.i("who", "that was he after all, and now it is known")
    }

    private fun mix(old: FloatArray?, p: FloatArray) = if (old == null) p else Timbre.unit(FloatArray(p.size) { old[it] * .88f + p[it] * .12f })

    fun forget() {
        him = null
        read = true
        Vault.put("voice", "")
        Prefs.onlyHim = false
        seen.value = emptyList()
        rest()
        JLog.i("who", "forgotten")
    }

    /** A picture that nobody else's voice would give: sixty strokes of different length, for the screen. */
    fun emblem(): FloatArray? = him()?.let { h ->
        val a = h.talk ?: h.near
        val n = 72
        val v = FloatArray(n) { i -> (0 until a.size / n).sumOf { k -> kotlin.math.abs(a[i * (a.size / n) + k]).toDouble() }.toFloat() }
        val lo = v.min()
        val hi = v.max()
        FloatArray(n) { ((v[it] - lo) / (hi - lo).coerceAtLeast(1e-6f)) }
    }

    // ------------------------------------------------------------------ kept under lock and key

    @Synchronized
    private fun save(h: Person) {
        fun put(o: JSONObject, k: String, v: FloatArray?) { if (v != null) o.put(k, ByteBuffer.allocate(v.size * 4).order(ByteOrder.LITTLE_ENDIAN).also { b -> v.forEach { b.putFloat(it) } }.array().let { Base64.encodeToString(it, Base64.NO_WRAP) }) }
        val o = JSONObject().put("v", 1).put("start", h.start.toDouble())
        put(o, "near", h.near); put(o, "far", h.far); put(o, "talk", h.talk); put(o, "word+", h.livedWord); put(o, "talk+", h.livedTalk)
        for ((k, l) in listOf("words" to h.words, "talks" to h.talks, "words-" to h.alienWords, "talks-" to h.alienTalks)) o.put(k, JSONArray(l.map { it.toDouble() }))
        if (him === h) Vault.put("voice", o.toString())
    }

    private fun open(s: String): Person {
        val o = JSONObject(s)
        fun get(k: String): FloatArray? = o.optString(k).takeIf { it.isNotEmpty() }?.let { ByteBuffer.wrap(Base64.decode(it, Base64.NO_WRAP)).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().let { b -> FloatArray(b.remaining()).also { a -> b.get(a) } } }
        return Person(get("near")!!, get("far")!!, get("talk"), o.optDouble("start", WORD.toDouble()).toFloat()).also { p ->
            p.livedWord = get("word+")
            p.livedTalk = get("talk+")
            fun list(k: String) = o.optJSONArray(k)?.let { a -> (0 until a.length()).map { a.getDouble(it).toFloat() } }.orEmpty()
            p.words = list("words")
            p.talks = list("talks")
            p.alienWords = list("words-")
            p.alienTalks = list("talks-")
        }
    }
}
