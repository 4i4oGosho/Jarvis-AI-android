package bg.gerdjika.jarvis

import bg.gerdjika.jarvis.brain.relay
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.Collections

/** Two who can answer, and one owner who must never hear both of them. */
class RelayTest {
    private val heard: MutableList<String> = Collections.synchronizedList(ArrayList())
    private val why: MutableList<String> = Collections.synchronizedList(ArrayList())

    private fun ask(patience: Long, other: (suspend ((String) -> Unit) -> String)?, one: suspend (() -> Unit, (String) -> Unit) -> String): String =
        runBlocking(Dispatchers.Default) { relay(patience, { heard += it }, { why += it?.message ?: "slow" }, other, one) }

    private fun fails(patience: Long, other: (suspend ((String) -> Unit) -> String)?, one: suspend (() -> Unit, (String) -> Unit) -> String): String =
        runCatching { ask(patience, other, one) }.exceptionOrNull()!!.message.orEmpty()

    @Test fun nobodyElseIsTroubled() {
        var asked = false
        assertEquals("one", ask(200, { asked = true; "other" }) { begin, say -> begin(); say("At once"); say(", sir."); "one" })
        assertEquals(listOf("At once", ", sir."), heard)
        assertFalse(asked)
        assertTrue(why.isEmpty())
    }

    @Test fun aCommandWithoutWords() = assertEquals("one", ask(200, { "other" }) { begin, _ -> begin(); delay(30); "one" })

    @Test fun whoeverHasBegunIsLeftInPeace() {
        assertEquals("one", ask(60, { say -> say("Never"); "other" }) { begin, say -> begin(); delay(250); say("Late, but mine."); "one" })
        assertEquals(listOf("Late, but mine."), heard)
        assertTrue("he had begun, so nobody was impatient", why.isEmpty())
    }

    @Test fun oneThatSleeps() {
        var gone = false
        assertEquals("other", ask(60, { say -> delay(40); say("Here I am, sir."); delay(150); "other" }) { begin, say -> try { delay(170); begin(); say("So am I."); "one" } finally { gone = true } })
        assertEquals(listOf("Here I am, sir."), heard)
        assertEquals(listOf("slow"), why)
        assertTrue(gone)
    }

    @Test fun bothAreAskedAndTheFirstOneIsQuickerAfterAll() {
        assertEquals("one", ask(50, { say -> delay(300); say("Too late."); "other" }) { begin, say -> delay(120); begin(); say("Sorry, sir."); delay(260); say(" Done."); "one" })
        assertEquals(listOf("Sorry, sir.", " Done."), heard)
    }

    @Test fun oneThatCannot() {
        val t0 = System.currentTimeMillis()
        assertEquals("other", ask(5000, { say -> say("Allow me."); "other" }) { _, _ -> throw IOException("overrun") })
        assertTrue("nobody waits for somebody who has said no", System.currentTimeMillis() - t0 < 2000)
        assertEquals(listOf("overrun"), why)
        assertEquals(listOf("Allow me."), heard)
    }

    @Test fun oneThatBeginsAndFallsSilentBeforeAWord() = assertEquals("other", ask(5000, { "other" }) { begin, _ -> begin(); throw IOException("broken off") })

    @Test fun halfAnAnswerIsOut() {
        var asked = false
        assertEquals("broken off", fails(5000, { asked = true; "other" }) { begin, say -> begin(); say("The answer is"); throw IOException("broken off") })
        assertFalse("he would hear it twice", asked)
        assertEquals(listOf("The answer is"), heard)
    }

    @Test fun nobodyCan() {
        assertEquals("nor I", fails(5000, { throw IOException("nor I") }) { _, _ -> throw IOException("not I") })
        assertEquals("not I", fails(5000, null) { _, _ -> throw IOException("not I") })
        assertEquals("the other one still may", "one", ask(40, { throw IOException("nor I") }) { begin, _ -> delay(160); begin(); "one" })
    }

    @Test fun heHangsUp() = runBlocking(Dispatchers.Default) {
        val ends = Collections.synchronizedList(ArrayList<Int>())
        val both = CompletableDeferred<Unit>()
        val j = async { relay<String>(30, {}, {}, { try { both.complete(Unit); awaitCancellation() } finally { ends += 2 } }) { _, _ -> try { awaitCancellation() } finally { ends += 1 } } }
        both.await()
        j.cancelAndJoin()
        assertEquals(setOf(1, 2), ends.toSet())
    }
}
