package bg.gerdjika.jarvis.ui

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.util.Size
import android.view.OrientationEventListener
import android.view.Surface
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import bg.gerdjika.jarvis.core.Bus
import bg.gerdjika.jarvis.core.JLog
import bg.gerdjika.jarvis.core.Phase
import bg.gerdjika.jarvis.core.Prefs
import bg.gerdjika.jarvis.service.JarvisService
import bg.gerdjika.jarvis.tools.Code
import bg.gerdjika.jarvis.tools.Eye
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.LuminanceSource
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.sin

/**
 * His eyes. Opened for a question it stays open: he goes on asking, and each time what lies in front of the camera at that moment is looked at.
 * Opened for a photo it takes that and goes away again.
 */
class EyeActivity : ComponentActivity() {
    private lateinit var view: PreviewView
    private var provider: ProcessCameraProvider? = null
    private var lens: Camera? = null
    private var shot: ImageCapture? = null
    private var eye: ImageAnalysis? = null
    private val saving get() = intent.getBooleanExtra("save", false)
    private val front = mutableStateOf(false)
    private val zoom = mutableFloatStateOf(1f)
    private val torch = mutableStateOf(false)
    private val dark = mutableStateOf(false)
    private val left = mutableIntStateOf(0)
    private val blink = mutableIntStateOf(0)
    private val focus = mutableStateOf<Offset?>(null)
    private val reader = Executors.newSingleThreadExecutor()
    @Volatile private var want: CompletableDeferred<Eye.Glance?>? = null
    @Volatile private var frames = 0
    @Volatile private var luma = 128f
    @Volatile private var steady = 0
    private val seen = mutableStateOf<Code?>(null)
    @Volatile private var seenAt = 0L
    @Volatile private var readAt = 0L
    private var turn = false
    /** The code that lies in front of it, or did a moment ago. */
    val code: Code? get() = seen.value?.takeIf { System.currentTimeMillis() - seenAt < 6000 }
    private val codes by lazy {
        MultiFormatReader().apply { setHints(mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE, BarcodeFormat.EAN_13, BarcodeFormat.EAN_8, BarcodeFormat.UPC_A, BarcodeFormat.DATA_MATRIX))) }
    }
    @Volatile private var reads = false                                  // the pictures come by themselves; if this phone cannot do that as well, the screen is copied instead

    val isFront get() = front.value

    private val ask = registerForActivityResult(ActivityResultContracts.RequestPermission()) { yes ->
        if (yes) lifecycleScope.launch { begin() } else { Eye.came(this, Eye.Way.DENIED); finishAndRemoveTask() }
    }

    override fun onCreate(b: Bundle?) {
        enableEdgeToEdge(SystemBarStyle.dark(0), SystemBarStyle.dark(0))
        super.onCreate(b)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        front.value = intent.getBooleanExtra("front", false)
        // the screen he came from says goodbye a moment after this one has come
        lifecycleScope.launch { repeatOnLifecycle(Lifecycle.State.STARTED) { while (true) { Bus.screenOpen.value = true; delay(200) } } }
        view = PreviewView(this).apply { scaleType = PreviewView.ScaleType.FILL_CENTER }
        setContent {
            JarvisTheme {
                Eyes(view, saving, front.value, zoom.floatValue, torch.value, dark.value, left.intValue, blink.intValue, focus.value, seen.value,
                    close = { leave() }, flip = { flip() }, light = { light(!torch.value) }, photo = { lifecycleScope.launch { photo() } }, open = { bg.gerdjika.jarvis.tools.Kit.scope.launch { Eye.act("open_code") } }, pinch = { zoomBy(it) }, touch = { focusOn(it) })
            }
        }
        if (saving) lifecycleScope.launch {
            val ok = runCatching {
                start()
                for (i in intent.getIntExtra("countdown", 0) downTo 1) { left.intValue = i; delay(1000) }
                left.intValue = 0
                if (intent.getIntExtra("countdown", 0) < 2) settle()
                photo()
            }.onFailure { JLog.w("eye", "photo", it) }.getOrDefault(false)
            taken?.complete(ok)
            delay(260)
            finishAndRemoveTask()
        } else if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) lifecycleScope.launch { begin() }
        else ask.launch(Manifest.permission.CAMERA)
    }

    private suspend fun begin() {
        val ok = runCatching {
            start()
            settle()
            for (i in 0 until 40) if (reads && frames == 0) delay(100)
            if (reads && frames == 0) error("not a single picture; somebody else may be holding it")
            true
        }.onFailure { JLog.w("eye", "the camera does not open", it) }.getOrDefault(false)
        if (ok) Eye.came(this, Eye.Way.OPEN) else { Eye.came(this, Eye.Way.SHUT); finishAndRemoveTask() }
    }

    private suspend fun start() {
        if (provider == null) {
            val ready = CompletableDeferred<ProcessCameraProvider>()
            val f = ProcessCameraProvider.getInstance(this)
            f.addListener({ runCatching { f.get() }.onSuccess { ready.complete(it) }.onFailure { ready.completeExceptionally(it) } }, ContextCompat.getMainExecutor(this))
            provider = ready.await()
        }
        val cam = provider!!
        fun side(f: Boolean) = if (f) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
        if (!cam.hasCamera(side(front.value))) front.value = !front.value
        val pre = Preview.Builder().build().also { it.surfaceProvider = view.surfaceProvider }
        val shot = ImageCapture.Builder().setCaptureMode(if (saving) ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY else ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY).setJpegQuality(92).build()
        val see = ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setResolutionSelector(ResolutionSelector.Builder().setResolutionStrategy(ResolutionStrategy(Size(1280, 960), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)).build()).build()
        see.setAnalyzer(reader) { im -> im.use { i -> runCatching { look(i) }.onFailure { e -> if (frames % 60 == 1) JLog.w("eye", "a frame", e) } } }
        eye?.clearAnalyzer()
        eye = see
        frames = 0
        steady = 0
        cam.unbindAll()
        lens = try {
            cam.bindToLifecycle(this, side(front.value), pre, shot, see).also { reads = true }
        } catch (e: IllegalArgumentException) {
            JLog.w("eye", "three streams are too many for this camera: ${e.message}")
            reads = false
            cam.unbindAll()
            cam.bindToLifecycle(this, side(front.value), pre, shot)
        }
        this.shot = shot
        torch.value = false
        zoom.floatValue = 1f
    }

    /** Every frame passes here; only one that somebody is waiting for costs anything. */
    private fun look(im: ImageProxy) {
        frames++
        if (frames % 3 == 0) {
            val y = im.planes[0]
            val b = y.buffer
            var s = 0L
            var n = 0
            for (r in 0 until im.height step 48) for (c in 0 until im.width step 48) {
                val at = r * y.rowStride + c * y.pixelStride
                if (at < b.limit()) { s += b.get(at).toInt() and 255; n++ }
            }
            val l = if (n == 0) 128f else s.toFloat() / n
            steady = if (abs(l - luma) < 3f) steady + 1 else 0
            luma = l
            val d = l < 26f && !torch.value
            if (d != dark.value && steady > 2) dark.value = d
        }
        val now = System.currentTimeMillis()
        if (!saving && (want != null || now - readAt > 330)) { readAt = now; read(im) }
        want?.let { w ->
            want = null
            w.complete(runCatching {
                val m = im.toBitmap()
                Eye.Glance(jpeg(m, im.imageInfo.rotationDegrees), luma < 26f)
            }.onFailure { JLog.w("eye", "frame", it) }.getOrNull())
        }
    }

    /** QR codes and barcodes are read right here, without asking anybody. */
    private fun read(im: ImageProxy) {
        val p = im.planes[0]
        if (p.pixelStride != 1) return
        val b = p.buffer.duplicate().apply { rewind() }
        val y = ByteArray(minOf(b.remaining(), p.rowStride * im.height)).also { b.get(it) }
        val rows = minOf(im.height, y.size / p.rowStride)
        val w = minOf(im.width, p.rowStride)
        fun look(s: LuminanceSource) = runCatching { codes.decodeWithState(BinaryBitmap(HybridBinarizer(s))) }.getOrNull().also { codes.reset() }
        // The sensor lies on its side, so the stripes of a barcode lie across for it. A square code does not care; so the two ways take turns, unless he has just asked.
        turn = !turn
        val r = (if (turn || want != null) look(PlanarYUVLuminanceSource(y, p.rowStride, rows, 0, 0, w, rows, false)) else null) ?: if (turn && want == null) null else ByteArray(w * rows).let { t ->
            for (r in 0 until rows) for (c in 0 until w) t[c * rows + rows - 1 - r] = y[r * p.rowStride + c]
            look(PlanarYUVLuminanceSource(t, rows, w, 0, 0, rows, w, false))
        }
        if (r != null && !r.text.isNullOrBlank()) {
            if (seen.value?.text != r.text.trim()) {
                seen.value = Code(r.text.trim(), r.barcodeFormat != BarcodeFormat.QR_CODE && r.barcodeFormat != BarcodeFormat.DATA_MATRIX)
                JLog.i("eye", "a code, ${seen.value?.kind?.name?.lowercase()}")
                runOnUiThread { runCatching { view.performHapticFeedback(android.view.HapticFeedbackConstants.CONTEXT_CLICK) } }
            }
            seenAt = System.currentTimeMillis()
        } else if (seen.value != null && System.currentTimeMillis() - seenAt > 6000) seen.value = null
    }

    /** Light and sharpness find themselves within the first moment. */
    private suspend fun settle() {
        val t = System.currentTimeMillis()
        if (!reads) return delay(1300)
        while (System.currentTimeMillis() - t < 2600 && (frames < 5 || steady < 2 && System.currentTimeMillis() - t < 1300)) delay(40)
        delay(80)
    }

    private fun jpeg(m: Bitmap, turned: Int): ByteArray {
        val most = if (Eye.small) 960f else 1280f
        val k = minOf(1f, most / maxOf(m.width, m.height))
        val b = if (k == 1f && turned == 0) m else Bitmap.createBitmap(m, 0, 0, m.width, m.height, Matrix().apply { postScale(k, k); postRotate(turned.toFloat()) }, true)
        return ByteArrayOutputStream(200_000).also { b.compress(Bitmap.CompressFormat.JPEG, if (Eye.small) 70 else 82, it) }.toByteArray()
    }

    /** What lies in front of it at this moment. */
    suspend fun glance(): Eye.Glance? {
        if (!reads) return withContext(Dispatchers.Main) { view.bitmap }?.let { m -> withContext(Dispatchers.Default) { Eye.Glance(jpeg(m, 0), false) } }
        val w = CompletableDeferred<Eye.Glance?>()
        want = w
        return w.await()
    }

    fun flip(): Boolean {
        val f = !front.value
        if (provider?.hasCamera(if (f) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA) != true) return false
        front.value = f
        lifecycleScope.launch { runCatching { start() }.onFailure { JLog.w("eye", "the other side", it) } }
        return true
    }

    fun light(on: Boolean): Boolean {
        val l = lens ?: return false
        if (!l.cameraInfo.hasFlashUnit()) return false
        l.cameraControl.enableTorch(on)
        torch.value = on
        if (on) dark.value = false
        return true
    }

    fun zoomBy(k: Float): String {
        val z = lens?.cameraInfo?.zoomState?.value
        val x = (zoom.floatValue * k).coerceIn(z?.minZoomRatio ?: 1f, minOf(z?.maxZoomRatio ?: 1f, 12f))
        lens?.cameraControl?.setZoomRatio(x)
        zoom.floatValue = x
        return String.format(Locale.US, "%.1f", x)
    }

    private fun focusOn(p: Offset) {
        val at = view.meteringPointFactory.createPoint(p.x, p.y)
        runCatching { lens?.cameraControl?.startFocusAndMetering(FocusMeteringAction.Builder(at).build()) }
        focus.value = p
        lifecycleScope.launch { delay(900); if (focus.value == p) focus.value = null }
    }

    suspend fun photo(): Boolean {
        val s = shot ?: return false
        val got = CompletableDeferred<Boolean>()
        s.takePicture(ContextCompat.getMainExecutor(this), object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(im: ImageProxy) {
                blink.intValue++
                val buf = im.planes[0].buffer
                val raw = ByteArray(buf.remaining()).also { buf.get(it) }
                val rot = im.imageInfo.rotationDegrees
                im.close()
                lifecycleScope.launch(Dispatchers.IO) { got.complete(runCatching { keep(raw, rot); true }.onFailure { JLog.w("eye", "keeping it", it) }.getOrDefault(false)) }
            }

            override fun onError(e: ImageCaptureException) {
                JLog.w("eye", "camera", e)
                got.complete(false)
            }
        })
        return withTimeoutOrNull(9000) { got.await() } == true
    }

    private fun keep(raw: ByteArray, rot: Int) {
        val src = BitmapFactory.decodeByteArray(raw, 0, raw.size)
        val up = if (rot != 0) Bitmap.createBitmap(src, 0, 0, src.width, src.height, Matrix().apply { postRotate(rot.toFloat()) }, true) else src
        val v = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "Jarvis_${System.currentTimeMillis()}.jpg")
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Jarvis")
        }
        val u = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v) ?: error("no place for it in the gallery")
        contentResolver.openOutputStream(u)?.use { up.compress(Bitmap.CompressFormat.JPEG, 95, it) }
    }

    /** He has pressed the cross: with the camera goes the conversation about it. */
    private fun leave() {
        if (!saving) JarvisService.live?.stopTalking()
        shut()
    }

    fun shut() = runOnUiThread { Eye.left(this); if (!isFinishing) finishAndRemoveTask() }


    /** The screen stays upright, but he may hold the phone on its side; the picture is to be the right way up all the same. */
    private val tilt by lazy {
        object : OrientationEventListener(this) {
            override fun onOrientationChanged(d: Int) {
                if (d == ORIENTATION_UNKNOWN) return                      // it lies flat or looks down on a table
                val r = when (d) { in 50..130 -> Surface.ROTATION_270; in 140..220 -> Surface.ROTATION_180; in 230..310 -> Surface.ROTATION_90; in 0..40, in 320..360 -> Surface.ROTATION_0; else -> return }
                eye?.let { if (it.targetRotation != r) it.targetRotation = r }
                shot?.let { if (it.targetRotation != r) it.targetRotation = r }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        tilt.enable()
    }

    override fun onStop() {
        super.onStop()
        tilt.disable()
        Bus.screenOpen.value = false
        taken?.complete(false)
        if (!isChangingConfigurations && checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) shut()          // he has gone somewhere else; nothing looks on behind his back
    }

    override fun onDestroy() {
        Eye.left(this)
        eye?.clearAnalyzer()
        want?.complete(null)
        reader.shutdown()
        super.onDestroy()
    }

    companion object {
        private var taken: CompletableDeferred<Boolean>? = null

        /** One photo for the gallery, and the camera is gone again. */
        suspend fun shoot(ctx: Context, front: Boolean, countdown: Int): Boolean {
            val r = CompletableDeferred<Boolean>()
            taken = r
            withContext(Dispatchers.Main) {
                runCatching {
                    ctx.startActivity(Intent(ctx, EyeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("front", front).putExtra("save", true).putExtra("countdown", countdown))
                }.onFailure { r.complete(false) }
            }
            return withTimeoutOrNull(20_000L + countdown * 1000L) { r.await() } == true
        }
    }
}

// ---------------------------------------------------------------------- what it looks like

@Composable
private fun Eyes(
    view: PreviewView, saving: Boolean, front: Boolean, zoom: Float, torch: Boolean, dark: Boolean, left: Int, blink: Int, focus: Offset?, code: Code?,
    close: () -> Unit, flip: () -> Unit, light: () -> Unit, photo: () -> Unit, open: () -> Unit, pinch: (Float) -> Unit, touch: (Offset) -> Unit
) {
    val phase by Bus.phase.collectAsState()
    val lines by Bus.lines.collectAsState()
    val note by Bus.note.collectAsState()
    val tint by animateColorAsState(C.of(phase), tween(420), label = "tint")
    val since = remember { System.currentTimeMillis() - 4000 }
    val now = lines.filter { it.at >= since }
    val mine = now.lastOrNull { it.mine }
    val his = now.lastOrNull { !it.mine }?.takeIf { mine == null || it.at >= mine.at }
    var flash by remember { mutableStateOf(0f) }
    LaunchedEffect(blink) { if (blink > 0) { flash = .85f; val t0 = withFrameMillis { it }; while (flash > 0f) flash = .85f - (withFrameMillis { it } - t0) / 260f } }

    BackHandler { close() }
    BoxWithConstraints(Modifier.fillMaxSize().background(C.void).statusBarsPadding().navigationBarsPadding()) {
      val high = minOf((maxWidth - 24.dp) * 4 / 3, maxHeight * if (saving) .8f else .585f)
      Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 14.dp, top = 8.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(7.dp).background(if (saving) C.cyan else C.red, CircleShape))
            GapW(9.dp)
            Hud(if (saving) "Снимка" else if (front) "Очи · предна камера" else "Очи · на живо", color = C.ink)
            Spacer(Modifier.weight(1f))
            Hud(String.format(Locale.US, "%.1f×", zoom).replace('.', ','), color = if (zoom > 1.05f) C.cyan else C.dim)
            GapW(12.dp)
            Round(Ico.CLOSE, "Затвори", size = 42.dp, tint = C.dim, onClick = close)
        }
        Box(
            Modifier.size(high * 3 / 4, high).clip(RoundedCornerShape(26.dp)).background(Color.Black)
                .border(1.dp, tint.copy(alpha = .35f), RoundedCornerShape(26.dp))
                .pointerInput(Unit) { detectTransformGestures { _, _, z, _ -> if (z != 1f) pinch(z) } }
                .pointerInput(Unit) { detectTapGestures { touch(it) } }
        ) {
            AndroidView({ view }, Modifier.fillMaxSize())
            Glass(phase, tint, focus)
            if (code != null) Row(
                Modifier.align(Alignment.BottomCenter).padding(bottom = 16.dp, start = 26.dp, end = 26.dp).glass(RoundedCornerShape(50), strength = 1.4f)
                    .clickable(enabled = code.kind == Code.Kind.LINK || code.kind == Code.Kind.WIFI) { open() }.padding(horizontal = 18.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically
            ) {
                Text(code.label, Modifier.weight(1f, fill = false), style = T.body.copy(fontSize = 15.sp), color = C.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (code.kind == Code.Kind.LINK || code.kind == Code.Kind.WIFI) { GapW(12.dp); Hud(if (code.kind == Code.Kind.LINK) "Отвори" else "Свържи се", color = C.cyan) }
            } else if (dark && !torch) Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 18.dp).glass(RoundedCornerShape(50), tint = C.amber).padding(horizontal = 16.dp, vertical = 8.dp)) { Text("Тъмно е. Кажете „светни“.", style = T.small, color = C.ink) }
            if (left > 0) Text("$left", Modifier.align(Alignment.Center), color = C.ink, style = T.hero.copy(fontSize = 96.sp))
            if (flash > 0f) Box(Modifier.fillMaxSize().background(Color.White.copy(alpha = flash.coerceIn(0f, 1f))))
        }
        if (saving) return@Column
        Column(Modifier.fillMaxWidth().weight(1f).padding(horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            if (mine != null) Text("„${mine.text.trimEnd('.')}“", style = T.small, color = C.dim, textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Gap(5.dp)
            Text(
                his?.text ?: if (phase == Phase.LISTENING) "Питайте каквото искате за това, което виждам." else "", style = T.title.copy(fontWeight = FontWeight.Normal, fontSize = 17.5.sp, lineHeight = 24.sp),
                color = if (his != null) C.ink else C.faint, textAlign = TextAlign.Center, maxLines = 4, overflow = TextOverflow.Ellipsis
            )
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 26.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
            Pulse(tint)
            GapW(12.dp)
            Hud(note.ifEmpty { caption(phase) }, color = tint)
            GapW(12.dp)
            Pulse(tint)
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 46.dp).padding(top = 12.dp, bottom = 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Round(Ico.LIGHT, if (torch) "Изгаси" else "Светни", size = 52.dp, tint = if (torch) C.amber else C.dim, onClick = light)
            Box(Modifier.size(70.dp).border(2.dp, C.cyan.copy(alpha = .55f), CircleShape).padding(8.dp).clip(CircleShape).background(Brush.radialGradient(listOf(Color(0xFFF4FCFF), Color(0xFFB9E9FA))))
                .clickable(role = Role.Button, onClickLabel = "Снимка", onClick = photo).semantics { contentDescription = "Снимка" })
            Round(Ico.FLIP, "Другата камера", size = 52.dp, tint = C.dim, onClick = flip)
        }
      }
    }
}

/** The glass he looks through: corners, a slowly turning sight, and a line that sweeps while he thinks. */
@Composable
private fun Glass(phase: Phase, tint: Color, focus: Offset?) {
    val calm = Prefs.qaCalm
    val t = rememberInfiniteTransition(label = "glass")
    val turn by if (calm) remember { mutableStateOf(12f) } else t.animateFloat(0f, 360f, infiniteRepeatable(tween(28_000, easing = LinearEasing)), label = "turn")
    val sweep by if (calm) remember { mutableStateOf(.4f) } else t.animateFloat(0f, 1f, infiniteRepeatable(tween(1500, easing = LinearEasing), RepeatMode.Reverse), label = "sweep")
    val on by animateFloatAsState(if (phase == Phase.THINKING) 1f else 0f, tween(260), label = "on")
    Canvas(Modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        val m = w * .055f
        val l = w * .085f
        val s = 2.2f * density
        for ((x, dx) in listOf(m to 1f, w - m to -1f)) for ((y, dy) in listOf(m to 1f, h - m to -1f)) {
            drawLine(tint.copy(alpha = .9f), Offset(x, y), Offset(x + dx * l, y), s, StrokeCap.Round)
            drawLine(tint.copy(alpha = .9f), Offset(x, y), Offset(x, y + dy * l), s, StrokeCap.Round)
        }
        val c = Offset(w / 2, h / 2)
        val r = w * .115f
        rotate(turn, c) { for (k in 0..2) drawArc(tint.copy(alpha = .55f), k * 120f, 62f, false, Offset(c.x - r, c.y - r), androidx.compose.ui.geometry.Size(r * 2, r * 2), style = Stroke(1.3f * density, cap = StrokeCap.Round)) }
        rotate(-turn * 1.7f, c) { for (k in 0..35) if (k % 3 != 2) drawLine(tint.copy(alpha = .28f), Offset(c.x, c.y - r * 1.16f), Offset(c.x, c.y - r * 1.24f), 1f * density) }
        drawCircle(tint.copy(alpha = .8f), 1.8f * density, c)
        for (k in 0..14) {                                               // a ruler at the edge, for the look of it
            val y = h * .22f + k * h * .04f
            drawLine(tint.copy(alpha = .30f), Offset(w - m * .55f, y), Offset(w - m * (if (k % 5 == 0) 1.15f else .85f), y), 1f * density)
        }
        if (on > .01f) {
            val y = h * (.06f + .88f * sweep)
            drawRect(Brush.verticalGradient(listOf(Color.Transparent, tint.copy(alpha = .22f * on)), y - h * .16f, y), Offset(0f, y - h * .16f), androidx.compose.ui.geometry.Size(w, h * .16f))
            drawLine(tint.copy(alpha = .9f * on), Offset(0f, y), Offset(w, y), 1.6f * density)
        }
        focus?.let { drawCircle(C.amber, 34f * density, it, style = Stroke(1.6f * density)) }
    }
}

/** Whoever is speaking, as five strokes. */
@Composable
internal fun Pulse(tint: Color, wide: androidx.compose.ui.unit.Dp = 34.dp, high: androidx.compose.ui.unit.Dp = 16.dp) {
    var t by remember { mutableStateOf(0L) }
    var v by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) { while (true) if (Prefs.qaCalm) { delay(400); v = Bus.level } else withFrameMillis { t = it; v += (Bus.level - v) * .3f } }
    Box(Modifier.size(wide, high).drawBehind {
        for (k in 0..4) {
            val x = size.width * (k + .5f) / 5
            val h = size.height * (.12f + .84f * v * (.55f + .45f * abs(sin(t / 90f + k * 1.3f)))) / 2
            drawLine(tint, Offset(x, size.height / 2 - h), Offset(x, size.height / 2 + h), 2.2f * density, StrokeCap.Round)
        }
    })
}
