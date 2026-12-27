package bg.gerdjika.jarvis.voice

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import bg.gerdjika.jarvis.core.JLog
import com.whl.quickjs.android.QuickJSLoader
import com.whl.quickjs.wrapper.JSCallFunction
import com.whl.quickjs.wrapper.JSFunction
import com.whl.quickjs.wrapper.JSObject
import com.whl.quickjs.wrapper.QuickJSContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * His voice for Bulgarian: bgmtts2 by Mony Dochev (MIT), a small model that knows this one language and has a second one beside it only for
 * where the stress falls. All of it works on the phone. The text is prepared by its author's own JavaScript, which runs in QuickJS; the
 * three models run in the ONNX Runtime that is here anyway for the wake word. How to put this together on Android has been learnt from the
 * app in Bradara/bgmtts-tools (MIT); see ci/bulgarian.
 */
internal class Bulgarian private constructor(private val text: OrtSession, private val sound: OrtSession, private val stress: OrtSession, private val voices: List<String>) : Closeable {
    private val env = OrtEnvironment.getEnvironment()
    private lateinit var front: Front
    private var space = -1L
    private var marks = emptySet<Long>()

    class Said(val pcm: FloatArray, val pieces: Int)

    /** [voice] is "man" or "man2"; the pause after a sentence is part of the sound. */
    fun say(what: String, voice: String, speed: Float): Said {
        val v = max(0, voices.indexOf(voice))
        val out = ArrayList<FloatArray>()
        val blocks = JSONArray(front.call("blocks", what, voice, false))
        for (b in 0 until blocks.length()) {
            val l = JSONArray(front.call("sentences", blocks.getJSONObject(b).getString("text"), true, 0))
            for (i in 0 until l.length()) l.getJSONObject(i).let { out += speak(longs(it.getJSONArray("ids")), it.getString("plain"), v, speed.coerceIn(.7f, 1.25f)) }
        }
        val all = FloatArray(out.sumOf { it.size })
        var at = 0
        for (p in out) { p.copyInto(all, at); at += p.size }
        return Said(all, out.size)
    }

    private fun speak(ids: LongArray, plain: String, voice: Int, speed: Float): FloatArray {
        val n = ids.size
        return tensor(ids, 1, n.toLong()).use { tokens ->
            tensor(longArrayOf(voice.toLong()), 1).use { v ->
                text.run(mapOf("tokens" to tokens, "voice" to v)).use { a ->
                    val dur = floats(a.get("dur").get() as OnnxTensor)
                    val d = frames(ids, dur, speed, space, marks)
                    val t = d.sum()
                    val path = FloatArray(n * t)
                    var f = 0
                    for (i in 0 until n) repeat(d[i]) { path[i * t + f++] = 1f }
                    OnnxTensor.createTensor(env, FloatBuffer.wrap(path), longArrayOf(1, n.toLong(), t.toLong())).use { p ->
                        sound.run(mapOf("h" to a.get("h").get() as OnnxTensor, "t_en" to a.get("t_en").get() as OnnxTensor, "aln" to p, "voice" to v)).use { r ->
                            val w = soften(floats(r.get("wav").get() as OnnxTensor))
                            trim(w.copyOf(max(0, w.size - 50)), plain, speed)
                        }
                    }
                }
            }
        }
    }

    /** Asked by the JavaScript for every sentence: which vowel of each word carries the stress. */
    private fun stressed(json: String): String {
        val f = JSONObject(json)
        val words = f.getInt("Nw").toLong()
        val vowels = f.getInt("V")
        val open = ArrayList<OnnxTensor>()
        fun keep(t: OnnxTensor) = t.also { open += it }
        try {
            val ids = longs(f.getJSONArray("ids"))
            val t = ids.size.toLong()
            val mask = table(f.getJSONArray("vmask")).let { m -> ByteBuffer.allocateDirect(m.size).apply { m.forEach { put(if (it != 0L) 1 else 0) }; rewind() } }
            val cap = f.getJSONArray("cap").let { a -> FloatArray(a.length()) { a.getDouble(it).toFloat() } }
            val given = mapOf(
                "ids" to keep(tensor(ids, 1, t)), "att" to keep(tensor(LongArray(ids.size) { 1 }, 1, t)), "tok_word" to keep(tensor(longs(f.getJSONArray("tok_word")), 1, t)),
                "chars" to keep(tensor(table(f.getJSONArray("chars")), words, f.getInt("L").toLong())), "vpos" to keep(tensor(table(f.getJSONArray("vpos")), words, vowels.toLong())),
                "vmask" to keep(OnnxTensor.createTensor(env, mask, longArrayOf(words, vowels.toLong()), OnnxJavaType.BOOL)),
                "cap" to keep(OnnxTensor.createTensor(env, FloatBuffer.wrap(cap), longArrayOf(words)))
            )
            return stress.run(given).use { r ->
                val g = floats(r.get("logits").get() as OnnxTensor)
                val out = JSONArray()
                for (w in 0 until words.toInt()) {
                    val row = g.copyOfRange(w * vowels, (w + 1) * vowels)
                    val best = row.indices.maxByOrNull { row[it] } ?: 0
                    out.put(JSONArray().put(best).put(1 / row.sumOf { exp((it - row[best]).toDouble()) }))
                }
                out.toString()
            }
        } finally {
            open.forEach { it.close() }
        }
    }

