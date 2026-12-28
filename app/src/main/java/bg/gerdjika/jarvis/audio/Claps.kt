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
 * end is a closer look at both: which parts of the sound they are made of, and how fast each of them fades. In a room with bare walls a clap
 * hangs in the air, and from the far end of it only half of all real ones used to count; now it is seven out of ten, for four mistakes in six
 * and a half hours of nothing but doors, steps, keys, dogs and fireworks. Whoever claps in his own way teaches him the rest; see the page.
 *
 * [first]: told at once of anything that could be the first of the two.
 */
class Claps(private val first: () -> Unit = {}) {
    /** What a loud noise was, or two of them. One that begins like a clap is [ONE] at first, and [ALONE] when no other has followed. */
    enum class Kind { ONE, ALONE, DULL, FAINT, ECHO, QUICK, SLOW, MANY, UNEVEN, NOISE, OTHER, TWO }

    /**
     * [loud]: in dB below the loudest possible, of two the softer one; [gap]: the thousandths of a second between them; [hands]: how much they
     * sounded like that, and [least] the one that did so less; [fade]: by how many dB they had faded a tenth of a second later, the one that hung
     * in the air for longer.
     */
    class Heard(val kind: Kind, val loud: Float, val gap: Int = 0, val hands: Float = 0f, val least: Float = 0f, val fade: Float = 0f)

    /** Told of everything that is loud, whatever it was: for the page where he tries it out. */
    @Volatile var told: ((Heard) -> Unit)? = null
    /** From how much on it is hands, how loud a clap has to be, and how fast it has to fade. Whoever claps in his own way has taught him other figures. */
    @Volatile var sure = SURE
    @Volatile var floor = FLOOR
    @Volatile var fade = FADE
    /** Somebody is talking, or a film is on: there he wants to be surer of it. */
    @Volatile var strict = false

    /** How much the last pair sounded like hands, both together; from [sure] on they were. */
    var hands = 0f
        private set
    private class Knock(val at: Long, val peak: Float, val hiss: Float, val fade: Float, val clap: Boolean)

    private val level = FloatArray(KEEP)                                     // loudness of every 4 ms, in dB below the loudest possible
    private val sharp = FloatArray(KEEP)                                     // the same for the differences between neighbouring samples: the high part of the sound
    private val raw = ShortArray(KEEP * BLOCK)
    private var n = 0L
    private var next = 14L
    private var last = 0
    private val knocks = ArrayDeque<Knock>()
    private var judged = -1L                                                 // the last knock about which everything has been said

    fun reset() {
        n = 0; next = 14; last = 0; judged = -1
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
        if (b.at == judged || n - b.at < AFTER + 29) return 0
        val a = knocks.getOrNull(knocks.size - 2)?.takeIf { it.at != judged }
        if (a == null) {
            if (n - b.at < LONELY) return 0
            judged = b.at
            if (b.clap) told?.invoke(Heard(Kind.ALONE, b.peak, fade = b.fade))
            return 0
        }
        val wrong = wrong(a, b, knocks.getOrNull(knocks.size - 3))
        val loud = minOf(a.peak, b.peak)
        val gap = ((b.at - a.at) * 4).toInt()
        judged = b.at
        while (knocks.size > 1) knocks.removeFirst()                         // the last one still counts as something loud before the next
        if (wrong != null) {
            if (a.clap || b.clap) told?.invoke(Heard(wrong, loud, gap))
            return 0
        }
        val one = hand(a.at)
        val two = hand(b.at)
        hands = one + two
        val h = Heard(Kind.TWO, loud, gap, hands, minOf(one, two), maxOf(a.fade, b.fade))
        val but = objection(h)
        told?.invoke(if (but == null) h else Heard(but, loud, gap, hands, h.least, h.fade))
        return if (but == null) 1 else -1
    }

