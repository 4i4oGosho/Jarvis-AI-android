package bg.gerdjika.jarvis.ui

import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.graphics.Region
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.IntState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import bg.gerdjika.jarvis.BuildConfig
import bg.gerdjika.jarvis.audio.Who
import bg.gerdjika.jarvis.core.Bus
import bg.gerdjika.jarvis.core.Card
import bg.gerdjika.jarvis.core.JLog
import bg.gerdjika.jarvis.core.Line
import bg.gerdjika.jarvis.core.Pending
import bg.gerdjika.jarvis.core.Phase
import bg.gerdjika.jarvis.core.Prefs
import bg.gerdjika.jarvis.service.JarvisAccessibility
import bg.gerdjika.jarvis.service.JarvisService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Jarvis as a black bar at the top of the screen while he works above another app. It grows out of the camera, says that he is listening, what he has
 * heard, what he is doing and what he answers, and goes back to where it came from. A touch unfolds it, a push upwards sends it away.
 *
 * When his hands are allowed, the window belongs to them: Android trusts such a window, and a finger beside the bar reaches the app beneath. Without them
 * it is an ordinary floating window, no wider than the bar has to be.
 */
class Island(private val ctx: Context) {
    private val main = Handler(Looper.getMainLooper())
    private val d = ctx.resources.displayMetrics.density
    private var view: View? = null
    private var owner: Owner? = null
    private var wm: WindowManager? = null                                 // whoever has put it there has to take it away
    private var place: WindowManager.LayoutParams? = null
    private var going: Runnable? = null
    private var loose = false                                             // the window is large, and only the black part of it takes a finger
    private var high = 0                                                  // where the clock and the camera end
    private var box = android.graphics.Rect()
    private var waiting = false
    private var sent = false                                              // he has sent it away himself: no tick then
    private var wrong = false                                             // it has not ended well, and there is no tick for that either

    private var up by mutableStateOf(false)
    private var done by mutableStateOf(false)
    private var open by mutableStateOf(false)
    private var since by mutableLongStateOf(0L)
    private var under by mutableIntStateOf(0)                             // so far down reaches a notification that has just dropped in from the top; 0 when there is none

    // ------------------------------------------------------------------ coming and going

