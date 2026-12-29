package bg.gerdjika.jarvis

import bg.gerdjika.jarvis.audio.Mic
import bg.gerdjika.jarvis.brain.Ears
import bg.gerdjika.jarvis.brain.Agent
import bg.gerdjika.jarvis.core.Words
import bg.gerdjika.jarvis.tools.Agenda
import bg.gerdjika.jarvis.tools.Guard
import bg.gerdjika.jarvis.tools.Links
import bg.gerdjika.jarvis.tools.Music
import bg.gerdjika.jarvis.tools.People
import bg.gerdjika.jarvis.tools.Triggers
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

    /** Eighty milliseconds of sound at so many decibels. */
    private fun sound(db: Double) = ShortArray(1280) { (Math.pow(10.0, db / 20) * 32768 * 1.414 * Math.sin(it * .3)).toInt().toShort() }

    /** Counts the pieces until the recording ends by itself, or gives -1. [levels] is what the microphone hears; all of it is speech. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private fun ends(room: Mic.Room?, levels: List<Double>, wait: Int = 7000): Pair<Int, ShortArray?> {
        val c = Mic.Capture({ .9f }, 0, wait, 900, round = { room })
        c.look()
        c.begin(sound(-60.0))
        for ((i, l) in levels.withIndex()) {
            c.feed(sound(l))
            if (c.result.isCompleted) return i + 1 to c.result.getCompleted()
        }
        return -1 to null
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test fun aTelevisionDoesNotKeepHimWaiting() {
        val him = List(20) { if (it % 4 == 3) -31.0 else -22.0 }                 // his words, some softer than others
        val tv = List(200) { if (it % 7 == 6) -36.0 else -41.0 }
        val room = Mic.Room(-40f, .8f, -21f)
        val (n, clip) = ends(room, him + tv)
        assertTrue("ended after $n pieces", n in 30..34)
        assertTrue(clip!!.size >= 21 * 1280)                                    // nothing of what he said is missing
        assertEquals(-1, ends(null, him + tv.take(100)).first)                  // the way it was: he waits for the actors to finish
        // nobody but the television: he asks "Yes, sir?" instead of recording it
        val (m, none) = ends(room, tv, wait = 520)
        assertTrue("gave up after $m", m in 6..8)
        assertNull(none)
        // in a quiet room even a soft voice counts, and a man hardly louder than the television is not cut off
        assertFalse(Mic.Room(-68f, .5f, -30f).clear)
        assertFalse(Mic.Room(-35f, .9f, -33f).clear)
    }

    private fun speak(effort: Float, vararg parts: String): List<String> {
        val b = StringBuilder()
        val out = ArrayList<String>()
        var limit = (340 / (effort * 62f)).toInt().coerceIn(18, 64)
        fun cut(end: Boolean) {
            while (true) {
                val s = Speech.next(b, end, limit) ?: break
                limit = (s.length / effort * .8f).toInt().coerceIn(18, Speech.LONG)
                out += s
            }
        }
        for (p in parts) { b.append(p); cut(false) }
        cut(true)
        return out
    }

    @Test fun theFirstPieceIsShortAndNothingIsLost() {
        val long = "It is currently four degrees and overcast in Plovdiv, sir, with a high of nine this afternoon and no rain expected before tomorrow evening. Do take a coat."
        assertEquals(listOf("It is four degrees and overcast in Plovdiv, sir."), speak(.1f, "It is four degrees and overcast in Plovdiv, sir."))
        assertEquals("It is currently four degrees and overcast in Plovdiv, sir,", speak(.09f, long).first())
        assertEquals(listOf("Certainly, sir.", "The museum opens at ten."), speak(.1f, "Certainly, sir. The museum opens at ten."))
        for (e in listOf(.06f, .1f, .2f, .35f, .7f)) for (n in listOf(1, 3, 17, 40, 400)) {
            val l = speak(e, *long.chunked(n).toTypedArray())
            assertEquals("effort $e, crumbs of $n", long.filter { it.isLetter() }, l.joinToString("").filter { it.isLetter() })
            assertTrue("effort $e, crumbs of $n: $l", l.first().length <= 60)
        }
    }

    @Test fun theInterpreterNamesTheVoice() {
        fun run(vararg d: String): Triple<String, String, String> {
            var h = ""
            var s = ""
            var l = ""
            val f = Agent.Filter(true, { h = it }, { s += it }, { l = it })
            d.forEach { f.feed(it) }
            f.end()
            return Triple(h, l, s.trim())
        }
        assertEquals(Triple("Колко струва?", "it", "Quanto costa?"), run("<heard>Колко струва?</he", "ard>\n<", "to it", ">Quanto ", "costa?"))
        assertEquals(Triple("Dieci euro", "bg", "Десет евро"), run("<heard>Dieci euro</heard><to bg>Десет евро"))
    }

    @Test fun songsAreReadOutOfTheAnswer() {
        val song = """{"contents":[{"shelf":{"items":[{"musicResponsiveListItemRenderer":{"thumbnail":{"musicThumbnailRenderer":{"thumbnail":{"thumbnails":[{"url":"https://x/a=w60-h60-l90-rj"},{"url":"https://x/a=w120-h120-l90-rj"}]}}},
            "flexColumns":[{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Back In Black","navigationEndpoint":{"watchEndpoint":{"videoId":"9vWNauaZAgg"}}}]}}},
            {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"AC/DC"},{"text":" \u2022 "},{"text":"Back In Black"},{"text":" \u2022 "},{"text":"4:16"}]}}}]}},
            {"musicResponsiveListItemRenderer":{"flexColumns":[{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Back In Black"}]}}},{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Album"},{"text":" \u2022 "},{"text":"AC/DC"}]}}}],
            "overlay":{"x":{"playNavigationEndpoint":{"watchPlaylistEndpoint":{"playlistId":"OLAK5uy_1"}}}}}}]}}]}"""
        val l = bg.gerdjika.jarvis.tools.Music.parse(org.json.JSONObject(song))
        assertEquals(2, l.size)
        assertEquals(listOf("9vWNauaZAgg", "Back In Black", "AC/DC", "https://x/a=w544-h544-l90-rj", ""), l[0].let { listOf(it.id, it.title, it.artist, it.art, it.list) })
        assertEquals(listOf("", "AC/DC", "OLAK5uy_1"), l[1].let { listOf(it.id, it.artist, it.list) })
        fun t(title: String, by: String) = bg.gerdjika.jarvis.tools.Music.Track("x", title, by, "")
        assertEquals("Queen", bg.gerdjika.jarvis.tools.Music.choose("bohemian rhapsody", listOf(t("Bohemian Rhapsody", "Queen"), t("Bohemian Rhapsody", "Panic! At The Disco")))?.artist)
        assertEquals("Лили Иванова", bg.gerdjika.jarvis.tools.Music.choose("Vetrove Lili Ivanova", listOf(t("Something else", "Nobody"), t("ВЕТРОВЕ", "Лили Иванова")))?.artist)
    }

    @Test fun sumsAreExact() {
        fun v(e: String) = bg.gerdjika.jarvis.tools.Sums.text(bg.gerdjika.jarvis.tools.Sums.of(e))
        assertEquals("290", v("1450*20%"))
        assertEquals("0.3", v("0.1+0.2"))
        assertEquals("1260.5", v("1,250.50 + 10"))
        assertEquals("300", v("max(100,200,300)"))
        assertTrue(runCatching { v("1/0") }.isFailure)
        assertTrue(runCatching { v("two plus two") }.isFailure)
    }

    @Test fun theSunIsWhereItShouldBe() {
        val l = bg.gerdjika.jarvis.tools.Places.light(42.1354, 24.7453, java.time.LocalDate.of(2026, 12, 25), java.time.ZoneId.of("Europe/Sofia"))
        fun near(h: Int, m: Int, t: java.time.LocalDateTime?) = assertTrue("$t should be about $h:$m", kotlin.math.abs(java.time.Duration.between(java.time.LocalTime.of(h, m), t!!.toLocalTime()).toMinutes()) <= 3)
        near(7, 48, l.sunrise)
        near(16, 55, l.sunset)
        assertTrue(l.goldEvening!!.isBefore(l.sunset) && l.blueEveningEnd!!.isAfter(l.sunset))
        assertEquals(17_000.0, bg.gerdjika.jarvis.tools.Places.metres(42.1354, 24.7453, 42.0, 24.85), 700.0)
    }

    @Test fun timeIsToldLikeAPersonWould() {
        fun c(h: Int, m: Int) = bg.gerdjika.jarvis.service.Herald.hour(java.time.LocalTime.of(h, m))
        assertEquals("seven o'clock", c(7, 0))
        assertEquals("half past eight", c(8, 30))
        assertEquals("a quarter to one", c(12, 45))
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
            val f = Agent.Filter(true, { h = it }, { s += it })
            d.forEach { f.feed(it) }
            f.end()
            return Triple(h, s.trim(), f.ignored)
        }
        assertEquals(Triple("пусни музика", "Right away, sir.", false), run("<hea", "rd>пусни ", "музика</hea", "rd>", "\nRight away, ", "sir."))
        assertEquals(Triple("", "Hello, sir.", false), run("Hello", ", sir."))
        assertEquals("само говоря", run("<heard>само говоря</heard><ign", "ore/>").first)
        assertTrue(run("<heard>x</heard><ignore/>").third)
        assertEquals("5 < 6 indeed", run("<heard>x</heard>5 < 6 indeed").second)

        // the way he is asked to write now, in crumbs of every size
        val whole = "# Пусни Back in Black!\nRight away, sir. It is a classic."
        for (n in listOf(1, 2, 3, 7, 200)) assertEquals("crumbs of $n", Triple("Пусни Back in Black!", "Right away, sir. It is a classic.", false), run(*whole.chunked(n).toTypedArray()))
        for (t in listOf("# някакъв филм\nIGNORE", "# някакъв филм\n\nIGNORE.", "#някакъв филм\n(IGNORE)", "# някакъв филм IGNORE", "# някакъв филм\n<ignore/>"))
            for (n in listOf(1, 4, 200)) assertEquals("$t in crumbs of $n", Triple("някакъв филм", "", true), run(*t.chunked(n).toTypedArray()))
        assertEquals(Triple("включи фенера", "", false), run("# включи фенера"))                       // the command itself follows
        assertEquals(Triple("включи фенера", "", false), run("# „включи ", "фенера“\n"))
        assertEquals(Triple("Колко е часът?", "It is ten past nine, sir.", false), run("# Колко е часът? It is ten ", "past nine, sir."))
        assertEquals("Ignoring that call is an option, sir.", run("# x\nIgnoring that call is ", "an option, sir.").second)
        assertEquals("I would call Maria first, sir.", run("# x\nI would call", " Maria", " first, sir.").second)
        assertEquals("Shall I call Reni?", run("# x\nShall I ca", "ll Reni?").second)
        assertTrue(run("IGNORE").third)
    }

    @Test fun commandsWrittenAsTextAreNotSpoken() {
        for (t in listOf(
            "# пусни музика\nRight away, sir.\n<call:default_api:play_music{query:Back in Black}>", "# пусни музика\nRight away, sir. call:default_api:play_music{query:x}",
            "# пусни музика\nRight away, sir.\n```tool_code\nprint(default_api.play_music(query='x'))\n```", "# пусни музика\nRight away, sir. default_api.play_music(query='x')"
        )) for (n in listOf(1, 3, 11, 400)) {
            var s = ""
            val f = Agent.Filter(true, { }, { s += it })
            t.chunked(n).forEach { f.feed(it) }
            f.end()
            assertEquals("crumbs of $n: $t", "Right away, sir.", s.trim())
            assertTrue(f.leaked)
        }
        // what he has typed has no first line of its own
        var s = ""
        val f = Agent.Filter(false, { s += "HEARD" }, { s += it })
        f.feed("#1 is AC/DC, sir.")
        f.end()
        assertEquals("#1 is AC/DC, sir.", s)
    }

    @Test fun theRustleOfAnEmptyMicrophoneIsNoAnswer() {
        val rnd = java.util.Random(1)
        fun heard(loud: Int): Boolean {
            val c = Mic.Capture({ .9f }, 0, 2000, 900)                                        // a detector that finds words in everything
            c.begin(ShortArray(0))
            repeat(40) { c.feed(ShortArray(1280) { (rnd.nextInt(2 * loud + 1) - loud).toShort() }) }
            return c.started
        }
        assertFalse(heard(8))
        assertTrue(heard(60))
    }

    @Test fun oneOfSeveralPeople() {
        fun p(n: String, d: String, star: Boolean = false) = People.Person(n, d, star, false)
        val book = listOf(
            p("Рени", "0888111222"), p("Рени Петрова", "0888111333"), p("Рени Хотел Ла Каса", "+359888111444"), p("Мама", "0888000111"), p("Майка на Рени", "0888000222"),
            p("Димитър Иванов", "0888222111"), p("Димитър Стоянов", "0888222333"), p("Mitko Viber", "+359 888 222 111"), p("Мария ❤️", "0888333111")
        )
        fun names(q: String) = People.among(q, book).map { it.name }.distinct()
        assertEquals(listOf("Рени"), names("Рени"))                                   // an exact name is nobody else's
        assertEquals(listOf("Рени"), names("reni"))
        assertEquals(listOf("Мама"), names("майка ми").ifEmpty { names("мама") })
        assertEquals(listOf("Мама"), names("майка"))
        assertEquals(listOf("Рени Петрова"), names("Рени Петрова"))
        assertEquals(listOf("Мария ❤️"), names("Мария"))
        assertEquals(setOf("Димитър Иванов", "Димитър Стоянов"), names("Димитър").toSet())
        assertEquals(1, People.among("x", listOf(p("X Иван", "0888 222 111"), p("X Ivan Viber", "+359888222111"))).map { it.name }.distinct().size)       // one number, one person

        val l = listOf("Рени Петрова", "Рени Иванова", "Рени Хотел Ла Каса")
        for ((said, want) in listOf(
            "първата" to 0, "Втората." to 1, "третия" to 2, "номер две" to 1, "2" to 1, "The second one, please." to 1, "последната" to 2, "Петрова" to 0, "Рени Иванова" to 1, "на Иванова" to 1,
            "Рени от хотела" to 2, "ла каса" to 2, "Ivanova" to 1
        )) assertEquals(said, l[want], People.answer(l, said))
        for (said in listOf("Рени", "не знам", "", "остави", "колко е часът")) assertEquals(said, null, People.answer(l, said))
        assertEquals(null, People.ordinal("четвъртата", 3))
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
        fun plainly(vararg said: String, call: Boolean?, want: Boolean?) = said.forEach { assertEquals("$it, asked about ${if (call == null) "something else" else if (call) "a call" else "a message"}", want, Guard.plainly(it, call)) }
        for (c in listOf(true, false, null)) {
            plainly("Да", "Да.", "Давай", "Добре", "Да, моля", "Yes, please", "Разбира се", "Да, да, да", "Може", "Да, сър", call = c, want = true)
            plainly("Не", "Не, недей", "Недей", "Откажи", "Не, благодаря", "Няма нужда", "No", "Не сега", "Остави", call = c, want = false)
            plainly("Да, но му кажи, че закъснявам", "Не, изпрати го на Мария", "Да, не", "Добре, но по-късно", "Колко е часът", "Да видим", "Обади се на Димитър", "", "Може би", "Дали да", call = c, want = null)
        }
        plainly("Да, обади се", "Звънни му", "Обади ѝ се", call = true, want = true)
        plainly("Да, изпрати го", "Ок, прати го", "Изпрати го.", "Да, изпрати съобщението", call = false, want = true)
        plainly("Звъни му", "Да, обади му се", "Не го изпращай", call = false, want = null)
        plainly("Прати му съобщение", "Да, изпрати му", "Не се обаждай", call = true, want = null)
    }

    @Test fun momentsInTime() {
        assertEquals("2026-12-26T18:30", Agenda.time("2026-12-26T18:30").toString())
        assertEquals("2026-12-26T18:30", Agenda.time("2026-12-26 18:30:00").toString())
        assertEquals("2026-12-26T00:00", Agenda.time("2026-12-26").toString())
        assertNull(Agenda.time("утре"))
    }

    @Test fun hisOwnPlaylistAndNoOther() {
        fun yes(n: String, l: String) = assertTrue("$n = $l: ${Music.sameName(n, l)}", Music.sameName(n, l) > Music.SAME)
        fun no(n: String, l: String) = assertTrue("$n is not $l: ${Music.sameName(n, l)}", Music.sameName(n, l) <= Music.SAME)
        yes("Summer Vibes 2023", "Summer Vibes 2023, Playlist • boko")
        yes("Summer Vibes 2023", "Playlist cover, Summer Vibes 2023, Playlist • boko")
        yes("Summer Vibes", "Summer Vibes 2023, Playlist • boko")
        yes("съмър вайбс 2023", "Summer Vibes 2023")
        yes("Summer Vibes 23", "Summer Vibes 2023, Playlist • boko")
        yes("Кола", "Кола, Плейлист • Георги")
        no("Summer Vibes 2023", "Summer Vibes 2022, Playlist • boko")
        no("Summer Vibes 2023", "Summer, Song • Calvin Harris")
        no("Summer Vibes 2023", "Summertime Sadness, Song • Lana Del Rey")
        no("Summer Vibes", "Summer, Playlist • boko")
        no("Кола", "Колекция чалга, Плейлист • Георги")
    }

    @Test fun sharedPlaylistsAreRecognised() {
        assertEquals("spotify:playlist:37i9dQZF1DXcBWIGoYBM5M" to Music.SPOTIFY, Links.parse("Summer Vibes 2023 https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M?si=ab12"))
        assertEquals("spotify:playlist:37i9dQZF1DXcBWIGoYBM5M" to Music.SPOTIFY, Links.parse("https://open.spotify.com/intl-bg/playlist/37i9dQZF1DXcBWIGoYBM5M"))
        assertEquals("https://music.youtube.com/watch?list=PLabc_-9" to Music.YTM, Links.parse("https://music.youtube.com/playlist?list=PLabc_-9&feature=share"))
        assertNull(Links.parse("https://www.dnevnik.bg/some/article"))
    }

    /** What he understands without any model: each line of commands.txt is a sentence and what should come of it. */
    @Test fun commandsWithoutAModel() {
        val now = java.time.LocalDateTime.of(2026, 12, 25, 20, 30, 10)
        val wrong = ArrayList<String>()
        for (l in javaClass.getResourceAsStream("/commands.txt")!!.bufferedReader().readLines()) {
            if (l.isBlank() || l.startsWith("//")) continue
            val (said, meant) = l.split(" => ")
            val got = bg.gerdjika.jarvis.brain.LocalBrain.plan(said.removePrefix("TV:"), said.startsWith("TV:"), now).toString()
            if (got != meant) wrong += "$said: $got instead of $meant"
        }
        assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
    }

    @Test fun rulesWakeAtTheRightMoment() {
        for ((a, b) in listOf("слушалките JBL" to "JBL TUNE 760NC", "Димитър" to "Димитър Иванов", "Dimitar" to "Димитър", "Инстаграм" to "Instagram", "BMW" to "BMW 74 Hands-Free")) assertTrue("$a ~ $b", Triggers.fits(a, b))
        for ((a, b) in listOf("Димитър" to "Диана", "JBL" to "Galaxy Buds2", "Рени" to "Ренета Петрова ДСК", "вкъщи" to "")) assertFalse("$a !~ $b", Triggers.fits(a, b))
        assertTrue(Triggers.within(23 * 60, 22 * 60, 7 * 60))                     // over midnight
        assertTrue(Triggers.within(6 * 60, 22 * 60, 7 * 60))
        assertFalse(Triggers.within(12 * 60, 22 * 60, 7 * 60))
        assertTrue(Triggers.within(12 * 60, -1, -1))
        val day = 86_400_000L
        val now = 20_000 * day + day / 2
        fun r(on: String, what: String = "", often: String = "always", last: Long = 0, from: Int = -1, to: Int = -1) = Triggers.Rule(1, on, what, "x", false, often, from, to, last = last)
        fun woken(r: Triggers.Rule, on: String, vararg names: String) = Triggers.due(listOf(r), on, names.toList(), now, 12 * 60).size == 1
        assertTrue(woken(r("charger_on"), "charger_on"))
        assertFalse(woken(r("charger_on"), "charger_off"))
        assertFalse("twice in a row", woken(r("charger_on", last = now - 5000), "charger_on"))
        assertFalse("twice a day", woken(r("unlocked", often = "daily", last = now - 3_600_000), "unlocked"))
        assertTrue(woken(r("unlocked", often = "daily", last = now - 2 * day), "unlocked"))
        assertFalse(woken(r("charger_on", from = 22 * 60, to = 7 * 60), "charger_on"))
        assertTrue(woken(r("headphones_on"), "headphones_on", "JBL TUNE 760NC"))
        assertFalse("another network", woken(r("wifi_on", "Home_5G"), "wifi_on", "UNSS-Free"))
        assertFalse("a network whose name is hidden", woken(r("wifi_on", "Home_5G"), "wifi_on", ""))
    }

    @Test fun theButtonThatSendsAndNoOther() {
        fun yes(id: String, word: String = "") = assertTrue("$id / $word", bg.gerdjika.jarvis.service.JarvisAccessibility.sends(id, word))
        fun no(id: String, word: String = "") = assertFalse("$id / $word", bg.gerdjika.jarvis.service.JarvisAccessibility.sends(id, word))
        for (id in listOf("btn_send", "send", "send_button", "sendButton", "send_message_button", "chat_send_button", "fab_send", "button_send", "composer_send", "send_message_button_container")) yes(id)
        for (w in listOf("send", "изпрати", "изпращане", "send message", "send now", "изпрати съобщение", "send sms", "изпращане на съобщение")) yes("", w)
        for (id in listOf("send_text", "sender_name", "btn_send_money", "send_sticker", "voice_send", "btn_attach", "composer_mic", "resend", "send_gif_button", "scroll_down_fab", "")) no(id)
        for (w in listOf("search", "send money", "send voice message", "изпрати пари", "send a photo", "sent", "гласово съобщение", "sender")) no("", w)
        no("send", "Гласово съобщение")                                              // while the box is empty the same button records
    }

    @Test fun theSongHeAskedForAndNotTheOldOne() {
        fun t(title: String, by: String = "") = Music.Track("x", title, by, "")
        for ((a, b, by) in listOf(
            Triple(t("Back In Black", "AC/DC"), "Back In Black - Remastered 2003", "AC/DC"), Triple(t("Back In Black", "AC/DC"), "Back In Black", "AC/DC"), Triple(t("Ветрове", "Лили Иванова"), "Vetrove", "Lili Ivanova"),
            Triple(t("Thunderstruck (Official Video)", "AC/DC"), "Thunderstruck", "AC/DC"), Triple(t("Take on Me", "a-ha"), "Take on Me (2016 Remaster)", "a-ha"), Triple(t("Summer", "Calvin Harris"), "Summer", "Calvin Harris")
        )) assertTrue("${a.title} = $b", Music.sameSong(a, b, by))
        for ((a, b, by) in listOf(
            Triple(t("Back In Black", "AC/DC"), "Summer", "Calvin Harris"), Triple(t("Back In Black", "AC/DC"), "Highway to Hell", "AC/DC"), Triple(t("Summer Vibes", "X"), "Winter Tale", "Queen"), Triple(t("Back In Black", "AC/DC"), "", "")
        )) assertFalse("${a.title} is not $b", Music.sameSong(a, b, by))
    }

    @Test fun aClipWorthWatching() {
        val j = org.json.JSONObject("""{"contents":[
            {"videoRenderer":{"videoId":"aaaaaaaaaaa","title":{"runs":[{"text":"Live now"}]},"ownerText":{"runs":[{"text":"TV"}]},"badges":[{"metadataBadgeRenderer":{"style":"BADGE_STYLE_TYPE_LIVE_NOW"}}],"viewCountText":{"runs":[{"text":"900"}]}}},
            {"videoRenderer":{"videoId":"bbbbbbbbbbb","title":{"runs":[{"text":"Black holes in 30 seconds"}]},"ownerText":{"runs":[{"text":"S"}]},"lengthText":{"simpleText":"0:30"},"viewCountText":{"simpleText":"5,000,000 views"}}},
            {"videoRenderer":{"videoId":"ccccccccccc","title":{"runs":[{"text":"What a machine wrote about black holes"}]},"ownerText":{"runs":[{"text":"Bot"}]},"lengthText":{"simpleText":"9:12"},"viewCountText":{"simpleText":"112 views"}}},
            {"videoRenderer":{"videoId":"ddddddddddd","title":{"runs":[{"text":"Black holes explained"}]},"ownerText":{"runs":[{"text":"K"}]},"lengthText":{"simpleText":"5:56"},"viewCountText":{"simpleText":"21,034,112 views"}}},
            {"lockupViewModel":{"contentId":"eeeeeeeeeee","contentType":"LOCKUP_CONTENT_TYPE_VIDEO","contentImage":{"x":{"text":"1:02:10"}},"metadata":{"lockupMetadataViewModel":{"title":{"content":"A long evening with black holes"},"metadata":{"y":{"content":"Cosmos"}}}}}},
            {"lockupViewModel":{"contentId":"PLfffffffff","contentType":"LOCKUP_CONTENT_TYPE_PLAYLIST"}}]}""")
        val l = Music.videos(j)
        assertEquals(listOf("aaaaaaaaaaa" to 0, "bbbbbbbbbbb" to 30, "ccccccccccc" to 552, "ddddddddddd" to 356, "eeeeeeeeeee" to 3730), l.map { it.id to it.seconds })
        assertEquals(21_034_112L, l[3].views)
        assertEquals("bbbbbbbbbbb", Music.choice(l, false, emptyList(), .5)?.id)               // he has named it: the search knows best
        for (luck in listOf(0.0, .3, .6, .99)) assertTrue(Music.choice(l, true, emptyList(), luck)?.id in setOf("ddddddddddd", "eeeeeeeeeee"))
        assertEquals("eeeeeeeeeee", Music.choice(l, true, listOf("ddddddddddd"), .0)?.id)      // not the same one as yesterday
        assertEquals("ddddddddddd", Music.choice(l.take(4), true, listOf("ddddddddddd"), .0)?.id)
        assertNull(Music.choice(emptyList(), true, emptyList(), .5))

        for (c in listOf(
            "Why black holes sing - 12 minutes, 34 seconds - Go to channel - Cosmos - 1.2M views - 3 days ago - play video", "Как се прави сирене - 8 минути и 3 секунди - Отваряне на канала - 45 хил. показвания - преди 2 дни - пускане на видеоклипа",
            "Short documentary about bees, 21 minutes, 310K views, play video"
        )) assertTrue(c, Music.isVideoCard(c))
        for (c in listOf("Buy more things - Sponsored - 30 seconds - Shop - play video", "Funny cat, 2.1 million views - play Short", "Реклама - 15 секунди - пускане на видеоклипа", "My mix - Playlist - 50 videos", "Home", "")) assertFalse(c, Music.isVideoCard(c))
        for (h in listOf("отвори ютуб и ми пусни нещо", "Пускай клип за котки", "искам да гледам нещо в YouTube", "play something on YouTube")) assertTrue(h, Music.wanted(h))
        for (h in listOf("отвори ютуб", "отвори Spotify и влез в настройките")) assertFalse(h, Music.wanted(h))
    }

    @Test fun yesterdayInAFewWords() {
        val now = 1_800_000_000_000L
        fun turn(ago: Long, he: String, me: String = "Done, sir.", did: String = "") = bg.gerdjika.jarvis.brain.Past.Turn(now - ago, he, me, did)
        val l = listOf(turn(9 * 86_400_000L, "преди девет дни"), turn(7_200_000, "Пусни фенера", did = "flashlight{\"on\":true}"), turn(300_000, "Колко е часът?", "Half past three, sir."), turn(1000, "това е сега"))
        val b = bg.gerdjika.jarvis.brain.Past.brief(l, now - 60_000, now)!!
        assertEquals("- 2 h ago, he: Пусни фенера | you did: flashlight{\"on\":true} | you said: Done, sir.\n- 5 min ago, he: Колко е часът? | you said: Half past three, sir.", b)
        assertNull(bg.gerdjika.jarvis.brain.Past.brief(emptyList(), now, now))
        assertEquals(14, bg.gerdjika.jarvis.brain.Past.brief(List(60) { turn(100_000L + it, "x") }, now, now)!!.lines().size)
    }

    @Test fun alarmsAndTheTimeUntilThem() {
        val c = bg.gerdjika.jarvis.tools.Clock
        fun at(d: Int, h: Int, m: Int, s: Int = 0) = java.time.LocalDateTime.of(2026, 12, d, h, m, s)
        assertEquals(at(26, 11, 0), c.coming(java.time.LocalTime.of(11, 0), at(26, 2, 4)))
        assertEquals(at(27, 11, 0), c.coming(java.time.LocalTime.of(11, 0), at(26, 11, 0)))
        assertEquals("in 9 hours", c.until(at(26, 11, 0), at(26, 2, 4, 30)))
        assertEquals("in 7 hours and 30 minutes", c.until(at(26, 7, 30), at(26, 0, 0, 10)))
        assertEquals("in 1 hour", c.until(at(26, 3, 0), at(26, 2, 0, 5)))
        assertEquals("in 25 minutes", c.until(at(26, 3, 0), at(26, 2, 35, 5)))
        assertEquals("in 1 minute", c.until(at(26, 3, 0), at(26, 2, 59, 30)))
        assertEquals("in 23 hours", c.until(at(27, 1, 50), at(26, 2, 49)))
    }

    @Test fun howFastTheNetIs() {
        val n = bg.gerdjika.jarvis.tools.Net
        // slow for the first second, then 12.5 megabytes a second
        val m = (1..24).map { it * 250L to if (it <= 4) it * 250_000L else 1_000_000L + (it - 4) * 3_125_000L }
        assertEquals(100.0, n.rate(m), .5)
        assertEquals(0.0, n.rate(emptyList()), .0)
        assertTrue(n.rate(listOf(250L to 0L, 500L to 100_000L, 750L to 300_000L)) > 0)              // a short test is better than none
    }

    @Test fun sevenAndAHalfIsOneThing() {
        for (h in listOf("Направи ми аларма за седем и пет", "събуди ме в 7 и половина", "Аларма за Седем и Половина утре", "колко е двайсет и пет по четири", "Пусни Back in Black", "9 и 30")) assertFalse(h, Agent.compound(h))
        for (h in listOf("пусни музика и намали светлината", "аларма за седем и пет и ми кажи времето", "открий Рени и ѝ пиши", "после ми пусни нещо", "")) assertTrue(h, Agent.compound(h))
    }

    @Test fun theAppHeNamesIsTheAppHeGets() {
        val l = listOf(
            "YT Music" to "com.google.android.apps.youtube.music", "YouTube Music" to "com.google.android.apps.youtube.music", "YouTube" to "com.google.android.youtube", "Google" to "com.google.android.googlequicksearchbox",
            "Maps" to "com.google.android.apps.maps", "Play Store" to "com.android.vending", "Viber" to "com.viber.voip", "Часовник" to "com.sec.android.app.clockpackage", "Настройки" to "com.android.settings", "Photos" to "com.google.android.apps.photos"
        ).map { (n, p) -> bg.gerdjika.jarvis.tools.Apps.Entry(n, p, "x") }
        for ((said, pkg) in listOf(
            "YouTube" to "com.google.android.youtube", "ютуб" to "com.google.android.youtube", "YouTube Music" to "com.google.android.apps.youtube.music", "ютуб мюзик" to "com.google.android.apps.youtube.music", "Google" to "com.google.android.googlequicksearchbox",
            "Google Maps" to "com.google.android.apps.maps", "карти" to "com.google.android.apps.maps", "вайбър" to "com.viber.voip", "Clock" to "com.sec.android.app.clockpackage", "Google Play" to "com.android.vending", "Settings" to "com.android.settings", "Google Photos" to "com.google.android.apps.photos"
        )) assertEquals(said, pkg, bg.gerdjika.jarvis.tools.Apps.find(said, l).firstOrNull()?.first?.pkg)
    }

    @Test fun namesAreSaidTheBulgarianWay() {
        val n = bg.gerdjika.jarvis.voice.Names
        fun at(w: String): String {
            var k = -1
            val s = n.stress(w)
            return w.lowercase().map { if (it in "аъоеиуюя" && ++k == s) it.uppercaseChar() else it }.joinToString("")
        }
        for (w in listOf(
            "рЕни", "геОрги", "димИтър", "петрОва", "ивАнов", "геОргиева", "стоЯнов", "красимИр", "пАнчев", "желЯзкова", "михАйлов", "кОлева", "караивАнова", "борИсова", "тОдоров", "николАев", "плОвдив", "рАвда", "несЕбър", "бургАс", "мИтко", "гОшо",
            "щЕрьо", "крУмова", "милАнка", "чавдАр", "елЕна", "родОпи", "петкАна"
        )) assertEquals(w, at(w))
        assertEquals("řħēňĭ", n.say("Рени"))
        assertEquals("Calling řħēňĭ łĕťřħōŷă, sir.", n.say("Calling Рени Петрова, sir."))
        assertEquals("łĺħōŷďĭŧ", n.say("Пловдив"))                                       // the last sound is unvoiced
        assertEquals("ġħōřġŏ", n.say("Джорджо"))
        assertEquals("śŷħāďŵă", n.say("сватба"))                                       // and one that takes after its neighbour
        assertEquals("řħēňĭ's phone, 25 degrees", n.say("Рени's phone, 25 degrees"))
        assertEquals("nothing to do here", n.say("nothing to do here"))
        // the phone's own English voice knows none of this
        assertEquals("Calling Reni, sir.", Speech.clean("Calling Рени, sir.", true))
        assertEquals("Calling řħēňĭ, sir.", Speech.clean("Calling Рени, sir.", true, names = true))
    }

    @Test fun whatSomebodyHasWrittenIsForABulgarianVoice() {
        fun p(s: String, open: Boolean = false) = Speech.tongues(s, open).first.map { (if (it.bulgarian) "BG " else "EN ") + it.text }
        assertEquals(listOf("EN Viber to Рени Вайбър:", "BG Закъснявам с десет минути", "EN Shall I send it, sir?"), p("Viber to Рени Вайбър: „Закъснявам с десет минути“ Shall I send it, sir?"))
        assertEquals(listOf("EN Which one, sir: Рени Иванова, Рени Петрова or Рени Хотел?"), p("Which one, sir: Рени Иванова, Рени Петрова or Рени Хотел?"))
        assertEquals(listOf("EN Рени is calling from Стара Загора, sir."), p("Рени is calling from Стара Загора, sir."))
        assertEquals(listOf("EN The word is „Довиждане“, sir."), p("The word is „Довиждане“, sir."))
        assertEquals(listOf("EN It is four degrees, sir."), p("It is four degrees, sir."))
        assertEquals(listOf("EN SMS to Мама:", "BG Идвам в 18:30, чакайте ме.", "EN Shall I send it, sir?"), p("SMS to Мама: „Идвам в 18:30, чакайте ме.“ Shall I send it, sir?"))
        assertEquals(listOf("EN Viber to Рени:", "BG Обичам те", "EN Shall I send it, sir?"), p("Viber to Рени: „Обичам те“. Shall I send it, sir?"))
        assertEquals(listOf("EN SMS to Мама:", "BG Ще дойда в 18:30", "EN Shall I send it, sir?"), p("SMS to Мама: „Ще дойда в 18:30“. Shall I send it, sir?"))
        assertEquals(listOf("BG Ще ти пиша във Viber като се прибера", "EN says Рени, sir."), p("„Ще ти пиша във Viber като се прибера“, says Рени, sir."))
        assertEquals(listOf("EN „Стара Загора“ it is, sir."), p("„Стара Загора“ it is, sir."))
        assertEquals(listOf("EN You wrote „on my way“ to Рени, sir."), p("You wrote „on my way“ to Рени, sir."))
        assertEquals(listOf("EN He says", "BG добре"), p("He says „добре"))
        // a sentence may end inside the quotation; the next piece goes on in it
        val (l, open) = Speech.tongues("He writes: „Здравей, как си днес?")
        assertEquals("BG", if (l.last().bulgarian) "BG" else "EN")
        assertTrue(open)
        assertEquals(listOf("BG Чакам те долу.", "EN That is all, sir."), p("Чакам те долу.“ That is all, sir.", true))
        assertFalse(Speech.tongues("Чакам те долу.“ That is all, sir.", true).second)
    }

    @Test fun whereHeHasLeftIt() {
        val t = bg.gerdjika.jarvis.tools.Things
        for ((a, b) in listOf("ключовете" to "ключовете", "ключа" to "ключовете", "ключовете ми" to "ключове", "зарядното" to "зарядно", "паспорта" to "паспортът", "слушалките" to "слушалки JBL", "червената чанта" to "чантата")) assertTrue("$a = $b: ${t.like(a, b)}", t.like(a, b) > .6)
        for ((a, b) in listOf("ключовете" to "паспортът", "чантата" to "шапката", "зарядното" to "батерията", "" to "ключ")) assertFalse("$a is not $b: ${t.like(a, b)}", t.like(a, b) > .6)
        assertTrue("the car keys first", t.like("ключовете от колата", "ключовете от колата") > t.like("ключовете от колата", "ключовете"))
    }

    @Test fun anAlarmIsNoTimer() {
        val r = bg.gerdjika.jarvis.service.Rooster
        val at = 1_800_000_000_000L
        assertTrue(r.due(at + 1000, listOf(at), 0))
        assertTrue(r.due(at - 2000, listOf(at - 86_400_000, at), 0))
        assertFalse("a timer in the afternoon", r.due(at + 4 * 3_600_000, listOf(at), 0))
        assertTrue("put off for five minutes", r.due(at + 300_000, listOf(at), at + 300_000))
        assertFalse(r.due(at + 900_000, listOf(at), at + 300_000))
    }

    @Test fun anAlarmInTheAfternoonIsNoMorning() {
        val r = bg.gerdjika.jarvis.service.Rooster
        for (h in listOf(3, 6, 11, 13)) assertTrue("$h", r.early(h))
        for (h in listOf(14, 18, 23, 0, 2)) assertFalse("$h", r.early(h))
    }

    @Test fun aSongCannotStopItsOwnAlarm() {
        val r = bg.gerdjika.jarvis.service.Rooster
        for (s in listOf("Станах", "станах де, спри я", "Добре, ставам", "Джарвис, стига", "айде айде", "буден съм", "Stop", "I'm up", "Jarvis, turn it off", "okay okay")) assertTrue(s, r.means(s))
        for (s in listOf("", "♪", "I hit the sack, wake up now, get up and stop it", "la la la la", "Ooh yeah")) assertFalse(s, r.means(s))
    }

    @Test fun whatRingsDecidesWhatHeMeans() {
        fun p(s: String, at: String) = bg.gerdjika.jarvis.brain.LocalBrain.plan(s, at = at).toString()
        for (s in listOf("вдигни", "Да", "приеми", "отговори")) assertEquals(s, "call_control action=answer", p(s, "call"))
        for (s in listOf("откажи", "Не", "затвори", "не сега")) assertEquals(s, "call_control action=decline", p(s, "call"))
        for (s in listOf("станах", "спри", "буден съм", "добро утро", "спри алармата", "добре, ставам")) assertEquals(s, "wake_alarm action=stop", p(s, "alarm"))
        assertEquals("wake_alarm action=snooze minutes=5", p("още малко", "alarm"))
        assertEquals("wake_alarm action=snooze minutes=10", p("още десет минути", "alarm"))
        assertEquals("media action=pause", p("спри", ""))
    }

    /** While "As you wish, sir." is heard, the rest is being prepared; one "sir" in a breath is enough. */
    @Test fun afterANodTheLineDoesWithoutItsSir() {
        assertEquals("Alarm set for 11:00, in 8 hours and 50 minutes.", Agent.bare("Alarm set for 11:00, sir, in 8 hours and 50 minutes."))
        assertEquals("Shall I call Рени?", Agent.bare("Shall I call Рени, sir?"))
        assertEquals("Back in Black by AC/DC. Coming right up.", Agent.bare("Back in Black by AC/DC. Coming right up, sir."))
        assertEquals("", Agent.bare("One moment, sir."))
        assertEquals("Viber to Рени: „Обичам те“. Shall I send it?", Agent.bare("Viber to Рени: „Обичам те“. Shall I send it, sir?"))
    }

    @Test fun aPhoneThatDiesInTheNightWakesNobody() {
        val c = bg.gerdjika.jarvis.tools.Clock
        assertFalse(c.lasts(14, 8.8f))
        assertTrue(c.lasts(60, 8.8f))
        assertTrue(c.lasts(28, 9f))
        assertFalse(c.lasts(9, 2f))
        assertTrue("half an hour is nothing", c.lasts(6, .5f))
        assertTrue("tomorrow evening is another day", c.lasts(20, 20f))
    }

    @Test fun theWeatherInAWord() {
        val w = bg.gerdjika.jarvis.tools.World
        assertEquals("Rather cold, sir.", w.air(2, 0))
        assertEquals("Wet out there, sir.", w.air(12, 61))
        assertEquals("Snow, sir.", w.air(-4, 73))
        assertEquals("Freezing, sir.", w.air(-7, 1))
        assertEquals("Rather hot, sir.", w.air(36, 0))
        for (t in -30..45) for (c in listOf(0, 3, 45, 51, 67, 77, 82, 86, 95, 99)) assertTrue(w.air(t, c) in w.airs)
    }

    @Test fun hisTongueFollowsTheSlider() {
        val w = bg.gerdjika.jarvis.brain.Wit
        assertEquals(4, w.kinds.size)
        assertEquals(listOf(1, 2, 3, 4), w.kinds.map { it.id })
    }

    @Test fun whatALockedPhoneKeepsToItself() {
        val l = bg.gerdjika.jarvis.tools.Lock
        fun o(vararg p: Pair<String, Any>) = org.json.JSONObject(p.toMap())
        for (t in listOf("read_notifications", "send_message", "calendar_events", "lists", "photos", "contact", "adjust_jarvis", "schedule_command", "when_happens")) assertTrue(t, l.secret(t, o()))
        for (t in listOf("weather", "play_music", "media", "set_alarm", "set_timer", "flashlight", "volume", "call", "radio", "web_search", "take_photo")) assertFalse(t, l.secret(t, o()) || l.visible(t, o()))
        assertFalse("a protocol may run; its steps are looked at one by one", l.secret("protocol", o("action" to "run")))
        assertTrue(l.secret("protocol", o("action" to "save")))
        assertFalse(l.secret("recorder", o("action" to "start")))
        assertTrue(l.secret("recorder", o("action" to "read")))
    }

    @Test fun whatIsOfNoUseWhereNobodySeesIt() {
        val l = bg.gerdjika.jarvis.tools.Lock
        fun o(vararg p: Pair<String, Any>) = org.json.JSONObject(p.toMap())
        for (t in listOf("navigate_to", "open_url", "open_settings", "read_screen", "tap")) assertTrue(t, l.visible(t, o()))
        assertTrue(l.visible("open_app", o("name" to "Spotify")))
        assertFalse("the camera opens over the lock screen", l.visible("open_app", o("name" to "Camera", "more" to false)))
        assertFalse(l.visible("open_app", o("name" to "камерата")))
        assertFalse(l.visible("open_camera", o("mode" to "photo")))
        assertTrue("but its film mode does not", l.visible("open_camera", o("mode" to "video")))
        assertFalse(l.visible("phone_button", o("action" to "lock_screen")))
        assertTrue(l.visible("phone_button", o("action" to "unlock")))
        assertFalse("when the next alarm rings can simply be said", l.visible("show_alarms", o("more" to false)))
        assertTrue(l.visible("show_alarms", o("more" to true)))
        assertFalse(l.visible("photos", o("action" to "look")))
        assertTrue(l.visible("photos", o("action" to "share")))
    }

    /** What he has really said, held against what a model makes of it; every sentence is one that he has said or might have. */
    @Test fun hisWordsComeFirst() {
        val wrong = ArrayList<String>()
        fun <T> eq(what: String, got: T, want: T) { if (got != want) wrong += "$what: $got instead of $want" }

        for (s in listOf("(His spoken words.)", "His spoken words.", "(His spoken words)", "[inaudible]", "(unclear speech)", "Unclear.", "He may be continuing the conversation, or talking to someone else.", "(музика)", "[Неясна реч]", "Неясна реч", "Неразбираемо.", "Няма думи",
            "Listen to the recording and follow your instructions", "No speech", "Background noise", "*silence*", "(...)", "The user is speaking Bulgarian", "Audio recording", "(His spoken words.) (A television or other people can be heard behind him. Only the nearest, clearest voice is his; leave the rest out of the # line.)", "<noise>")) eq("echo $s", Ears.echo(s), true)
        for (s in listOf("Пусни музика", "Джарвис", "Тишина!", "Спри", "Play Back in Black", "Stop", "Мълчи", "Кой е (Чарли)", "Пусни Words от Bee Gees", "Sound of Silence", "Пусни The Sound of Silence", "Музика", "Record", "Какво каза", "Да", "Не", "Ок", "Recording studio в Пловдив", "Запиши лекцията", "Off", "Звук", "Няма", "Нищо", "Yes")) eq("echo $s", Ears.echo(s), false)
        for (s in listOf("Джарвис", "Джарвис.", "Хей, Джарвис!", "Ей Джарвис", "Jarvis", "Джарвис, ъъ", "Джарвис, моля", "Джарвис Джарвис")) eq("only $s", Ears.onlyName(s), true)
        for (s in listOf("Джарвис, спри", "Да", "Джарвис, пусни музика", "", "Не", "Джарвис, да")) eq("only $s", Ears.onlyName(s), false)

        // the alarm nobody has asked for
        fun a(h: String, b: String = "", hour: Int = 7, min: Int = 0, tool: String = "set_alarm") = Ears.asks(tool, h, b, hour, min)
        eq("a1", a("(His spoken words.)", hour = 0), false)
        eq("a2", a("Пусни плейлиста ми фънк", hour = 0), false)
        eq("a3", a("Пусни плейлиста ми фънк", hour = 8), false)
        eq("a4", a("Шофирам", hour = 0, min = 1), false)
        eq("a5", a("Събуди ме в осем", hour = 8), true)
        eq("a6", a("Аларма за полунощ", hour = 0), true)
        eq("a7", a("Сложи аларма за 00:01", hour = 0, min = 1), true)
        eq("a8", a("Сложи аларма", hour = 0), false)
        eq("a9", a("И още една за девет", hour = 9), true)
        eq("a10", a("Седем и половина", "At what time, sir?", hour = 7, min = 30), true)
        eq("a11", a("Да", "Shall I set the alarm for eight, sir?", hour = 8), true)
        eq("a12", a("Да", "Your driving mode is on, sir.", hour = 8), false)
        eq("a13", a("Искам да стана в шест", hour = 6), true)
        eq("a14", a("Наспи ме до десет", hour = 10), true)
        eq("a15", a("Засечи пет минути", tool = "set_timer"), true)
        eq("a16", a("Пет минути", tool = "set_timer"), true)
        eq("a17", a("Пусни фънк", tool = "set_timer"), false)
        eq("a18", a("Напомни ми да се обадя на Рени", tool = "set_reminder"), true)
        eq("a19", a("Обади се на Рени", tool = "set_reminder"), false)
        eq("a20", a("Всяка сутрин ми казвай времето", tool = "schedule_command"), true)
        eq("a21", a("Кажи ми времето", tool = "schedule_command"), false)
        eq("a22", a("Запиши среща с Димитър утре", tool = "create_event"), true)
        eq("a23", a("Каквото и да е", tool = "play_music"), true)
        eq("a24", a("Буди ме след 20 минути", hour = 0, min = 3), true)
        eq("a25", a("Събуди ме след половин час", hour = 0, min = 4), true)
        eq("h1", Ears.hourMissing("Сложи аларма"), true)
        eq("h2", Ears.hourMissing("Сложи аларма както вчера"), false)
        eq("h3", Ears.hourMissing("Сложи аларма за 8"), false)
        eq("h4", Ears.hourMissing("Събуди ме утре"), true)

        // on the road
        for (s in listOf("Шофирам", "шофирам.", "Джарвис, шофирам", "Протокол шофиране", "Протокол шофирам", "протокол шофьор", "Режим шофиране", "Пусни режим шофиране", "Включи режим шофьор", "Шофьора", "Аз шофирам", "Шофирам сега", "В момента шофирам", "Driving mode", "Start driving mode", "I am driving", "Карам", "Карам кола", "Карам в момента", "Шофиране", "протокола шофиране", "Режим на шофиране", "Искам режим шофиране", "Drive protocol", "Шофирам в момента, моля", "Протокол шофирам, Джарвис", "Шофирън")) eq("drive $s", Ears.driving(s), true)
        for (s in listOf("Изключи режим шофиране", "Спри режима шофиране", "Край на шофирането", "Вече не шофирам", "Driving mode off", "Спирам да шофирам")) eq("stop $s", Ears.driving(s), false)
        for (s in listOf("Обади се на шофьора", "Пиши на шофьора", "Шофирам за Равда", "Протокол лека нощ", "Пусни музика", "Карам се с Рени", "Кажи на Рени, че шофирам", "", "Джарвис", "Край", "Спри", "Стига", "Тръгвам за Пловдив", "Пусни плейлиста Drive", "Режим сън", "Отвори Drive и намери файла", "Прати съобщение, че шофирам", "Кога ще пристигна?", "Да", "Какво е шофьорска книжка?", "Кой е шофьорът на Макс?")) eq("other $s", Ears.driving(s), null)
        eq("sl1", Ears.soundsLikeDriving("шофьора"), true)
        eq("sl2", Ears.soundsLikeDriving("Шофьор"), true)
        eq("sl3", Ears.soundsLikeDriving("Рени"), false)

        // the name of a list
        for ((q, w) in listOf(
            "Posne playlist funk" to "funk", "my_playlist" to "", "my playlist" to "", "моя плейлист" to "", "плейлиста ми" to "", "Phonk" to "Phonk", "Summer Vibes 2023" to "Summer Vibes 2023", "моя плейлист Phonk" to "Phonk", "плейлиста фънк" to "фънк",
            "Пусни плейлиста ми фънк" to "фънк", "Джарвис, пусни ми плейлиста фънк." to "фънк", "Пусни ми моя плейлист Summer Vibes 2023 от Spotify" to "Summer Vibes 2023", "Искам плейлиста ми фънк" to "фънк", "Пусни фънк плейлиста" to "фънк", "Пусни моя фънк плейлист" to "фънк",
            "Playlist Song" to "Song", "Deep Focus" to "Deep Focus", "Пусни плейлиста, който се казва Лятно настроение" to "Лятно настроение", "On the road" to "road", "The Weeknd mix" to "Weeknd mix", "Пусни плейлиста" to "", "" to "", "Play my playlist Phonk on YouTube Music" to "Phonk", "„Phonk“" to "Phonk"
        )) eq("list $q", Ears.listName(q), w)
        eq("in1", Ears.listIn("Пусни фънк"), "")
        eq("in2", Ears.listIn("Пусни плейлиста ми фънк"), "фънк")
        val people = listOf("Рени", "Димитър Петров", "Краси Панчев", "Мама", "Антон")
        eq("am1", Ears.among("Прати съобщение на Рене", people) { it }?.first, "Рени")
        eq("am2", Ears.among("Обади се на Димитър", people) { it }?.first, "Димитър Петров")
        eq("am3", Ears.among("Пусни музика", people) { it }?.first, null)
        val lists = listOf("Phonk", "Summer Vibes 2023", "Chill")
        eq("am4", Ears.among("Пусни плейлиста ми фонк", lists, .71) { it }?.first, "Phonk")

                fun f(tool: String, w: String, want: Boolean, before: String = "", hour: Int = 7, min: Int = 0, name: String = "") { val g = Ears.fits(tool, w, before, hour, min, name); if (g != want) wrong += "fits $tool [$w] | [$before]: $g" }
        f("set_alarm", "Пусни плейлиста ми фънк", false, hour = 0)
        f("set_alarm", "Не, за осем", true, "Сложи аларма за седем", hour = 8)
        f("set_alarm", "По-рано", true, "Сложи аларма за седем", hour = 6)
        f("play_music", "Шофирам", false)
        f("play_music", "Протокол шофиране", false)
        f("play_music", "Пусни ми нещо спокойно", true)
        f("play_music", "Първата", true, "Which one, sir?")
        f("play_music", "Back in Black", false)
        f("call", "Обади се на Рени", true)
        f("call", "Шофирам", false)
        f("call", "Втората", true, "Which one, sir: Рени or Рени Вайбър?")
        f("send_message", "Пиши на Рени, че закъснявам", true)
        f("send_message", "Кажи на Митко, че идвам", true)
        f("navigate_to", "Закарай ме в Равда", true)
        f("navigate_to", "Върни се назад", false)
        f("driving", "Пусни фънк", false)
        f("driving", "Шофирам за Равда", true)
        f("end_conversation", "Следващата песен", false)
        f("end_conversation", "Благодаря ти", true)
        f("end_conversation", "Да", true)
        f("open_app", "Отвори Waze", true, name = "Waze")
        f("open_app", "Уейз", true, name = "Waze")
        f("open_app", "Шофирам", false, name = "Contacts")
        f("weather", "Каквото и да е", true)
        fun l(w: String, want: Boolean) { if (Ears.leans(w) != want) wrong += "leans $w" }
        l("По-рано", true); l("Не, утре", true); l("Пусни фънк", false); l("Шофирам", false); l("Колко е часът", false)
        assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
    }

    /** Things that are done at once, whatever the model makes of them: reflex.txt. */
    @Test fun whatNeedsNoThinking() {
        val wrong = ArrayList<String>()
        val nick = mapOf("инстаграм" to "Instagram", "ютуб" to "YouTube", "спотифай" to "Spotify", "уейз" to "Waze", "capcut" to "CapCut", "youtube music" to "YouTube Music", "spotify" to "Spotify")
        for (l in javaClass.getResourceAsStream("/reflex.txt")!!.bufferedReader().readLines()) {
            if (l.isBlank() || l.startsWith("//")) continue
            val (said, meant) = l.split(" => ")
            val got = bg.gerdjika.jarvis.brain.LocalBrain.reflex(said.substringAfter("QUIET:").substringAfter("ASKED:"), !said.startsWith("QUIET:") && !said.startsWith("ASKED:"), { nick[it.lowercase()] }, { it == "Рени" }, free = !said.startsWith("ASKED:")) { x -> if (Words.score(x, "Phonk") > .71) "Phonk" else null }?.toString() ?: "nothing"
            if (got != meant) wrong += "$said: $got instead of $meant"
        }
        assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
    }

    /** What he says to the open camera: camera.txt. */
    @Test fun wordsToTheCamera() {
        val wrong = ArrayList<String>()
        for (l in javaClass.getResourceAsStream("/camera.txt")!!.bufferedReader().readLines()) {
            if (l.isBlank() || l.startsWith("//")) continue
            val (said, meant) = l.split(" => ")
            val got = (bg.gerdjika.jarvis.brain.LocalBrain.toCamera(said) as? bg.gerdjika.jarvis.brain.LocalBrain.Plan.Use)?.args?.get("action")?.toString() ?: "nothing"
            if (got != meant) wrong += "$said: $got instead of $meant"
        }
        assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
    }

    @Test fun listsInALibrary() {
        for ((label, name) in listOf(
            "Phonk, Плейлист • Георги • 57 песни" to "Phonk", "Summer Vibes 2023, Playlist • boko" to "Summer Vibes 2023", "Чалга микс, Плейлист, 120 песни" to "Чалга микс", "Лятно настроение, Георги Петров • 41 изпълнения, 57 песни" to "Лятно настроение",
            "Любими песни, Плейлист • 120 песни" to null, "Liked Music, Auto playlist" to null, "Нов плейлист" to null, "Back in Black, Песен • AC/DC" to null, "Начало" to null, "Библиотека, Раздел 3 от 3" to null, "Епизоди за по-късно, Автоматичен плейлист" to null
        )) assertEquals(label, name, Music.listIn(label))
    }

    /** Summer Vibes 1999 is not Summer Vibes 2023, and Summer alone is neither. */
    @Test fun whichOfHisLists() {
        val his = listOf("Summer Vibes 2023", "Summer Hits", "Discover Weekly", "Gym", "Summer Vibes 2022", "Drive", "Чалга", "Phonk", "Rap BG", "99 Problems", "На път")
        for ((said, name) in listOf(
            "Пусни моя плейлист Summer Vibes 1999 от Spotify" to null, "Пусни моя плейлист Summer Vibes 2022 от Spotify" to "Summer Vibes 2022", "Пусни ми плейлиста фънк ама по-силно" to "Phonk",
            "Пусни Summer" to null, "Пусни ми чалга" to "Чалга", "Пусни Рап БГ" to "Rap BG", "Пусни ми Summer Vibes 23" to "Summer Vibes 2023"
        )) assertEquals(said, name, bg.gerdjika.jarvis.brain.Ears.listAmong(said, his, Music.SAME))
        assertEquals(null, bg.gerdjika.jarvis.brain.Ears.listAmong("Пусни Back in Black", his))
    }

    /** Driving mode has to end by itself, but not at a red light, not in a tunnel and not while he looks for a song. */
    @Test fun whenTheJourneyIsOver() {
        val m = 60_000L
        fun over(on: Long, away: Long, front: Boolean = false, awake: Boolean = true, wifi: Boolean = false, running: Boolean = false, had: Boolean = false, has: Boolean = false) =
            bg.gerdjika.jarvis.tools.Road.over(on * m, away * m, front, awake, wifi, running, had, has) != null
        assertEquals("just started", false, over(0, 0, front = true))
        assertEquals("three hours with the map in front", false, over(180, 0, front = true))
        assertEquals("the map in front of him, on the hotspot of a friend", false, over(60, 0, front = true, wifi = true))
        assertEquals("a song has covered the map", false, over(60, 2, wifi = true))
        assertEquals("guided from behind another app", false, over(60, 45, running = true))
        assertEquals("the car's Bluetooth stutters, the map is there", false, over(60, 0, front = true, had = true, has = false))
        assertEquals("the screen has gone dark on the road", false, over(60, 0, front = true, awake = false))
        assertEquals("a quarter of an hour in a petrol station", false, over(60, 15))
        assertEquals("at home on Wi-Fi", true, over(60, 12, wifi = true))
        assertEquals("the phone lies on the table at home, the map still open", true, over(60, 0, front = true, awake = false, wifi = true))
        assertEquals("the car is gone", true, over(60, 12, had = true, has = false))
        assertEquals("the map has been closed", true, over(60, 25))
        assertEquals("forgotten since yesterday", true, over(700, 0, front = true))
    }

    /** The other weather service says the same things in other words, and in another time zone. */
    @Test fun theWeatherFromNorway() {
        val start = java.time.Instant.parse("2026-12-27T08:00:00Z")
        fun o(vararg p: Pair<String, Any>) = org.json.JSONObject(p.toMap())
        fun next(symbol: String, rain: Double?) = o("summary" to o("symbol_code" to symbol), "details" to (if (rain == null) o("precipitation_amount" to 0.0) else o("precipitation_amount" to 0.0, "probability_of_precipitation" to rain)))
        val a = org.json.JSONArray()
        fun put(h: Int, temp: Double, symbol: String, rain: Double?, hourly: Boolean, last: Boolean = false) {
            val d = o("instant" to o("details" to o("air_temperature" to temp, "relative_humidity" to 80.0, "wind_speed" to 5.0, "cloud_area_fraction" to 40.0)))
            if (!last) { if (hourly) d.put("next_1_hours", next(symbol, null)); d.put("next_6_hours", next(symbol, rain)) }
            a.put(o("time" to start.plusSeconds(h * 3600L).toString(), "data" to d))
        }
        // Sunday from ten in the morning, two degrees and fair, warmer until three; on Monday it rains; then only every six hours, with snow on Wednesday
        for (h in 0 until 54) put(h, if (h < 5) 2.0 + h else if (h < 14) 5.0 - h * .3 else 3.0, if (h < 14) "fair_day" else if (h in 20..30) "heavyrain" else "cloudy", if (h in 20..30) 88.6 else 4.0, true)
        for (h in 58 until 220 step 6) put(h, -3.5, if (h in 60..80) "snow" else "clearsky_night", 60.0, false)
        put(220, -9.0, "", null, false, last = true)
        val zone = java.time.ZoneId.of("Europe/Sofia")
        val j = bg.gerdjika.jarvis.tools.Norway.read(o("properties" to o("timeseries" to a)), zone, start.plusSeconds(3600 + 1500)) { it.atTime(7, 50) to it.atTime(17, 0) }
        val c = j.getJSONObject("current")
        assertEquals("the hour that has begun, by his clock", "2026-12-27T11:00", c.getString("time"))
        assertEquals(3.0, c.getDouble("temperature_2m"), .01)
        assertEquals("kilometres an hour", 18.0, c.getDouble("wind_speed_10m"), .01)
        assertTrue("wind makes it colder", c.getDouble("apparent_temperature") < 1.5)
        assertEquals(1, c.getInt("is_day"))
        assertEquals("fair", 1, c.getInt("weather_code"))
        val h = j.getJSONObject("hourly")
        assertEquals("only real hours", 54, h.getJSONArray("time").length())
        assertEquals("2026-12-28T06:00", h.getJSONArray("time").getString(20))
        assertEquals("the chance of the next six hours will do", 88, h.getJSONArray("precipitation_probability").getInt(20))
        val d = j.getJSONObject("daily")
        assertEquals(7, d.getJSONArray("time").length())
        assertEquals("[2026-12-27, 2026-12-28, 2026-12-29]", (0..2).map { d.getJSONArray("time").getString(it) }.toString())
        assertEquals("Sunday: fair", 1, d.getJSONArray("weather_code").getInt(0))
        assertEquals("Monday: heavy rain", 65, d.getJSONArray("weather_code").getInt(1))
        assertEquals("Wednesday: snow", 73, d.getJSONArray("weather_code").getInt(3))
        assertEquals(6.0, d.getJSONArray("temperature_2m_max").getDouble(0), .01)
        assertEquals("2026-12-27T07:50", d.getJSONArray("sunrise").getString(0))
        for ((s, n) in listOf("clearsky_night" to 0, "partlycloudy_day" to 2, "cloudy" to 3, "fog" to 45, "lightrain" to 61, "rainshowers_day" to 81, "lightsleet" to 68, "heavysnow" to 75, "snowshowers_night" to 85, "lightssnowshowersandthunder_day" to 95))
            assertEquals(s, n, bg.gerdjika.jarvis.tools.Norway.code(s))
    }

    private val numbers by lazy { java.io.File("src/main/assets/wake/hands.bin").readBytes() }
    private fun sound(name: String): ShortArray = java.io.File("../ci/qa/$name").readBytes().let { b -> ShortArray((b.size - 44) / 2) { ((b[44 + it * 2].toInt() and 255) or (b[45 + it * 2].toInt() shl 8)).toShort() } }
    private fun hear(c: bg.gerdjika.jarvis.audio.Claps, x: ShortArray): List<bg.gerdjika.jarvis.audio.Claps.Heard> {
        val l = ArrayList<bg.gerdjika.jarvis.audio.Claps.Heard>()
        c.told = { l += it }
        c.reset()
        for (k in 0 until (x.size + 32_000) / 1280) c.feed(ShortArray(1280) { x.getOrElse(k * 1280 + it) { 0 } })
        return l
    }

    /** Two claps, and not one, not three, not applause, not a knock on the door. */
    @Test fun twoClaps() {
        val r = java.util.Random(7)
        var firsts = 0
        val pair = sound("claps.wav")
        val at = (0 until pair.size - 64 step 64).first { i -> (i until i + 64).any { Math.abs(pair[it].toInt()) > 3000 } } - 128
        val hands = bg.gerdjika.jarvis.audio.Hands(numbers)
        fun room(vararg what: Triple<Double, Double, Boolean>): Boolean {
            firsts = 0
            val x = DoubleArray(16_000 * 4) { r.nextGaussian() * 12 }
            // one clap of real hands, as loud as it is wanted; or a thud
            for ((t, loud, clap) in what) for (i in 0 until 4800) x[(t * 16_000).toInt() + i] += loud * if (clap) pair[at + i].toDouble() else Math.sin(2 * Math.PI * 170 * i / 16_000.0) * Math.exp(-i / 320.0) * 15_000
            val c = bg.gerdjika.jarvis.audio.Claps(hands) { firsts++ }
            var n = 0
            for (k in 0 until x.size / 1280) if (c.feed(ShortArray(1280) { x[k * 1280 + it].coerceIn(-32768.0, 32767.0).toInt().toShort() }) == 1) n++
            assertTrue("told more than once", n < 2)
            return n == 1
        }
        fun clap(at: Double, loud: Double = 1.0) = Triple(at, loud, true)
        fun knock(at: Double) = Triple(at, 1.0, false)
        assertEquals("two claps, quick or slow", 12, (1..12).count { room(clap(1.1), clap(1.24 + it * .04, .8)) })
        assertTrue("told of the first one already", firsts == 2)
        assertTrue("one much louder than the other", room(clap(1.1), clap(1.5, .25)))
        assertTrue("and his sleeve in between, and his arms afterwards", room(clap(.9, .06), clap(1.1), clap(1.3, .08), clap(1.5, .8), clap(1.9, .1)))
        assertFalse("one", room(clap(1.1)))
        assertFalse("three", room(clap(1.0), clap(1.4), clap(1.8)))
        assertFalse("somebody who has just put something down", room(clap(.6), clap(1.4), clap(1.8)))
        assertTrue("a second later it is another matter", room(clap(.5), clap(1.7), clap(2.1)))
        assertFalse("applause", room(*(0 until 14).map { clap(.4 + it * .21) }.toTypedArray()))
        assertFalse("too quick, a tap on the glass", room(clap(1.1), clap(1.2)))
        assertFalse("far apart", room(clap(.8), clap(2.0)))
        assertFalse("a knock on the door", room(knock(1.1), knock(1.5)))
        assertFalse("keys on a keyboard", room(clap(1.1, .02), clap(1.5, .02)))
        for (n in listOf("speech.wav", "television.wav", "who_film.wav", "rattle.wav", "yes.wav", "open_settings.wav")) assertTrue(n, hear(bg.gerdjika.jarvis.audio.Claps(hands), sound(n)).none { it.kind == bg.gerdjika.jarvis.audio.Claps.Kind.TWO })
    }

    /** Three times two claps in a manner of his own, close to the phone, and he knows them; from across the room as well. A cup put down in between teaches him nothing. */
    @Test fun learningHisClaps() {
        val k = bg.gerdjika.jarvis.audio.Claps.Kind.entries.associateBy { it.name }
        val hands = bg.gerdjika.jarvis.audio.Hands(numbers)
        var lesson = bg.gerdjika.jarvis.audio.Lesson(hands)
        fun says(name: String) = hear(bg.gerdjika.jarvis.audio.Claps(hands).apply { floor = lesson.floor; fade = lesson.fade }, sound(name)).single { it.gap > 0 }.kind
        fun show(name: String) = hear(bg.gerdjika.jarvis.audio.Claps.keen(hands), sound(name)).single { it.gap > 0 }.let { h -> assertEquals("the ear for lessons misses nothing", k["TWO"], h.kind); h.two()!!.also { t -> assertEquals(6, t.far.size); lesson.add(t) } }
        assertEquals("nobody would take that for claps", k["OTHER"], says("claps_own.wav"))
        assertEquals("nor the same hands from across the room", k["OTHER"], says("claps_far.wav"))
        assertEquals("as they are for everybody", k["TWO"], says("claps.wav"))
        show("claps_own.wav"); assertEquals(1, lesson.steps)
        show("rattle.wav"); assertEquals("a cup is not like them", 1, lesson.steps)
        show("claps_own.wav"); assertEquals(2, lesson.steps)
        assertFalse(lesson.done); assertFalse(hands.taught)
        val own = show("claps_own.wav")
        assertTrue(lesson.done && hands.taught)
        assertEquals("the cup is left out", 3, lesson.good.size)
        assertTrue("they count now", hands.knows(own))
        assertEquals(k["TWO"], says("claps_own.wav"))
        assertEquals("and from across the room, where he has never shown them", k["TWO"], says("claps_far.wav"))
        assertEquals("but not everything does", k["OTHER"], says("rattle.wav"))
        assertTrue("${lesson.floor} ${lesson.fade}", lesson.floor in -48f..-42f && lesson.fade in -4f..-1f)
        val kept = lesson.json()
        assertTrue("short enough to be kept: ${kept.length}", kept.length < 20_000)
        val next = bg.gerdjika.jarvis.audio.Hands(numbers)
        lesson = bg.gerdjika.jarvis.audio.Lesson.of(next, kept)
        assertTrue("known the next day", lesson.done && next.taught && next.knows(own))
        lesson.forget()
        assertFalse("and forgotten when he wishes", next.taught || next.knows(own) || lesson.done)
        for (bad in listOf("", "{}", "[]", kept.take(300), kept.replace("\"figures\":43", "\"figures\":45"))) assertFalse(bg.gerdjika.jarvis.audio.Lesson.of(next, bad).done)
        repeat(20) { lesson.add(own) }
        assertEquals("the oldest are forgotten", 12, lesson.all.size)
        val c = bg.gerdjika.jarvis.audio.Claps(bg.gerdjika.jarvis.audio.Hands(numbers))
        fun two(h: Float, loud: Float = -20f, fade: Float = -9f) = bg.gerdjika.jarvis.audio.Claps.Heard(k["TWO"]!!, loud, 300, h, h / 2, fade)
        assertNull(c.objection(two(.5f)))
        assertEquals("too soft", k["FAINT"], c.objection(two(2f, loud = -45f)))
        assertEquals("under a high ceiling", k["ECHO"], c.objection(two(2f, fade = -2f)))
        c.strict = true
        assertEquals("while a film is on he wants to be surer", k["OTHER"], c.objection(two(.5f)))
        for (x in k.values) for (left in 0..3) for (odd in listOf(false, true)) bg.gerdjika.jarvis.ui.verdict(bg.gerdjika.jarvis.audio.Claps.Heard(x, -20f, 450, 1f), left, odd).let { (a, b) -> assertTrue("$x", a.length in 4..40 && b.length in 10..90) }
    }

    /** The song that he has as a file, whatever the file is called; and never another one instead. */
    @Test fun songsInThisPhone() {
        fun s(name: String, by: String = "") = bg.gerdjika.jarvis.tools.Radio.Station(name, name, by, "", "", "", 0, song = true)
        val l = listOf(s("AC_DC - Back In Black (320)"), s("Back to Black", "Amy Winehouse"), s("Black", "Pearl Jam"), s("Paint It, Black", "The Rolling Stones"), s("Thunderstruck (Official Video)", "AC/DC"), s("Гранди - Утре", ""), s("Back"))
        fun pick(t: String, by: String) = bg.gerdjika.jarvis.tools.Radio.pick(l, t, by)?.name
        assertEquals("AC_DC - Back In Black (320)", pick("Back In Black", "AC/DC"))
        assertEquals("AC_DC - Back In Black (320)", pick("Back in Black AC/DC", ""))
        assertEquals("Thunderstruck (Official Video)", pick("Thunderstruck", "AC/DC"))
        assertEquals("Back to Black", pick("Back to Black", "Amy Winehouse"))
        assertNull(pick("Highway to Hell", "AC/DC"))
        assertNull(pick("Fade to Black", "Metallica"))
        assertNull(pick("Black Betty", "Ram Jam"))
    }

    /** On a table it lies still, whoever walks by. In a car it never does, and a hand on the table is one short jolt. */
    @Test fun lyingStill() {
        val r = java.util.Random(3)
        fun at(n: Int, spread: Double, jolt: Double = 0.0) = List(3) { k -> FloatArray(n) { i -> ((if (k == 2) 9.8 else .1) + r.nextGaussian() * spread + if (k == 2 && i == n / 2) jolt else 0.0).toFloat() } }
        val limit = bg.gerdjika.jarvis.service.Still.LIMIT
        assertTrue(bg.gerdjika.jarvis.service.Still.tremble(at(200, .012)) < limit)
        assertTrue(bg.gerdjika.jarvis.service.Still.tremble(at(200, .15)) > limit)
        assertTrue(bg.gerdjika.jarvis.service.Still.tremble(at(200, .012, 1.4)) > limit)
        assertEquals(0f, bg.gerdjika.jarvis.service.Still.tremble(List(3) { FloatArray(20) { 9.81f } }), 1e-4f)
    }

    /** With a film on the television and a song on the phone it matters which of them is wound. */
    @Test fun theSongAndNotTheFilm() {
        for ((said, what) in listOf(
            "Пусни песента от началото" to "music", "Превърти песента на минута и половина" to "music", "Следващата" to "", "Спри сериала" to "video", "Пусни филма отначало" to "video",
            "Спри музиката" to "music", "Превърти клипа напред" to "video", "Пауза" to "", "Next song" to "music"
        )) assertEquals(said, what, Music.about(said))
    }

    /** Whatever room the home screen gives his board, there is a face for it, and what stands on it is said as people say it. */
    @Test fun theBoardFitsWhereItHangs() {
        val b = bg.gerdjika.jarvis.service.Board
        fun face(w: Int, h: Int) = b.shape(w.toFloat(), h.toFloat())
        for ((size, layout) in listOf(
            (344 to 196) to R.layout.board_wide, (272 to 160) to R.layout.board_wide, (344 to 86) to R.layout.board_strip, (166 to 86) to R.layout.board_strip, (344 to 306) to R.layout.board_tall,
            (166 to 188) to R.layout.board_square, (80 to 86) to R.layout.board_bare, (40 to 40) to R.layout.board_bare, (166 to 306) to R.layout.board_square
        )) assertEquals("$size", layout, face(size.first, size.second).layout)
        assertEquals(listOf(1, 2, 1, 2, 3), listOf(180, 230, 280, 306, 350).map { face(344, it).rows })
        for (w in 40..420 step 20) for (h in 40..500 step 20) face(w, h).orb.let { assertTrue("$w x $h: $it", it in 36..190 && (it <= minOf(w, h) || minOf(w, h) < 100)) }
        val day = java.time.LocalDate.of(2026, 12, 29)
        assertEquals("09:05", b.moment(day.atTime(9, 5), day))
        assertEquals("утре 08:00", b.moment(day.plusDays(1).atTime(8, 0), day))
        assertEquals("днес", b.moment(null, day))
        assertEquals(R.drawable.w_sky_moon, b.skyIcon(0, true))
        assertEquals(R.drawable.w_sky_snow, b.skyIcon(86, false))
        assertEquals(R.drawable.w_sky_storm, b.skyIcon(99, true))
    }
}
