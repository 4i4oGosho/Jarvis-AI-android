package bg.gerdjika.jarvis.voice

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** Gives the voice a body in the room: warmth below, clarity above and the first reflections of a hard-walled hall. */
object Hologram {
    private class Biquad(b0: Double, b1: Double, b2: Double, a0: Double, a1: Double, a2: Double) {
        private val x0 = b0 / a0
        private val x1 = b1 / a0
        private val x2 = b2 / a0
        private val y1 = a1 / a0
        private val y2 = a2 / a0
        private var z1 = 0.0
        private var z2 = 0.0
        fun run(v: Double): Double {
            val o = v * x0 + z1
            z1 = v * x1 - o * y1 + z2
            z2 = v * x2 - o * y2
            return o
        }
    }

    private fun highpass(sr: Int, f: Double): Biquad {
        val w = 2 * PI * f / sr
        val al = sin(w) / (2 * 0.707)
        val c = cos(w)
        return Biquad((1 + c) / 2, -(1 + c), (1 + c) / 2, 1 + al, -2 * c, 1 - al)
    }

    private fun peak(sr: Int, f: Double, q: Double, db: Double): Biquad {
        val a = 10.0.pow(db / 40)
        val w = 2 * PI * f / sr
        val al = sin(w) / (2 * q)
        val c = cos(w)
        return Biquad(1 + al * a, -2 * c, 1 - al * a, 1 + al / a, -2 * c, 1 - al / a)
    }

    fun apply(x: FloatArray, sr: Int, on: Boolean): ShortArray {
        val tail = if (on) sr * 9 / 100 else 0
        val y = DoubleArray(x.size + tail)
        val hp = highpass(sr, 75.0)
        val body = peak(sr, 170.0, 0.9, if (on) 2.6 else 0.0)
        val air = peak(sr, 3400.0, 0.8, if (on) 2.4 else 0.0)
        for (i in x.indices) y[i] = air.run(body.run(hp.run(x[i].toDouble())))
        if (on) {
            val taps = intArrayOf(sr * 11 / 1000, sr * 19 / 1000, sr * 31 / 1000, sr * 47 / 1000)
            val gain = doubleArrayOf(0.13, 0.10, 0.07, 0.045)
            val wet = DoubleArray(y.size)
            for (k in taps.indices) for (i in taps[k] until y.size) wet[i] += y[i - taps[k]] * gain[k]
            var lp = 0.0
            for (i in y.indices) {                       // reflections lose their top end
                lp += (wet[i] - lp) * 0.38
                y[i] += lp
            }
        }
        var pk = 1e-6
        var e = 0.0
        for (v in y) {
            pk = maxOf(pk, abs(v))
            e += v * v
        }
        val rms = sqrt(e / maxOf(1, x.size)) + 1e-9
        val g = minOf(0.92 / pk, 0.16 / rms)
        return ShortArray(y.size) { (y[it] * g * 32767).toInt().coerceIn(-32768, 32767).toShort() }
    }
}
