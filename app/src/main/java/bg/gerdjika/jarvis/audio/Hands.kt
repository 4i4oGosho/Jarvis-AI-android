package bg.gerdjika.jarvis.audio

import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** Two claps of his: how far apart, how loud the softer one, how fast they fade, the figures of both, and what both would be from across the room. */
class Two(val gap: Int, val loud: Float, val fade: Float, val own: List<FloatArray>, val far: List<FloatArray>) {
    fun json() = JSONObject().put("gap", gap).put("loud", loud.toDouble()).put("fade", fade.toDouble()).put("own", rows(own)).put("far", rows(far))
    private fun rows(l: List<FloatArray>) = JSONArray().apply { for (v in l) put(JSONArray().apply { for (x in v) put((x * 10).roundToInt()) }) }

    companion object {
        fun of(o: JSONObject): Two? {
            fun rows(a: JSONArray) = (0 until a.length()).map { i -> a.getJSONArray(i).let { r -> FloatArray(r.length()) { r.getInt(it) / 10f } } }
            val own = rows(o.getJSONArray("own"))
            val far = rows(o.getJSONArray("far"))
            return if (own.size != 2 || (own + far).any { it.size != Figures.ALL }) null else Two(o.getInt("gap"), o.getDouble("loud").toFloat(), o.getDouble("fade").toFloat(), own, far)
        }
    }
}

/**
 * What a sudden sound is made of, in forty-three figures: how its first 32 thousandths of a second are shared out between nine heights, by how
 * much each of them has faded 40 and 80 thousandths later, how sudden it is, how much of a thump lies under it, its course in steps of four
 * thousandths, and how it hisses. All that is taken from what lies above 450 Hz: close to the phone the hands push the air as well, and that
 * thump is different every time. No figure goes further than any had gone when the judgement was learnt, or a room without an echo, or a
 * microphone that lets nothing through above 4 kHz, would weigh more than the hands themselves. That was the mistake of the ear before this one.
 */
object Figures {
    const val ALL = 43
    internal const val BLOCK = 64
    /** So many blocks are looked at, beginning with the one before the sound. */
    internal const val SPAN = 29
    private const val NEAR = 512                                             // 32 ms
    private const val N = 1024
    private val SOFT = DoubleArray(NEAR) { if (it < NEAR / 2) 1.0 else .5 - .5 * cos(2 * PI * it / (NEAR - 1)) }
    private val COS = DoubleArray(N / 2) { cos(2 * PI * it / N) }
    private val SIN = DoubleArray(N / 2) { sin(2 * PI * it / N) }
    /** The nine heights, as numbers of tones that are 15.6 Hz apart: from 400 Hz to 8 kHz. */
    private val PARTS = intArrayOf(400, 630, 1000, 1500, 2000, 2600, 3400, 4500, 6000, 8000).let { hz -> IntArray(hz.size) { i -> min(NEAR, Math.ceil(hz[i] / 15.625).toInt()) } }

    private fun db(p: Double) = 10 * log10(p + 1e-10)

    /** [h]: the sound without its deep part; [power]: how strong that is in every block, [whole]: with the deep part, [steps]: from sample to sample. */
    fun of(h: FloatArray, power: DoubleArray, whole: DoubleArray, steps: DoubleArray): FloatArray {
        val a = parts(h, 0)
        val b = parts(h, 640)
        val c = parts(h, 1280)
        val all = 10 * log10(a.sumOf { Math.pow(10.0, it / 10) })
        val v = FloatArray(ALL)
        fun put(i: Int, x: Double, lo: Double, hi: Double) { v[i] = x.coerceIn(lo, hi).toFloat() }
        fun sum(p: DoubleArray, from: Int, to: Int): Double { var s = 0.0; for (i in from until to) s += p[i]; return s }
        for (i in 0 until 9) {
            put(i, a[i] - all, -20.0, 0.0)
            put(9 + i, b[i] - a[i], -18.0, 3.0)
            put(18 + i, c[i] - a[i], -18.0, 3.0)
        }
        put(27, db(sum(power, 0, 3) / sum(power, 0, 9)), -15.0, 0.0)
        put(28, db(sum(whole, 1, 9) / sum(power, 1, 9)), 0.0, 14.0)
        val peak = (1..6).maxOf { db(power[it]) }
        for (i in 0 until 11) put(29 + i, db(power[i]) - peak, -24.0, 24.0)
        for (g in 0 until 3) put(40 + g, db(sum(steps, 3 * g, 3 * g + 3)) - db(sum(power, 3 * g, 3 * g + 3)), -20.0, 6.0)
        return v
    }

