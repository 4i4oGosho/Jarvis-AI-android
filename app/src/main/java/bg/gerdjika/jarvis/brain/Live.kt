package bg.gerdjika.jarvis.brain

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Base64
import bg.gerdjika.jarvis.audio.Mic
import bg.gerdjika.jarvis.core.Bus
import bg.gerdjika.jarvis.core.JLog
import bg.gerdjika.jarvis.core.Phase
import bg.gerdjika.jarvis.core.Prefs
import bg.gerdjika.jarvis.core.Vault
import bg.gerdjika.jarvis.tools.Eye
import bg.gerdjika.jarvis.tools.Kit
import bg.gerdjika.jarvis.tools.Toolbox
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Real-time conversation: the microphone streams to Gemini Live and its own voice streams back, with the same tools.
 * While it talks our microphone sends silence, so it never answers itself; saying "Джарвис" interrupts it.
 */
class Live(private val mic: Mic) {
    /** null when it ended normally, otherwise the reason it could not go on. */
    val finished = CompletableDeferred<String?>()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var ws: WebSocket? = null
    private val player = Player()
    @Volatile private var ready = false
    @Volatile private var ending = false
    @Volatile private var lastSound = System.currentTimeMillis()
    private val heard = StringBuilder()
    private val said = StringBuilder()
    private val did = java.util.concurrent.CopyOnWriteArrayList<String>()
    private var fresh = true

