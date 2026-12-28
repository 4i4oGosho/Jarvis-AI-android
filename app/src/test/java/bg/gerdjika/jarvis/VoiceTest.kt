package bg.gerdjika.jarvis

import bg.gerdjika.jarvis.audio.Timbre
import bg.gerdjika.jarvis.audio.Who
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random

/** Cutting speech out of a room, and drawing the line between him and everybody else. */
class VoiceTest {
    private val r = Random(7)
    private fun room(ms: Int, loud: Int) = ShortArray(ms * 16) { (r.nextInt(-loud, loud + 1)).toShort() }
    /** Something with the ups and downs of a word. */
    private fun word(ms: Int, loud: Int, pitch: Int) = ShortArray(ms * 16) { i ->
        val t = i / 16000.0
        (loud * (.35 + .65 * abs(sin(PI * t * 5))) * (sin(2 * PI * pitch * t) + .5 * sin(4 * PI * pitch * t)) / 1.5).toInt().toShort()
    }
    private fun ShortArray.over(o: ShortArray, at: Int) = copyOf().also { a -> for (i in o.indices) if (at * 16 + i < a.size) a[at * 16 + i] = (a[at * 16 + i] + o[i]).toShort() }

    @Test fun theWordIsCutOut() {
        val w = Timbre.word(room(2000, 40).over(word(650, 9000, 130), 1100))
        assertNotNull(w)
        assertTrue("${w!!.ms} ms", w.ms in 520..760)
        assertTrue("${w.pcm.size / 16} ms with its edges", w.pcm.size / 16 in 640..980)
    }

    @Test fun whoeverTalksBeforeItStaysOut() {
        val film = word(1000, 1500, 210)
        val w = Timbre.word(room(2000, 40).over(film, 60).over(word(600, 9000, 130), 1200))!!
        assertTrue("${w.ms} ms", w.ms in 440..760)
    }

    @Test fun aWordInTheMiddleOfAFilmComesMixed() {
        val w = Timbre.word(room(2000, 40).over(word(1300, 7000, 180), 20).over(word(600, 8500, 130), 1340))!!
        assertTrue(w.mixed)
        assertTrue("${w.ms} ms", w.ms <= 920)
        assertTrue(!Timbre.word(room(2000, 40).over(word(650, 9000, 130), 1100))!!.mixed)
    }

    /** In a car the engine is nearly as loud as he is. For a lesson the name is found all the same, and it is known that it was not quiet. */
    @Test fun theNameIsFoundInACar() {
        fun car(ms: Int, loud: Double): ShortArray {
            var a = 0.0
            var b = 0.0
            return ShortArray(ms * 16) { i ->
                a = a * .97 + (r.nextFloat() - .5) * .03
                b = b * .97 + a * .03
                (loud * (b * 160 + .5 * sin(2 * PI * 58 * i / 16000) + .3 * sin(2 * PI * 116 * i / 16000))).toInt().coerceIn(-30000, 30000).toShort()
            }
        }
        fun voice(ms: Int, loud: Int) = ShortArray(ms * 16) { i ->
            val t = i / 16000.0
            (loud * (.35 + .65 * abs(sin(PI * t * 5))) * (1..20).sumOf { sin(2 * PI * 130 * it * t + it) / it.toDouble().coerceAtLeast(3.0) } / 1.6).toInt().toShort()
        }
        val quiet = Timbre.name(room(1700, 40).over(voice(620, 9000), 800))!!
        assertTrue("${quiet.ms} ms", quiet.ms in 480..760 && !quiet.mixed)
        assertTrue("${quiet.over} dB", quiet.over > 25)
        for (k in 1..6) {
            val x = car(1700, 7000.0).over(voice(620, 9000), 800)
            val n = Timbre.name(x)
            assertNotNull("lost in the noise", n)
            assertTrue("$k: ${n!!.ms} ms, mixed ${n.mixed}", n.ms in 420..860 && !n.mixed)
            assertTrue("${n.over} dB", n.over < Timbre.CALM)
        }
        assertTrue(Timbre.word(car(1700, 7000.0).over(voice(620, 9000), 800)).let { it == null || it.mixed || it.ms > 860 })    // which is why the lesson once failed there
        val line = car(7000, 7000.0).over(voice(1500, 9000), 600).over(voice(1700, 8000), 2700).over(voice(1200, 9000), 5200)
        assertTrue("${Timbre.sentence(line)?.ms} ms", (Timbre.sentence(line)?.ms ?: 0) >= Timbre.SENTENCE)
        assertNull(Timbre.sentence(ShortArray(300 * 16)))
    }

