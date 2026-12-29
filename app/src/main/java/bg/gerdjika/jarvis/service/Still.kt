package bg.gerdjika.jarvis.service

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Whether the phone lies still. Two claps are for a phone on a table: in a car a hole in the road knocks twice as well, once for each axle, and in
 * a pocket everything knocks. All that moves the phone, and a clap does not. Measured only for two seconds after something that could be a clap.
 */
class Still(ctx: Context) : SensorEventListener {
    private val sensors = ctx.getSystemService(SensorManager::class.java)
    private val what = sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val main = Handler(Looper.getMainLooper())
    private val seen = Array(3) { FloatArray(MOST) }
    private var n = 0
    private var on = false
    private val off = Runnable { rest() }

    @Synchronized
    fun watch() {
        val s = what ?: return
        main.removeCallbacks(off)
        main.postDelayed(off, 2200)
        if (on) return
        n = -5                                                           // the first ones may still be from before, when it lay some other way
        on = runCatching { sensors.registerListener(this, s, 5000, main) }.getOrDefault(false)
    }

    @Synchronized
    fun rest() {
        if (on) sensors.unregisterListener(this)
        on = false
    }

    @Synchronized
    override fun onSensorChanged(e: SensorEvent) {
        if (n >= 0) for (k in 0..2) seen[k][n % MOST] = e.values[k]
        n++
    }

    override fun onAccuracyChanged(s: Sensor?, a: Int) = Unit

    /** By how much it trembles, in metres per second squared: a hundredth or two on a table, ten times that in a car. Null when nobody knows. */
    @Synchronized
    fun tremble(): Float? = if (n < 8) null else tremble(seen.map { it.copyOf(minOf(n, MOST)) })

    companion object {
        private const val MOST = 440
        const val LIMIT = .08f
        /** On a bed, or on his knees, while he claps beside it. Whoever walks about with it is far beyond that. */
        const val BED = .4f
        /** So quiet is only a table; no hand is. */
        const val TABLE = .05f

        /** The spread of all three directions together; a single jolt counts as well, however short it was. */
        internal fun tremble(a: List<FloatArray>): Float {
            var spread = 0.0
            var jolt = 0f
            for (x in a) {
                val mid = x.average()
                spread += x.sumOf { (it - mid) * (it - mid) } / x.size
                jolt = maxOf(jolt, x.maxOf { abs(it - mid.toFloat()) })
            }
            return maxOf(sqrt(spread).toFloat(), jolt / 7)
        }
    }
}