    fun start() {
        val key = Vault.geminiKeys.firstOrNull() ?: return close("NO_KEY")
        val model = Gemini.liveModel() ?: return close("no live model for this key")
        val host = if (bg.gerdjika.jarvis.BuildConfig.QA) Gemini.base.replace(":8085", ":8086") else Gemini.base
        val url = host.replaceFirst("http", "ws") + "/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=$key"
        ws = Gemini.http.newBuilder().readTimeout(0, TimeUnit.MILLISECONDS).pingInterval(20, TimeUnit.SECONDS).build()
            .newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
                override fun onOpen(w: WebSocket, r: Response) {
                    w.send(setup(model).toString())
                }
                override fun onMessage(w: WebSocket, text: String) = take(text)
                override fun onMessage(w: WebSocket, bytes: ByteString) = take(bytes.utf8())
                override fun onClosing(w: WebSocket, code: Int, reason: String) {
                    w.close(1000, null)
                    close(if (ready && code == 1000) null else "$code $reason")
                }
                override fun onFailure(w: WebSocket, t: Throwable, r: Response?) = close(if (ending) null else (r?.code?.toString() ?: "") + " " + t.message)
            })
        scope.launch {
            delay(12_000)
            if (!ready) close("no answer from Gemini Live")
            while (!finished.isCompleted) {
                delay(1000)
                if (player.playing) lastSound = System.currentTimeMillis()
                val idle = System.currentTimeMillis() - lastSound
                if (ending && !player.playing || idle > IDLE_MS && Bus.pending.value == null && !Eye.live || idle > 60_000) close(null)
            }
        }
        JLog.i("live", "connecting to $model")
    }

    private fun setup(model: String): JSONObject {
        val s = JSONObject().put("model", "models/$model")
        s.put(
            "generationConfig", JSONObject().put("responseModalities", JSONArray().put("AUDIO")).put(
                "speechConfig", JSONObject().put("voiceConfig", JSONObject().put("prebuiltVoiceConfig", JSONObject().put("voiceName", Prefs.liveVoice)))
            )
        )
        s.put(
            "systemInstruction", JSONObject().put(
                "parts", JSONArray().put(
                    JSONObject().put("text", Agent.prompt(live = true) + "\n\nVOICE\nSpeak with a refined, low, calm British accent, measured pace, slightly amused.")
                )
            )
        )
        s.put("tools", JSONArray().put(JSONObject().put("functionDeclarations", Toolbox.declarations(live = true))))
        s.put("inputAudioTranscription", JSONObject()).put("outputAudioTranscription", JSONObject())
        s.put("realtimeInputConfig", JSONObject().put("automaticActivityDetection", JSONObject().put("silenceDurationMs", 700).put("prefixPaddingMs", 200)))
        s.put("contextWindowCompression", JSONObject().put("slidingWindow", JSONObject()))
        return JSONObject().put("setup", s)
    }

    private fun begin() {
        ready = true
        JLog.i("live", "ready")
        Kit.turn++
        ws?.send(
            JSONObject().put(
                "clientContent", JSONObject().put("turns", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", "Jarvis?")))))
                    .put("turnComplete", true)
            ).toString()
        )
        Bus.phase.value = Phase.LISTENING
        mic.liveSink = { f ->
            val talking = player.playing
            if (!talking) {
                Bus.level = Mic.loud(f)
                if (Bus.phase.value == Phase.SPEAKING) Bus.phase.value = Phase.LISTENING
            }
            val b = ByteBuffer.allocate(f.size * 2).order(ByteOrder.LITTLE_ENDIAN)
            if (!talking) b.asShortBuffer().put(f)
            ws?.send("{\"realtimeInput\":{\"audio\":{\"mimeType\":\"audio/pcm;rate=16000\",\"data\":\"${Base64.encodeToString(b.array(), Base64.NO_WRAP)}\"}}}")
        }
    }

    private fun take(text: String) {
        val j = runCatching { JSONObject(text) }.getOrNull() ?: return
        if (j.has("setupComplete")) return begin()
        j.optJSONObject("error")?.let { return close(it.optString("message")) }
        j.optJSONObject("toolCall")?.optJSONArray("functionCalls")?.let { a -> scope.launch { act(a) } }
        if (j.has("goAway")) {
            JLog.i("live", "server is closing the session")
            ending = true
        }
        val c = j.optJSONObject("serverContent") ?: return
        c.optJSONObject("inputTranscription")?.optString("text")?.takeIf { it.isNotEmpty() }?.let {
            lastSound = System.currentTimeMillis()
            if (fresh) {
                fresh = false
                Kit.turn++
                heard.setLength(0)
            }
            heard.append(it)
            Kit.heard = heard.toString().trim()
            Bus.say(true, Kit.heard, live = true)
        }
        if (c.optBoolean("interrupted")) player.flush()
        c.optJSONObject("modelTurn")?.optJSONArray("parts")?.let { ps ->
            for (i in 0 until ps.length()) {
                val d = ps.getJSONObject(i).optJSONObject("inlineData") ?: continue
                val rate = Regex("rate=(\\d+)").find(d.optString("mimeType"))?.groupValues?.get(1)?.toInt() ?: 24_000
                player.push(Base64.decode(d.getString("data"), Base64.DEFAULT), rate)
                Bus.phase.value = Phase.SPEAKING
            }
        }
        c.optJSONObject("outputTranscription")?.optString("text")?.takeIf { it.isNotEmpty() }?.let {
            said.append(it)
            Bus.say(false, said.toString().trim(), live = true)
        }
        if (c.optBoolean("turnComplete")) {
            fresh = true
            Past.keep(heard.toString().trim(), said.toString().trim(), did.toList())
            did.clear()
            heard.setLength(0)
            said.setLength(0)
            Bus.settle()
            lastSound = System.currentTimeMillis()
        }
    }

    private suspend fun act(calls: JSONArray) {
        val out = JSONArray()
        for (i in 0 until calls.length()) {
            val c = calls.getJSONObject(i)
            val name = c.getString("name")
            Bus.note.value = Agent.status(name)
            val o = Toolbox.run(name, c.optJSONObject("args") ?: JSONObject())
            if (o.ok) did += name + (c.optJSONObject("args")?.toString()?.take(140) ?: "")
            // with a song playing an open ear would only hear the singer
            if (name == "end_conversation" || o.end && c.optJSONObject("args")?.optBoolean("more") != true) ending = true
            if (name == "look_with_camera" && o.ok) watch()
            out.put(JSONObject().put("id", c.optString("id")).put("name", name).put("response", JSONObject().put(if (o.ok) "result" else "error", o.data)))
        }
        Bus.note.value = ""
        lastSound = System.currentTimeMillis()
        ws?.send(JSONObject().put("toolResponse", JSONObject().put("functionResponses", out)).toString())
    }

    private var watching: Job? = null

    /** While the camera is open, what it sees goes along with the sound, about once a second. */
    private suspend fun watch() {
        look()
        if (watching?.isActive == true) return
        watching = scope.launch { while (Eye.live && !finished.isCompleted) { delay(1100); look() } }
    }

    private suspend fun look() {
        val g = Eye.jpeg() ?: return
        ws?.send("{\"realtimeInput\":{\"video\":{\"mimeType\":\"image/jpeg\",\"data\":\"$g\"}}}")
    }

    /** The owner said the name while it was talking. */
    fun hush() {
        player.flush()
        lastSound = System.currentTimeMillis()
        Bus.phase.value = Phase.LISTENING
    }

    fun close(why: String?) {
        if (finished.isCompleted) return
        if (why != null) JLog.w("live", "ended: $why")
        mic.liveSink = null
        runCatching { ws?.close(1000, null) }
        player.stop()
        Bus.level = 0f
        finished.complete(why)
        scope.cancel()
    }

    private class Player {
        private val q = LinkedBlockingQueue<Pair<ShortArray, Int>>()
        @Volatile private var run = true
        @Volatile private var until = 0L
        val playing get() = q.isNotEmpty() || System.currentTimeMillis() < until

        private val worker = thread(name = "jarvis-live-out") {
            var t: AudioTrack? = null
            var rate = 0
            while (run) {
                val (pcm, r) = runCatching { q.poll(200, TimeUnit.MILLISECONDS) }.getOrNull() ?: continue
                if (t == null || r != rate) {
                    t?.release()
                    rate = r
                    t = AudioTrack.Builder()
                        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                        .setAudioFormat(AudioFormat.Builder().setSampleRate(r).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                        .setBufferSizeInBytes(maxOf(AudioTrack.getMinBufferSize(r, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT), r / 5 * 2))
                        .build().also { it.play() }
                }
                var i = 0
                val step = r / 40
                while (i < pcm.size && run) {
                    val n = minOf(step, pcm.size - i)
                    if (t.write(pcm, i, n) <= 0) break
                    until = System.currentTimeMillis() + 260
                    Bus.level = Mic.loud(pcm.copyOfRange(i, i + n))
                    i += n
                }
            }
            t?.runCatching { pause(); flush(); release() }
        }

        fun push(b: ByteArray, rate: Int) {
            val s = ShortArray(b.size / 2)
            ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(s)
            q.add(s to rate)
        }

        fun flush() {
            q.clear()
            until = 0
        }

        fun stop() {
            run = false
            flush()
            worker.interrupt()
        }
    }

    companion object {
        private const val IDLE_MS = 14_000L
    }
}
