package bg.gerdjika.jarvis.audio

import kotlin.math.abs
import kotlin.math.log10

/**
 * Two claps, and nothing else that is loud around them. A clap begins within a few thousandths of a second, hisses more than it thuds, and is
 * gone after a tenth of a second; a door, a cough, a plate or a word is different in at least one of these. What decides in the end is the
 * pattern: two of a kind, a quarter to two thirds of a second apart, with quiet before and after them. Applause and music do not have that.
 */
class Claps {
    private class Knock(val at: Long, val peak: Float, val hiss: Float, val clap: Boolean)

    private val level = FloatArray(KEEP)                                     // loudness of every 4 ms, in dB below the loudest possible
    private val sharp = FloatArray(KEEP)                                     // the same for the differences between neighbouring samples: the high part of the sound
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

    /** The next piece of what the microphone hears, at 16 kHz. True once, half a second after the second clap. */
    fun feed(f: ShortArray): Boolean {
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
            level[(n % KEEP).toInt()] = db(s / BLOCK / FULL)
            sharp[(n % KEEP).toInt()] = db(d / BLOCK / FULL)
            n++
            i += BLOCK
        }
        while (next < n - 28) next += look(next)
        val b = knocks.lastOrNull() ?: return false
        if (n - b.at < AFTER + 29 || knocks.size < 2) return false
        val yes = pair(knocks[knocks.size - 2], b, knocks.getOrNull(knocks.size - 3))
        while (knocks.size > 1) knocks.removeFirst()                         // the last one still counts as something loud before the next
        return yes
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
        knocks.addLast(Knock(k, peak, hiss, hiss > -8.5f && quiet < -8f))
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
    }
}