    @Test fun thereMayBeNoWord() {
        assertNull(Timbre.word(ShortArray(300 * 16)))
        assertNull(Timbre.word(room(2000, 40).over(word(80, 9000, 130), 1500)))                 // a knock
        assertNull(Timbre.word(room(2000, 40)))                                                 // an empty room is nobody's voice
        assertNull(Timbre.talk(room(3000, 40)))
    }

    @Test fun pausesAreLeftOut() {
        val x = room(5000, 40).over(word(700, 9000, 120), 300).over(word(900, 8000, 125), 2000).over(word(500, 9000, 118), 3900)
        val t = Timbre.talk(x)!!
        assertTrue("${t.ms} ms", t.ms in 1750..2400)
        assertTrue("${t.pcm.size / 16} ms are left", t.pcm.size / 16 in 2100..3100)
        assertTrue(Timbre.talk(room(9000, 40).over(word(8000, 9000, 120), 500))!!.pcm.size <= 72_000)
    }

    @Test fun fromFurtherAwayItIsStillTheSameLength() {
        val x = word(600, 9000, 130)
        for (k in 0..2) Timbre.away(x, k, 3).let { y -> assertEquals(x.size + 1600, y.size); assertTrue(y.maxOf { abs(it.toInt()) } in 2000..32767) }
    }

    @Test fun whatEverybodyHasInCommonIsTakenOff() {
        val all = Timbre.unit(FloatArray(8) { 1f })
        val zero = FloatArray(8)
        val he = Timbre.unit(FloatArray(8) { 1f + if (it == 2) .8f else 0f })
        val she = Timbre.unit(FloatArray(8) { 1f + if (it == 5) .8f else 0f })
        assertTrue(Timbre.dot(he, she) > .9f)
        assertTrue(Timbre.dot(Timbre.own(he, all, zero, 500), Timbre.own(she, all, zero, 500)) < .1f)
        assertTrue(Timbre.dot(Timbre.own(he, zero, all, 2500), Timbre.own(she, zero, all, 2500)) < .1f)
        assertEquals(1f, Timbre.dot(Timbre.own(he, all, zero, 500), Timbre.own(he, all, zero, 500)), 1e-4f)
    }

    /** It starts from what was true for others, rises over the strangers that are heard here, and keeps away from his own calls. */
    @Test fun theLineBetweenHimAndTheOthers() {
        val none = emptyList<Float>()
        assertEquals(.30f, Who.line(none, none, .30f), 1e-4f)
        assertTrue(Who.line(none, List(12) { .16f + it * .005f }, .30f) > .40f)                 // here strangers sound more like him than usual
        assertTrue(Who.line(none, List(12) { .0f }, .30f) < .30f)
        assertTrue(Who.line(List(10) { .42f }, List(12) { .20f }, .30f) <= .3201f)                // but he himself comes first
        assertEquals(.46f, Who.line(List(10) { .85f }, none, .30f), 1e-4f)                        // never beyond a certain point
        assertTrue(Who.line(List(10) { .30f }, List(12) { .25f }, .30f) >= .2399f)
    }

