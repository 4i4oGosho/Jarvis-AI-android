package bg.gerdjika.jarvis.voice

import android.content.Context
import android.net.ConnectivityManager
import bg.gerdjika.jarvis.BuildConfig
import bg.gerdjika.jarvis.brain.Gemini
import bg.gerdjika.jarvis.core.Bus
import bg.gerdjika.jarvis.core.JLog
import bg.gerdjika.jarvis.core.Prefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

/** The larger, more natural voice (Kokoro, Apache-2.0), fetched once and then used offline. */
object Premium {
    private class Piece(val name: String, val size: Long, val sha: String)

    /**
     * The publisher's full model, stored in half the space (ci/voice.py). The small one offered in the first versions was quicker
     * to fetch, but its shortened numbers make a phone need more than a second for a second of speech, however many cores help.
     */
    private const val HOME = "https://github.com/${BuildConfig.REPO}/releases/download/voice-1/"
    private val model = Piece("kokoro.onnx", 173333506L, "MODEL_SHA")
    private val pieces = listOf(
        model,
        Piece("voices.bin", 5755904L, "a372c67b056ef0b695c375d39b99630d23fb07ad4c8d87aa32a19a62fca523ad"),
        Piece("tokens.txt", 1078L, "4f31c71282d14af4e926cd12462078fe9d20d00c589e63fe2750a8f56d6d7f7b"),
    )
    val megabytes = pieces.sumOf { it.size } / 1_000_000

    /** null - nothing going on, 0..1 - how much has arrived */
    val progress = MutableStateFlow<Float?>(null)
    val message = MutableStateFlow("")

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private fun dir() = Voice.premiumDir()
    private fun old() = File(dir(), "model.int8.onnx")

    /** What there is to speak with, or null. */
    fun file(): File? = File(dir(), model.name).takeIf { it.exists() } ?: old().takeIf { it.exists() }
    val outdated get() = file()?.name == old().name

    /** Goes on while the owner looks at other pages, and speaks up in the new voice when it is ready. */
    fun start(ctx: Context) {
        if (progress.value != null) return
        progress.value = 0f
        scope.launch {
            if (!fetch(ctx.applicationContext)) return@launch
            Prefs.voiceEngine = "premium"
            if (Voice.premium.none { it.id == Prefs.premiumId }) Prefs.premiumId = Voice.premium.first().id
            Voice.refresh()
            Voice.say("At your service, sir. All systems are operational.")
        }
    }

    /** Whoever speaks with the slow model of the first versions gets the quick one by himself, as soon as there is a network that costs nothing. */
    fun renew(ctx: Context) {
        if (progress.value != null || !outdated || Prefs.voiceEngine != "premium") return
        if (ctx.getSystemService(ConnectivityManager::class.java).let { it.activeNetwork == null || it.isActiveNetworkMetered }) return
        progress.value = 0f
        scope.launch {
            JLog.i("premium", "fetching the quicker model")
            if (!fetch(ctx.applicationContext)) return@launch
            while (Bus.panel.value || Voice.isSpeaking) delay(500)
            Voice.refresh()
        }
    }

    private suspend fun fetch(ctx: Context): Boolean = withContext(Dispatchers.IO) {
        val dir = dir().apply { mkdirs() }
        try {
            message.value = ""
            val need = pieces.filter { File(dir, it.name).length() != it.size }
            val all = need.sumOf { it.size }.coerceAtLeast(1)
            if (dir.usableSpace < all + 200_000_000) {
                message.value = "Няма място: гласът иска около $megabytes MB."
                return@withContext false
            }
            var before = 0L
            for (p in need) {
                val part = File(dir, p.name + ".part")
                val md = MessageDigest.getInstance("SHA-256")
                if (part.length() >= p.size) part.delete()
                // what has arrived before the connection broke is not fetched again
                if (part.exists()) part.inputStream().use { i -> val b = ByteArray(1 shl 16); while (true) { val n = i.read(b); if (n < 0) break; md.update(b, 0, n) } }
                var have = part.length()
                val r = Request.Builder().url(HOME + p.name).apply { if (have > 0) header("Range", "bytes=$have-") }.build()
                Gemini.http.newCall(r).execute().use { res ->
                    if (!res.isSuccessful) error("HTTP ${res.code}")
                    if (res.code != 206 && have > 0) { have = 0; md.reset() }
                    FileOutputStream(part, have > 0).use { o ->
                        val i = res.body!!.byteStream()
                        val b = ByteArray(1 shl 16)
                        while (true) {
                            val n = i.read(b)
                            if (n < 0) break
                            md.update(b, 0, n)
                            o.write(b, 0, n)
                            have += n
                            progress.value = ((before + have).toFloat() / all).coerceIn(0f, 1f)
                        }
                    }
                }
                if (have < p.size) error("${p.name} broke off at $have")
                val got = md.digest().joinToString("") { "%02x".format(it) }
                if (got != p.sha) {
                    part.delete()
                    error("${p.name} is damaged")
                }
                val to = File(dir, p.name)
                to.delete()
                if (!part.renameTo(to)) error("${p.name} could not be stored")
                before += p.size
            }
            old().delete()
            JLog.i("premium", "installed")
            true
        } catch (e: Exception) {
            JLog.w("premium", "download", e)
            message.value = "Изтеглянето прекъсна. Натиснете пак и ще продължи оттам, докъдето е стигнало."
            false
        } finally {
            progress.value = null
        }
    }

    fun remove() = dir().deleteRecursively()
}
