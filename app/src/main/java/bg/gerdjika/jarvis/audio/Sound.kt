package bg.gerdjika.jarvis.audio

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Base64
import bg.gerdjika.jarvis.BuildConfig
import bg.gerdjika.jarvis.core.JLog
import bg.gerdjika.jarvis.core.Prefs
import bg.gerdjika.jarvis.tools.Kit
import org.json.JSONObject
import java.io.ByteArrayOutputStream

/** What he has said, in the shape in which it travels. */
object Sound {
    private const val AAC = "audio/aac"

    /** On the road a second of sound takes a second to send; packed it is a sixth of the size, and nobody hears the difference. At home it goes as it is. */
    internal fun narrow(): Boolean {
        if (BuildConfig.QA) return Prefs.qaNarrow
        val cm = Kit.ctx.getSystemService(ConnectivityManager::class.java)
        return cm.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true
    }

    /** One part of a request. */
    fun part(pcm: ShortArray, asItIs: Boolean = false): JSONObject {
        val packed = if (asItIs || Prefs.wavOnly || !narrow()) null else runCatching {
            val out = ByteArrayOutputStream(pcm.size / 4)
            Aac(out).run { feed(pcm); feed(ShortArray(2048)); close() }                      // the encoder keeps the last breath to itself unless something follows
            out.toByteArray().takeIf { it.size > pcm.size / 40 }
        }.onFailure { JLog.w("mic", "packing", it) }.getOrNull()
        val b = packed ?: Mic.wav(pcm)
        return JSONObject().put("inlineData", JSONObject().put("mimeType", if (packed != null) AAC else "audio/wav").put("data", Base64.encodeToString(b, Base64.NO_WRAP)))
    }

    fun isPacked(part: JSONObject) = part.optJSONObject("inlineData")?.optString("mimeType") == AAC
}
