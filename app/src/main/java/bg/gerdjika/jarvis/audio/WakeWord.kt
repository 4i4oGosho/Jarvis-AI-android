package bg.gerdjika.jarvis.audio

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * Hears "Джарвис" / "Jarvis" entirely on the phone.
 *
 * Every 80 ms of sound becomes 8 mel frames; a frozen speech embedding network turns the last 760 ms of them
 * into 96 numbers, and two small classifiers trained for this one word look at the last 16 such vectors: one has learnt
 * in front of talking televisions, the other knows quiet rooms better.
 * While the room is quiet only the mel step runs, which is what keeps the battery cost low.
 */
class WakeWord(ctx: Context) : AutoCloseable {
    private val env = OrtEnvironment.getEnvironment()
    private val opts = OrtSession.SessionOptions().apply {
        setIntraOpNumThreads(1)
        setInterOpNumThreads(1)
        addConfigEntry("session.intra_op.allow_spinning", "0")
    }
    private val mel = env.createSession(ctx.assets.open("wake/melspectrogram.onnx").readBytes(), opts)
    private val emb = env.createSession(ctx.assets.open("wake/embedding_model.onnx").readBytes(), opts)
    private val clf = env.createSession(ctx.assets.open("wake/jarvis_ww.onnx").readBytes(), opts)
    private val melIn = mel.inputNames.first()
    private val embIn = emb.inputNames.first()
    private val clfIn = clf.inputNames.first()

    private val raw = direct(CTX + HOP)
    private val tail = FloatArray(CTX)
    private val frames = FloatArray(FRAMES * BINS)          // rolling mel history, newest last
    private var seen = 0
    private val vecs = FloatArray(WIN * DIM)                // rolling embeddings, newest last
    private val vecBuf = direct(WIN * DIM)
    private var floor = Float.NaN
    private var quiet = 100
    private var warm = false

    var lastEnergy = 0f
        private set

    /** Something is sounding, or was a second ago. */
    val awake get() = quiet <= HANG

    /** What the ear for quiet rooms makes of the same second. */
    var calm = 0f
        private set

    private fun direct(n: Int): FloatBuffer = ByteBuffer.allocateDirect(n * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()

    fun reset() {
        tail.fill(0f)
        frames.fill(0f)
        vecs.fill(0f)
        seen = 0
        quiet = 100
        warm = false
    }

    /** Feed exactly [HOP] samples; returns 0..1, how much the last second sounded like the name, also behind other voices. */
    fun process(pcm: ShortArray): Float {
        calm = 0f
        raw.rewind()
        raw.put(tail)
        for (i in 0 until HOP) raw.put(pcm[i].toFloat())
        for (i in 0 until CTX) tail[i] = pcm[HOP - CTX + i].toFloat()
        raw.rewind()

        OnnxTensor.createTensor(env, raw, longArrayOf(1, (CTX + HOP).toLong())).use { t ->
            mel.run(mapOf(melIn to t)).use { r ->
                val b = (r[0] as OnnxTensor).floatBuffer
                System.arraycopy(frames, NEW * BINS, frames, 0, (FRAMES - NEW) * BINS)
                val off = (FRAMES - NEW) * BINS
                for (i in 0 until NEW * BINS) frames[off + i] = b.get(i) / 10f + 2f
            }
        }
        if (seen < 1000) seen++

        var e = -99f
        for (f in FRAMES - NEW until FRAMES) {
            var s = 0f
            for (k in 4 until 28) s += frames[f * BINS + k]
            e = maxOf(e, s / 24f)
        }
        lastEnergy = e
        floor = if (floor.isNaN()) e else if (e < floor) floor + (e - floor) * 0.35f else floor + (e - floor) * 0.004f
        quiet = if (e > floor + ACTIVE) 0 else quiet + 1
        if (seen < WARM_HOPS) return 0f
        if (quiet > HANG) {
            warm = false
            return 0f
        }

        val need = if (warm) 1 else WIN
        val batch = direct(need * SPAN * BINS)
        for (n in need - 1 downTo 0) {
            val end = FRAMES - n * NEW
            batch.put(frames, (end - SPAN) * BINS, SPAN * BINS)
        }
        batch.rewind()
        OnnxTensor.createTensor(env, batch, longArrayOf(need.toLong(), SPAN.toLong(), BINS.toLong(), 1)).use { t ->
            emb.run(mapOf(embIn to t)).use { r ->
                val b = (r[0] as OnnxTensor).floatBuffer
                if (need < WIN) System.arraycopy(vecs, need * DIM, vecs, 0, (WIN - need) * DIM)
                b.get(vecs, (WIN - need) * DIM, need * DIM)
            }
        }
        warm = true

        vecBuf.rewind()
        vecBuf.put(vecs)
        vecBuf.rewind()
        OnnxTensor.createTensor(env, vecBuf, longArrayOf(1, WIN.toLong(), DIM.toLong())).use { t ->
            clf.run(mapOf(clfIn to t)).use { r ->
                val b = (r[0] as OnnxTensor).floatBuffer
                calm = b.get(b.limit() - 1)
                return b.get(0)
            }
        }
    }

    override fun close() {
        clf.close()
        emb.close()
        mel.close()
        opts.close()
    }

    companion object {
        const val HOP = 1280                       // 80 ms at 16 kHz
        private const val CTX = 480
        private const val NEW = 8
        private const val BINS = 32
        private const val SPAN = 76
        private const val WIN = 16
        private const val DIM = 96
        private const val FRAMES = SPAN + (WIN - 1) * NEW
        private const val WARM_HOPS = FRAMES / NEW + 1
        private const val ACTIVE = 0.42f           // about 4 dB above the room
        private const val HANG = 12                // keep looking for a second after it went quiet
    }
}