    fun show() {
        going?.let(main::removeCallbacks)
        going = null
        done = false
        open = false
        sent = false
        wrong = false
        since = System.currentTimeMillis() - 1500
        if (view != null) {
            up = true
            return
        }
        JarvisAccessibility.self?.let { if (put(it, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)) return }
        if (Settings.canDrawOverlays(ctx)) put(ctx, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
    }

    private fun put(c: Context, type: Int): Boolean {
        val w = c.getSystemService(WindowManager::class.java)
        loose = type == WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY && Build.VERSION.SDK_INT >= 33
        high = runCatching { w.currentWindowMetrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.statusBars() or WindowInsets.Type.displayCutout()).top }.getOrDefault(0)
        val o = Owner().also { it.up() }
        val v = ComposeView(c).apply {
            setViewTreeLifecycleOwner(o)
            setViewTreeSavedStateRegistryOwner(o)
            setViewTreeViewModelStoreOwner(o)
            keepScreenOn = true
            addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) = borders(v)
                override fun onViewDetachedFromWindow(v: View) = Unit
            })
            setContent { JarvisTheme { Bar() } }
        }
        val l = WindowManager.LayoutParams(
            0, 0, type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            fitInsetsTypes = 0
            windowAnimations = 0
            title = "Jarvis bar"
        }
        under = 0
        fit(l, false, w)
        up = false
        return runCatching { w.addView(v, l) }.onSuccess {
            view = v
            owner = o
            wm = w
            place = l
            main.post { if (view === v && !done) up = true }                // it has to be small before it can grow
            mini(Bus.mini.value)
        }.onFailure {
            JLog.w("island", "could not appear", it)
            o.down()
        }.isSuccess
    }

    /** Folded, the window is no higher than it has to be: every point of it is painted anew with every step of the light. The bar sits at the top in the middle whatever its size, so nothing jumps. */
    private fun fit(l: WindowManager.LayoutParams, wide: Boolean, w: WindowManager) {
        val b = w.currentWindowMetrics.bounds
        val top = maxOf(high, under)
        l.width = if (loose || wide) WindowManager.LayoutParams.MATCH_PARENT else min((TIGHT * d).toInt(), b.width())
        l.height = if (wide) min(top + (610 * d).toInt(), b.height() * 9 / 10) else top + (130 * d).toInt()
    }

    private fun later(ms: Long, what: () -> Unit) {
        going = Runnable { going = null; what() }.also { main.postDelayed(it, ms) }
    }

    /** [now]: something else takes its place. Otherwise it says that it is done and goes back into the camera. */
    fun hide(now: Boolean = false) {
        if (view == null) return
        going?.let(main::removeCallbacks)
        going = null
        if (now) return away()
        done = !sent && !wrong && Bus.pending.value == null && Bus.lines.value.any { !it.mine && it.at >= since }
        later(if (done) 1500 else 60) {
            up = false
            borders()
            later(420) { away() }
        }
    }

    private fun away() {
        val v = view ?: return
        view = null
        up = false
        owner?.down()
        owner = null
        runCatching { wm?.removeViewImmediate(v) }
        wm = null
        place = null
        box = android.graphics.Rect()
    }

    private fun dismiss() {
        JLog.i("island", "sent away")
        sent = true
        JarvisService.live?.stopTalking()
    }

    /** His finger is needed on the screen: the bar only tells what he is doing, and lets everything through. */
    fun mini(on: Boolean) {
        val v = view ?: return
        if (loose) return borders()
        val l = place ?: return
        l.flags = if (on) l.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE else l.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        l.alpha = if (on) .8f else 1f                                     // any denser, and Android keeps every touch from the app beneath
        runCatching { wm?.updateViewLayout(v, l) }
    }

    /** Only the black takes a finger; everything beside it belongs to the app beneath. */
    private fun borders(v: View? = view) {
        if (v == null || !loose || Build.VERSION.SDK_INT < 33) return
        runCatching { v.rootSurfaceControl?.setTouchableRegion(if (Bus.mini.value || !up) Region() else Region(box)) }.onFailure { JLog.w("island", "its borders", it) }
    }

    private fun moved(r: androidx.compose.ui.geometry.Rect) {
        val b = android.graphics.Rect(r.left.toInt(), r.top.toInt(), r.right.roundToInt(), r.bottom.roundToInt())
        if (abs(b.left - box.left) < 3 && abs(b.right - box.right) < 3 && abs(b.top - box.top) < 3 && abs(b.bottom - box.bottom) < 3) return
        box = b
        if (waiting) return
        waiting = true
        main.postDelayed({ waiting = false; borders() }, 70)
    }

    // ------------------------------------------------------------------ what is seen

    @Composable
    private fun Bar() {
        val phase by Bus.phase.collectAsState()
        val lines by Bus.lines.collectAsState()
        val note by Bus.note.collectAsState()
        val pending by Bus.pending.collectAsState()
        val card by Bus.card.collectAsState()
        val mini by Bus.mini.collectAsState()
        val shy by Bus.shy.collectAsState()
        SideEffect { if (phase == Phase.ERROR) wrong = true else if (phase == Phase.LISTENING || phase == Phase.THINKING || phase == Phase.SPEAKING) wrong = false }

        val now = lines.filter { it.at >= since }
        val mine = now.lastOrNull { it.mine }
        val his = now.lastOrNull { !it.mine }?.takeIf { mine == null || it.at >= mine.at }
        val sight = card?.takeIf { it !is Card.Tune }                     // of a song one hears enough; its name fits into the bar
        var folded by remember(sight, pending?.id) { mutableStateOf(false) }
        val wide = up && !done && !mini && (open || (sight != null || pending != null) && !folded)
        val fold by rememberUpdatedState<() -> Unit> { open = false; folded = true }

        LaunchedEffect(Unit) {                                             // a message drops in while he is speaking: he moves out of its way, and back when it has gone
            while (loose) {
                if (!mini) {
                    val to = withContext(Dispatchers.Default) { JarvisAccessibility.self?.banner(high) ?: 0 }
                    if (to > 0 && under == 0) JLog.i("island", "something has dropped in as far as $to, and it moves down")
                    under = to
                }
                delay(if (BuildConfig.QA && Prefs.qaCalm) 700 else 260)
            }
        }
        val wasUnder = remember { intArrayOf(0) }
        LaunchedEffect(wide, under) {                                      // the window makes room before the bar unfolds or moves down, and shrinks after it has folded or gone up again
            if (!wide || under < wasUnder[0]) delay(450)
            wasUnder[0] = under
            val v = view ?: return@LaunchedEffect
            val l = place ?: return@LaunchedEffect
            val w = wm ?: return@LaunchedEffect
            val was = l.width to l.height
            fit(l, wide, w)
            if (was != l.width to l.height) runCatching { w.updateViewLayout(v, l) }
        }

        val tint by animateColorAsState(if (done) C.green else C.of(phase), tween(320), label = "tint")
        val grown = animateFloatAsState(if (up) 1f else 0f, if (up) spring(.70f, 300f) else spring(1f, 520f), label = "grown")
        val radius by animateDpAsState(if (wide) 30.dp else 21.dp, tween(260), label = "radius")
        val low = animateIntAsState((under - high).coerceAtLeast(0), spring(.86f, 420f), label = "low")
        val clock = clock()
        val edge = remember { mutableIntStateOf(0) }
        val isWide by rememberUpdatedState(wide)

        Box(Modifier.fillMaxSize().graphicsLayer { alpha = if (shy) 0f else 1f }, contentAlignment = Alignment.TopCenter) {
            Shell(
                grown, high, low, if (wide) 430.dp else 376.dp, radius, wide, edge, ::moved,
                light = { r -> light(phase, done, tint, clock.value, r) }, glow = { r -> glow(phase, tint, clock.value, r) },
                modifier = Modifier
                    .pointerInput(Unit) {
                        var way = 0f
                        detectVerticalDragGestures(
                            onDragStart = { way = 0f },
                            onDragEnd = { if (way < -16.dp.toPx()) { if (isWide) fold() else dismiss() } else if (way > 16.dp.toPx()) open = true }
                        ) { c, by -> way += by; c.consume() }
                    }
                    .clickable(remember { MutableInteractionSource() }, null, enabled = !wide, onClickLabel = "Разгъни", role = Role.Button) { open = true }
            ) {
                AnimatedContent(
                    wide, contentAlignment = Alignment.TopCenter, label = "wide",
                    transitionSpec = { fadeIn(tween(210, 80)) togetherWith fadeOut(tween(90)) using SizeTransform(clip = false) { _, _ -> snap() } }
                ) { w ->
                    if (w) Unfolded(phase, note, tint, clock, mine, his, sight, pending) { fold() }
                    else Folded(steady(Said.of(phase, mine, his, note, done, card)), phase, tint, clock, edge)
                }
            }
        }
    }

    @Composable
    private fun Folded(now: Said, phase: Phase, tint: Color, clock: State<Float>, edge: IntState) = Ends(
        edge,
        left = {
            Crossfade(done, animationSpec = tween(200), label = "tick") { ok ->
                if (ok) Box(Modifier.size(26.dp), contentAlignment = Alignment.Center) { Icon(Ico.CHECK, size = 19.dp, color = C.green, weight = 2.6f) }
                else Ball(tint, 26.dp, clock, phase == Phase.THINKING)
            }
        },
        right = { if (!done) Wave(tint, clock, phase, 21.dp, 16.dp) }
    ) {
        AnimatedContent(
            now, contentKey = { it.key }, contentAlignment = Alignment.CenterStart, label = "words",
            transitionSpec = {
                (fadeIn(tween(180, 50)) + slideInVertically(tween(230)) { it / 3 }) togetherWith (fadeOut(tween(100)) + slideOutVertically(tween(160)) { -it / 3 }) using SizeTransform(clip = false) { _, _ -> snap() }
            }
        ) { Text(it.text, color = if (it.faint) C.dim else C.ink, style = LINE, maxLines = it.lines, overflow = TextOverflow.Ellipsis) }
    }

    @Composable
    private fun Unfolded(phase: Phase, note: String, tint: Color, clock: State<Float>, mine: Line?, his: Line?, card: Card?, pending: Pending?, fold: () -> Unit) {
        val he by Who.shown.collectAsState()
        Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 16.dp)) {
            Row(Modifier.fillMaxWidth().clickable(remember { MutableInteractionSource() }, null, onClickLabel = "Сгъни", role = Role.Button, onClick = fold), verticalAlignment = Alignment.CenterVertically) {
                Ball(tint, 38.dp, clock, phase == Phase.THINKING)
                GapW(11.dp)
                Column(Modifier.weight(1f)) {
                    Text("Джарвис", style = T.title.copy(fontSize = 16.sp, lineHeight = 20.sp), color = C.ink)
                    Text(note.ifEmpty { Said.doing(phase, pending != null) } + (he?.let { " · Вашият глас, $it%" } ?: ""), style = T.small.copy(fontSize = 12.5.sp, lineHeight = 17.sp), color = tint, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Wave(tint, clock, phase, 27.dp, 20.dp)
            }
            if (mine != null) Text("„${mine.text}“", Modifier.padding(top = 12.dp), style = T.small.copy(fontSize = 14.sp), color = C.dim, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (his != null && his.text != pending?.question)
                Text(his.text, Modifier.padding(top = 7.dp), style = T.title.copy(fontWeight = FontWeight.Normal, fontSize = 17.sp, lineHeight = 24.sp), color = C.ink, maxLines = if (card != null) 4 else 8, overflow = TextOverflow.Ellipsis)
            card?.let { Gap(12.dp); CardView(it) }
            pending?.let { Gap(12.dp); Question(it) }
            Gap(14.dp)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Pill("Спри", Modifier.weight(1f), tint = C.red) { dismiss() }
                Pill("Отвори Джарвис", Modifier.weight(1.55f)) {
                    runCatching { ctx.startActivity(Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("page", Page.HOME.name)) }.onFailure { JLog.w("island", "opening the app", it) }
                }
            }
        }
    }

    /** Two words that follow each other too quickly are only a flicker. */
    @Composable
    private fun steady(wish: Said): Said {
        var shown by remember { mutableStateOf(wish) }
        val at = remember { longArrayOf(System.currentTimeMillis()) }
        LaunchedEffect(wish.key) {
            if (wish.key != shown.key) {
                delay(maxOf(shown.least - (System.currentTimeMillis() - at[0]), wish.idle, 0L))
                at[0] = System.currentTimeMillis()
            }
            shown = wish
        }
        return if (wish.key == shown.key) wish else shown
    }
}

