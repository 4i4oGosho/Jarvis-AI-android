package bg.gerdjika.jarvis.voice

import android.content.Context
import bg.gerdjika.jarvis.BuildConfig
import bg.gerdjika.jarvis.brain.Gemini
import bg.gerdjika.jarvis.core.JLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.util.zip.ZipInputStream

/** The larger, more natural voice (Kokoro, Apache-2.0). Fetched once on request, then works offline. */
object Premium {
    /** null - nothing going on, 0..1 - downloading, 2 - unpacking */
    val progress = MutableStateFlow<Float?>(null)
    val message = MutableStateFlow("")

    suspend fun fetch(ctx: Context): Boolean = withContext(Dispatchers.IO) {
        val zip = File(ctx.cacheDir, "kokoro.zip")
        try {
            progress.value = 0f
            message.value = ""
            val r = Request.Builder().url("https://github.com/${BuildConfig.REPO}/releases/download/voices/kokoro-en.zip").build()
            Gemini.http.newCall(r).execute().use { res ->
                if (!res.isSuccessful) error("HTTP ${res.code}")
                val all = res.body!!.contentLength().coerceAtLeast(1)
                var got = 0L
                res.body!!.byteStream().use { i ->
                    zip.outputStream().use { o ->
                        val b = ByteArray(1 shl 16)
                        while (true) {
                            val n = i.read(b)
                            if (n < 0) break
                            o.write(b, 0, n)
                            got += n
                            progress.value = (got.toFloat() / all).coerceIn(0f, 1f)
                        }
                    }
                }
            }
            progress.value = 2f
            val dir = Voice.premiumDir()
            dir.deleteRecursively()
            dir.mkdirs()
            ZipInputStream(zip.inputStream().buffered()).use { z ->
                while (true) {
                    val e = z.nextEntry ?: break
                    val f = File(dir, File(e.name).name)               // flat archive; never outside our folder
                    if (!e.isDirectory) f.outputStream().use { z.copyTo(it) }
                }
            }
            Voice.hasPremium().also { if (!it) error("incomplete archive") }
        } catch (e: Exception) {
            JLog.w("premium", "download", e)
            message.value = "Изтеглянето не успя. Проверете Wi-Fi и опитайте пак."
            false
        } finally {
            zip.delete()
            progress.value = null
        }
    }

    fun remove() = Voice.premiumDir().deleteRecursively()
}
