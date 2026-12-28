package bg.gerdjika.jarvis.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * The arithmetic of knowing a voice. A network turns a piece of speech into a few hundred numbers, and two pieces by the same person point
 * the same way. What all voices have in common, the word itself and the way microphones hear, is taken off first: what is left is the person.
 */
internal object Timbre {
    /** Only the speech, and for how long somebody really speaks in it. [over]: how far it rises above everything else that sounds there, in decibels. */
    class Speech(val pcm: ShortArray, val ms: Int, val mixed: Boolean = false, val over: Float = 99f)

    private const val STEP = 160                                         // 10 ms
    private const val LIFT = 3f
    private const val EDGE = 8                                           // what is left standing around it, in steps

    private fun levels(x: ShortArray) = FloatArray(x.size / STEP) { i ->
        var s = 0.0
        for (k in i * STEP until i * STEP + STEP) s += x[k].toDouble() * x[k]
        (10 * log10(s / STEP / (32768.0 * 32768.0) + 1e-9)).toFloat()
    }

    /** Below this it is no longer his voice: a good deal quieter than the loudest moment, or not above the room any more. */
    private fun bar(l: FloatArray, top: Float): Float = min(top - 8f, max(top - 25f, l.sortedArray()[l.size / 10] + 5f))

    /** Where in it the word lies, in steps, and whether nothing else is as loud there. */
    private class Place(val from: Int, val to: Int, val clean: Boolean)

    private fun place(l: FloatArray): Place? {
        if (l.size < 40) return null
        val near = max(0, l.size - 125)
        var top = near
        for (i in near until l.size) if (l[i] > l[top]) top = i
        if (l[top] < l.sortedArray()[l.size / 10] + 10f) return null      // the room, and nothing that stands out of it
        fun cut(bar: Float, most: Int): Pair<Int, Int>? {
            fun walk(d: Int): Int {                                      // a "в" or a "с" may be quiet for a moment
                var at = top
                var i = top
                while (i in l.indices && (i - at) * d <= 13) {
                    if (l[i] >= bar) at = i
                    i += d
                }
                return at
            }
            val a = max(walk(-1), top - most)
            val b = min(walk(1), top + most)
            return if (b - a < 22) null else a to b
        }
        // whoever was talking before it, on a screen perhaps, is not to be taken for him
        val before = if (top - 75 >= 35) l.copyOfRange(0, top - 75).sortedArray().let { it[it.size * 8 / 10] } else -90f
        val plain = bar(l, l[top])
        val own = if (l[top] - before < 8f) null else cut(max(plain, before + LIFT), 70)
        val (a, b) = own ?: cut(plain, 45) ?: return null
        return Place(a, b, clean = own != null)
    }

    private fun speech(x: ShortArray, p: Place, over: Float = 99f): Speech {
        val from = max(0, p.from - EDGE) * STEP
        return Speech(x.copyOfRange(from, min(x.size, (p.to + 1 + EDGE) * STEP)), (p.to - p.from + 1) * 10, mixed = !p.clean, over = over)
    }

    /**
     * The word that has just been said, cut out of the last second or two. When it does not stand out of what was being said before, it comes
     * [Speech.mixed] with that: less to go by, but still something.
     */
    fun word(x: ShortArray): Speech? = place(levels(x))?.let { speech(x, it) }

    /** One part of the sound only, between [lo] and [hi] cycles a second: how loud it is there in every step. */
    private fun band(x: ShortArray, lo: Double, hi: Double): FloatArray {
        val mid = sqrt(lo * hi)
        val a = sin(2 * PI * mid / 16_000) * (hi - lo) / (2 * mid)
        val g = a / (1 + a)
        val c1 = 2 * cos(2 * PI * mid / 16_000) / (1 + a)
        val c2 = (a - 1) / (1 + a)
        val m = DoubleArray(8)                                           // twice the same filter, and what each of them remembers
        fun pass(v: Double, o: Int): Double {
            val y = g * (v - m[o + 1]) + c1 * m[o + 2] + c2 * m[o + 3]
            m[o + 1] = m[o]; m[o] = v
            m[o + 3] = m[o + 2]; m[o + 2] = y
            return y
        }
        return FloatArray(x.size / STEP) { i ->
            var s = 0.0
            for (k in i * STEP until i * STEP + STEP) pass(pass(x[k].toDouble(), 0), 4).let { s += it * it }
            (10 * log10(s / STEP / (32768.0 * 32768.0) + 1e-9)).toFloat()
        }
    }

    /**
     * How far every moment rises above what sounds there all the time, in those parts of the sound in which it rises most. An engine, the
     * wind and the rain are loud somewhere, but always there; a voice comes and goes in all of them. The room itself lies at -60.
     */
    private fun rise(x: ShortArray): FloatArray {
        val l = BANDS.map { (lo, hi) -> band(x, lo, hi).let { b -> val still = max(-75f, b.sortedArray()[b.size * 3 / 10]); FloatArray(b.size) { max(0f, b[it] - still) } } }
        return FloatArray(l[0].size) { i -> l.map { it[i] }.sortedDescending().let { (it[0] + it[1]) / 2 - 60 } }
    }

    private val BANDS = listOf(250.0 to 500.0, 500.0 to 1000.0, 1000.0 to 2000.0, 2000.0 to 4000.0)

