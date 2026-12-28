package bg.gerdjika.jarvis.brain

import bg.gerdjika.jarvis.BuildConfig
import bg.gerdjika.jarvis.core.JLog
import bg.gerdjika.jarvis.core.Prefs
import bg.gerdjika.jarvis.core.Vault
import bg.gerdjika.jarvis.service.JarvisService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.Locale

/**
 * Anthropic's Claude, the light and quick one, with a key of the owner's own. It costs money, a fifth of a cent or so for a command, and therefore
 * everything it says goes into a book, and there is a line it never crosses. It has no ears: his words reach it in writing. Whenever it is of no
 * use - no money, no answer, too much to do - Gemini takes over, see [Mind].
 */
object Claude {
    const val MODEL = "claude-haiku-5-5"
    private const val VERSION = "2026-10-21"
    private val JSON = "application/json; charset=utf-8".toMediaType()

    private val base: String
        get() = if (BuildConfig.QA && Prefs.qaBase.isNotEmpty()) Prefs.qaBase else "https://api.anthropic.com"

    class Failure(val code: Int, val kind: String, message: String, val wait: Long = 0) : IOException(message) {
        val badKey get() = code == 401 || code == 403
        /** Nothing left to pay with, or he has set himself a limit over there. */
        val broke get() = code == 402 || money.containsMatchIn(message.orEmpty() + " " + kind)
    }

    private val money = Regex("credit balance|usage limit|spend(ing)?[_ ]limit|billing", RegexOption.IGNORE_CASE)

    // -------------------------------------------------------------- may he be asked?

    private val key get() = Vault.get("claude")

    val hasKey get() = key.isNotEmpty()
    /** There is a key, and the owner wants him. */
    val on get() = Prefs.claude && hasKey
    /** So much of his money has gone, in euro. */
    val spent get() = euro(Prefs.claudeSpent)
    val capped get() = spent >= Prefs.claudeCap
    val ready get() = on && !capped && System.currentTimeMillis() >= Prefs.claudeRest

    private fun euro(billionths: Long) = billionths / 1e9 * Prefs.euroPerDollar

    /** What the settings and the self-check say about him. */
    fun state(): String = when {
        !hasKey -> "Няма ключ"
        !Prefs.claude -> "Изключен"
        capped -> "Таванът от ${Prefs.claudeCap} € е достигнат, отговаря Gemini"
        Prefs.claudeWhy == "key" -> "Anthropic отказва ключа, отговаря Gemini"
        Prefs.claudeWhy == "money" -> "Парите при Anthropic са свършили, отговаря Gemini"
        Prefs.claudeWhy == "model" -> "Ключът няма достъп до Haiku 5.5, отговаря Gemini"
        !ready -> "Претоварен е в момента, отговаря Gemini"
        else -> "Отговаря Claude Haiku 5.5"
    }

    fun price(euro: Double): String = String.format(Locale("bg"), if (euro in 0.00001..0.0999) "%.3f €" else "%.2f €", euro)

    /** The next line in the book. */
    private fun spend(billionths: Long) {
        if (billionths <= 0) return
        val before = capped
        synchronized(this) { Prefs.claudeSpent += billionths }
        if (!before && capped) {
            JLog.i("claude", "the limit of ${Prefs.claudeCap} euro is reached")
            JarvisService.live?.hint("Claude стигна тавана от ${Prefs.claudeCap} €", "Нататък отговаря безплатният Gemini. Таванът се вдига от Настройки → Мозък.", 7005)
        }
    }

    /** He has put in more money, or wants to count from today. */
    fun newBook() {
        Prefs.claudeSpent = 0
        Prefs.claudeAsked = 0
        forgive()
    }

    /** Whatever was wrong is given another chance. */
    fun forgive() {
        Prefs.claudeWhy = ""
        Prefs.claudeRest = 0
        crowded = 0
    }

