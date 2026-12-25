package bg.gerdjika.jarvis.audio

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import java.nio.FloatBuffer

/** Silero voice activity detector: tells speech from every other noise, 32 ms at a time. */
class Vad(ctx: Context) : AutoCloseable {
    private val env = OrtEnvironment.getEnvironment()
    private val s = env.createSession(
        ctx.assets.open("wake/silero_vad.onnx").readBytes(),
        OrtSession.SessionOptions().apply { setIntraOpNumThreads(1) }
    )
    private var h = FloatArray(128)
    private var c = FloatArray(128)
    private val win = FloatArray(512)
    private var fill = 0
    var prob = 0f
        private set

    fun reset() {
        h = FloatArray(128)
        c = FloatArray(128)
        fill = 0
        prob = 0f
    }

    /** Returns the highest speech probability inside this chunk. */
    fun feed(pcm: ShortArray): Float {
        var best = -1f
        for (v in pcm) {
            win[fill++] = v / 32768f
            if (fill == 512) {
                fill = 0
                best = maxOf(best, step())
            }
        }
        if (best >= 0f) prob = best
        return prob
    }

    private fun step(): Float {
        val x = OnnxTensor.createTensor(env, FloatBuffer.wrap(win), longArrayOf(1, 512))
        val th = OnnxTensor.createTensor(env, FloatBuffer.wrap(h), longArrayOf(2, 1, 64))
        val tc = OnnxTensor.createTensor(env, FloatBuffer.wrap(c), longArrayOf(2, 1, 64))
        try {
            s.run(mapOf("x" to x, "h" to th, "c" to tc)).use { r ->
                val p = (r[0] as OnnxTensor).floatBuffer.get(0)
                val nh = FloatArray(128)
                val nc = FloatArray(128)
                (r[1] as OnnxTensor).floatBuffer.get(nh)
                (r[2] as OnnxTensor).floatBuffer.get(nc)
                h = nh
                c = nc
                return p
            }
        } finally {
            x.close()
            th.close()
            tc.close()
        }
    }

    override fun close() = s.close()
}
