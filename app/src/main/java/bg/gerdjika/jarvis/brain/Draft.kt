package bg.gerdjika.jarvis.brain

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import org.json.JSONArray
import org.json.JSONObject

/**
 * An answer begun before it is certain that the owner has finished speaking. When he has, it is half a second ahead;
 * when he goes on, it is thrown away unread. Nothing is said or done while it is only a draft. [written] are his words, from
 * somebody who does nothing but write them down. The question is put together here and not by whoever holds the microphone.
 * [inWriting] turns those words into the same question without the sound, or into null when nobody has to think about them.
 */
class Draft(scope: CoroutineScope, prepare: suspend () -> Order, inWriting: (String, JSONArray?) -> JSONObject?) {
    /** [names] is null when nobody has to write anything down. [sight]: what the camera has seen while he said it. */
    class Order(val body: JSONObject, val sound: JSONObject, val names: List<String>?, val sight: JSONArray? = null)

    private val words = Channel<String>(Channel.UNLIMITED)
    private val order: Deferred<Order> = scope.async(Dispatchers.IO) { prepare() }
    val written: Deferred<String?> = scope.async(Dispatchers.IO) { runCatching { order.await() }.getOrNull()?.let { o -> o.names?.let { Gemini.write(o.sound, it) } } }
    private val plainer: Deferred<JSONObject?> = scope.async(Dispatchers.IO) { runCatching { written.await()?.let { inWriting(it, order.await().sight) } }.getOrNull() }
    private val reply: Deferred<Gemini.Reply> = scope.async(Dispatchers.IO) {
        try {
            Gemini.ask(order.await().body, rush = true, plainer = plainer) { words.trySend(it) }
        } finally {
            words.close()
        }
    }

    /** The recording it answers. */
    suspend fun sound(): JSONObject = order.await().sound
    suspend fun sight(): JSONArray? = order.await().sight

    /** Hands over what has been written so far and then the rest as it comes. */
    suspend fun read(onText: (String) -> Unit): Gemini.Reply {
        for (w in words) onText(w)
        return reply.await()
    }

    /** His words have come first, and they were enough. */
    fun dropAnswer() = reply.cancel()

    fun drop() {
        reply.cancel()
        plainer.cancel()
        written.cancel()
        order.cancel()
    }
}