    /** Something only the owner can put right. He is told once, and Gemini goes on meanwhile. */
    private fun trouble(why: String, ms: Long, title: String, text: String) {
        val news = Prefs.claudeWhy != why
        Prefs.claudeWhy = why
        Prefs.claudeRest = System.currentTimeMillis() + ms
        if (news) JarvisService.live?.hint(title, "$text Дотогава отговаря безплатният Gemini.", 7005)
    }

    @Volatile private var crowded = 0

    private fun took(e: Failure) {
        JLog.w("claude", "said ${e.code} ${e.kind}: ${e.message?.take(260)}")
        when {
            e.broke -> trouble("money", 3 * 3600_000L, "Парите за Claude свършиха", "Заредете от platform.claude.com, после докоснете „Опитай пак“ в Настройки → Мозък.")
            e.badKey -> trouble("key", 24 * 3600_000L, "Anthropic отказа ключа", "Направете нов в platform.claude.com и го поставете в Настройки → Мозък.")
            e.code == 404 -> trouble("model", 24 * 3600_000L, "Claude Haiku 5.5 не е достъпен", "Този ключ няма достъп до него.")
            e.code == 429 -> Prefs.claudeRest = System.currentTimeMillis() + (if (e.wait > 0) e.wait else 20_000L).coerceAtMost(120_000)
            e.code >= 500 -> {                                             // overrun: asked less and less often until he answers again
                Prefs.claudeRest = System.currentTimeMillis() + minOf(10 * 60_000L, 8_000L shl minOf(2 * crowded, 12))
                crowded++
            }
        }
    }

    // -------------------------------------------------------------- the key

    /** Tries a key with the smallest question there is: only an answer proves that there is money behind it. Null when all is well, or what is wrong. */
    suspend fun check(key: String): String? = withContext(Dispatchers.IO) {
        val q = JSONObject().put("model", MODEL).put("max_tokens", 16).put("stream", true).put("thinking", JSONObject().put("type", "disabled")).put("output_config", JSONObject().put("effort", "low"))
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", "Reply with the single word: ready")))
        try {
            send(key, q)
            forgive()
            JLog.i("claude", "key ok")
            null
        } catch (e: Failure) {
            JLog.w("claude", "key check ${e.code} ${e.kind}: ${e.message?.take(200)}")
            when {
                e.message.orEmpty().contains("workspace", true) -> "Този ключ е за цялата организация. Създайте друг и при „Scope“ изберете едно пространство (Default)."
                e.broke -> "Ключът е верен, но зад него няма пари. Заредете от „Зареди“ и натиснете „Провери“ пак."
                e.badKey -> "Anthropic не приема този ключ. Копирайте го пак целия; започва с „sk-ant-“."
                e.code == 404 -> "Този ключ няма достъп до Claude Haiku 5.5."
                e.code == 429 || e.code >= 500 -> "Anthropic е претоварен в момента. Опитайте пак след минута."
                else -> "Anthropic отговори с грешка ${e.code}: ${e.message?.take(120)}"
            }
        } catch (e: IOException) {
            "Няма връзка с Anthropic. Проверете интернета и опитайте пак."
        }
    }

    @Volatile private var warmed = 0L

    /** Shakes hands with the server while he is still speaking. */
    fun warm() {
        if (!ready || System.currentTimeMillis() - warmed < 60_000) return
        warmed = System.currentTimeMillis()
        runCatching { Gemini.http.newCall(Request.Builder().url("$base/").head().build()).execute().close() }
    }

    // -------------------------------------------------------------- asking

    /**
     * [body] is a question in Gemini's form, without any sound in it. [effort]: low for a command, medium for work that takes several steps, high when he is stuck.
     * [begin] is told when he starts to answer, [onText] gets the words. The answer is in Gemini's form again.
     */
    suspend fun ask(body: JSONObject, effort: String = "low", begin: () -> Unit = {}, onText: (String) -> Unit = {}): Gemini.Reply = withContext(Dispatchers.IO) {
        val k = key.ifEmpty { throw Failure(401, "NO_KEY", "no key") }
        try {
            send(k, Dialect.request(body, MODEL, effort), begin, onText).also {
                crowded = 0
                Prefs.claudeAsked++
                if (Prefs.claudeWhy.isNotEmpty()) forgive()
            }
        } catch (e: Failure) {
            took(e)
            throw e
        }
    }