    private fun tensor(a: LongArray, vararg shape: Long) = OnnxTensor.createTensor(env, LongBuffer.wrap(a), shape)
    private fun floats(t: OnnxTensor): FloatArray = t.floatBuffer.let { b -> FloatArray(b.remaining()).also { b.get(it) } }

    override fun close() {
        runCatching { front.close() }
        runCatching { text.close(); sound.close(); stress.close() }
    }

    /** The JavaScript lives on a thread of its own: it has to stay on one, and its regular expressions need a deep stack. */
    private class Front(script: String, stress: (String) -> String) : Closeable {
        private val thread = Executors.newSingleThreadExecutor { Thread(null, it, "jarvis-voice-js", 32L shl 20) }
        private lateinit var js: QuickJSContext
        private lateinit var bgm: JSObject
        private val functions = HashMap<String, JSFunction>()

        init {
            there {
                if (!loaded) { QuickJSLoader.init(); loaded = true }
                js = QuickJSContext.create()
                js.setConsole(object : QuickJSContext.Console {
                    override fun log(info: String?) = Unit
                    override fun info(info: String?) = Unit
                    override fun warn(info: String?) { JLog.w("voice", "text: ${info?.take(160)}") }
                    override fun error(info: String?) { JLog.w("voice", "text: ${info?.take(160)}") }
                })
                js.globalObject.setProperty("__stressRun", JSCallFunction { a -> runCatching { stress(a[0] as String) }.onFailure { JLog.w("voice", "stress", it) }.getOrDefault("") })
                js.evaluate(script, "frontend.js")
                bgm = js.globalObject.getJSObject("bgm")
            }
        }

        fun init(data: Map<String, String>) = there {
            val o = js.createNewJSObject()
            for ((k, v) in data) o.setProperty(k, v)
            function("init").call(o)
            o.release()
        }

        fun call(name: String, vararg args: Any): String = there { function(name).call(*args) as String }
        private fun function(name: String) = functions.getOrPut(name) { bgm.getJSFunction(name) }

        private fun <T> there(run: () -> T): T = try { thread.submit<T> { run() }.get() } catch (e: ExecutionException) { throw e.cause ?: e }

        override fun close() {
            try { there { functions.values.forEach { it.release() }; bgm.release(); js.destroy() } } finally { thread.shutdown() }
        }

        private companion object { @Volatile var loaded = false }
    }

    companion object {
        const val RATE = 24_000
        private const val DIR = "voice/bulgarian"

        /** Takes a second or two; everything else is quick after that. */
        fun load(ctx: Context, threads: Int): Bulgarian {
            val t0 = System.currentTimeMillis()
            fun bytes(name: String) = ctx.assets.open("$DIR/$name").use { it.readBytes() }
            fun words(name: String) = String(bytes(name), Charsets.UTF_8)
            val env = OrtEnvironment.getEnvironment()
            val o = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(threads)
                setInterOpNumThreads(1)
                setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            }
            val names = JSONArray(words("voices.json"))
            val v = Bulgarian(env.createSession(bytes("text.fp16.onnx"), o), env.createSession(bytes("decoder.mix.onnx"), o), env.createSession(bytes("stress_small.onnx"), o), List(names.length()) { names.getString(it) })
            val models = System.currentTimeMillis() - t0
            v.front = Front(words("frontend.js")) { v.stressed(it) }
            v.front.init(mapOf("numStress" to words("num_stress.json"), "vocab" to words("vocab.txt"), "acronyms" to words("acronyms.json"), "en" to words("en_bg.tsv"), "symbols" to words("symbols.json")))
            val s = JSONObject(v.front.call("symInfo"))
            v.space = s.getLong("space")
            v.marks = longs(s.getJSONArray("punct")).toSet()
            JLog.i("voice", "Bulgarian loaded in ${System.currentTimeMillis() - t0} ms, $models of them for the models, $threads threads")
            return v
        }