    /** How strong each of the nine heights is in the 32 thousandths of a second from [o] on. */
    private fun parts(h: FloatArray, o: Int): DoubleArray {
        val re = DoubleArray(N)
        val im = DoubleArray(N)
        for (i in 0 until NEAR) re[Integer.reverse(i) ushr 22] = h[o + i] * SOFT[i]
        var half = 1
        while (half < N) {
            val step = N / 2 / half
            for (from in 0 until N step 2 * half) for (k in 0 until half) {
                val i = from + k
                val j = i + half
                val x = re[j] * COS[k * step] + im[j] * SIN[k * step]
                val y = im[j] * COS[k * step] - re[j] * SIN[k * step]
                re[j] = re[i] - x; im[j] = im[i] - y
                re[i] += x; im[i] += y
            }
            half *= 2
        }
        return DoubleArray(9) { p ->
            var s = 1e-9
            for (k in PARTS[p] until PARTS[p + 1]) s += re[k] * re[k] + im[k] * im[k]
            10 * log10(s)
        }
    }

    /** Three rooms, from a small one with a carpet to a large one with bare walls: what comes after the clap itself. */
    private val rooms by lazy {
        var x = 9
        listOf(.35 to 3.0, .5 to -2.0, .7 to -6.0).map { (hang, over) ->
            val h = DoubleArray(SPAN * BLOCK) { i ->
                x = x * 1664525 + 1013904223
                val t = i / 16_000.0
                ((x ushr 8) / 16_777_216.0 * 2 - 1) * exp(-6.9 * t / hang) * min(1.0, t / .004)
            }
            val g = sqrt(Math.pow(10.0, -over / 10) / h.sumOf { it * it })
            for (i in h.indices) h[i] *= g
            h[0] = 1.0
            h
        }
    }

    /** The same clap from across the room, three times: its first 35 thousandths of a second, and then the room. He learns both from a lesson next to the phone. */
    fun far(h: FloatArray): List<FloatArray> {
        val z = DoubleArray(560) { h[it].toDouble() * if (it < 32) it / 32.0 else if (it < 320) 1.0 else .5 + .5 * cos(PI * (it - 320) / 240) }
        return rooms.map { room ->
            val y = FloatArray(SPAN * BLOCK) { n ->
                var s = 0.0
                for (m in 0..min(n, 559)) s += z[m] * room[n - m]
                s.toFloat()
            }
            val power = DoubleArray(SPAN) { b -> var s = 0.0; for (i in b * BLOCK until (b + 1) * BLOCK) s += y[i].toDouble() * y[i]; s / BLOCK }
            val steps = DoubleArray(SPAN) { b -> var s = 0.0; for (i in b * BLOCK until (b + 1) * BLOCK) { val d = y[i].toDouble() - if (i == 0) 0f else y[i - 1]; s += d * d }; s / BLOCK }
            of(y, power, power, steps)
        }
    }
}

/**
 * Whether it was hands. What he knows of all people comes in [numbers]: the sums over the claps of thirteen of them, near and far and through
 * every kind of microphone, and over thirty-six thousand other noises. A lesson adds his own to these sums, with as much weight as all the
 * others together, and the judgement is worked out anew: then it is his hands that he listens for.
 */
class Hands(numbers: ByteArray) {
    private val n = Figures.ALL * 2 + 1
    private val mid: FloatArray
    private val wide: FloatArray
    private val usual: FloatArray
    private val right: FloatArray
    private val sums: Array<DoubleArray>

    init {
        val f = ByteBuffer.wrap(numbers).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        fun take(k: Int) = FloatArray(k).also { f.get(it) }
        mid = take(n - 1)
        wide = take(n - 1)
        usual = take(Figures.ALL)
        right = take(n)
        val t = take(n * (n + 1) / 2)
        sums = Array(n) { DoubleArray(n) }
        var i = 0
        for (r in 0 until n) for (c in r until n) { sums[r][c] = t[i].toDouble(); sums[c][r] = t[i++].toDouble() }
    }

    /** [weights] of every figure; from [sure] on it was he, and with [tempo] thousandths of a second between the two. */
    private class Judge(val weights: DoubleArray, val sure: Float, val tempo: Float)

    private val anybody = Judge(solve(emptyList()), ANYBODY, 0f)
    @Volatile private var judge = anybody
    val sure get() = judge.sure
    /** He goes by a lesson. */
    val taught get() = judge !== anybody

    private fun spread(v: FloatArray) = DoubleArray(n) {
        when {
            it < Figures.ALL -> (v[it] - mid[it]).toDouble() / wide[it]
            it < n - 1 -> v[it - Figures.ALL].let { x -> (x * x / 20.0 - mid[it]) / wide[it] }
            else -> 1.0
        }
    }

    /** The judgement that is wrong least often, about all of these together: least squares. */
    private fun solve(his: List<List<FloatArray>>): DoubleArray {
        val a = Array(n) { sums[it].copyOf() }
        val b = DoubleArray(n) { right[it].toDouble() }
        for (l in his) for (v in l) {
            val z = spread(v)
            for (r in 0 until n) { b[r] += z[r] / l.size; for (c in 0 until n) a[r][c] += z[r] * z[c] / l.size }
        }
        for (r in 0 until n) a[r][r] += .02
        for (c in 0 until n) {                                               // the root of the matrix, and then down and up again
            for (k in 0 until c) a[c][c] -= a[c][k] * a[c][k]
            a[c][c] = sqrt(a[c][c])
            for (r in c + 1 until n) { for (k in 0 until c) a[r][c] -= a[r][k] * a[c][k]; a[r][c] /= a[c][c] }
        }
        for (r in 0 until n) { for (k in 0 until r) b[r] -= a[r][k] * b[k]; b[r] /= a[r][r] }
        for (r in n - 1 downTo 0) { for (k in r + 1 until n) b[r] -= a[k][r] * b[k]; b[r] /= a[r][r] }
        return b
    }