/** So wide is the window, in dp, when it takes every finger that lands on it. */
private const val TIGHT = 316

private val LINE = T.body.copy(fontSize = 14.5.sp, lineHeight = 19.sp, fontWeight = FontWeight.Medium)

/** What stands in the bar. [key] is another one when it is something else, and the same when there is only more of it. */
internal data class Said(val key: String, val text: String, val lines: Int = 1, val faint: Boolean = false) {
    /** So long it stays, however fast the next thing comes: what he has said wants to be read. */
    val least get() = if (key.startsWith("mine")) 650L else if (key.startsWith("note")) 550L else 0L
    /** "One moment" says nothing that could not wait a moment itself. */
    val idle get() = if (key == "state ${caption(Phase.THINKING)}") 500L else 0L

    companion object {
        fun state(p: Phase) = if (p == Phase.IDLE || p == Phase.OFF) "Джарвис" else caption(p)

        /** Beneath his name, where the name would only be said twice. */
        fun doing(p: Phase, asks: Boolean) = when {
            asks -> "Чакам отговора Ви"
            p == Phase.SPEAKING -> "Говоря"
            p == Phase.IDLE || p == Phase.OFF -> "Готово"
            else -> caption(p)
        }

        fun of(phase: Phase, mine: Line?, his: Line?, note: String, done: Boolean, card: Card? = null): Said = when {
            done -> Said("done", (card as? Card.Tune)?.title?.takeIf { it.isNotBlank() } ?: his?.text ?: "Готово", 2)
            note.isNotEmpty() && phase != Phase.SPEAKING -> Said("note $note", note)
            his != null -> Said("his ${his.at}", his.text, 3, faint = phase == Phase.LISTENING)          // still there to be read while he waits for the next word
            phase == Phase.LISTENING && mine?.live == true -> Said("mine ${mine.at}", mine.text, 2)
            phase == Phase.THINKING && mine != null -> Said("mine ${mine.at}", "„${mine.text}“", 2, faint = true)
            else -> Said("state ${state(phase)}", state(phase))
        }
    }
}

