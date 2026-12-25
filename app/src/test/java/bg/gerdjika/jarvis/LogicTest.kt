package bg.gerdjika.jarvis

import bg.gerdjika.jarvis.brain.Agent
import bg.gerdjika.jarvis.core.Words
import bg.gerdjika.jarvis.tools.Agenda
import bg.gerdjika.jarvis.tools.Guard
import bg.gerdjika.jarvis.voice.Speech
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LogicTest {
    private fun near(q: String, c: String, min: Double) = assertTrue("$q ~ $c = ${Words.score(q, c)} (${Words.norm(q)} / ${Words.norm(c)})", Words.score(q, c) >= min)
    private fun far(q: String, c: String, max: Double) = assertTrue("$q !~ $c = ${Words.score(q, c)}", Words.score(q, c) <= max)

    @Test fun namesInBothAlphabets() {
        near("Мария", "Мария Иванова", .78)
        near("Maria", "Мария Иванова", .78)
        near("Митко", "Mitko Visionary", .78)
        near("Рени", "Reni", .95)
        near("Цвети", "Cveti", .9)
        near("Джорджо", "Giorgio", .4)
        near("Кристиян Петров", "Kristian Petrov", .85)
        far("Мария", "Мартин", .77)
        far("Иван", "Стоян Георгиев", .7)
    }

    @Test fun theRightPersonWins() {
        val l = listOf("Мария Иванова", "Марин", "Мариета", "Мария Петрова Работа", "Мама")
        assertEquals("Мария Иванова", Words.best("Мария Иванова", l) { listOf(it) }.first().first)
        assertEquals("Мама", Words.best("мама", l) { listOf(it) }.first().first)
        assertEquals("Марин", Words.best("Марин", l) { listOf(it) }.first().first)
    }

    @Test fun appNamesAsBulgariansSayThem() {
        near("инстаграм", "Instagram", .9)
        near("ютуб", "YouTube", .8)
        near("дискорд", "Discord", .95)
        near("спотифай", "Spotify", .7)
        near("вайбър", "Viber", .5)
        near("тик ток", "TikTok", .95)
        near("хром", "Chrome", .8)
        near("джарвис", "Jarvis", .95)
    }

    @Test fun sentencesAreCutWhereAPersonWouldBreathe() {
        val b = StringBuilder("Good evening, sir. It is 6.5 degrees at 7 p.m. in Plovdiv")
        assertEquals(listOf("Good evening, sir."), Speech.sentences(b, false))
        assertEquals(listOf("It is 6.5 degrees at 7 p.m. in Plovdiv"), Speech.sentences(b, true))
        val c = StringBuilder("Done")
        assertEquals(emptyList<String>(), Speech.sentences(c, false))
        assertEquals(listOf("Done"), Speech.sentences(c, true))
        assertEquals(listOf("Right away, sir.", "Next."), Speech.sentences(StringBuilder("Right away, sir.\nNext.\n"), true))
    }

    @Test fun textIsMadeSpeakable() {
        assertEquals("It is 6 degrees with 40 percent rain", Speech.clean("It is **6°C** with 40% rain ☔", true))
        assertEquals("Calling Dimitar, sir.", Speech.clean("Calling Димитър, sir.", true))
        assertEquals("See the link", Speech.clean("See https://example.com/x?y=1", true))
        assertEquals("Димитър звъни", Speech.clean("Димитър звъни", false))
    }

    @Test fun transcriptIsSeparatedFromTheAnswer() {
        fun run(vararg d: String): Triple<String, String, Boolean> {
            var h = ""
            var s = ""
            val f = Agent.Filter({ h = it }, { s += it })
            d.forEach { f.feed(it) }
            f.end()
            return Triple(h, s.trim(), f.ignored)
        }
        assertEquals(Triple("пусни музика", "Right away, sir.", false), run("<hea", "rd>пусни ", "музика</hea", "rd>", "\nRight away, ", "sir."))
        assertEquals(Triple("", "Hello, sir.", false), run("Hello", ", sir."))
        assertEquals("само говоря", run("<heard>само говоря</heard><ign", "ore/>").first)
        assertTrue(run("<heard>x</heard><ignore/>").third)
        assertEquals("5 < 6 indeed", run("<heard>x</heard>5 < 6 indeed").second)
    }

    @Test fun riskyButtonsAreRecognised() {
        for (t in listOf("Send", "Изпрати", "Плати сега", "Delete", "Buy now", "Потвърди поръчката", "Изтрий чата")) assertTrue(t, Guard.isRisky(t))
        for (t in listOf("Search", "Търсене", "Мария Иванова", "Display", "Sender info", "Следваща")) assertFalse(t, Guard.isRisky(t))
        for (p in listOf("com.dskbank.mobile", "com.revolut.revolut", "bg.ubb.mobile", "com.google.android.apps.walletnfcrel", "com.paypal.android.p2pmobile")) assertTrue(p, Guard.isPrivate(p))
        for (p in listOf("com.instagram.android", "com.android.settings", "com.google.android.youtube", "com.waze")) assertFalse(p, Guard.isPrivate(p))
    }

    @Test fun codesAreHidden() {
        assertFalse(Guard.hideCodes("Вашият код е 482913. Не го споделяйте.").contains("482913"))
        assertFalse(Guard.hideCodes("Your verification code: 48 29 13").contains("48 29 13"))
        assertTrue(Guard.hideCodes("Среща в 18:30 на ул. Гладстон 12").contains("18:30"))
    }

    @Test fun yesAndNo() {
        assertEquals(true, Guard.consent("Да, давай"))
        assertEquals(false, Guard.consent("Не, недей"))
        assertEquals(true, Guard.consent("yes please"))
        assertNull(Guard.consent("колко е часът"))
    }

    @Test fun momentsInTime() {
        assertEquals("2026-12-26T18:30", Agenda.time("2026-12-26T18:30").toString())
        assertEquals("2026-12-26T18:30", Agenda.time("2026-12-26 18:30:00").toString())
        assertEquals("2026-12-26T00:00", Agenda.time("2026-12-26").toString())
        assertNull(Agenda.time("утре"))
    }
}