    /**
     * What is known of him from now on; nothing at all makes him one of many again. Whoever claps now this way and now that is met halfway: all
     * that he has shown is to count, within limits.
     */
    fun learn(l: List<Two>) {
        if (l.isEmpty()) { judge = anybody; return }
        val w = solve(listOf(l.flatMap { it.own }, l.flatMap { it.far }).filter { it.isNotEmpty() })
        val t = l.map { it.gap }.sorted()[l.size / 2].toFloat()
        val least = l.minOf { both(weigh(it.own[0], w), weigh(it.own[1], w), it.gap, t) }
        judge = Judge(w, (least - .15f).coerceIn(LEAST, HIS), t)
    }

    /** How much one sound is like hands: about one when it is, and about minus one when it is not. */
    fun weigh(v: FloatArray): Float = weigh(v, judge.weights)

    private fun weigh(v: FloatArray, w: DoubleArray): Float {
        val z = spread(v)
        var s = 0.0
        for (i in 0 until n) s += w[i] * z[i]
        return s.toFloat()
    }

    /** And two of them, [gap] thousandths of a second apart: the lesser one counts double when it is not, and whoever claps in his own time is known by that too. */
    fun both(a: Float, b: Float, gap: Int): Float = both(a, b, gap, judge.tempo)

    private fun both(a: Float, b: Float, gap: Int, tempo: Float) = a + b + min(0f, min(a, b)) - if (tempo > 0) .8f * max(0f, abs(log2(gap / tempo)) - .5f) else 0f

    /** Whether these would count now. */
    fun knows(t: Two) = both(weigh(t.own[0]), weigh(t.own[1]), t.gap) > sure

    /**
     * Whether one man has made both of them, in the same way: compared by what claps of one lesson usually differ in. What hardly sounds like
     * hands to begin with has to be much more alike before it is believed to be his way of clapping, and not a cup that was put down.
     */
    fun alike(a: Two, b: Two): Boolean = distance(a, b) < if (min(odds(a), odds(b)) > HARDLY) ALIKE else SAME

    internal fun distance(a: Two, b: Two): Float {
        var s = 0f
        for (i in 0 until Figures.ALL) { val d = ((a.own[0][i] + a.own[1][i]) - (b.own[0][i] + b.own[1][i])) / 2 / usual[i]; s += d * d }
        return s / Figures.ALL
    }

    /** How much they would be like hands if nobody knew him. */
    internal fun odds(t: Two) = both(weigh(t.own[0], anybody.weights), weigh(t.own[1], anybody.weights), t.gap, 0f)

    companion object {
        private const val ANYBODY = .3f
        private const val HIS = .65f
        private const val LEAST = .35f
        private const val ALIKE = 4f
        private const val SAME = 1.5f
        private const val HARDLY = -1.8f
    }
}

/**
 * What he has shown of his clapping. Only what has come twice in much the same way counts, so that a cup put down in the middle of the lesson
 * teaches nothing; three of that kind, and he is known. Every further one makes it better, and the oldest are forgotten.
 */
class Lesson(private val hands: Hands, first: List<Two> = emptyList()) {
    var all = first
        private set
    val good get() = all.filter { a -> all.any { it !== a && hands.alike(a, it) } }
    /** So many have been understood, of [WANTED]. */
    val steps get() = min(WANTED, max(good.size, min(1, all.size)))
    val done get() = good.size >= WANTED

    fun add(t: Two) { all = (all + t).takeLast(MOST); if (done) hands.learn(good) }
    fun forget() { all = emptyList(); hands.learn(all) }

    /** How soft and how lingering a clap of his may be, a little beyond what he has shown. */
    val floor get() = if (!done) Claps.FLOOR else (good.minOf { it.loud } - 8).coerceIn(Claps.LOWEST, Claps.FLOOR)
    val fade get() = if (!done) Claps.FADE else (good.maxOf { it.fade } + 3).coerceIn(Claps.FADE, -1f)

    fun json() = JSONObject().put("figures", Figures.ALL).put("pairs", JSONArray().apply { for (t in all) put(t.json()) }).toString()

    companion object {
        const val WANTED = 3
        const val MOST = 12

        /** From where it was kept; whatever is no longer understood is as if it had never been. */
        fun of(hands: Hands, s: String): Lesson {
            val l = runCatching {
                val o = JSONObject(s)
                if (o.getInt("figures") != Figures.ALL) emptyList() else o.getJSONArray("pairs").let { a -> (0 until a.length()).mapNotNull { Two.of(a.getJSONObject(it)) } }
            }.getOrDefault(emptyList())
            return Lesson(hands, l).also { if (it.done) hands.learn(it.good) }
        }
    }
}
