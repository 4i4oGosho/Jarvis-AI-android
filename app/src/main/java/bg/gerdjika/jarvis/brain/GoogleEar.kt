package bg.gerdjika.jarvis.brain

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import bg.gerdjika.jarvis.core.Bus
import bg.gerdjika.jarvis.core.JLog
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Google's own dictation: free and instant, used when Gemini is not listening itself. */
object GoogleEar {
    /** Our own service is registered as a recognizer too, so the real one has to be named explicitly. */
    fun engine(ctx: Context): ComponentName? {
        val l = ctx.packageManager.queryIntentServices(Intent(RecognitionService.SERVICE_INTERFACE), 0)
            .map { ComponentName(it.serviceInfo.packageName, it.serviceInfo.name) }.filter { it.packageName != ctx.packageName }
        return l.firstOrNull { it.packageName == "com.google.android.googlequicksearchbox" }
            ?: l.firstOrNull { it.packageName == "com.google.android.tts" }
            ?: l.firstOrNull { it.packageName == "com.google.android.as" } ?: l.firstOrNull()
    }

    /** Opens its own microphone session; ours must be closed meanwhile. Returns null when nothing was said. */
    suspend fun listen(ctx: Context): String? = withContext(Dispatchers.Main) {
        val c = engine(ctx) ?: return@withContext null.also { JLog.w("ear", "no speech recognizer on this phone") }
        val done = CompletableDeferred<String?>()
        val r = SpeechRecognizer.createSpeechRecognizer(ctx, c)
        r.setRecognitionListener(object : RecognitionListener {
            override fun onResults(b: Bundle?) { done.complete(b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()) }
            override fun onError(e: Int) {
                JLog.i("ear", "error $e")
                done.complete(null)
            }
            override fun onPartialResults(b: Bundle?) {
                b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.takeIf { it.isNotBlank() }?.let { Bus.say(true, it, live = true) }
            }
            override fun onRmsChanged(v: Float) { Bus.level = ((v + 2) / 12f).coerceIn(0f, 1f) }
            override fun onReadyForSpeech(b: Bundle?) = Unit
            override fun onBeginningOfSpeech() = Unit
            override fun onBufferReceived(b: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onEvent(t: Int, b: Bundle?) = Unit
        })
        r.startListening(
            Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "bg-BG")
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, ctx.packageName)
        )
        try {
            withTimeoutOrNull(20_000) { done.await() }
        } finally {
            r.destroy()
            Bus.level = 0f
        }
    }
}
