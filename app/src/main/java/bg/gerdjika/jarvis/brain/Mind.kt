package bg.gerdjika.jarvis.brain

import bg.gerdjika.jarvis.core.JLog
import bg.gerdjika.jarvis.core.Vault
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicReference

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

    private class Late : Exception()

    /**
     * The same as [Gemini.ask], whoever answers in the end. A recording goes to Claude as soon as it has been written down ([plainer]); if it takes ears
     * to understand it, or nobody can write it down, it stays with Gemini.
     */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    suspend fun ask(
        body: JSONObject, smart: Boolean = false, effort: String? = null, rush: Boolean = false, avoid: Set<String> = emptySet(), plainer: Deferred<JSONObject?>? = null,
        onText: (String) -> Unit = {}
    ): Gemini.Reply {
        if (!Claude.ready || Claude.MODEL in avoid) return Gemini.ask(body, smart, effort = effort, rush = rush, avoid = avoid, plainer = plainer, onText = onText)
        val google = Vault.geminiKeys.isNotEmpty()
        val sound = Dialect.forEars(body)
        val q = if (!sound) body else if (plainer == null) null else if (google) withTimeoutOrNull(DICTATION) { plainer.await() } else plainer.await()
        if (q == null) return Gemini.ask(body, smart, effort = effort, rush = rush, avoid = avoid, plainer = plainer, onText = onText)
        val hard = if (smart) "high" else if (effort == "MEDIUM") "medium" else "low"

        return withContext(Dispatchers.IO) {
            supervisorScope {
                val first = AtomicReference<String?>(null)                 // whoever has begun to answer goes on alone
                val news = Channel<Pair<String, Result<Gemini.Reply>?>>(Channel.UNLIMITED)          // no result yet: he has begun
                val running = LinkedHashMap<String, Job>()
                var spoken = false

                fun start(who: String, run: suspend (begin: () -> Unit, say: (String) -> Unit) -> Gemini.Reply) {
                    fun begin() {
                        if (first.compareAndSet(null, who)) news.trySend(who to null) else if (first.get() != who) throw Late()
                    }
                    running[who] = launch {
                        val r = runCatching { run(::begin) { begin(); spoken = true; onText(it) } }
                        news.trySend(who to r)
                    }
                }
                fun stop() { running.values.forEach { it.cancel() }; running.clear() }
                fun help(why: String) {
                    JLog.i("mind", "$why, Gemini is asked too")
                    start("gemini") { _, say -> Gemini.ask(q, smart, effort = effort, rush = rush, avoid = avoid, onText = say) }
                }

                val since = System.currentTimeMillis()
                var alone = google                                         // nobody else has been asked so far, and there is somebody
                start("claude") { begin, say -> Claude.ask(q, hard, begin, say) }
                while (true) {
                    val wait = alone && rush && first.get() == null
                    val n = select<Pair<String, Result<Gemini.Reply>?>?> {
                        news.onReceive { it }
                        if (wait) onTimeout(maxOf(1L, since + PATIENCE - System.currentTimeMillis())) { null }
                    }
                    if (n == null) {
                        alone = false
                        help("Claude keeps him waiting")
                        continue
                    }
                    val (who, r) = n
                    if (r == null) {                                       // the others may go home
                        running.filterKeys { it != who }.forEach { (k, j) -> j.cancel(); running.remove(k) }
                        continue
                    }
                    if (running.remove(who) == null) continue              // one that has been sent home already
                    r.getOrNull()?.let { stop(); return@supervisorScope it }
                    val e = r.exceptionOrNull()!!
                    if (e is Late) continue
                    if (e is CancellationException || e !is Exception) { stop(); throw e }
                    if (first.get() == who) {
                        if (spoken) { stop(); throw e }                    // half an answer is out already; nobody can begin anew
                        first.set(null)
                    }
                    if (alone) {
                        alone = false
                        help("Claude is of no use (${(e as? Claude.Failure)?.let { "${it.code} ${it.kind}" } ?: e.javaClass.simpleName})")
                    } else if (running.isEmpty()) throw e
                }
                @Suppress("UNREACHABLE_CODE") error("nobody")
            }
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
