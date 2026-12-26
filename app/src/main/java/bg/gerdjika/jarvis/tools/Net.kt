package bg.gerdjika.jarvis.tools

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiInfo
import bg.gerdjika.jarvis.brain.Gemini
import bg.gerdjika.jarvis.core.Bus
import bg.gerdjika.jarvis.core.Card
import bg.gerdjika.jarvis.core.JLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody
import okio.BufferedSink
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

/** How fast the internet is, measured the way the well known sites do it: several streams at once, the slow first moments left out. */
object Net {
    private const val HOST = "https://speed.cloudflare.com"

    /** Megabits a second from the bytes that had come after each quarter of a second; what is counted begins when the streams have warmed up. */
    internal fun rate(marks: List<Pair<Long, Long>>): Double {
        if (marks.size < 3) return 0.0
        val from = marks.firstOrNull { it.first >= 1000 } ?: marks.first()
        val to = marks.last()
        val a = if (to.first - from.first >= 700) from else marks.first()
        return if (to.first <= a.first) 0.0 else (to.second - a.second) * 8.0 / 1000 / (to.first - a.first)
    }

    /** Lets [streams] of them run for [ms] and counts. */
    private suspend fun run(streams: Int, ms: Long, limit: Long, one: suspend (AtomicLong) -> Unit): Double = coroutineScope {
        val sum = AtomicLong()
        val t0 = System.currentTimeMillis()
        val jobs = (0 until streams).map { launch(Dispatchers.IO) { while (true) { try { one(sum) } catch (e: CancellationException) { throw e } catch (e: Exception) { delay(200) } } } }
        val marks = ArrayList<Pair<Long, Long>>()
        while (System.currentTimeMillis() - t0 < ms && sum.get() < limit) {
            delay(250)
            marks += System.currentTimeMillis() - t0 to sum.get()
        }
        jobs.forEach { it.cancel() }
        rate(marks)
    }

    private suspend fun ping(): Int? = withContext(Dispatchers.IO) {
        val l = ArrayList<Long>()
        for (i in 0 until 6) runCatching {
            val t = System.nanoTime()
            Gemini.cancellable(Gemini.http.newCall(Request.Builder().url("$HOST/__down?bytes=0").build())) { it.body?.bytes() }
            if (i > 0) l += (System.nanoTime() - t) / 1_000_000                 // the first one also shakes hands
        }
        l.sorted().getOrNull(l.size / 2)?.toInt()
    }

    private class Noise(private val sum: AtomicLong) : RequestBody() {
        private val piece = ByteArray(32 * 1024).also { java.util.Random(7).nextBytes(it) }
        override fun contentType() = "application/octet-stream".toMediaType()
        override fun contentLength() = 6_000_000L
        override fun writeTo(sink: BufferedSink) {
            var left = contentLength()
            while (left > 0) {
                val n = minOf(left, piece.size.toLong()).toInt()
                sink.write(piece, 0, n)
                sink.flush()
                sum.addAndGet(n.toLong())
                left -= n
            }
        }
    }

    private fun nice(x: Double) = if (x >= 10) "%.0f".format(Locale.US, x) else "%.1f".format(Locale.US, x)

    suspend fun test(): Out {
        val cm = Kit.ctx.getSystemService(ConnectivityManager::class.java)
        val nc = cm.getNetworkCapabilities(cm.activeNetwork) ?: return fail("The phone is not connected to anything.")
        val wifi = nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
        val paid = !nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        Kit.tell(if (paid) "A short test, sir, to spare your data." else "Measuring the connection, sir. Ten seconds.")
        val delayMs = withTimeoutOrNull(5000) { ping() } ?: return fail("There is a network, but nothing comes through it.")
        val down = run(if (paid) 3 else 5, if (paid) 3500 else 6000, if (paid) 40_000_000 else 900_000_000) { sum ->
            Gemini.cancellable(Gemini.http.newCall(Request.Builder().url("$HOST/__down?bytes=25000000").build())) { r ->
                if (!r.isSuccessful) error("HTTP ${r.code}")
                val b = ByteArray(32 * 1024)
                val s = r.body!!.byteStream()
                while (true) { val n = s.read(b); if (n < 0) break; sum.addAndGet(n.toLong()) }
            }
        }
        val up = run(3, if (paid) 2500 else 4500, if (paid) 15_000_000 else 400_000_000) { sum ->
            Gemini.cancellable(Gemini.http.newCall(Request.Builder().url("$HOST/__up").post(Noise(sum)).build())) { it.body?.bytes() }
        }
        val mhz = (nc.transportInfo as? WifiInfo)?.frequency ?: 0
        JLog.i("net", "${if (wifi) "wifi $mhz MHz, link ${(nc.transportInfo as? WifiInfo)?.linkSpeed}" else "mobile"}: down ${nice(down)}, up ${nice(up)}, delay $delayMs")
        if (down < .05) return fail("The connection is up, but the measuring server could not be reached.")
        Bus.card.value = Card.Rows("Скорост на интернета", listOf(Card.Row("Сваляне", "${nice(down)} Mbps"), Card.Row("Качване", "${nice(up)} Mbps"), Card.Row("Забавяне", "$delayMs ms"), Card.Row("Мрежа", if (wifi) "Wi-Fi" + (if (mhz > 5900) ", 6 GHz" else if (mhz > 4900) ", 5 GHz" else if (mhz > 0) ", 2.4 GHz" else "") else "Мобилна")))
        val verdict = when { down >= 100 -> "Splendid."; down >= 25 -> "Perfectly respectable."; down >= 8 -> "Adequate, no more."; else -> "I have seen carrier pigeons do better." }
        val hint = if (wifi && down < 25 && mhz in 1..4000) " You are on the slower band of the wifi." else ""
        val line = "${nice(down)} megabits down and ${nice(up)} up, sir, with $delayMs milliseconds of delay. $verdict$hint"
        return ok(
            "Download ${nice(down)} Mbps, upload ${nice(up)} Mbps, delay $delayMs ms, on ${if (wifi) "wifi${if (mhz > 0) " at $mhz MHz" else ""}" else "mobile data"}.",
            if (Kit.tell(line)) "" else line                              // he has already said that he is measuring; this comes after it
        )
    }
}

val netTools = listOf(
    Tool("internet_speed", "Measure how fast the internet connection is right now, wifi or mobile. The only right way to do a speed test; no app or website is needed.", schema()) { Net.test() },
)
