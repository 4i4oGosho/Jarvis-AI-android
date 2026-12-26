package bg.gerdjika.jarvis.ui

import android.Manifest
import android.app.KeyguardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import bg.gerdjika.jarvis.core.Bus
import bg.gerdjika.jarvis.core.JLog
import bg.gerdjika.jarvis.service.JarvisService
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream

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
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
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

/** Looks through the camera for a second and hands the picture back. */
class EyeActivity : ComponentActivity() {
    override fun onCreate(b: Bundle?) {
        enableEdgeToEdge(SystemBarStyle.dark(0), SystemBarStyle.dark(0))
        super.onCreate(b)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val front = intent.getBooleanExtra("front", false)
        val wait = intent.getIntExtra("countdown", 0)
        val save = intent.getBooleanExtra("save", false)
        val view = PreviewView(this).apply { scaleType = PreviewView.ScaleType.FILL_CENTER }
        val left = mutableIntStateOf(wait)
        setContent {
            JarvisTheme {
                Box(Modifier.fillMaxSize().background(C.void)) {
                    AndroidView({ view }, Modifier.fillMaxSize())
                    Box(Modifier.fillMaxSize().padding(26.dp).statusBarsPadding().navigationBarsPadding().border(1.dp, C.cyan.copy(alpha = .5f), RoundedCornerShape(28.dp)))
                    Hud("Jarvis гледа", Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 42.dp), C.cyan)
                    if (left.intValue > 0) Text("${left.intValue}", Modifier.align(Alignment.Center), color = C.ink, style = T.hero.copy(fontSize = 96.sp))
                }
            }
        }
        lifecycleScope.launch {
            val jpg = runCatching { capture(view, front, wait, save) { left.intValue = it } }.onFailure { JLog.w("eye", "capture", it) }.getOrNull()
            result?.complete(jpg)
            finishAndRemoveTask()
        }
    }

    private suspend fun capture(view: PreviewView, front: Boolean, wait: Int, save: Boolean, tick: (Int) -> Unit): ByteArray? {
        val ready = CompletableDeferred<ProcessCameraProvider>()
        val f = ProcessCameraProvider.getInstance(this)
        f.addListener({ runCatching { f.get() }.onSuccess { ready.complete(it) }.onFailure { ready.completeExceptionally(it) } }, ContextCompat.getMainExecutor(this))
        val cam = ready.await()
        val pre = Preview.Builder().build().also { it.surfaceProvider = view.surfaceProvider }
        val shot = ImageCapture.Builder().setCaptureMode(if (save) ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY else ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY).setJpegQuality(92).build()
        var sel = if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
        if (!cam.hasCamera(sel)) sel = if (front) CameraSelector.DEFAULT_BACK_CAMERA else CameraSelector.DEFAULT_FRONT_CAMERA
        cam.unbindAll()
        cam.bindToLifecycle(this, sel, pre, shot)
        for (i in wait downTo 1) {
            tick(i)
            delay(1000)
        }
        tick(0)
        if (wait < 2) delay(1300)                         // exposure and focus settle
        val got = CompletableDeferred<ByteArray?>()
        shot.takePicture(ContextCompat.getMainExecutor(this), object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(im: ImageProxy) {
                val buf = im.planes[0].buffer
                val raw = ByteArray(buf.remaining()).also { buf.get(it) }
                val rot = im.imageInfo.rotationDegrees
                im.close()
                lifecycleScope.launch(Dispatchers.Default) { got.complete(runCatching { finishPicture(raw, rot, save) }.getOrNull()) }
            }

            override fun onError(e: ImageCaptureException) {
                JLog.w("eye", "camera", e)
                got.complete(null)
            }
        })
        return withTimeoutOrNull(9000) { got.await() }
    }

    private suspend fun finishPicture(raw: ByteArray, rot: Int, save: Boolean): ByteArray = withContext(Dispatchers.IO) {
        val src = BitmapFactory.decodeByteArray(raw, 0, raw.size)
        val up = if (rot != 0) Bitmap.createBitmap(src, 0, 0, src.width, src.height, Matrix().apply { postRotate(rot.toFloat()) }, true) else src
        if (save) {
            val v = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "Jarvis_${System.currentTimeMillis()}.jpg")
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Jarvis")
            }
            contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v)?.let { u -> contentResolver.openOutputStream(u)?.use { up.compress(Bitmap.CompressFormat.JPEG, 95, it) } }
        }
        val k = 1280f / maxOf(up.width, up.height)
        val s = if (k < 1) Bitmap.createScaledBitmap(up, (up.width * k).toInt(), (up.height * k).toInt(), true) else up
        ByteArrayOutputStream().also { s.compress(Bitmap.CompressFormat.JPEG, 84, it) }.toByteArray()
    }

    override fun onStart() {
        super.onStart()
        Bus.screenOpen.value = true
    }

    override fun onStop() {
        super.onStop()
        Bus.screenOpen.value = false
        result?.complete(null)
    }

    companion object {
        private var result: CompletableDeferred<ByteArray?>? = null

        suspend fun look(ctx: Context, front: Boolean, save: Boolean, countdown: Int): ByteArray? {
            val r = CompletableDeferred<ByteArray?>()
            result = r
            withContext(Dispatchers.Main) {
                runCatching {
                    ctx.startActivity(
                        Intent(ctx, EyeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("front", front).putExtra("save", save).putExtra("countdown", countdown)
                    )
                }.onFailure { r.complete(null) }
            }
            return withTimeoutOrNull(20_000L + countdown * 1000L) { r.await() }
        }
    }
}