        private fun longs(a: JSONArray) = LongArray(a.length()) { a.getLong(it) }
        private fun table(a: JSONArray): LongArray = (0 until a.length()).flatMap { i -> longs(a.getJSONArray(i)).asIterable() }.toLongArray()

        // ---- the sums around the models; the same as in the author's core/engine.js

        /** How many frames of 25 ms every sound lasts. Rounded along the way, so that the tempo stays exact. */
        internal fun frames(ids: LongArray, dur: FloatArray, speed: Float, space: Long, marks: Set<Long>): IntArray {
            val d = IntArray(ids.size)
            var sum = 0.0
            var before = 0L
            for (i in ids.indices) {
                sum += dur[i].toDouble() / speed
                val fl = floor(sum).toLong()
                val rest = sum - fl
                val r = if (rest > .5) fl + 1 else if (rest < .5) fl else if (fl % 2 == 0L) fl else fl + 1
                d[i] = max(1L, r - before).toInt()
                before = r
            }
            if (d.isNotEmpty()) d[0] = min(d[0], 4)
            for (i in 1 until ids.size) if (ids[i] == space && ids[i - 1] !in marks && (i + 1 >= ids.size || ids[i + 1] !in marks)) d[i] = min(d[i], 1)
            return d
        }

        /** The recordings it has learnt from hiss a little; where с, ш and ц are too loud, they are turned down. */
        internal fun soften(x: FloatArray, db: Double = 6.0, hz: Double = 4500.0, ratio: Double = .35): FloatArray {
            if (x.size < 64) return x
            val w = tan(PI * hz / RATE)
            val q = sqrt(.5)
            val n = 1 / (1 + w / q + w * w)
            val a1 = 2 * (w * w - 1) * n
            val a2 = (1 - w / q + w * w) * n
            fun high(src: FloatArray, dst: FloatArray, back: Boolean) {
                var x1 = 0.0; var x2 = 0.0; var y1 = 0.0; var y2 = 0.0
                for (k in src.indices) {
                    val i = if (back) src.size - 1 - k else k
                    val v = src[i].toDouble()
                    val y = n * v - 2 * n * x1 + n * x2 - a1 * y1 - a2 * y2
                    x2 = x1; x1 = v; y2 = y1; y1 = y
                    dst[i] = y.toFloat()
                }
            }
            val h = FloatArray(x.size)
            high(x, h, false)
            high(h, h, true)
            val a = exp(-1 / (4.0 / 1e3 * RATE))
            fun smooth(e: DoubleArray): DoubleArray {
                var v = 0.0
                for (i in e.indices) { v = a * v + (1 - a) * e[i]; e[i] = v }
                v = 0.0
                for (i in e.indices.reversed()) { v = a * v + (1 - a) * e[i]; e[i] = v }
                return e
            }
            val eh = smooth(DoubleArray(x.size) { h[it].toDouble() * h[it] })
            val ex = smooth(DoubleArray(x.size) { x[it].toDouble() * x[it] })
            return FloatArray(x.size) { i ->
                val t = ((eh[i] / (ex[i] + 1e-9) - ratio) / .3).coerceIn(0.0, 1.0)
                (x[i] - (1 - 10.0.pow(-db * t * t * (3 - 2 * t) / 20)) * h[i]).toFloat()
            }
        }

        /** Shorter than in a book that is read aloud: this is a conversation. */
        private val pause = mapOf('.' to .34, '?' to .36, '!' to .36, '…' to .5, ',' to .14, ';' to .2, ':' to .2)

        /** Takes the silence off both ends and puts the pause there that belongs after the last sign. */
        internal fun trim(w: FloatArray, plain: String, speed: Float): FloatArray {
            val b = 240
            val n = w.size / b
            if (n < 3) return w
            val top = w.maxOf { abs(it) }
            val rms = DoubleArray(n) { k -> var e = 0.0; for (i in k * b until k * b + b) e += w[i].toDouble() * w[i]; sqrt(e / b) }
            fun loud(k: Int) = sqrt(((if (k > 0) rms[k - 1].pow(2) else 0.0) / 2 + rms[k].pow(2) + (if (k < n - 1) rms[k + 1].pow(2) else 0.0) / 2) / 2) > .01 * top
            val first = (0 until n).firstOrNull { loud(it) } ?: return w
            val last = (n - 1 downTo first).first { loud(it) }
            val from = max(0, first * b - 1440)
            val to = min(w.size, (last + 1) * b + 1440)
            val sign = plain.trimEnd { it in "\"»“”'" || it.isWhitespace() }.lastOrNull()
            return w.copyOfRange(from, to).copyOf(to - from + (RATE * (pause[sign] ?: .34) / speed).roundToInt())
        }
    }
}
