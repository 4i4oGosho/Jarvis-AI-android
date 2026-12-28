package bg.gerdjika.jarvis.brain

import bg.gerdjika.jarvis.core.JLog
import bg.gerdjika.jarvis.core.Vault
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/**
 * Who thinks. Claude, when the owner has given him a key and there is something left to spend; Gemini otherwise, and whenever Claude keeps him
 * waiting, fails or has run out of money. The ears stay with Google in any case: that costs nothing, and Claude has none.
 */
object Mind {
    /** Nobody to think with; only the simple commands are left. */
    val none get() = Vault.geminiKeys.isEmpty() && !Claude.on

    /** Asking now would only cost time. */
    fun resting() = Gemini.resting() && !Claude.ready

    fun warm() {
        Gemini.warm()
        Claude.warm()
    }

    /** By then a healthy Claude has begun, and somebody has written down what was said. */
    private const val PATIENCE = 3800L
    private const val DICTATION = 4200L

    /**
     * The same as [Gemini.ask], whoever answers in the end. A recording goes to Claude as soon as it has been written down ([plainer]); if it takes ears
     * to understand it, or nobody can write it down, it stays with Gemini.
     */
    suspend fun ask(
        body: JSONObject, smart: Boolean = false, effort: String? = null, rush: Boolean = false, avoid: Set<String> = emptySet(), plainer: Deferred<JSONObject?>? = null,
        onText: (String) -> Unit = {}
    ): Gemini.Reply {
        suspend fun google() = Gemini.ask(body, smart, effort = effort, rush = rush, avoid = avoid, plainer = plainer, onText = onText)
        if (!Claude.ready || Claude.MODEL in avoid) return google()
        val spare = Vault.geminiKeys.isNotEmpty()
        val q = if (!Dialect.forEars(body)) body else if (plainer == null) null else if (spare) withTimeoutOrNull(DICTATION) { plainer.await() } else plainer.await()
        if (q == null) return google()
        val hard = if (smart) "high" else if (effort == "MEDIUM") "medium" else "low"
        return withContext(Dispatchers.IO) {
            relay(
                if (rush) PATIENCE else Long.MAX_VALUE / 4, onText,
                why = { e -> JLog.i("mind", (if (e == null) "Claude keeps him waiting" else "Claude is of no use (${(e as? Claude.Failure)?.let { "${it.code} ${it.kind}" } ?: e.javaClass.simpleName})") + ", Gemini is asked too") },
                other = if (!spare) null else { say -> Gemini.ask(q, smart, effort = effort, rush = rush, avoid = avoid, onText = say) }
            ) { begin, say -> Claude.ask(q, hard, begin, say) }
        }
    }

    /** One question with an optional picture, no tools, no history. When nobody is waiting for the answer ([calm]) the one who costs nothing is asked first. */
    suspend fun quick(prompt: String, jpeg: ByteArray? = null, smart: Boolean = false, calm: Boolean = false): String {
        suspend fun paid() = withTimeoutOrNull(if (calm) 90_000L else 20_000L) { Claude.quick(prompt, jpeg, if (smart) "medium" else "low") }.orEmpty()
        suspend fun free() = Gemini.quick(prompt, jpeg, smart)
        if (!Claude.ready) return free()
        if (Vault.geminiKeys.isEmpty()) return paid()
        val said = try {
            if (calm) free() else paid()
        } catch (e: java.io.IOException) {
            JLog.w("mind", "a small question, asking the other one", e)
            ""
        }
        return said.ifBlank { if (calm) paid() else free() }
    }
}
