package bg.gerdjika.jarvis.audio

import kotlin.math.abs
import kotlin.math.log10

/**
 * Two claps, and nothing else that is loud around them. A clap begins within a few thousandths of a second and is gone after a tenth of a
 * second. Then comes the pattern: two of a kind, between an eighth and two thirds of a second apart, with quiet before and after them. Applause
 * and music do not have that. What decides in the end are the [Hands]: they go by forty-three figures about each of the two, and by whatever
 * he has shown them of his own.
 *
 * Everything is measured above 450 Hz. Under that lies the push of air that comes with a clap close by, and the weight of steps and doors.
 *
 * [first]: told at once of anything that could be the first of the two.
 */
class Claps(private val hands: Hands, private val first: () -> Unit = {}) {
    /** What a loud noise was, or two of them. One that begins like a clap is [ONE] at first, and [ALONE] when no other has followed. */
    enum class Kind { ONE, ALONE, DULL, FAINT, ECHO, QUICK, SLOW, MANY, UNEVEN, NOISE, OTHER, TWO }

    /** One sudden sound: when it began, in steps of 4 ms, how loud it was, by how many dB it had faded a tenth of a second later, and its figures. */
    class Knock(val at: Long, val peak: Float, val fade: Float, val clap: Boolean, val figures: FloatArray, val far: List<FloatArray>)

    /**
     * [loud]: in dB below the loudest possible, of two the softer one; [gap]: the thousandths of a second between them; [hands]: how much they
     * sounded like that, and [least] the one that did so less; [fade]: by how many dB they had faded a tenth of a second later, the one that hung
     * in the air for longer.
     */
    class Heard(val kind: Kind, val loud: Float, val gap: Int = 0, val hands: Float = 0f, val least: Float = 0f, val fade: Float = 0f, val knocks: List<Knock> = emptyList()) {
        fun but(k: Kind) = Heard(k, loud, gap, hands, least, fade, knocks)
        /** Two that belong together: all that is still in question is whose hands they were. */
        val pair get() = kind == Kind.TWO || kind == Kind.FAINT || kind == Kind.ECHO || kind == Kind.OTHER
        fun two() = if (!pair || knocks.size != 2) null else Two(gap, loud, fade, knocks.map { it.figures }, knocks.flatMap { it.far })
        /** For the log: with these the ear can be put right without having heard them. */
        fun figures() = knocks.joinToString(" / ") { k -> k.figures.joinToString(" ") { "${Math.round(it)}" } }
    }

    /** Told of everything that is loud, whatever it was: for the page where he tries it out. */
    @Volatile var told: ((Heard) -> Unit)? = null
    /** How loud a clap has to be, and how fast it has to fade. */
    @Volatile var floor = FLOOR
    @Volatile var fade = FADE
    /** Somebody is talking, or a film is on: there he wants to be surer of it. */
    @Volatile var strict = false
    /** For so long, in steps of 4 ms, nothing else may have begun before the first one. Whoever tries it out claps again before that. */
    @Volatile var rest = REST
    /** Misses nothing that could be two claps, and works out how they would sound from afar: for a lesson. */
    private var keen = false

    /** The last pair that was judged. */
    var last: Heard? = null
        private set

    private val level = FloatArray(KEEP)                                     // loudness of every 4 ms, in dB below the loudest possible
    private val power = DoubleArray(KEEP)                                    // the same as it is, and with the deep part, and for the differences between neighbouring samples
    private val whole = DoubleArray(KEEP)
    private val steps = DoubleArray(KEEP)
    private val sound = FloatArray(KEEP * BLOCK)
    private val deep = DoubleArray(4)                                        // what the filter remembers
    private var before = 0.0
    private var n = 0L
    private var next = 14L
    private val knocks = ArrayDeque<Knock>()
    private var judged = -1L                                                 // the last knock about which everything has been said

    fun reset() {
        n = 0; next = 14; before = 0.0; judged = -1
        deep.fill(0.0)
        knocks.clear()
    }

    private fun e(i: Long) = level[(i % KEEP).toInt()]
    private fun p(i: Long) = power[(i % KEEP).toInt()]
    private fun db(p: Double) = (10 * log10(p + 1e-10)).toFloat()
    private fun sorted(from: Long, to: Long) = FloatArray((to - from).toInt().coerceAtLeast(0)) { e(from + it) }.also { it.sort() }

