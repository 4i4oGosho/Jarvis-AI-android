package bg.gerdjika.jarvis

import bg.gerdjika.jarvis.core.Card
import bg.gerdjika.jarvis.core.Line
import bg.gerdjika.jarvis.core.Phase
import bg.gerdjika.jarvis.ui.Said
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** What stands in the black bar from the moment he is called until he has gone again. */
class BarTest {
    private val asks = Line(true, "Какво ще е времето утре?", at = 100)
    private val answers = Line(false, "Rain, sir.", at = 200)

    @Test fun oneConversation() {
        assertEquals("Джарвис", Said.of(Phase.IDLE, null, null, "", false).text)
        assertEquals("Слушам Ви", Said.of(Phase.LISTENING, null, null, "", false).text)
        assertEquals("Момент", Said.of(Phase.THINKING, null, null, "", false).text)
        assertEquals("first he sees that he has been understood", "„Какво ще е времето утре?“", Said.of(Phase.THINKING, asks, null, "", false).text)
        assertEquals("then what is being done about it", "Проверявам времето", Said.of(Phase.THINKING, asks, null, "Проверявам времето", false).text)
        assertEquals("the answer goes before everything else", "Rain, sir.", Said.of(Phase.SPEAKING, asks, answers, "Проверявам времето", false).text)
        val after = Said.of(Phase.LISTENING, asks, answers, "", false)
        assertEquals("it can still be read while he waits for the next word", "Rain, sir.", after.text)
        assertTrue(after.faint)
        assertEquals("Rain, sir.", Said.of(Phase.IDLE, asks, answers, "", true).text)
        assertEquals("Готово", Said.of(Phase.IDLE, asks, null, "", true).text)
        assertEquals("a song is known by its name", "Back in Black", Said.of(Phase.IDLE, asks, answers, "", true, Card.Tune("Back in Black", "AC/DC", "", "Spotify")).text)
    }

    @Test fun hisNameIsNotSaidTwice() {
        for (p in Phase.entries) for (asks in listOf(true, false)) assertNotEquals("$p", "Джарвис", Said.doing(p, asks))
        assertEquals("Слушам Ви", Said.doing(Phase.LISTENING, false))
        assertEquals("Говоря", Said.doing(Phase.SPEAKING, false))
        assertEquals("the question goes before the voice that reads it", "Чакам отговора Ви", Said.doing(Phase.SPEAKING, true))
        assertEquals("Готово", Said.doing(Phase.IDLE, false))
    }

    @Test fun nothingFlickers() {
        val a = Said.of(Phase.SPEAKING, asks, answers, "", false)
        assertEquals("more of the same is the same", a.key, Said.of(Phase.SPEAKING, asks, answers.copy(text = "Rain, sir. Take an umbrella."), "", false).key)
        assertEquals("and stays when he has finished", a.key, Said.of(Phase.LISTENING, asks, answers, "", false).key)
        assertNotEquals(a.key, Said.of(Phase.THINKING, asks.copy(at = 300), null, "", false).key)
        assertTrue("his words want to be read", Said.of(Phase.THINKING, asks, null, "", false).least > 400)
        assertTrue("„one moment“ can wait", Said.of(Phase.THINKING, null, null, "", false).idle > 0)
        assertEquals("an answer cannot", 0L, a.idle)
    }

    @Test fun wordsAsTheyAreSpoken() {
        val live = Line(true, "Отвори", at = 100, live = true)
        assertEquals("Отвори", Said.of(Phase.LISTENING, live, null, "", false).text)
        assertEquals("a new sentence takes the place of the old answer", "Слушам Ви", Said.of(Phase.LISTENING, asks, null, "", false).text)
        assertEquals("Няма интернет.", Said.of(Phase.ERROR, asks, Line(false, "Няма интернет.", at = 200), "", false).text)
    }
}