/** Seconds since he has appeared. Whoever draws reads it, and nothing has to be composed anew for that. */
@Composable
private fun clock(): State<Float> = produceState(0f) {
    var t0 = 0L
    while (true) {
        withInfiniteAnimationFrameNanos { if (t0 == 0L) t0 = it; value = (it - t0) / 1e9f }
        delay(if (BuildConfig.QA && Prefs.qaCalm) 110 else 9)                 // sixty times a second is plenty, also on a screen that could do twice as much; the test phone draws with its processor
    }
}

/**
 * The black shape itself. It wants to be as large as what is in it, but never gets there at once, and it begins and ends as something no larger
 * than the camera. [edge] tells the ends of the bar how far the black reaches at the moment.
 */
@Composable
private fun Shell(
    grown: State<Float>, high: Int, low: State<Int>, limit: Dp, radius: Dp, wide: Boolean, edge: MutableIntState, where: (androidx.compose.ui.geometry.Rect) -> Unit,
    light: DrawScope.(Float) -> Unit, glow: DrawScope.(Float) -> Unit, modifier: Modifier, content: @Composable () -> Unit
) {
    val w = remember { Animatable(0f) }
    val h = remember { Animatable(0f) }
    var wish by remember { mutableStateOf(IntSize.Zero) }
    LaunchedEffect(wish) {
        if (wish == IntSize.Zero) return@LaunchedEffect
        if (w.value == 0f) {
            w.snapTo(wish.width.toFloat())
            h.snapTo(wish.height.toFloat())
        } else {
            launch { w.animateTo(wish.width.toFloat(), spring(.80f, 360f)) }
            h.animateTo(wish.height.toFloat(), spring(.86f, 360f))
        }
    }
    val shape = RoundedCornerShape(radius)
    val black = remember(wide) { if (wide) Brush.verticalGradient(0f to Color.Black, .45f to Color.Black, 1f to Color(0xFF08131F)) else Brush.verticalGradient(listOf(Color.Black, Color.Black)) }
    Layout(
        content,
        Modifier
            .offset {
                val k = grown.value.coerceIn(0f, 1f)
                IntOffset(0, ((high / 2f - SEED.toPx() / 2) * (1 - k) + (high + low.value + 5.dp.toPx()) * k).roundToInt())
            }
            .onGloballyPositioned { where(it.boundsInWindow()) }
            .drawBehind { glow(min(radius.toPx(), size.height / 2)) }
            .clip(shape).background(black)
            .drawWithContent { drawContent(); light(min(radius.toPx(), size.height / 2)) }
            .border(1.dp, C.glassEdge, shape)
            .then(modifier)
    ) { ms, c ->
        val p = ms.map { it.measure(Constraints(maxWidth = min(limit.roundToPx(), (c.maxWidth - 20.dp.roundToPx()).coerceAtLeast(0)), maxHeight = c.maxHeight)) }
        val size = IntSize(p.maxOfOrNull { it.width } ?: 0, p.maxOfOrNull { it.height } ?: 0)
        if (size != wish) wish = size
        val k = grown.value.coerceAtLeast(0f)
        val s = SEED.toPx()
        val ww = (s + ((if (w.value == 0f) size.width.toFloat() else w.value) - s) * k).roundToInt().coerceAtLeast(1)
        val hh = (s + ((if (h.value == 0f) size.height.toFloat() else h.value) - s) * k.coerceAtMost(1f)).roundToInt().coerceAtLeast(1)
        if (edge.intValue != ww) edge.intValue = ww
        layout(ww, hh) {
            for (x in p) x.placeWithLayer((ww - x.width) / 2, if (hh < x.height && !wide) (hh - x.height) / 2 else 0) { alpha = ((k - .5f) / .5f).coerceIn(0f, 1f) }
        }
    }
}