    /** One question with an optional picture, no tools, no history. */
    suspend fun quick(prompt: String, jpeg: ByteArray? = null, effort: String = "low"): String {
        val parts = JSONArray()
        if (jpeg != null) parts.put(JSONObject().put("inlineData", JSONObject().put("mimeType", "image/jpeg").put("data", android.util.Base64.encodeToString(jpeg, android.util.Base64.NO_WRAP))))
        parts.put(JSONObject().put("text", prompt))
        return ask(JSONObject().put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts))), effort).text.trim()
    }

    private suspend fun send(key: String, q: JSONObject, begin: () -> Unit = {}, onText: (String) -> Unit = {}): Gemini.Reply {
        val t0 = System.currentTimeMillis()
        val text = q.toString()
        val r = Request.Builder().url("$base/v1/messages").header("x-api-key", key).header("anthropic-version", VERSION).post(text.toRequestBody(JSON)).build()
        var began = 0L
        var first = 0L
        val book = Dialect.Reader(MODEL, { began = System.currentTimeMillis() - t0; begin() }) { if (first == 0L) first = System.currentTimeMillis() - t0; onText(it) }
        try {
            return Gemini.cancellable(Gemini.http.newCall(r)) { res ->
                if (!res.isSuccessful) throw failure(res.code, res.body?.string().orEmpty(), (res.header("retry-after")?.toDoubleOrNull() ?: 0.0).times(1000).toLong())
                val src = res.body!!.source()
                while (!book.done) {
                    val line = src.readUtf8Line() ?: break
                    if (!line.startsWith("data:")) continue
                    val j = JSONObject(line.substring(5).trim())
                    if (j.optString("type") == "error") throw failure(529, j.toString())          // it can also happen in the middle of a sentence
                    book.take(j)
                }
                if (!book.done) throw IOException("the answer broke off")
                val a = book.reply(Gemini.BY)
                JLog.i("claude", "${System.currentTimeMillis() - t0} ms (began $began, first word $first), ${a.calls.size} calls, ${a.finish}, read ${book.read}, knew ${book.knew}, ${price(euro(book.bill))}")
                a
            }
        } catch (e: CancellationException) {
            if (!book.opened && System.currentTimeMillis() - t0 > 150) spend(Dialect.guess(text.length))        // called back; they may have begun to read all the same
            throw e
        } finally {
            if (book.opened) spend(book.bill)
        }
    }

    private fun failure(code: Int, body: String, wait: Long = 0): Failure {
        val e = runCatching { JSONObject(body).getJSONObject("error") }.getOrNull()
        val kind = e?.optString("type").orEmpty()
        val at = when (kind) { "authentication_error" -> 401; "billing_error" -> 402; "permission_error" -> 403; "rate_limit_error" -> 429; "invalid_request_error" -> 400; else -> code }
        return Failure(at, listOf(kind, e?.optJSONObject("details")?.optString("error_code").orEmpty()).filter { it.isNotEmpty() }.joinToString(" "), e?.optString("message") ?: body.take(300), wait)
    }

    /** His balance is in dollars and he counts in euro. The rate moves by a hair a day, so once in a few days is enough. */
    suspend fun refreshRate() {
        if (!hasKey || System.currentTimeMillis() - Prefs.euroAt < 3 * 24 * 3600_000L) return
        runCatching { bg.gerdjika.jarvis.tools.World.rate("USD", "EUR") }.getOrNull()?.takeIf { it in .5..1.5 }?.let {
            Prefs.euroPerDollar = it.toFloat()
            Prefs.euroAt = System.currentTimeMillis()
        }
    }
}