    /** The word as it is said for a lesson, also in a car: there he has time, so it is worth looking for it in every way there is. */
    fun name(x: ShortArray): Speech? {
        val l = levels(x)
        fun over(p: Place): Float {
            val rest = l.filterIndexed { i, _ -> i < p.from - EDGE || i > p.to + EDGE }.sorted()
            return if (rest.size < 20) 0f else (p.from..p.to).maxOf { l[it] } - rest[rest.size / 2]
        }
        val p = place(l)
        // on the road the loudest moment may just as well be a hole in it, so there the second look comes first
        val best = if (p?.clean == true && over(p) >= CALM) p else place(rise(x))?.takeIf { it.clean } ?: p ?: return null
        return speech(x, best, over(best))
    }

    /** Where a name rises so far above everything else, it is quiet enough to be learnt from. */
    const val CALM = 15f

    /** Everything that is said in it, without the pauses. [room]: how loud it is there anyway, in decibels. */
    fun talk(x: ShortArray, room: Float = -90f): Speech? = talk(x, levels(x), room)

    /** The same for a lesson, also in a car: there most of a sentence is hardly louder than the engine. */
    fun sentence(x: ShortArray): Speech? {
        val plain = talk(x)
        if (x.size < STEP * 40 || plain != null && plain.ms >= SENTENCE) return plain
        return listOfNotNull(plain, talk(x, rise(x), -90f)).maxByOrNull { it.ms }
    }

    /** For so long he speaks in the sentence that he reads for the lesson; with less than that he has not read it to the end. */
    const val SENTENCE = 2300

    private fun talk(x: ShortArray, l: FloatArray, room: Float): Speech? {
        if (l.size < 40) return null
        val top = l.sortedArray().let { it[it.size - 1 - it.size / 50] }
        if (top < l.sortedArray()[l.size / 10] + 8f) return null
        val bar = max(bar(l, top), min(top - 8f, room + 4f))
        val on = BooleanArray(l.size) { l[it] >= bar }
        val keep = BooleanArray(l.size)
        var ms = 0
        for (i in l.indices) if (on[i]) {
            ms += 10
            for (k in max(0, i - EDGE)..min(l.size - 1, i + EDGE)) keep[k] = true
        }
        if (ms < 220) return null
        var n = keep.count { it }
        var skip = max(0, n - 450)                                       // the last four and a half seconds are plenty
        n -= skip
        val out = ShortArray(n * STEP)
        var o = 0
        for (i in l.indices) if (keep[i]) {
            if (skip > 0) { skip--; continue }
            System.arraycopy(x, i * STEP, out, o, STEP)
            o += STEP
        }
        return Speech(out, min(ms, n * 10))
    }

    /** The same words from further away: 0 at arm's length, 1 across a room, 2 across a large and bare one. So he does not have to walk about while he is being learnt. */
    fun away(x: ShortArray, kind: Int, seed: Int): ShortArray {
        val (rt, direct, snr) = listOf(Triple(.30f, 6f, 22f), Triple(.42f, 1.5f, 17f), Triple(.52f, -2.5f, 12f))[kind]
        val r = Random(seed * 31 + kind)
        val taps = 700
        val at = IntArray(taps) { (16 * (3 + r.nextFloat() * rt * 900)).toInt() }
        val g = FloatArray(taps) { (if (r.nextBoolean()) 1f else -1f) * exp(-6.9f * at[it] / 16_000f / rt) }
        val k = 10f.pow(-direct / 20) / sqrt(g.sumOf { (it * it).toDouble() }).toFloat()
        val y = FloatArray(x.size + 1600)
        for (i in x.indices) y[i] += x[i].toFloat()
        for (t in 0 until taps) {
            val a = at[t]
            val w = g[t] * k
            for (i in 0 until min(x.size, y.size - a)) y[i + a] += x[i] * w
        }
        val loud = sqrt(y.sumOf { (it * it).toDouble() } / y.size).toFloat()
        var hum = 0f
        val noise = FloatArray(y.size) { hum = hum * .94f + (r.nextFloat() - .5f); hum + (r.nextFloat() - .5f) * .6f }
        val still = loud * 10f.pow(-snr / 20) / sqrt(noise.sumOf { (it * it).toDouble() } / noise.size).toFloat()
        val top = max(1f, y.maxOf { kotlin.math.abs(it) } / 30_000f)
        return ShortArray(y.size) { ((y[it] + noise[it] * still) / top).toInt().coerceIn(-32768, 32767).toShort() }
    }

    fun unit(v: FloatArray): FloatArray {
        val n = sqrt(v.sumOf { (it * it).toDouble() }).toFloat().coerceAtLeast(1e-9f)
        return FloatArray(v.size) { v[it] / n }
    }

    fun dot(a: FloatArray, b: FloatArray): Float {
        var s = 0f
        for (i in a.indices) s += a[i] * b[i]
        return s
    }

    /** What several pieces by one person have in common. */
    fun mean(l: List<FloatArray>): FloatArray = unit(FloatArray(l[0].size) { i -> l.sumOf { it[i].toDouble() }.toFloat() })

    /** [word] and [talk]: what everybody sounds like when he says this one word, and when he talks. Between the two there is no border. */
    fun own(raw: FloatArray, word: FloatArray, talk: FloatArray, ms: Int): FloatArray {
        val v = unit(raw)
        val t = ((ms - 900) / 900f).coerceIn(0f, 1f)
        return unit(FloatArray(v.size) { v[it] - word[it] * (1 - t) - talk[it] * t })
    }
}