private val SEED = 22.dp

/** The words in the middle, and at each end something that stays at its end while the black grows and shrinks. */
@Composable
private fun Ends(edge: IntState, left: @Composable () -> Unit, right: @Composable () -> Unit, middle: @Composable () -> Unit) = Layout({
    Box(Modifier.background(Color.Black, CircleShape)) { left() }
    Box { middle() }
    Box(Modifier.background(Color.Black, CircleShape)) { right() }
}) { (a, b, c), cons ->
    val from = 7.dp.roundToPx()
    val gap = 9.dp.roundToPx()
    val l = a.measure(Constraints())
    val r = c.measure(Constraints())
    val to = if (r.width == 0) 8.dp.roundToPx() else 14.dp.roundToPx()
    val x = b.measure(Constraints(maxWidth = (cons.maxWidth - from - to - 2 * gap - l.width - r.width).coerceAtLeast(0)))
    val w = from + l.width + gap + x.width + gap + r.width + to
    val h = maxOf(38.dp.roundToPx(), x.height + 18.dp.roundToPx())
    layout(w, h) {
        val lack = (w - edge.intValue) / 2
        x.place(from + l.width + gap, (h - x.height) / 2)
        l.place(from + lack, (h - l.height) / 2, 1f)
        r.place(w - to - r.width - lack, (h - r.height) / 2, 1f)
    }
}

