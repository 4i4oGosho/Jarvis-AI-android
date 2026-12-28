package bg.gerdjika.jarvis.assist

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import android.speech.RecognitionListener
import android.speech.RecognitionService
import android.speech.SpeechRecognizer
import bg.gerdjika.jarvis.brain.GoogleEar
import bg.gerdjika.jarvis.core.JLog
import bg.gerdjika.jarvis.core.Prefs
import bg.gerdjika.jarvis.service.JarvisService
import bg.gerdjika.jarvis.ui.MainActivity

/**
 * Makes Jarvis the phone's digital assistant. Android keeps this service alive and starts it after every reboot,
 * which is also what allows the microphone to open again without the owner touching anything.
 */
class JarvisInteractionService : VoiceInteractionService() {
    override fun onReady() {
        super.onReady()
        JLog.i("assist", "ready as the default assistant")
        if (Prefs.listening && JarvisService.live?.hearing != true) JarvisService.start(this)
    }

    override fun onLaunchVoiceAssistFromKeyguard() {
        JarvisService.start(this, JarvisService.TALK)
    }
}

class JarvisSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession = Session(this)

    private class Session(ctx: Context) : VoiceInteractionSession(ctx) {
        override fun onCreate() {
            super.onCreate()
            setUiEnabled(false)            // the orb is drawn by our own panel
        }

        override fun onShow(args: Bundle?, flags: Int) {
            super.onShow(args, flags)
            JLog.i("assist", "called by button or gesture")
            // sent away he does not come for a button pressed by accident; the page says so and how to bring him back
            if (!JarvisService.start(context, JarvisService.TALK) && Prefs.off) runCatching { startAssistantActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.onFailure { JLog.w("assist", "opening the page", it) }
            hide()
        }
    }
}

/**
 * Android requires an assistant to bring a speech recognizer and then offers it to every other app on the phone.
 * Ours simply hands the work to Google's, so nothing else stops understanding the owner.
 */
class SpeechProxyService : RecognitionService() {
    private var r: SpeechRecognizer? = null

    override fun onStartListening(i: Intent, cb: Callback) {
        val c = GoogleEar.engine(this)
        if (c == null) {
            runCatching { cb.error(SpeechRecognizer.ERROR_CLIENT) }
            return
        }
        r?.destroy()
        r = SpeechRecognizer.createSpeechRecognizer(this, c).apply {
            setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(b: Bundle?) { runCatching { cb.readyForSpeech(b) } }
                override fun onBeginningOfSpeech() { runCatching { cb.beginningOfSpeech() } }
                override fun onRmsChanged(v: Float) { runCatching { cb.rmsChanged(v) } }
                override fun onBufferReceived(b: ByteArray?) { runCatching { cb.bufferReceived(b) } }
                override fun onEndOfSpeech() { runCatching { cb.endOfSpeech() } }
                override fun onError(e: Int) { runCatching { cb.error(e) } }
                override fun onResults(b: Bundle?) { runCatching { cb.results(b) } }
                override fun onPartialResults(b: Bundle?) { runCatching { cb.partialResults(b) } }
                override fun onEvent(t: Int, b: Bundle?) = Unit
            })
            startListening(i)
        }
    }

    override fun onStopListening(cb: Callback) { r?.stopListening() }
    override fun onCancel(cb: Callback) { r?.cancel() }

    override fun onDestroy() {
        r?.destroy()
        r = null
        super.onDestroy()
    }
}
