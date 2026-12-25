package bg.gerdjika.jarvis.brain

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import org.json.JSONObject

/**
 * An answer begun before it is certain that the owner has finished speaking. When he has, it is half a second ahead;
 * when he goes on, it is thrown away unread. Nothing is said or done while it is only a draft.
 */
class Draft(scope: CoroutineScope, body: JSONObject) {
    private val words = Channel<String>(Channel.UNLIMITED)
    private val reply: Deferred<Gemini.Reply> = scope.async(Dispatchers.IO) {
        try {
            Gemini.ask(body, rush = true) { words.trySend(it) }
        } finally {
            words.close()
        }
    }

    /** Hands over what has been written so far and then the rest as it comes. */
    suspend fun read(onText: (String) -> Unit): Gemini.Reply {
        for (w in words) onText(w)
        return reply.await()
    }

    fun drop() = reply.cancel()
}