/** The large hologram, seen from afar. */
@Composable
private fun Ball(tint: Color, size: Dp, clock: State<Float>, busy: Boolean) {
    val a = remember { FloatArray(3) }                                    // loudness, angle, and when that was
    Canvas(Modifier.size(size)) {
        val s = clock.value
        val dt = (s - a[2]).coerceIn(0f, .12f)
        a[2] = s
        a[0] += (Bus.level - a[0]) * .3f
        a[1] = (a[1] + dt * if (busy) 260f else 46f) % 3600f
        val m = center
        val r = this.size.minDimension * .42f
        drawCircle(Brush.radialGradient(0f to tint.copy(alpha = .34f + .3f * a[0]), 1f to Color.Transparent, center = m, radius = r * 1.18f), r * 1.18f, m)
        val core = r * (.70f + .30f * a[0] + .035f * sin(s * 2.3f))
        drawCircle(Brush.radialGradient(0f to Color(0xFFF2FCFF), .30f to tint, .62f to tint.copy(alpha = .38f), 1f to tint.copy(alpha = 0f), center = m, radius = core), core, m)
        rotate(a[1], m) {
            drawCircle(Brush.sweepGradient(listOf(tint, tint.copy(alpha = .10f), tint.copy(alpha = .8f), tint.copy(alpha = .06f), tint), m), r * .96f, m, style = Stroke(1.5.dp.toPx()))
        }
        val k = r * .74f
        rotate(-a[1] * .6f, m) { for ((from, len) in listOf(20f to 66f, 150f to 42f, 240f to 74f)) drawArc(tint.copy(alpha = .62f), from, len, false, Offset(m.x - k, m.y - k), Size(k * 2, k * 2), style = Stroke(1.dp.toPx())) }
    }
}

private val hill = floatArrayOf(.55f, .85f, 1f, .80f, .5f)

