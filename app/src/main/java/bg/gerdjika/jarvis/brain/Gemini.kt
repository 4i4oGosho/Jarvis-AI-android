package bg.gerdjika.jarvis.brain

import android.content.Context
import bg.gerdjika.jarvis.App
import bg.gerdjika.jarvis.BuildConfig
import bg.gerdjika.jarvis.audio.Sound
import bg.gerdjika.jarvis.core.JLog
import bg.gerdjika.jarvis.core.Prefs
import bg.gerdjika.jarvis.core.Vault
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.Calendar
import java.util.TimeZone
import java.util.concurrent.TimeUnit

/** Google's Gemini over plain HTTPS, with the free tier's habits built in: several models, several keys, daily limits. */
object Gemini {
    val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS).readTimeout(45, TimeUnit.SECONDS).writeTimeout(30, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true).build()

    private val JSON = "application/json; charset=utf-8".toMediaType()

    val base: String
        get() = if (BuildConfig.QA && Prefs.qaBase.isNotEmpty()) Prefs.qaBase else "https://generativelanguage.googleapis.com"

    class Failure(val code: Int, val status: String, message: String) : IOException(message) {
        var model = ""
        val badKey get() = code == 400 && message!!.contains("API key", true) || code == 401 || code == 403 && !message!!.contains("quota", true)
        val quota get() = code == 429
    }

    class Reply(val content: JSONObject, val text: String, val calls: List<JSONObject>, val finish: String, val model: String)

    /** Our own note on every answer: which model gave it. It never leaves the phone. */
    const val BY = "_by"

    // -------------------------------------------------------------- which model

    private val sp get() = App.self.getSharedPreferences("models", Context.MODE_PRIVATE)

    /** The newest light model is not the best one here: with sound it is slower than the one before it and mishears more. */
    private val FAST = listOf("gemini-3.1-flash-lite", "gemini-3.5-flash-lite")
    private val SMART = listOf("gemini-helium", "gemini-4-hydrogen", "gemini-3.8-flash", "gemini-3.6-flash")

    private val known: List<Pair<String, Set<String>>>
        get() = runCatching {
            val a = JSONArray(sp.getString("list", "[]"))
            (0 until a.length()).map { i ->
                val o = a.getJSONObject(i)
                val m = o.getJSONArray("m")
                o.getString("n") to (0 until m.length()).map { m.getString(it) }.toSet()
            }
        }.getOrDefault(emptyList())

    private fun version(n: String) = if (n == "gemini-helium") 4.1 else Regex("gemini-(\\d+(?:\\.\\d+)?)").find(n)?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0
    private val special = Regex("image|tts|live|audio|embed|vision|robotics|computer|transcribe|omni|translate|thinking|exp|customtools")

    private fun chain(smart: Boolean): List<String> {
        val all = known.filter { "generateContent" in it.second }.map { it.first }
        if (all.isEmpty()) return if (smart) SMART + FAST else FAST + SMART
        val text = all.filter { it in SMART || it.startsWith("gemini-") && "flash" in it && !special.containsMatchIn(it) }         // of the others none is free
        fun rank(l: List<String>) = l.sortedWith(compareBy({ "latest" in it }, { "preview" in it }, { -version(it) }))
        val lite = FAST.filter { it in all } + rank(text.filter { "lite" in it && it !in FAST })
        val full = SMART.filter { it in all } + rank(text.filter { "lite" !in it && it !in SMART })
        // the wise ones are often overrun; the one that jumps in for them has to be one that is not
        val out = if (smart) full.take(1) + lite.take(1) + full.drop(1).take(2) + lite.drop(1) + full.drop(3) else lite + full
        return out.ifEmpty { if (smart) SMART + FAST else FAST + SMART }.distinct()
    }

    fun liveModel(): String? {
        val all = known.filter { "bidiGenerateContent" in it.second }.map { it.first }
        if (known.isEmpty()) return "gemini-3.8-live"
        return listOf("gemini-3.8-live").firstOrNull { it in all }
            ?: all.filter { ("live" in it || "native-audio" in it) && "translate" !in it && "thinking" !in it }.maxByOrNull { version(it) }
    }

    /** Free quotas are per project and per model, and renew at midnight in California. */
    private fun nextReset(): Long = Calendar.getInstance(TimeZone.getTimeZone("America/Los_Angeles")).apply {
        add(Calendar.DAY_OF_MONTH, 1)
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 1); set(Calendar.SECOND, 0)
    }.timeInMillis

    private fun blockKey(model: String, key: String) = "until_${model}_${key.hashCode()}"
    private fun blocked(model: String, key: String) = sp.getLong(blockKey(model, key), 0) > System.currentTimeMillis()
    private fun block(model: String, key: String, until: Long) = sp.edit().putLong(blockKey(model, key), until).apply()

    /** Checks a key and remembers which models it can use. Returns null when all is well, or what is wrong. */
    suspend fun check(key: String): String? = withContext(Dispatchers.IO) {
        try {
            val out = JSONArray()
            var page = ""
            do {
                val r = Request.Builder().url("$base/v1beta/models?pageSize=200" + if (page.isEmpty()) "" else "&pageToken=$page")
                    .header("x-goog-api-key", key).build()
                val j = http.newCall(r).execute().use { res ->
                    val b = res.body?.string().orEmpty()
                    if (!res.isSuccessful) throw failure(res.code, b)
                    JSONObject(b)
                }
                val a = j.optJSONArray("models") ?: JSONArray()
                for (i in 0 until a.length()) {
                    val m = a.getJSONObject(i)
                    out.put(JSONObject().put("n", m.getString("name").removePrefix("models/")).put("m", m.optJSONArray("supportedGenerationMethods") ?: JSONArray()))
                }
                page = j.optString("nextPageToken")
            } while (page.isNotEmpty())
            val gone = sp.all.filter { (k, v) -> k.startsWith("until_") && v is Long && v > System.currentTimeMillis() + 24 * 3600_000L }          // what is on the list and still refused
            sp.edit().clear().putString("list", out.toString()).putLong("listed", System.currentTimeMillis()).apply { gone.forEach { (k, v) -> putLong(k, v as Long) } }.apply()
            JLog.i("gemini", "key ok, ${out.length()} models, chain ${chain(false).take(4)} live ${liveModel()}")
            null
        } catch (e: Failure) {
            JLog.w("gemini", "key check ${e.code}", e)
            when {
                e.badKey -> "Google не приема този ключ. Копирайте го пак целия от aistudio.google.com/apikey."
                e.quota -> null
                else -> "Google отговори с грешка ${e.code}: ${e.message?.take(120)}"
            }
        } catch (e: IOException) {
            "Няма връзка с Google. Проверете интернета и опитайте пак."
        }
    }

    suspend fun refreshModels() {
        val k = Vault.geminiKeys.firstOrNull() ?: return
        if (System.currentTimeMillis() - sp.getLong("listed", 0) > 3 * 24 * 3600_000L) check(k)
    }

    /** Shakes hands with the server before there is anything to ask, so that the question itself does not have to wait for that. */
    fun warm() {
        if (Vault.geminiKeys.isEmpty() || System.currentTimeMillis() - warmed < 60_000) return
        warmed = System.currentTimeMillis()
        runCatching { http.newCall(Request.Builder().url("$base/").head().build()).execute().close() }
    }

    @Volatile private var warmed = 0L

    fun failure(code: Int, body: String): Failure {
        val e = runCatching {
            val t = body.trim()
            (if (t.startsWith("[")) JSONArray(t).getJSONObject(0) else JSONObject(t)).getJSONObject("error")
        }.getOrNull()
        val detail = e?.optJSONArray("details")?.toString().orEmpty()
        return Failure(code, e?.optString("status").orEmpty(), (e?.optString("message") ?: body.take(300)) + " " + detail.take(600))
    }

    // -------------------------------------------------------------- when it is of no use

    @Volatile private var lostAt = 0L

    /** There was no way through to Google a moment ago. */
    fun lost() { lostAt = System.currentTimeMillis() }

    /** Asking now would only cost time: no key, no network, or every free model is used up. The phone's own ears and commands have to do. */
    fun resting(): Boolean {
        val keys = Vault.geminiKeys
        if (keys.isEmpty() || System.currentTimeMillis() - lostAt < 40_000) return true
        return chain(false).all { m -> keys.all { blocked(m, it) } }
    }

    // -------------------------------------------------------------- asking

    // ---- who goes first today

    private class Mark(val until: Long)

    /** A model that began to answer while the usual one kept him waiting, and one whose answer could not be used. */
    private val quick = java.util.concurrent.ConcurrentHashMap<String, Mark>()
    private val shaky = java.util.concurrent.ConcurrentHashMap<String, Mark>()
    /** How often in a row a model has been too busy to answer. */
    private val crowded = java.util.concurrent.ConcurrentHashMap<String, Int>()
    private fun on(m: Map<String, Mark>, k: String) = (m[k]?.until ?: 0) > System.currentTimeMillis()

    /** For the test phone: what the models have done so far is forgotten. */
    fun evenHands() {
        quick.clear(); shaky.clear(); crowded.clear(); pace = 900f
        sp.edit().apply { sp.all.keys.filter { it.startsWith("until_") }.forEach { remove(it) } }.apply()
    }

    /**
     * How long a light model takes to begin, lately and on this network. On the road everything is slower, and a second question sent after
     * the first one only makes both of them later.
     */
    @Volatile private var pace = 900f
    private fun patience(smart: Boolean) = if (smart) 4500L else (pace * 1.55f).toLong().coerceIn(1300, 3600)

    /** What came back from [model] made no sense: for a while the others are asked before it. */
    fun distrust(model: String) { shaky[model] = Mark(System.currentTimeMillis() + 30 * 60_000) }

    /** [again]: the same model is asked a second time, because it seems to be stuck with the first question. [read]: it has had his words, not the sound. */
    private class Lane(val model: String, val key: String, val blocked: Boolean, val second: Boolean = false, val again: Boolean = false) { @Volatile var read = false }
    private class Beaten : Exception()
    /** Every model that could be asked has been asked, and not one of them has said a word. */
    class Silence : IOException("nobody answered in time")
    private const val SILENCE = 18_000
    private sealed class News(val lane: Lane) {
        class Began(l: Lane) : News(l)
        class Done(l: Lane, val r: Result<Reply>) : News(l)
    }

    /**
     * Sends [body] (without model) and streams the answer. Moves on to the next model or key by itself when one is
     * used up, overloaded or gone. With [rush] it does not wait for a slow one either: when nobody has begun to answer after
     * a moment, the next model is asked as well, and whoever speaks first goes on alone. [onText] only ever gets that one's words.
     * An [extra] request uses something the free plan may lack, so its refusal says nothing about the models themselves.
     * [effort] is how hard it should think (LOW, MEDIUM); the light models think as little as possible by default, which
     * is quick, but makes them stop half-way through work that takes several steps.
     * [avoid] are the models that have just failed at this very question.
     * [plainer] is the same question with his words in place of the recording, as soon as somebody has written them down. Read it is answered
     * in half the time, so with [rush] the next model gets it at once, whoever is still listening to the sound.
     */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    suspend fun ask(
        body: JSONObject, smart: Boolean = false, extra: Boolean = false, effort: String? = null, rush: Boolean = false, avoid: Set<String> = emptySet(), plainer: Deferred<JSONObject?>? = null,
        onText: (String) -> Unit = {}
    ): Reply = withContext(Dispatchers.IO) {
        val keys = Vault.geminiKeys.ifEmpty { throw Failure(401, "NO_KEY", "API key missing") }
        val models = chain(smart).let { l ->
            if (extra) l.take(2) else l.sortedBy { (if (it in avoid) 8 else 0) + (if (on(shaky, it)) 4 else 0) + (if (on(quick, it)) 0 else 1) }
        }
        val all = models.flatMap { m -> keys.map { k -> Lane(m, k, blocked(m, k)) } }
        val up = all.filter { !it.blocked }
        val queue = ArrayDeque(up.take(3))
        // a question can get stuck on its way; put once more it is often answered at once
        if (rush && !extra) queue.addAll(up.take(2).map { Lane(it.model, it.key, blocked = false, second = true, again = true) })
        queue.addAll(up.drop(3))
        if (!extra) queue.addAll(all.filter { it.blocked })                        // those that are resting come last
        if (queue.isEmpty()) throw Failure(429, "ALL_BUSY", "every free model is used up for now")

        val first = java.util.concurrent.atomic.AtomicReference<Lane?>(null)
        val spoken = java.util.concurrent.atomic.AtomicBoolean(false)
        val news = Channel<News>(Channel.UNLIMITED)
        val began = System.currentTimeMillis()
        supervisorScope {
            val running = LinkedHashMap<Lane, Job>()
            var better: JSONObject? = null
            /** Is there anybody else to ask? Whoever has been sent away in the meantime does not have to be asked again. */
            fun ready(): Boolean {
                queue.removeAll { it.again && blocked(it.model, it.key) }
                return queue.firstOrNull()?.blocked == false
            }
            fun start() {
                val l = queue.removeFirst()
                val ask = better ?: body
                l.read = better != null
                running[l] = launch {
                    val r = runCatching {
                        once(l.model, l.key, ask, if (smart && "lite" !in l.model) "LOW" else effort ?: if ("lite" in l.model) null else "LOW", begin = {
                            if (first.compareAndSet(null, l)) news.trySend(News.Began(l)) else if (first.get() !== l) throw Beaten()
                        }) {
                            spoken.set(true)
                            onText(it)
                        }
                    }
                    news.trySend(News.Done(l, r))
                }
            }
            fun stop() { running.values.forEach { it.cancel() }; running.clear() }

            start()
            var last: Exception = Failure(429, "ALL_BUSY", "every free model is used up for now")
            var patience = began + patience(smart)                                   // by then a healthy light model has begun
            var helpers = 0
            var reading = rush && !extra && plainer != null
            while (true) {
                val mayHelp = rush && !extra && first.get() == null && helpers < 4 && ready()
                val now = System.currentTimeMillis()
                val until = if (mayHelp) patience else if (rush && first.get() == null) maxOf(patience, began + SILENCE) else Long.MAX_VALUE
                var written = false
                val n = select<News?> {                                                // unlike a timeout around receive() this cannot lose what comes at the last moment
                    news.onReceive { it }
                    if (reading) plainer!!.onAwait { better = it; reading = false; written = true; null }
                    if (until != Long.MAX_VALUE) onTimeout(maxOf(1L, until - now)) { null }
                }
                if (n == null) {
                    if (first.get() != null) continue
                    if (written && (better == null || !mayHelp)) continue                // there is nothing to think about, or nobody left to do it
                    if (!mayHelp) { stop(); if (better == null) lost(); throw Silence() }          // whoever has written his words down has got through
                    helpers++
                    patience = System.currentTimeMillis() + if (smart) 4500 else if (better != null) 2500 else 3000
                    JLog.i("gemini", if (written) "his words are there, ${queue.first().model} gets them" else "${running.keys.joinToString { it.model }} keeps him waiting, asking ${queue.first().model} too${if (better != null) ", in writing" else ""}")
                    start()
                    continue
                }
                val l = n.lane
                if (n is News.Began) {
                    if ("lite" in l.model && helpers == 0) pace += (System.currentTimeMillis() - began - pace) * .3f
                    val slow = running.keys.firstOrNull()?.takeIf { it !== l && it.model != l.model && it.read == l.read }          // reading is quicker than listening for everybody
                    if (slow != null) { quick[l.model] = Mark(System.currentTimeMillis() + 10 * 60_000); quick.remove(slow.model) }
                    running.filter { it.key !== l }.forEach { (o, j) -> j.cancel(); running.remove(o) }
                    continue
                }
                if (running.remove(l) == null) continue                              // one that has been sent away already
                val r = (n as News.Done).r
                r.getOrNull()?.let { stop(); lostAt = 0; crowded.remove(l.model); return@supervisorScope it }
                val e = r.exceptionOrNull()
                if (e is Beaten) continue
                if (e !is Exception || e is CancellationException) { stop(); throw e!! }
                last = e
                if (e is Failure) {
                    e.model = l.model
                    JLog.w("gemini", "${l.model} said ${e.code} ${e.status}: ${e.message?.take(260)}")
                    when {
                        extra -> Unit
                        e.badKey -> if (keys.size == 1 && running.isEmpty()) throw e
                        e.quota -> {
                            val daily = e.message!!.contains("PerDay", true) || e.message!!.contains("per day", true)
                            block(l.model, l.key, if (daily) nextReset() else System.currentTimeMillis() + 60_000)
                        }
                        e.code == 404 -> block(l.model, l.key, System.currentTimeMillis() + 30 * 24 * 3600_000L)      // Google has taken it away; the list says so only much later
                        e.code == 400 -> if (running.isEmpty()) throw e          // the question itself is wrong; but the other one may already be answering it
                        else -> {
                            // one that is overrun stays so for a while: it is asked less and less often until it answers again
                            val n = crowded.merge(l.model, 1) { a, b -> a + b } ?: 1
                            block(l.model, l.key, System.currentTimeMillis() + minOf(15 * 60_000L, 20_000L * (1L shl minOf(2 * (n - 1), 12))))
                            if (!l.second) queue.addLast(Lane(l.model, l.key, blocked = true, second = true))        // overloaded for a moment only, usually
                        }
                    }
                } else if (e is IOException && !extra && running.isEmpty() && first.get() == null) {
                    lost()
                    throw e
                }
                if (first.get() === l) {
                    if (spoken.get()) { stop(); throw e }
                    first.set(null)
                }
                if (running.isEmpty()) {
                    ready()
                    // when the free allowance is what is missing, the ones that rest for the same reason have nothing to add
                    if ((last as? Failure)?.quota == true && queue.none { !it.blocked || it.second } && all.any { !it.blocked }) queue.clear()
                    if (queue.isEmpty()) throw last
                    if (queue.first().second) delay(500)
                    start()
                }
            }
            @Suppress("UNREACHABLE_CODE") throw last
        }
    }

    private suspend fun once(model: String, key: String, body: JSONObject, effort: String?, begin: () -> Unit = {}, onText: (String) -> Unit): Reply {
        val req = JSONObject(body.toString())
        // Every model signs its own thoughts and does not accept another's signature; for those there is an agreed word instead.
        req.optJSONArray("contents")?.let { c ->
            for (i in 0 until c.length()) {
                val from = c.getJSONObject(i).remove(BY)?.toString()
                val ps = c.getJSONObject(i).optJSONArray("parts") ?: continue
                for (n in 0 until ps.length()) ps.getJSONObject(n).let { p ->
                    if (from != null && from != model && p.has("thoughtSignature")) p.put("thoughtSignature", Dialect.UNSIGNED)
                    for (k in listOf("functionCall", "functionResponse")) p.optJSONObject(k)?.let { if (it.optString("id").startsWith("toolu_")) it.remove("id") }          // Claude's numbers mean nothing here
                }
            }
        }
        val think = effort != null && version(model) >= 3.0
        if (think) (req.optJSONObject("generationConfig") ?: JSONObject().also { req.put("generationConfig", it) }).put("thinkingConfig", JSONObject().put("thinkingLevel", effort))
        try {
            return send(model, key, req, begin, onText)
        } catch (e: Failure) {
            if (!think || e.code != 400 || !e.message!!.contains("thinking", true)) throw e
            return once(model, key, body, null, begin, onText)             // a model without this setting
        }
    }

    private suspend fun send(model: String, key: String, req: JSONObject, begin: () -> Unit, onText: (String) -> Unit): Reply {
        val t0 = System.currentTimeMillis()
        val r = Request.Builder().url("$base/v1beta/models/$model:streamGenerateContent?alt=sse")
            .header("x-goog-api-key", key).post(req.toString().toRequestBody(JSON)).build()
        return cancellable(http.newCall(r)) { res ->
            if (!res.isSuccessful) throw failure(res.code, res.body?.string().orEmpty())
            val src = res.body!!.source()
            val parts = JSONArray()
            val text = StringBuilder()
            val calls = ArrayList<JSONObject>()
            var finish = ""
            var first = 0L
            var came = 0L
            var read = 0
            var known = 0
            while (true) {
                val line = src.readUtf8Line() ?: break
                if (!line.startsWith("data:")) continue
                val j = JSONObject(line.substring(5).trim())
                j.optJSONObject("error")?.let { throw failure(it.optInt("code", 500), JSONObject().put("error", it).toString()) }
                if (came == 0L) came = System.currentTimeMillis() - t0
                j.optJSONObject("usageMetadata")?.let { u -> read = u.optInt("promptTokenCount", read); known = u.optInt("cachedContentTokenCount", known) }
                val c = j.optJSONArray("candidates")?.optJSONObject(0)
                if (c == null) {
                    j.optJSONObject("promptFeedback")?.optString("blockReason")?.takeIf { it.isNotEmpty() }?.let { finish = "BLOCKED_$it" }
                    continue
                }
                c.optString("finishReason").takeIf { it.isNotEmpty() }?.let { finish = it }
                val ps = c.optJSONObject("content")?.optJSONArray("parts") ?: continue
                if (ps.length() > 0) begin()
                for (i in 0 until ps.length()) {
                    val p = ps.getJSONObject(i)
                    parts.put(p)
                    p.optJSONObject("functionCall")?.let { calls += it }
                    if (p.has("text") && !p.optBoolean("thought")) {
                        val s = p.getString("text")
                        if (s.isNotEmpty()) {
                            if (first == 0L) first = System.currentTimeMillis() - t0
                            text.append(s)
                            onText(s)
                        }
                    }
                }
            }
            begin()
            JLog.i("gemini", "$model ${System.currentTimeMillis() - t0} ms (began $came, first word $first), ${calls.size} calls, $finish${if (read > 0) ", read $read, knew $known" else ""}")
            Reply(JSONObject().put("role", "model").put("parts", merge(parts)).put(BY, model), text.toString(), calls, finish, model)
        }
    }

    /** A blocking network call that ends at once when the owner interrupts. */
    suspend fun <T> cancellable(call: Call, read: (Response) -> T): T = coroutineScope {
        val watch = launch(Dispatchers.IO) {
            try {
                awaitCancellation()
            } finally {
                call.cancel()
            }
        }
        try {
            withContext(Dispatchers.IO) { call.execute().use(read) }
        } catch (e: IOException) {
            ensureActive()
            throw e
        } finally {
            watch.cancel()
        }
    }

    /** Streamed text arrives in crumbs; glue them together but leave every signed or special part untouched. */
    private fun merge(parts: JSONArray): JSONArray {
        val out = JSONArray()
        var buf: StringBuilder? = null
        fun flush() {
            buf?.let { if (it.isNotEmpty()) out.put(JSONObject().put("text", it.toString())) }
            buf = null
        }
        for (i in 0 until parts.length()) {
            val p = parts.getJSONObject(i)
            val plain = p.length() == 1 && p.has("text")
            if (plain) (buf ?: StringBuilder().also { buf = it }).append(p.getString("text"))
            else {
                flush()
                if (!(p.has("text") && p.optString("text").isEmpty() && !p.has("thoughtSignature"))) out.put(p)
            }
        }
        flush()
        if (out.length() == 0) out.put(JSONObject().put("text", " "))
        return out
    }

    // -------------------------------------------------------------- his words, and nothing else

    /** Models that do nothing but write down speech, the newest first. Their allowance is their own and does not come out of anybody else's. */
    private fun writers(): List<String> {
        fun n(m: String) = Regex("transcribe-(\\d+(?:\\.\\d+)?)").find(m)?.groupValues?.get(1)?.toDoubleOrNull()?.plus(100) ?: version(m)
        val l = known.filter { "transcribe" in it.first && "live" !in it.first && "generateContent" in it.second }.map { it.first }.sortedWith(compareBy({ "preview" in it }, { -n(it) }))
        return (l + listOf("gemini-transcribe-1", "gemini-3.5-transcribe")).distinct().take(4)
    }

    /**
     * Writes down what is said in [sound], word for word. The model that acts is given seventy tools and a page of instructions along with the
     * recording, and for all that it sometimes mishears; this one has nothing else to do, and it is told the [names] he uses. Empty when
     * there are no words in it, null when nobody could write it down.
     */
    suspend fun write(sound: JSONObject, names: List<String>): String? = withContext(Dispatchers.IO) {
        val t0 = System.currentTimeMillis()
        val one = JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(sound)))
        for (m in writers()) for (k in Vault.geminiKeys) {
            if (blocked(m, k)) continue
            for (bare in listOf(false, true)) try {                                   // without the list of names, should it not like that
                val cfg = JSONObject().put("languageCodes", JSONArray(listOf("bg-BG", "en-US"))).apply { if (!bare) put("customVocabulary", JSONArray(names.take(100))) }
                val b = JSONObject().put("contents", one)
                if (!bare || names.isNotEmpty()) b.put("generationConfig", JSONObject().put("audioTranscriptionConfig", cfg))
                val s = withTimeoutOrNull(if (bare) 3000 else 4500) { unary(m, k, b) } ?: break
                JLog.i("ears", "$m ${System.currentTimeMillis() - t0} ms, ${if (s.isEmpty()) "no words" else "${s.split(' ').size} words"}")
                return@withContext s
            } catch (e: Failure) {
                JLog.w("ears", "$m said ${e.code} ${e.status}: ${e.message?.take(200)}")
                when {
                    e.code == 403 -> { block(m, k, System.currentTimeMillis() + 24 * 3600_000L); break }
                    e.badKey -> return@withContext null
                    e.quota -> { block(m, k, if (e.message!!.contains("PerDay", true)) nextReset() else System.currentTimeMillis() + 60_000); break }
                    e.code == 404 -> { block(m, k, System.currentTimeMillis() + 7 * 24 * 3600_000L); break }
                    e.code == 400 -> if (bare || Sound.isPacked(sound) && e.message!!.contains("mime", true)) break
                    else -> { block(m, k, System.currentTimeMillis() + 20_000); break }
                }
            } catch (e: IOException) {
                JLog.w("ears", "$m: ${e.message}")
                return@withContext null
            }
        }
        // Nobody who does only that is to be had. One of the light models can write as well, now that it has nothing else to do.
        try {
            val how = "You write down speech, word for word, and nothing else. A Bulgarian is talking to Jarvis (Джарвис), the voice assistant of his phone; usually it is one short command. Bulgarian words go in Cyrillic, the names of apps, " +
                "bands and songs the way they are really spelled. Do not translate, do not answer, do not explain. When there are no clear words, write only a dash.\nNames he uses, for what is hard to make out; one of them only if that is what it sounds like: ${names.joinToString()}."
            val b = JSONObject().put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", how))))
                .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", "Write down what is said in this recording.")).put(sound))))
                .put("generationConfig", JSONObject().put("maxOutputTokens", 400))
            val r = withTimeoutOrNull(4500) { ask(b, avoid = setOf(chain(false).first())) } ?: return@withContext null
            val s = r.text.trim().trim('#', '"', '„', '“', '”', '«', '»').replace(Regex("\\s+"), " ").trim()
            JLog.i("ears", "${r.model} has written it down instead, ${System.currentTimeMillis() - t0} ms, ${if (Ears.echo(s) || s.none { it.isLetterOrDigit() }) "no words" else "${s.split(' ').size} words"}")
            if (Ears.echo(s) || s.none { it.isLetterOrDigit() }) "" else s
        } catch (e: IOException) {
            JLog.w("ears", "nobody can write it down: ${e.message?.take(120)}")
            null
        }
    }

    private suspend fun unary(model: String, key: String, body: JSONObject): String {
        val r = Request.Builder().url("$base/v1beta/models/$model:generateContent").header("x-goog-api-key", key).post(body.toString().toRequestBody(JSON)).build()
        return cancellable(http.newCall(r)) { res ->
            val t = res.body?.string().orEmpty()
            if (!res.isSuccessful) throw failure(res.code, t)
            val ps = JSONObject(t).optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts") ?: JSONArray()
            val s = (0 until ps.length()).joinToString("") { i -> ps.getJSONObject(i).let { p -> p.optString("text").ifEmpty { p.optJSONObject("audioTranscription")?.optString("text").orEmpty() } } }.replace(Regex("\\s+"), " ").trim()
            if (Ears.echo(s) || s.none { it.isLetterOrDigit() }) "" else s
        }
    }

    /** Watches a video on YouTube and answers a question about it. */
    suspend fun watch(url: String, question: String): String {
        val b = JSONObject().put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("fileData", JSONObject().put("fileUri", url))).put(JSONObject().put("text", question)))))
            .put("generationConfig", JSONObject().put("mediaResolution", "MEDIA_RESOLUTION_LOW"))
        return ask(b, smart = true, extra = true).text.trim()
    }

    /** One question with an optional picture, no tools, no history. */
    suspend fun quick(prompt: String, jpeg: ByteArray? = null, smart: Boolean = false, search: Boolean = false): String {
        val parts = JSONArray()
        if (jpeg != null) parts.put(
            JSONObject().put("inlineData", JSONObject().put("mimeType", "image/jpeg").put("data", android.util.Base64.encodeToString(jpeg, android.util.Base64.NO_WRAP)))
        )
        parts.put(JSONObject().put("text", prompt))
        val b = JSONObject().put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
        if (search) b.put("tools", JSONArray().put(JSONObject().put("googleSearch", JSONObject())))
        return ask(b, smart, extra = search, rush = !search).text.trim()
    }
}