    /** Whoever always sounds the same is told from others more strictly than somebody whose takes differ. */
    @Test fun theLessonDrawsTheFirstLine() {
        fun voice(own: Float, seed: Int) = Random(seed).let { q -> Timbre.unit(FloatArray(64) { i -> (if (i < 32) 1f else 0f) * own + (q.nextFloat() - .5f) }) }
        val even = Who.first(List(5) { voice(1f, it) }, List(5) { k -> List(3) { voice(1f, 10 + k * 3 + it) } })
        val uneven = Who.first(List(5) { voice(.18f, it) }, List(5) { k -> List(3) { voice(.18f, 10 + k * 3 + it) } })
        assertEquals(.42f, even, 1e-4f)
        assertTrue("$uneven", uneven in .27f..<.42f)
        assertEquals(.30f, Who.first(List(2) { voice(1f, it) }, List(2) { emptyList() }), 1e-4f)
    }

    /** What stands in a code on a wall, and what of it the brain may know. */
    @Test fun codes() {
        val link = bg.gerdjika.jarvis.tools.Code("https://www.facecafe.bg/menu?t=4")
        assertEquals(bg.gerdjika.jarvis.tools.Code.Kind.LINK, link.kind)
        assertEquals("facecafe.bg", link.label)
        assertEquals("good.bg@evil.com".substringAfter('@'), bg.gerdjika.jarvis.tools.Code("https://good.bg@evil.com/x").site)            // whose it really is
        val net = bg.gerdjika.jarvis.tools.Code("WIFI:T:WPA;S:Face \\; Cafe;P:se\\:cret\\\\1;H:false;;")
        assertEquals(bg.gerdjika.jarvis.tools.Code.Kind.WIFI, net.kind)
        assertEquals("Face ; Cafe", net.network)
        assertEquals("se:cret\\1", net.password)
        assertTrue(!net.open && "secret" !in net.told && "se:cret" !in net.told && "se:cret" !in net.label)
        assertTrue(bg.gerdjika.jarvis.tools.Code("WIFI:S:Guest;T:nopass;;").open)
        assertEquals(bg.gerdjika.jarvis.tools.Code.Kind.GOODS, bg.gerdjika.jarvis.tools.Code("3800000123456", stripes = true).kind)
        assertEquals(bg.gerdjika.jarvis.tools.Code.Kind.TEXT, bg.gerdjika.jarvis.tools.Code("3800000123456").kind)
    }

    /** As the camera sees it: on its side, not quite evenly lit, with rows longer than the picture. */
    private fun seen(text: String, f: com.google.zxing.BarcodeFormat, w: Int, h: Int, side: Boolean): Triple<ByteArray, Int, Int> {
        val m = com.google.zxing.MultiFormatWriter().encode(text, f, w, h)
        val (pw, ph) = 1280 to 960
        val stride = 1344
        val y = ByteArray(stride * ph) { (170 + (it % stride) / 40 + Random(it).nextInt(8)).toByte() }
        val (cw, ch) = if (side) m.height to m.width else m.width to m.height
        for (j in 0 until ch) for (i in 0 until cw) if (if (side) m.get(j, m.height - 1 - i) else m.get(i, j)) y[((ph - ch) / 2 + j) * stride + (pw - cw) / 2 + i] = (30 + Random(i * j).nextInt(12)).toByte()
        return Triple(y, stride, pw)
    }

    @Test fun codesInThePicture() {
        val r = bg.gerdjika.jarvis.tools.CodeReader()
        for (side in listOf(false, true)) {
            val (y, stride, w) = seen("https://www.facecafe.bg/menu", com.google.zxing.BarcodeFormat.QR_CODE, 420, 420, side)
            assertEquals("facecafe.bg", r.read(y, stride, w, 960, both = true)?.label)
            val (b, _, _) = seen("3800000123450", com.google.zxing.BarcodeFormat.EAN_13, 600, 260, side)
            val c = r.read(b, stride, w, 960, both = true)
            assertEquals("$side", "3800000123450", c?.text)
            assertEquals(bg.gerdjika.jarvis.tools.Code.Kind.GOODS, c?.kind)
            assertTrue(listOf(1, 2).any { r.read(b, stride, w, 960, both = false) != null })                 // one of two looks in a row will do
        }
        assertNull(r.read(ByteArray(1280 * 960) { 120 }, 1280, 1280, 960, both = true))
    }
}