/** Whoever is speaking can be seen here: he, or Jarvis. While he thinks, a wave goes through it. */
@Composable
private fun Wave(tint: Color, clock: State<Float>, phase: Phase, wide: Dp, high: Dp) {
    val a = remember { FloatArray(hill.size) { .16f } }
    Canvas(Modifier.size(wide, high)) {
        val s = clock.value
        val b = size.width / (hill.size * 2 - 1)
        for (i in hill.indices) {
            val wish = when (phase) {
                Phase.THINKING -> .20f + .34f * (.5f + .5f * sin(s * 5.2f - i * .95f))
                Phase.LISTENING, Phase.SPEAKING -> hill[i] * min(1f, Bus.level * 1.55f) * (.62f + .38f * sin(s * (9f + i * 2.3f) + i * 1.9f))
                else -> .16f
            }
            a[i] += (wish.coerceIn(.16f, 1f) - a[i]) * .38f
            val h = size.height * a[i]
            drawRoundRect(tint, Offset(i * b * 2, (size.height - h) / 2), Size(b, h), CornerRadius(b / 2))
        }
    }
}

private class Edge { val way = Path(); val piece = Path(); val measure = PathMeasure() }
private val rim = Edge()                                                  // there is only one bar, and only one thread that draws it

private fun DrawScope.outline(r: Float, inset: Float) {
    rim.way.reset()
    rim.way.addRoundRect(RoundRect(inset, inset, size.width - inset, size.height - inset, CornerRadius((r - inset).coerceAtLeast(0f))))
}

/** A light that runs along the edge with a tail behind it. The tail is laid down in layers, the longest first, so many of them that nobody sees where one ends. */
private fun DrawScope.comet(at: Float, tail: Float, colour: Color, wide: Float) {
    val len = rim.measure.length
    if (len < 1f) return
    val n = (len * tail / 9.dp.toPx()).toInt().coerceIn(12, 26)
    val each = 1f - .09f.pow(1f / n)
    val head = (at % 1f) * len
    val brush = Stroke(wide, cap = StrokeCap.Round)
    for (i in n downTo 1) {
        val from = head - len * tail * i / n
        rim.piece.reset()
        if (from < 0) {
            rim.measure.getSegment(len + from, len, rim.piece, true)
            if (head > 0) rim.measure.getSegment(0f, head, rim.piece, true)
        } else rim.measure.getSegment(from, head, rim.piece, true)
        drawPath(rim.piece, colour.copy(alpha = colour.alpha * each), style = brush)
    }
}

/** While he listens or thinks a light runs along the edge; while he speaks the whole edge is alight and goes with his voice. */
private fun DrawScope.light(phase: Phase, done: Boolean, tint: Color, s: Float, r: Float) {
    if (size.width < 8 || size.height < 8) return
    when {
        done || phase == Phase.ERROR -> {
            outline(r, .8.dp.toPx())
            drawPath(rim.way, tint.copy(alpha = .6f), style = Stroke(1.5.dp.toPx()))
        }
        phase == Phase.SPEAKING -> {
            val v = min(1f, Bus.level * 1.5f)
            val wide = (1.7f + 1.5f * v).dp.toPx()
            outline(r, wide / 2)
            drawPath(rim.way, tint.copy(alpha = .38f + .42f * v), style = Stroke(wide))
            rim.measure.setPath(rim.way, true)
            val white = Color(0xFFE4F8FF).copy(alpha = .55f + .45f * v)
            comet(s * .26f, .26f, white, wide)
            comet(s * .26f + .5f, .26f, white, wide)
        }
        phase == Phase.LISTENING || phase == Phase.THINKING -> {
            outline(r, .9.dp.toPx())
            rim.measure.setPath(rim.way, true)
            comet(s * if (phase == Phase.THINKING) .5f else .28f, .42f, tint, 1.8.dp.toPx())
        }
    }
}

private val halo = FloatArray(15) { 14f * ((it + 1) / 15f).pow(1.55f) }

/** What falls from it onto the page beneath: a breath of its own colour, and a little more of it with every loud word. */
private fun DrawScope.glow(phase: Phase, tint: Color, s: Float, r: Float) {
    if (size.width < 8 || size.height < 8) return
    val v = if (phase == Phase.SPEAKING || phase == Phase.LISTENING) min(1f, Bus.level * 1.4f) else .12f * sin(s * 2.4f)
    outline(r, 0f)
    for (d in halo) drawPath(rim.way, tint.copy(alpha = .0175f * (.75f + v)), style = Stroke((d * (1f + .35f * v)).dp.toPx() * 2))
}
