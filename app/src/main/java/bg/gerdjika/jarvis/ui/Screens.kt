package bg.gerdjika.jarvis.ui

import android.Manifest
import android.app.KeyguardManager
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import bg.gerdjika.jarvis.core.Bus
import bg.gerdjika.jarvis.core.JLog
import bg.gerdjika.jarvis.core.Prefs
import bg.gerdjika.jarvis.service.JarvisService
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Jarvis over the lock screen, and what the side button, the tile and the widget open. */
class AssistActivity : ComponentActivity() {
    override fun onCreate(b: Bundle?) {
        enableEdgeToEdge(SystemBarStyle.dark(0), SystemBarStyle.dark(0))
        super.onCreate(b)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        current = this
        setContent {
            JarvisTheme {
                Box(
                    Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color(0x9903060B), .45f to Color(0xCC03060B), 1f to Color(0xF503060B)))
                        .clickable(remember { MutableInteractionSource() }, null) { quit() }
                ) { Talk(Modifier.align(Alignment.BottomCenter).clickable(remember { MutableInteractionSource() }, null) { }.navigationBarsPadding().padding(bottom = 40.dp), close = { quit() }) }
            }
        }
        if (intent?.getStringExtra("from") != "service") call()
        lifecycleScope.launch {
            // leave as soon as the conversation is over
            withTimeoutOrNull(4000) { Bus.panel.first { it } }
            Bus.panel.first { !it }
            delay(900)
            if (!Bus.panel.value) finishAndRemoveTask()
        }
    }

    private fun call() {
        if (Prefs.off || checkSelfPermission(Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {      // the page says what is missing
            startActivity(Intent(this, MainActivity::class.java))
            finish()
        } else JarvisService.start(this, JarvisService.TALK)
    }

    override fun onNewIntent(i: Intent) {
        super.onNewIntent(i)
        if (i.getStringExtra("from") != "service") call()
    }

    private fun quit() {
        JarvisService.live?.stopTalking()
        finishAndRemoveTask()
    }

    /** Has the phone ask for the finger. [answer]: true, false when he waves it away, null when the phone did not even ask. */
    fun unlock(answer: (Boolean?) -> Unit) {
        runOnUiThread {
            runCatching {
                getSystemService(KeyguardManager::class.java).requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
                    override fun onDismissSucceeded() = answer(true)
                    override fun onDismissCancelled() = answer(false)
                    override fun onDismissError() = answer(null)
                })
            }.onFailure { JLog.w("lock", "asking", it); answer(null) }
        }
    }

    /** It is really in front and not behind the lock screen or another app. */
    @Volatile var seen = false
        private set

    override fun onStart() {
        super.onStart()
        seen = true
        Bus.screenOpen.value = true
    }

    override fun onStop() {
        super.onStop()
        seen = false
        Bus.screenOpen.value = false
    }

    override fun onDestroy() {
        if (current === this) current = null
        super.onDestroy()
    }

    companion object {
        @Volatile var current: AssistActivity? = null
            private set
    }
}
