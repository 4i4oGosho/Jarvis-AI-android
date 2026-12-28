package bg.gerdjika.jarvis.ui

import android.content.Context
import android.graphics.PixelFormat
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import bg.gerdjika.jarvis.audio.Who
import bg.gerdjika.jarvis.core.Bus
import bg.gerdjika.jarvis.core.JLog
import bg.gerdjika.jarvis.core.Pending
import bg.gerdjika.jarvis.core.Phase
import bg.gerdjika.jarvis.service.JarvisService
import bg.gerdjika.jarvis.tools.Kit

/** What a page needs around it to live in a window that belongs to no activity. */
internal class Owner : LifecycleOwner, SavedStateRegistryOwner, ViewModelStoreOwner {
    private val reg = LifecycleRegistry(this)
    private val saved = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = reg
    override val savedStateRegistry: SavedStateRegistry get() = saved.savedStateRegistry
    override val viewModelStore = ViewModelStore()
    fun up() { saved.performRestore(null); reg.currentState = Lifecycle.State.RESUMED }
    fun down() { reg.currentState = Lifecycle.State.DESTROYED; viewModelStore.clear() }
}

/** The floating Jarvis above whatever app is open: a large orb at the bottom. It is there for calls and alarms, and for whoever likes it better than the [Island]. */
class Overlay(private val ctx: Context) {
    private val wm = ctx.getSystemService(WindowManager::class.java)
    private var view: View? = null
    private var owner: Owner? = null
    private var small = false

    private fun params(mini: Boolean): WindowManager.LayoutParams {
        val d = ctx.resources.displayMetrics.density
        val flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or
            (if (mini) WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE else 0)
        return WindowManager.LayoutParams(
            if (mini) (92 * d).toInt() else WindowManager.LayoutParams.MATCH_PARENT,
            if (mini) (92 * d).toInt() else WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, flags, PixelFormat.TRANSLUCENT
        ).apply {
            gravity = if (mini) Gravity.TOP or Gravity.END else Gravity.BOTTOM
            if (mini) { x = (6 * d).toInt(); y = (44 * d).toInt() }
            windowAnimations = android.R.style.Animation_Toast
            title = "Jarvis"
        }
    }

    fun show() {
        if (view != null || !Settings.canDrawOverlays(ctx)) return
        val o = Owner().also { it.up() }
        val v = ComposeView(ctx).apply {
            setViewTreeLifecycleOwner(o)
            setViewTreeSavedStateRegistryOwner(o)
            setViewTreeViewModelStoreOwner(o)
            keepScreenOn = true
            setContent { JarvisTheme { Sheet() } }
        }
        small = Bus.mini.value
        runCatching { wm.addView(v, params(small)) }.onSuccess {
            view = v
            owner = o
        }.onFailure {
            JLog.w("overlay", "could not appear", it)
            o.down()
        }
    }

    fun mini(on: Boolean) {
        val v = view ?: return
        if (small == on) return
        small = on
        runCatching { wm.updateViewLayout(v, params(on)) }
    }

    fun hide() {
        val v = view ?: return
        view = null
        owner?.down()
        owner = null
        runCatching { wm.removeView(v) }
    }

    @Composable
    private fun Sheet() {
        val mini by Bus.mini.collectAsState()
        if (mini) {
            AndroidView({ OrbView(it, opaque = false, centerY = .5f, radius = .27f) }, Modifier.size(92.dp))
        } else Talk(Modifier.navigationBarsPadding(), close = { JarvisService.live?.stopTalking() })
    }
}

fun caption(p: Phase) = when (p) {
    Phase.LISTENING -> "Слушам Ви"
    Phase.THINKING -> "Момент"
    Phase.SPEAKING -> "Джарвис"
    Phase.ERROR -> "Има проблем"
    Phase.OFF -> "Изключен"
    Phase.IDLE -> "На линия"
}

/** What waits for his yes, with both answers beneath it. */
@Composable
internal fun Question(p: Pending) = Column(Modifier.fillMaxWidth().glass(tint = C.amber).padding(14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
    Text(p.detail, color = C.ink, style = T.body.copy(fontSize = 15.sp), textAlign = TextAlign.Center)
    Gap(12.dp)
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Pill("Не", tint = C.dim) { Kit.byHand(p.id, false) }
        Pill("Да, давай", strong = true, tint = C.amber) { Kit.byHand(p.id, true) }
    }
}

/** The conversation as a sheet: orb on top, words beneath, yes and no when he needs an answer. */
@Composable
fun Talk(modifier: Modifier = Modifier, close: () -> Unit) {
    val phase by Bus.phase.collectAsState()
    val lines by Bus.lines.collectAsState()
    val note by Bus.note.collectAsState()
    val pending by Bus.pending.collectAsState()
    val card by Bus.card.collectAsState()
    val he by Who.shown.collectAsState()
    var last by remember { mutableStateOf(0) }
    he?.let { last = it }
    val tint by animateColorAsState(C.of(phase), tween(450), label = "tint")
    val orb = if (card != null) 176.dp else 248.dp                        // steps back when there is something to look at
    var since by remember { mutableStateOf(System.currentTimeMillis() - 1500) }
    LaunchedEffect(Unit) { since = System.currentTimeMillis() - 1500 }
    val now = lines.filter { it.at >= since }
    val mine = now.lastOrNull { it.mine }
    val his = now.lastOrNull { !it.mine }?.takeIf { mine == null || it.at >= mine.at }

    Box(
        modifier.fillMaxWidth().background(Brush.verticalGradient(0f to Color.Transparent, .20f to Color(0x8003060B), .42f to Color(0xE003060B), .65f to Color(0xF503060B), 1f to Color(0xFC03060B))).padding(horizontal = 18.dp)
    ) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Gap(38.dp)                                                    // room for the darkness to fade out before the window ends
            Box(
                Modifier.size(orb).offset(y = 6.dp).drawBehind {
                    // a pool of darkness behind the light, whatever wallpaper or page lies underneath
                    drawCircle(Brush.radialGradient(0f to Color(0xF703060B), .58f to Color(0xE603060B), 1f to Color.Transparent, radius = size.width * .66f), size.width * .66f)
                }
            ) { AndroidView({ OrbView(it, opaque = false, centerY = .5f, radius = .235f) }, Modifier.fillMaxSize()) }
            Hud(note.ifEmpty { caption(phase) }, color = tint)
            AnimatedVisibility(he != null, enter = fadeIn(), exit = fadeOut()) { Hud("Гласът е Ваш · ${last}%", Modifier.padding(top = 3.dp), C.green.copy(alpha = .75f)) }
            Gap(8.dp)
            Column(Modifier.fillMaxWidth().padding(horizontal = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                AnimatedVisibility(mine != null, enter = fadeIn(), exit = fadeOut()) {
                    Text(mine?.text.orEmpty(), color = C.dim, style = T.small, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                if (his != null && his.text != pending?.question) {                   // the card below asks the same
                    Gap(6.dp)
                    Text(his.text, color = C.ink, style = T.title.copy(fontWeight = FontWeight.Normal, lineHeight = 25.sp), textAlign = TextAlign.Center, maxLines = if (card != null) 4 else 7, overflow = TextOverflow.Ellipsis)
                }
            }
            card?.let {
                Gap(14.dp)
                CardView(it)
            }
            pending?.let {
                Gap(14.dp)
                Question(it)
            }
            Gap(14.dp)
            Round(Ico.CLOSE, "Затвори", size = 44.dp, tint = C.dim, onClick = close)
            Gap(14.dp)
        }
    }
}
