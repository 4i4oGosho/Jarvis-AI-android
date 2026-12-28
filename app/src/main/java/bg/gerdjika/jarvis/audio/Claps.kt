package bg.gerdjika.jarvis.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.sin

/**
 * Two claps, and nothing else that is loud around them. A clap begins within a few thousandths of a second, hisses more than it thuds, and is
 * gone after a tenth of a second; a door, a cough, a plate or a word is different in at least one of these. Then comes the pattern: two of a
 * kind, a quarter to two thirds of a second apart, with quiet before and after them. Applause and music do not have that. What decides in the
 * end is a closer look at both: which parts of the sound they are made of, and how fast each of them fades. In nearly three hours of doors,
 * steps, keys, dogs and fireworks nineteen pairs had the pattern, and none of them had the hands.
 *
 * [first]: told at once of anything that could be the first of the two.
 */
class Claps(private val first: () -> Unit = {}) {
    /** How much the last pair sounded like hands, both together; from [SURE] on they were. */
    var hands = 0f
        private set
    private class Knock(val at: Long, val peak: Float, val hiss: Float, val clap: Boolean)

    private val level = FloatArray(KEEP)                                     // loudness of every 4 ms, in dB below the loudest possible
    private val sharp = FloatArray(KEEP)                                     // the same for the differences between neighbouring samples: the high part of the sound
    private val raw = ShortArray(KEEP * BLOCK)
    private var n = 0L
    private var next = 14L
    private var last = 0
    private val knocks = ArrayDeque<Knock>()

    fun reset() {
        n = 0; next = 14; last = 0
        knocks.clear()
    }

    private fun e(i: Long) = level[(i % KEEP).toInt()]
    private fun h(i: Long) = sharp[(i % KEEP).toInt()]
    private fun power(db: Float) = Math.pow(10.0, db / 10.0)
    private fun db(p: Double) = (10 * log10(p + 1e-10)).toFloat()
    private fun sorted(from: Long, to: Long) = FloatArray((to - from).toInt().coerceAtLeast(0)) { e(from + it) }.also { it.sort() }

    /** The next piece of what the microphone hears, at 16 kHz. Half a second after the second clap: 1 when it was two claps, -1 when it was two of something else. */
    fun feed(f: ShortArray): Int {
        var i = 0
        while (i + BLOCK <= f.size) {
            var s = 0.0
            var d = 0.0
            for (k in i until i + BLOCK) {
                val v = f[k].toInt()
                s += v.toDouble() * v
                val x = (v - last).toDouble()
                d += x * x
                last = v
            }
            System.arraycopy(f, i, raw, (n % KEEP).toInt() * BLOCK, BLOCK)
            level[(n % KEEP).toInt()] = db(s / BLOCK / FULL)
            sharp[(n % KEEP).toInt()] = db(d / BLOCK / FULL)
            n++
            i += BLOCK
        }
        while (next < n - 28) next += look(next)
        val b = knocks.lastOrNull() ?: return 0
        if (n - b.at < AFTER + 29 || knocks.size < 2) return 0
        val a = knocks[knocks.size - 2]
        val yes = pair(a, b, knocks.getOrNull(knocks.size - 3))
        while (knocks.size > 1) knocks.removeFirst()                         // the last one still counts as something loud before the next
        if (!yes) return 0
        val one = hand(a.at)
        val two = hand(b.at)
        hands = one + two
        return if (hands > SURE && minOf(one, two) > LEAST) 1 else -1
    }

    /** One clap from close by: eleven parts of its first 32 ms, by how much each has faded 40 and 80 ms later, and what all that says about hands. */
    private fun hand(at: Long): Float {
        val from = at * BLOCK - BLOCK
        val x = DoubleArray(NEAR + 1280 + 32) { raw[Math.floorMod(from + it, raw.size.toLong()).toInt()] / 32768.0 }
        fun parts(o: Int): FloatArray {
            val e = DoubleArray(PARTS.size - 1) { 1e-9 }
            var p = 0
            for (k in 0 until 512) {                                         // the strength of every tone up to 8 kHz, 16 Hz apart
                while (k * 15.625 >= PARTS[p + 1]) p++
                val c = cos(2 * PI * k / 1024)
                val s = sin(2 * PI * k / 1024)
                var re = 0.0
                var im = 0.0
                var u = 1.0
                var v = 0.0
                for (i in 0 until NEAR) {
                    val y = x[o + i] * FADE[i]
                    re += y * u
                    im += y * v
                    val t = u * c - v * s
                    v = u * s + v * c
                    u = t
                }
                e[p] += re * re + im * im
            }
            return FloatArray(e.size) { (10 * log10(e[it])).toFloat() }
        }
        val a = parts(32)
        val b = parts(32 + 640)
        val c = parts(32 + 1280)
        val all = (10 * log10(a.sumOf { Math.pow(10.0, it / 10.0) })).toFloat()
        var s = BIAS
        for (i in a.indices) {
            val share = a[i] - all
            s += HAND[i] * share + HAND[11 + i] * (b[i] - a[i]) + HAND[22 + i] * (c[i] - a[i]) + HAND[33 + i] * share * share / 20
        }
        return s
    }

