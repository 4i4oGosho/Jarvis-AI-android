package bg.gerdjika.jarvis.brain

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.supervisorScope
import java.util.concurrent.atomic.AtomicInteger

/** Too late: somebody else is answering already. */
private class Late : Exception()

/**
 * Two who can answer the same question. [one] is asked first. When he has not begun after [patience] milliseconds, or fails before he has said a word,
 * [other] is asked as well, and whoever begins first goes on alone: not a syllable of the slower one gets through to [onText]. Once something has been
 * said nobody can begin anew, and then a failure is a failure. [why] hears when and for what reason the other one was needed.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal suspend fun <T : Any> relay(
    patience: Long, onText: (String) -> Unit, why: (Throwable?) -> Unit = {}, other: (suspend (say: (String) -> Unit) -> T)?, one: suspend (begin: () -> Unit, say: (String) -> Unit) -> T
): T = supervisorScope {
    val first = AtomicInteger(0)                                            // whoever has begun to answer; nobody yet
    val news = Channel<Pair<Int, Result<T>?>>(Channel.UNLIMITED)            // no result yet: he has begun
    val running = LinkedHashMap<Int, Job>()
    var spoken = false

    fun start(who: Int, run: suspend (begin: () -> Unit, say: (String) -> Unit) -> T) {
        fun begin() {
            if (first.compareAndSet(0, who)) news.trySend(who to null) else if (first.get() != who) throw Late()
        }
        running[who] = launch {
            val r = runCatching { run(::begin) { begin(); spoken = true; onText(it) } }
            news.trySend(who to r)
        }
    }
    fun stop() { running.values.forEach { it.cancel() }; running.clear() }

    var spare = other
    fun help(e: Throwable?) {
        val o = spare!!
        spare = null
        why(e)
        start(2) { _, say -> o(say) }
    }

    val until = System.currentTimeMillis() + patience
    start(1, one)
    var last: Throwable? = null
    while (running.isNotEmpty()) {
        val wait = spare != null && first.get() == 0
        val n = select<Pair<Int, Result<T>?>?> {
            news.onReceive { it }
            if (wait) onTimeout(maxOf(1L, until - System.currentTimeMillis())) { null }
        }
        if (n == null) {
            help(null)
            continue
        }
        val (who, r) = n
        if (r == null) {                                                    // the others may go home
            running.filterKeys { it != who }.forEach { (k, j) -> j.cancel(); running.remove(k) }
            continue
        }
        if (running.remove(who) == null) continue                           // one that has been sent home already
        r.getOrNull()?.let { stop(); return@supervisorScope it }
        val e = r.exceptionOrNull()!!
        if (e is Late) continue
        if (e is CancellationException || e !is Exception || first.get() == who && spoken) { stop(); throw e }          // half an answer is out; nobody can begin anew
        last = e
        first.compareAndSet(who, 0)
        if (spare != null) help(e)
    }
    throw last ?: IllegalStateException("nobody was there to answer")
}