    /** Why these two do not count for him, whoever may have heard them; null when they do. */
    fun objection(h: Heard): Kind? {
        val more = if (strict) 2f else 0f
        return when {
            h.loud <= floor -> Kind.FAINT
            h.fade >= fade - more -> Kind.ECHO
            h.hands <= sure + more || h.least <= LEAST + (sure + more - SURE) / 2 -> Kind.OTHER
            else -> null
        }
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
                    val y = x[o + i] * SOFT[i]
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
        if (v <= floor || v - e(k - 2) <= 8) return 1
        for (j in k - 14 until k - 2) if (v <= e(j) + 11) return 1
        var peak = v
        var s = 0.0
        var d = 0.0
        for (j in k until k + 6) { peak = maxOf(peak, e(j)); s += power(e(j)); d += power(h(j)) }
        val hiss = db(d / s)
        var quiet = 0f
        for (j in k + 10 until k + 25) quiet = minOf(quiet, db((power(e(j)) + power(e(j + 1)) + power(e(j + 2)) + power(e(j + 3))) / 4) - peak)
        val clap = hiss > -12f && quiet < fade
        if (clap) first()
        told?.invoke(Heard(if (clap) Kind.ONE else Kind.DULL, peak, fade = quiet))
        knocks.addLast(Knock(k, peak, hiss, quiet, clap))
        while (knocks.size > 3) knocks.removeFirst()
        return 16
    }

    /** What is not as it is with two claps; null when all is well. */
    private fun wrong(a: Knock, b: Knock, before: Knock?): Kind? {
        if (!a.clap || !b.clap) return Kind.DULL
        if (b.at - a.at < 50) return Kind.QUICK
        if (b.at - a.at > 170) return Kind.SLOW
        if (abs(a.peak - b.peak) > 12 || abs(a.hiss - b.hiss) > 7f) return Kind.UNEVEN
        if (before != null && a.at - before.at < 175) return Kind.MANY
        val was = sorted(maxOf(0, a.at - 150, n - KEEP + 1), a.at - 2)
        if (was.isNotEmpty() && was[((was.size - 1) * .9f).toInt()] > a.peak - 18) return Kind.NOISE
        val between = sorted(a.at + 30, b.at - 2)
        if (between.isNotEmpty() && between[between.size / 2] > a.peak - 9) return Kind.NOISE
        val then = sorted(b.at + 45, b.at + AFTER)
        return if (then[((then.size - 1) * .8f).toInt()] > b.peak - 12) Kind.NOISE else null
    }

    companion object {
        private const val BLOCK = 64
        private const val FULL = 32768.0 * 32768
        private const val KEEP = 700                                         // nearly three seconds
        private const val AFTER = 150                                        // for so long after the second one it has to be quiet
        private const val LONELY = 375L                                      // a second and a half, and nobody expects a second one any more
        const val FLOOR = -38f                                               // about 75 dB: a clap within a few steps, never a keyboard
        private const val NEAR = 512                                         // 32 ms
        private val SOFT = DoubleArray(NEAR) { if (it < NEAR / 2) 1.0 else .5 - .5 * cos(2 * PI * it / (NEAR - 1)) }
        const val FADE = -3f
        const val SURE = 0f
        private const val LEAST = -1.5f
        /** Under this it was a knock on wood, whoever it was that knocked. */
        const val NEVER = -4f

        /** An ear that misses nothing that could be two claps, for as long as he tries it out. */
        fun keen() = Claps().apply { sure = -99f; floor = -48f; fade = .3f }

        /** How lenient he has to be for all of these to count, a little beyond the worst of them, but within limits: sure, floor and fade. */
        fun lesson(l: List<Heard>) = Triple(
            (l.minOf { it.hands } - 1f).coerceIn(-3f, SURE), (l.minOf { it.loud } - 4f).coerceIn(-48f, FLOOR), (l.maxOf { it.fade } + 2f).coerceIn(FADE, .3f)
        )
        private val PARTS = intArrayOf(0, 250, 400, 630, 1000, 1500, 2000, 2600, 3400, 4500, 6000, 8000)
        private const val BIAS = 6.932f
        /** Learnt from the claps of thirteen recordings, in rooms of every size, and from three and a half thousand other knocks. */
        private val HAND = floatArrayOf(
            -0.1450f, -0.0125f, 0.0045f, 0.2066f, 0.0449f, 0.1297f, 0.2845f, -0.0807f, -0.0277f, 0.0158f, -0.0850f,
            -0.0858f, 0.0029f, -0.0150f, 0.0384f, -0.0224f, 0.0463f, 0.0430f, -0.0623f, -0.0122f, 0.1018f, -0.0184f,
            -0.0272f, 0.0236f, 0.0509f, -0.0262f, 0.0037f, 0.0420f, 0.1348f, -0.0449f, -0.0750f, 0.0577f, -0.0404f,
            -0.0178f, -0.0452f, -0.0092f, -0.0137f, -0.0329f, -0.0735f, -0.0148f, 0.0107f, -0.0295f, -0.0329f, -0.0485f
        )
    }
}
