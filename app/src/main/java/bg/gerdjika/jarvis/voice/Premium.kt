package bg.gerdjika.jarvis.voice

import android.content.Context
import bg.gerdjika.jarvis.brain.Gemini
import bg.gerdjika.jarvis.core.JLog
import bg.gerdjika.jarvis.core.Prefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.security.MessageDigest

/** The larger, more natural voice (Kokoro, Apache-2.0), fetched once from its publisher and then used offline. */
object Premium {
    private const val URL = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/kokoro-int8-en-v0_19.tar.bz2"
    private val files = mapOf(
        "model.int8.onnx" to "e0530c5031c03c5dc957edfc6d72582c2246e9b4566643ff67eeb03610c11641",
        "voices.bin" to "a372c67b056ef0b695c375d39b99630d23fb07ad4c8d87aa32a19a62fca523ad",
        "tokens.txt" to "4f31c71282d14af4e926cd12462078fe9d20d00c589e63fe2750a8f56d6d7f7b",
    )

    /** null - nothing going on, 0..1 - how much has arrived */
    val progress = MutableStateFlow<Float?>(null)
    val message = MutableStateFlow("")

    private class Counting(i: InputStream, val seen: (Long) -> Unit) : FilterInputStream(i) {
        private var n = 0L
        override fun read(): Int = super.read().also { if (it >= 0) seen(++n) }
        override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also {
            if (it > 0) {
                n += it
                seen(n)
            }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Goes on while the owner looks at other pages, and speaks up in the new voice when it is ready. */
    fun start(ctx: Context) {
        if (progress.value != null) return
        progress.value = 0f
        scope.launch {
            if (!fetch(ctx.applicationContext)) return@launch
            Prefs.voiceEngine = "premium"
            Prefs.premiumId = Voice.premium.first().id
            Voice.refresh()
            Voice.say("At your service, sir. All systems are operational.")
        }
    }

    private suspend fun fetch(ctx: Context): Boolean = withContext(Dispatchers.IO) {
        val dir = Voice.premiumDir()
        val part = File(ctx.cacheDir, "premium.part").apply { deleteRecursively(); mkdirs() }
        try {
            progress.value = 0f
            message.value = ""
            Gemini.http.newCall(Request.Builder().url(URL).build()).execute().use { res ->
                if (!res.isSuccessful) error("HTTP ${res.code}")
                val all = res.body!!.contentLength().coerceAtLeast(1)
                val counted = Counting(res.body!!.byteStream()) { progress.value = (it.toFloat() / all).coerceIn(0f, 1f) }
                TarArchiveInputStream(BZip2CompressorInputStream(counted.buffered(1 shl 17), true)).use { tar ->
                    var left = files.size
                    while (left > 0) {
                        val e = tar.nextEntry ?: break
                        val name = e.name.substringAfterLast('/')
                        val want = files[name] ?: continue
                        val md = MessageDigest.getInstance("SHA-256")
                        File(part, name).outputStream().use { o ->
                            val b = ByteArray(1 shl 16)
                            while (true) {
                                val n = tar.read(b)
                                if (n < 0) break
                                md.update(b, 0, n)
                                o.write(b, 0, n)
                            }
                        }
                        val got = md.digest().joinToString("") { "%02x".format(it) }
                        if (got != want) error("$name is damaged")
                        left--
                    }
                    if (left > 0) error("incomplete archive")
                }
            }
            dir.deleteRecursively()
            if (!part.renameTo(dir)) part.copyRecursively(dir, overwrite = true)
            JLog.i("premium", "installed")
            Voice.hasPremium()
        } catch (e: Exception) {
            JLog.w("premium", "download", e)
            message.value = "Изтеглянето не успя. Проверете Wi-Fi и опитайте пак."
            false
        } finally {
            part.deleteRecursively()
            progress.value = null
        }
    }

    fun remove() = Voice.premiumDir().deleteRecursively()
}
