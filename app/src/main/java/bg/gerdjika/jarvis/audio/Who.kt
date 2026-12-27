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
    class Look internal constructor(val score: Float, val bar: Float, val ms: Int, internal val print: FloatArray, internal val first: Float) {
        /** Clearly him: hardly one stranger in a hundred comes as near as this. */
        val his get() = score >= bar + SURE
        /** Somebody else. [ease]: how much is to be forgiven, because there is noise around him. */
        fun strange(ease: Float = 0f) = score < bar - ease
        /** For people: 100 is he himself. */
        val percent get() = ((score + .05f) / .8f * 100).toInt().coerceIn(0, 100)
        override fun toString() = "${"%.2f".format(score)} of ${"%.2f".format(bar)} in $ms ms"
    }

    /** What has been learnt about him: his name for Jarvis from near and from further away, a sentence, and what his real calls have added since. */
    internal class Person(val near: FloatArray, val far: FloatArray, val talk: FloatArray?) {
        var livedWord: FloatArray? = null
        var livedTalk: FloatArray? = null
        val words = ArrayDeque<Float>()                                  // how much his last calls sounded like him
        val talks = ArrayDeque<Float>()
        val alienWords = ArrayDeque<Float>()                             // and how much those of everybody else
        val alienTalks = ArrayDeque<Float>()

        fun first(p: FloatArray) = maxOf(Timbre.dot(p, near), Timbre.dot(p, far), talk?.let { Timbre.dot(p, it) } ?: -1f)
        fun score(p: FloatArray) = maxOf(first(p), livedWord?.let { Timbre.dot(p, it) } ?: -1f, livedTalk?.let { Timbre.dot(p, it) } ?: -1f)

        fun bar(ms: Int): Float {
            val t = ((ms - 900) / 900f).coerceIn(0f, 1f)
            return line(words, alienWords, WORD) * (1 - t) + line(talks, alienTalks, TALK) * t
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

    private const val WORD = .30f
    private const val TALK = .40f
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
        val p = print(s ?: return null) ?: return null
        return Look(h.score(p), h.bar(s.ms), s.ms, p, h.first(p))
    }

    /** The word at the end of [pcm]: who has said it? Null when nobody can tell. */
    fun word(pcm: ShortArray): Look? = if (!on) null else look(Timbre.word(pcm))

    /** The same about a whole sentence, which says much more about a voice. [room]: how loud it is there anyway. */
    fun talk(pcm: ShortArray, room: Float = Mic.SILENCE): Look? = if (!on) null else look(Timbre.talk(pcm, room))

    /** For how long somebody speaks in it. */
    fun long(pcm: ShortArray): Int = Timbre.talk(pcm)?.ms ?: 0

    /** The words that are being answered at this moment are certainly his, whatever else is talking in the room. */
    @Volatile var sure = false

    // ------------------------------------------------------------------ learning

    /** What has come of a lesson: how many of the takes were of use and how much they sound alike. */
    class Lesson(val good: Int, val alike: Float) { val ok get() = good >= 3 && alike >= .30f }

    /**
     * He has said the name a few times and perhaps read a sentence. Each take is also heard as it would sound from across the room,
     * so that he does not have to walk about while he is being learnt.
     */
    fun teach(names: List<ShortArray>, sentence: ShortArray?): Lesson {
        val t = System.currentTimeMillis()
        val cut = names.mapNotNull { Timbre.word(it) }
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
        val far = good.flatMapIndexed { i, (s, _) -> around(s, i) }
        val said = sentence?.let { Timbre.talk(it) }?.takeIf { it.ms >= 1200 }
        val talked = said?.let { s -> print(s)?.takeIf { Timbre.dot(it, Timbre.mean(all)) > .12f }?.let { listOf(it) + around(s, 77) } }
        val h = Person(Timbre.mean(all), Timbre.mean(far.ifEmpty { all }), talked?.let { Timbre.mean(it) })
        him = h
        read = true
        save(h)
        JLog.i("who", "that is his voice now${if (h.talk != null) ", sentence and all" else ""}, after ${System.currentTimeMillis() - t} ms")
        return lesson
    }

    /** What he has said has turned out to be meant for him, so it was his voice: with every call it is known a little better. */
    fun learn(l: Look, sentence: Boolean, vouched: Boolean = false) {
        val h = him() ?: return
        // only what the lesson itself vouches for, or what comes with a long sentence that was his beyond doubt; or he would drift away to whoever talks most
        if (l.first < l.bar + if (vouched) -.22f else .04f) return
        if (sentence) {
            if (l.ms < 1200) return
            h.livedTalk = mix(h.livedTalk, l.print)
            h.talks.addLast(l.score)
            while (h.talks.size > 40) h.talks.removeFirst()
        } else {
            h.livedWord = mix(h.livedWord, l.print)
            h.words.addLast(l.score)
            while (h.words.size > 40) h.words.removeFirst()
        }
        Kit.scope.launch(Dispatchers.IO) { save(h) }
    }

    /** That was not he. What strangers sound like on this phone is worth knowing too; only the figure is kept, nothing of the voice. */
    fun alien(l: Look, sentence: Boolean) {
        val h = him() ?: return
        val to = if (sentence) h.alienTalks else h.alienWords
        to.addLast(l.score)
        while (to.size > 30) to.removeFirst()
        if (to.size % 5 == 0) Kit.scope.launch(Dispatchers.IO) { save(h) }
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
        val o = JSONObject().put("v", 1)
        put(o, "near", h.near); put(o, "far", h.far); put(o, "talk", h.talk); put(o, "word+", h.livedWord); put(o, "talk+", h.livedTalk)
        for ((k, l) in listOf("words" to h.words, "talks" to h.talks, "words-" to h.alienWords, "talks-" to h.alienTalks)) o.put(k, JSONArray(l.toList().map { it.toDouble() }))
        if (him === h) Vault.put("voice", o.toString())
    }

    private fun open(s: String): Person {
        val o = JSONObject(s)
        fun get(k: String): FloatArray? = o.optString(k).takeIf { it.isNotEmpty() }?.let { ByteBuffer.wrap(Base64.decode(it, Base64.NO_WRAP)).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().let { b -> FloatArray(b.remaining()).also { a -> b.get(a) } } }
        return Person(get("near")!!, get("far")!!, get("talk")).also { p ->
            p.livedWord = get("word+")
            p.livedTalk = get("talk+")
            for ((k, l) in listOf("words" to p.words, "talks" to p.talks, "words-" to p.alienWords, "talks-" to p.alienTalks)) o.optJSONArray(k)?.let { a -> for (i in 0 until a.length()) l.addLast(a.getDouble(i).toFloat()) }
        }
    }
}