    /** Does something begin here all of a sudden, and is it a clap? Returns how far to go on. */
    private fun look(k: Long): Int {
        val v = e(k)
        if (v <= FLOOR || v - e(k - 2) <= 8) return 1
        for (j in k - 14 until k - 2) if (v <= e(j) + 11) return 1
        var peak = v
        var s = 0.0
        var d = 0.0
        for (j in k until k + 6) { peak = maxOf(peak, e(j)); s += power(e(j)); d += power(h(j)) }
        val hiss = db(d / s)
        var quiet = 0f
        for (j in k + 10 until k + 25) quiet = minOf(quiet, db((power(e(j)) + power(e(j + 1)) + power(e(j + 2)) + power(e(j + 3))) / 4) - peak)
        val clap = hiss > -8.5f && quiet < -8f
        if (clap) first()
        knocks.addLast(Knock(k, peak, hiss, clap))
        while (knocks.size > 3) knocks.removeFirst()
        return 16
    }

    private fun pair(a: Knock, b: Knock, before: Knock?): Boolean {
        if (!a.clap || !b.clap || b.at - a.at !in 50..170 || abs(a.peak - b.peak) > 9 || abs(a.hiss - b.hiss) > 4.5f) return false
        if (before != null && a.at - before.at < 175) return false
        val was = sorted(maxOf(0, a.at - 150, n - KEEP + 1), a.at - 2)
        if (was.isNotEmpty() && was[((was.size - 1) * .9f).toInt()] > a.peak - 18) return false
        val between = sorted(a.at + 30, b.at - 2)
        if (between.isNotEmpty() && between[between.size / 2] > a.peak - 12) return false
        val then = sorted(b.at + 45, b.at + AFTER)
        return then[((then.size - 1) * .8f).toInt()] <= b.peak - 15
    }

    companion object {
        private const val BLOCK = 64
        private const val FULL = 32768.0 * 32768
        private const val KEEP = 700                                         // nearly three seconds
        private const val AFTER = 150                                        // for so long after the second one it has to be quiet
        private const val FLOOR = -38f                                       // about 75 dB: a clap within a few steps, never a keyboard
        private const val NEAR = 512                                         // 32 ms
        private val FADE = DoubleArray(NEAR) { if (it < NEAR / 2) 1.0 else .5 - .5 * cos(2 * PI * it / (NEAR - 1)) }
        const val SURE = 1.5f
        private const val LEAST = -1f
        private val PARTS = intArrayOf(0, 250, 400, 630, 1000, 1500, 2000, 2600, 3400, 4500, 6000, 8000)
        private const val BIAS = 6.905f
        /** Learnt from a thousand claps of thirteen recordings, in rooms of every size, and from two and a half thousand other knocks. */
        private val HAND = floatArrayOf(
            -0.0999f, -0.0036f, 0.0327f, 0.1688f, 0.0641f, 0.0922f, 0.2071f, -0.0427f, -0.0443f, 0.0032f, -0.0678f,
            -0.0732f, 0.0016f, -0.0221f, 0.0129f, -0.0033f, 0.0495f, 0.0562f, -0.0429f, 0.0004f, 0.0710f, -0.0040f,
            -0.0256f, -0.0102f, 0.0580f, -0.0357f, -0.0093f, 0.0253f, 0.0986f, -0.0463f, -0.0220f, 0.0451f, 0.0144f,
            -0.0037f, -0.0253f, -0.0131f, -0.0216f, -0.0221f, -0.0330f, -0.0291f, 0.0178f, -0.0453f, -0.0171f, -0.0581f
        )
    }
}