    /** The next piece of what the microphone hears, at 16 kHz. Half a second after the second clap: 1 when it was two claps, -1 when it was two of something else. */
    fun feed(f: ShortArray): Int {
        var i = 0
        while (i + BLOCK <= f.size) {
            val b = (n % KEEP).toInt()
            var s = 0.0
            var w = 0.0
            var d = 0.0
            for (k in 0 until BLOCK) {
                val x = f[i + k] / 32768.0
                w += x * x
                // all that lies under 450 Hz is left out
                val y = A0 * x + deep[0]
                deep[0] = -2 * A0 * x - A1 * y + deep[1]
                deep[1] = A0 * x - A2 * y
                val z = y + deep[2]
                deep[2] = -2 * y - B1 * z + deep[3]
                deep[3] = y - B2 * z
                s += z * z
                d += (z - before) * (z - before)
                before = z
                sound[b * BLOCK + k] = z.toFloat()
            }
            power[b] = s / BLOCK
            whole[b] = w / BLOCK
            steps[b] = d / BLOCK
            level[b] = db(s / BLOCK)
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
            if (b.clap) told?.invoke(Heard(Kind.ALONE, b.peak, fade = b.fade, knocks = listOf(b)))
            return 0
        }
        val wrong = wrong(a, b, knocks.getOrNull(knocks.size - 3))
        val gap = ((b.at - a.at) * 4).toInt()
        val one = hands.weigh(a.figures)
        val two = hands.weigh(b.figures)
        val h = Heard(wrong ?: Kind.TWO, minOf(a.peak, b.peak), gap, hands.both(one, two, gap), minOf(one, two), maxOf(a.fade, b.fade), listOf(a, b))
        judged = b.at
        while (knocks.size > 1) knocks.removeFirst()                         // the last one still counts as something loud before the next
        if (wrong != null) {
            if (a.clap || b.clap) told?.invoke(h)
            return 0
        }
        val but = if (keen) null else objection(h)
        val v = if (but == null) h else h.but(but)
        last = v
        told?.invoke(v)
        return if (but == null) 1 else -1
    }

    /** Why these two do not count for him, whoever may have heard them; null when they do. */
    fun objection(h: Heard): Kind? = when {
        h.loud <= floor -> Kind.FAINT
        h.fade >= fade -> Kind.ECHO
        h.hands <= hands.sure + (if (strict) MORE else 0f) -> Kind.OTHER
        else -> null
    }

    /** Does something begin here all of a sudden, and is it a clap? Returns how far to go on. */
    private fun look(k: Long): Int {
        val v = e(k)
        if (v <= LOWEST || v - e(k - 2) <= 8) return 1
        for (j in k - 14 until k - 2) if (v <= e(j) + 11) return 1
        var peak = v
        for (j in k until k + 6) peak = maxOf(peak, e(j))
        if (peak <= floor) return 1                                          // asked only now, so that every ear finds the same beginning
        knocks.lastOrNull()?.let { if (k - it.at < AFTER + 29 && peak < it.peak - ASIDE) return 1 }       // his sleeves, his arms coming down: nothing beside the clap itself
        var quiet = 0f
        for (j in k + 10 until k + 25) quiet = minOf(quiet, db((p(j) + p(j + 1) + p(j + 2) + p(j + 3)) / 4) - peak)
        val clap = quiet < fade
        if (clap) first()
        val from = k - 1
        val s = FloatArray(Figures.SPAN * BLOCK) { sound[((from * BLOCK + it) % sound.size).toInt()] }
        fun piece(a: DoubleArray) = DoubleArray(Figures.SPAN) { a[((from + it) % KEEP).toInt()] }
        val knock = Knock(k, peak, quiet, clap, Figures.of(s, piece(power), piece(whole), piece(steps)), if (keen && clap) Figures.far(s) else emptyList())
        told?.invoke(Heard(if (clap) Kind.ONE else Kind.DULL, peak, fade = quiet, knocks = listOf(knock)))
        knocks.addLast(knock)
        while (knocks.size > 3) knocks.removeFirst()
        return 16
    }

    /** What is not as it is with two claps; null when all is well. */
    private fun wrong(a: Knock, b: Knock, before: Knock?): Kind? {
        if (!a.clap || !b.clap) return Kind.DULL
        if (b.at - a.at < 33) return Kind.QUICK
        if (b.at - a.at > 175) return Kind.SLOW
        if (abs(a.peak - b.peak) > 16) return Kind.UNEVEN
        if (before != null && a.at - before.at < rest && before.peak > a.peak - ASIDE) return Kind.MANY
        val was = sorted(maxOf(0, a.at - 150, n - KEEP + 1), a.at - 2)
        if (was.isNotEmpty() && was[((was.size - 1) * .9f).toInt()] > a.peak - 16) return Kind.NOISE
        val between = sorted(a.at + 30, b.at - 2)
        if (between.isNotEmpty() && between[between.size / 2] > a.peak - 8) return Kind.NOISE
        val then = sorted(b.at + 45, b.at + AFTER)
        return if (then[((then.size - 1) * .8f).toInt()] > b.peak - 11) Kind.NOISE else null
    }

    companion object {
        private const val BLOCK = Figures.BLOCK
        private const val KEEP = 700                                         // nearly three seconds
        private const val AFTER = 150                                        // for so long after the second one it has to be quiet
        private const val LONELY = 375L                                      // a second and a half, and nobody expects a second one any more
        const val LOWEST = -48f                                              // under this nothing is looked at
        const val FLOOR = -42f                                               // about 70 dB: a clap within a few steps, hardly ever a keyboard
        const val FADE = -4f
        private const val MORE = .35f
        private const val ASIDE = 14f                                        // so much softer than the clap next to it is not another one
        const val REST = 250L                                                // a second: whoever types, walks or taps on something seldom stops for as long
        const val HASTE = 175L

        // Butterworth, of the fourth order, at 450 Hz
        private const val A0 = .7935475635094077
        private const val A1 = -1.693761556089083
        private const val A2 = .7205565259941455
        private const val B1 = -1.8447489012623366
        private const val B2 = .8739324608454551

        /** An ear that misses nothing that could be two claps, for as long as he tries it out. */
        fun keen(hands: Hands) = Claps(hands).apply { keen = true; floor = LOWEST; fade = -1f; rest = HASTE }
    }
}
