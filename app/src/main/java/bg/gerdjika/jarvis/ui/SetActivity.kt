package bg.gerdjika.jarvis.ui

import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import bg.gerdjika.jarvis.BuildConfig
import bg.gerdjika.jarvis.core.JLog
import bg.gerdjika.jarvis.core.Prefs
import bg.gerdjika.jarvis.tools.Prompter
import bg.gerdjika.jarvis.tools.Takes
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** For work on set: the whole screen is a clapperboard or a teleprompter, whichever way the phone is turned. */
class SetActivity : ComponentActivity() {
    override fun onCreate(b: Bundle?) {
        enableEdgeToEdge(SystemBarStyle.dark(0), SystemBarStyle.dark(0))
        super.onCreate(b)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.statusBars())             // with the lower bar hidden too, Android covers the slate with a lesson about full screens
        }
        show()
    }

    private fun show() {
        val page = intent?.getStringExtra("page") ?: "SLATE"
        showing = page
        if (page == "SLATE") Takes.load() else Prompter.load()
        window.attributes = window.attributes.apply { screenBrightness = if (page == "SLATE") 1f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE }
        setContent { JarvisTheme { key(page) { Box(Modifier.fillMaxSize().background(C.void)) { if (page == "SLATE") Slate { finish() } else Rolling { finish() } } } } }
    }

    override fun onNewIntent(i: Intent) {
        super.onNewIntent(i)
        intent = i
        show()
    }

    override fun finish() {
        if (BuildConfig.QA) JLog.w("slate", "page closed by " + Throwable().stackTrace.drop(1).take(22).joinToString(" < ") { it.className.substringAfterLast('.') + "." + it.methodName })
        super.finish()
    }

    override fun onStart() {
        super.onStart()
        showing = intent?.getStringExtra("page") ?: "SLATE"
    }

    override fun onStop() {
        super.onStop()
        showing = ""
        Prompter.rolling.value = false
    }

    companion object {
        /** SLATE, PROMPTER or nothing; so that a command knows whether it has to open the page first. */
        @Volatile var showing = ""
            private set
    }
}

// ---------------------------------------------------------------------- the clapperboard

@Composable
private fun Slate(close: () -> Unit) {
    val b by Takes.board.collectAsState()
    val busy by Takes.busy.collectAsState()
    val takes by Takes.list.collectAsState()
    val at by Takes.flash.collectAsState()
    var white by remember { mutableStateOf(false) }
    var shut by remember { mutableStateOf(false) }
    var held by remember { mutableLongStateOf(0L) }                  // the moment of the clap stays readable for a while
    var shelf by remember { mutableStateOf(false) }
    val seen = remember { at }                                       // a clap from before the page was opened is history
    BackHandler(shelf) { shelf = false }
    LaunchedEffect(at) {
        if (at == seen || at == 0L) return@LaunchedEffect
        // what is drawn in this frame reaches the eye about two frames later
        var last = withFrameNanos { it }
        while (true) {
            val t = withFrameNanos { it }
            val step = (t - last).coerceIn(4_000_000L, 40_000_000L)
            last = t
            if (t + 2 * step >= at) break
        }
        white = true
        shut = true
        JLog.i("slate", "flash drawn ${(at - System.nanoTime()) / 1_000_000} ms before the beep")
        held = System.currentTimeMillis()
        delay(90)
        white = false
        delay(1900)
        shut = false
        held = 0L
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth > maxHeight
        Column(Modifier.fillMaxSize().displayCutoutPadding().navigationBarsPadding().padding(horizontal = if (wide) 26.dp else 18.dp, vertical = 14.dp)) {
            Sticks(shut, Modifier.fillMaxWidth().height(if (wide) 74.dp else 104.dp))
            Gap(if (wide) 10.dp else 18.dp)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Title(b.title, Modifier.weight(1f))
                GapW(12.dp)
                Hud(remember { SimpleDateFormat("d MMM yyyy", Locale("bg")).format(Date()) }, color = C.dim)
            }
            Gap(if (wide) 8.dp else 14.dp)
            val figures: @Composable RowScope.() -> Unit = {
                Cell("Сцена", b.scene, Modifier.weight(1f), wide, { Takes.turnScene(-1) }, { Takes.turnScene(1) })
                GapW(12.dp)
                Cell("Дубъл", "${b.take}", Modifier.weight(1f), wide, { Takes.turnTake(-1) }, { Takes.turnTake(1) })
            }
            Row(Modifier.fillMaxWidth().weight(1f), content = figures)
            Gap(if (wide) 8.dp else 14.dp)
            Timecode(held, if (wide) 40 else 44)
            Gap(if (wide) 8.dp else 16.dp)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Round(Ico.CLOSE, "Затвори", size = 54.dp, tint = C.dim, onClick = close)
                Pill(if (busy) "Тишина" else "Клапа", Modifier.weight(1f).height(60.dp), strong = !busy, enabled = !busy) { Takes.clap() }
                Round(Ico.LIST, "Дублите", size = 54.dp, tint = C.dim) { shelf = true }
            }
            if (!wide) takes.lastOrNull()?.let { t ->
                Gap(14.dp)
                Row(Modifier.fillMaxWidth().glass(RoundedCornerShape(18.dp)).padding(start = 16.dp, end = 8.dp, top = 7.dp, bottom = 7.dp), verticalAlignment = Alignment.CenterVertically) { TakeLine(t) }
            }
            Gap(if (wide) 0.dp else 10.dp)
        }
        AnimatedVisibility(shelf, enter = fadeIn(tween(160)), exit = fadeOut(tween(120))) { Shelf(takes) { shelf = false } }
        if (white) Box(Modifier.fillMaxSize().background(Color.White))
    }
}

/** Hours, minutes, seconds and frames at 25 a second; by itself, so that only these figures are drawn anew all the time. */
@Composable
private fun Timecode(held: Long, size: Int) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) withFrameNanos {
            val t = System.currentTimeMillis()
            if (t / 40 != now / 40) now = t
        }
    }
    Text(code(if (held > 0) held else now), Modifier.fillMaxWidth(), style = T.hero.copy(fontFamily = Mono, fontWeight = FontWeight.SemiBold, fontSize = size.sp, lineHeight = 50.sp), color = if (held > 0) C.amber else C.ink, textAlign = TextAlign.Center, maxLines = 1)
}

private fun code(t: Long): String = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(t)) + ":%02d".format(t % 1000 * 25 / 1000)

@Composable
private fun Title(t: String, modifier: Modifier) {
    var v by remember(t) { mutableStateOf(t) }
    var writing by remember { mutableStateOf(false) }              // nothing but a touch may bring the keyboard up over the slate
    val style = T.title.copy(fontSize = 20.sp)
    Box(modifier) {
        if (writing) {
            val f = remember { FocusRequester() }
            BasicTextField(
                v, { v = it.take(40); Takes.set(title = v.trim()) }, Modifier.fillMaxWidth().focusRequester(f), textStyle = style.copy(color = C.ink), cursorBrush = SolidColor(C.cyan), singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { writing = false })
            )
            LaunchedEffect(Unit) { f.requestFocus() }
        } else Text(v.ifEmpty { "Име на проекта" }, Modifier.fillMaxWidth().clickable(remember { MutableInteractionSource() }, null, onClickLabel = "Напиши името") { writing = true }, style = style, color = if (v.isEmpty()) C.faint else C.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun Cell(name: String, value: String, modifier: Modifier, wide: Boolean, less: () -> Unit, more: () -> Unit) = Box(modifier.fillMaxHeight().glass(RoundedCornerShape(24.dp))) {
    Hud(name, Modifier.align(Alignment.TopStart).padding(start = 18.dp, top = 13.dp), C.cyan)
    BoxWithConstraints(Modifier.fillMaxSize().padding(top = 20.dp, bottom = if (wide) 0.dp else 58.dp, start = if (wide) 62.dp else 0.dp, end = if (wide) 62.dp else 0.dp), contentAlignment = Alignment.Center) {
        val s: TextUnit = with(LocalDensity.current) { minOf(maxHeight.toPx() * .74f, maxWidth.toPx() / (value.length.coerceAtLeast(1) * .68f)).coerceAtMost(170.dp.toPx()).toSp() }
        Text(value, style = T.hero.copy(fontWeight = FontWeight.SemiBold, fontSize = s, lineHeight = s), color = C.ink, maxLines = 1)
    }
    if (wide) {
        Round(Ico.MINUS, "$name назад", Modifier.align(Alignment.CenterStart).padding(start = 12.dp), size = 44.dp, tint = C.dim, onClick = less)
        Round(Ico.PLUS, "$name напред", Modifier.align(Alignment.CenterEnd).padding(end = 12.dp), size = 44.dp, tint = C.dim, onClick = more)
    } else Row(Modifier.align(Alignment.BottomCenter).padding(bottom = 13.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Round(Ico.MINUS, "$name назад", size = 46.dp, tint = C.dim, onClick = less)
        Round(Ico.PLUS, "$name напред", size = 46.dp, tint = C.dim, onClick = more)
    }
}

/** The two striped sticks; the upper one falls when he claps. */
@Composable
private fun Sticks(shut: Boolean, modifier: Modifier) {
    val a by animateFloatAsState(if (shut) 0f else -9f, tween(if (shut) 45 else 420), label = "stick")
    Canvas(modifier) {
        val h = size.height * .36f
        val y = size.height - 2 * h - 3.dp.toPx()
        stick(size.height - h, h, 1f)
        rotate(a, Offset(h * .5f, y + h)) { stick(y, h, -1f) }
    }
}

private fun DrawScope.stick(y: Float, h: Float, lean: Float) {
    val r = Path().apply { addRoundRect(RoundRect(0f, y, size.width, y + h, CornerRadius(h * .2f))) }
    clipPath(r) {
        drawRect(Color(0xFF0D1A26), Offset(0f, y), Size(size.width, h))
        val w = h * 1.25f
        var x = -2 * w
        while (x < size.width + 2 * w) {
            val p = Path().apply { moveTo(x, y + h); lineTo(x + w, y + h); lineTo(x + w + lean * h * .8f, y); lineTo(x + lean * h * .8f, y); close() }
            drawPath(p, C.ink)
            x += 2 * w
        }
    }
}

@Composable
private fun RowScope.TakeLine(t: Takes.Take) {
    Column(Modifier.weight(1f)) {
        Text("Сцена ${t.scene}, дубъл ${t.n}", style = T.body.copy(fontSize = 15.sp), color = C.ink, maxLines = 1)
        Text(SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(t.at)) + if (t.note.isEmpty()) "" else ", ${t.note}", style = T.small.copy(fontSize = 12.5.sp), color = C.dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    Verdict(Ico.CHECK, "Добър", t.good == true, C.green) { Takes.mark(t, if (t.good == true) null else true) }
    GapW(8.dp)
    Verdict(Ico.CLOSE, "Не става", t.good == false, C.red) { Takes.mark(t, if (t.good == false) null else false) }
}

@Composable
private fun Verdict(i: Ico, label: String, on: Boolean, tint: Color, click: () -> Unit) = Box(
    Modifier.size(42.dp).clip(RoundedCornerShape(50)).background(if (on) tint else C.glass).clickable(role = Role.Button, onClickLabel = label, onClick = click).semantics { contentDescription = label }, contentAlignment = Alignment.Center
) { Icon(i, size = 18.dp, color = if (on) C.void else C.dim, weight = 2.2f) }

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Shelf(l: List<Takes.Take>, close: () -> Unit) {
    val ctx = LocalContext.current
    var voice by remember { mutableStateOf(Prefs.slateVoice) }
    Column(Modifier.fillMaxSize().background(Color(0xF403060B)).displayCutoutPadding().navigationBarsPadding().padding(top = 8.dp)) {
        TopBar("Дублите", close) {
            if (l.isNotEmpty()) Round(Ico.SEND, "Сподели", size = 44.dp) {
                runCatching { ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, Takes.text()), "Дублите")) }
            }
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 18.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            if (l.isEmpty()) item { Text("Още няма дубли. Всяка клапа се записва тук с часа си, за да я намерите лесно в монтажа.", style = T.body, color = C.dim, modifier = Modifier.padding(8.dp)) }
            items(l.reversed()) { t -> Row(Modifier.fillMaxWidth().glass(RoundedCornerShape(18.dp)).padding(start = 16.dp, end = 8.dp, top = 7.dp, bottom = 7.dp), verticalAlignment = Alignment.CenterVertically) { TakeLine(t) } }
        }
        FlowRow(Modifier.padding(18.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Pill(if (voice) "Джарвис обявява: да" else "Джарвис обявява: не") { voice = !voice; Prefs.slateVoice = voice }
            if (l.isNotEmpty()) Pill("Изчисти", tint = C.red) { Takes.clear(); close() }
        }
    }
}

// ---------------------------------------------------------------------- the teleprompter

@Composable
private fun Rolling(close: () -> Unit) {
    val text by Prompter.text.collectAsState()
    val on by Prompter.rolling.collectAsState()
    val speed by Prompter.speed.collectAsState()
    val size by Prompter.size.collectAsState()
    val mirror by Prompter.mirror.collectAsState()
    val top by Prompter.top.collectAsState()
    var writing by remember { mutableStateOf(text.isEmpty()) }
    var count by remember { mutableIntStateOf(0) }
    val sc = rememberScrollState()
    BackHandler(writing && text.isNotEmpty()) { writing = false }
    if (writing) return Writing(text) { t -> if (t != null) Prompter.put(t); if (t == null && text.isEmpty()) close() else writing = false }

    LaunchedEffect(top) { sc.scrollTo(0) }
    LaunchedEffect(on) {
        if (!on) { count = 0; return@LaunchedEffect }
        if (sc.value == 0) for (n in 3 downTo 1) { count = n; delay(800) }
        count = 0
        var last = withFrameNanos { it }
        while (true) {
            val t = withFrameNanos { it }
            val secs = (t - last) / 1e9f
            last = t
            val whole = Prompter.words(text).coerceAtLeast(1) * 60f / Prompter.speed.value      // how long the whole text takes at this pace
            sc.scrollBy(sc.maxValue / whole * secs)
            if (sc.value >= sc.maxValue) { Prompter.rolling.value = false; break }
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val high = maxHeight
        Box(Modifier.fillMaxSize().graphicsLayer { scaleX = if (mirror) -1f else 1f }.clickable(remember { MutableInteractionSource() }, null) { Prompter.rolling.value = !on }) {
            Column(Modifier.fillMaxSize().verticalScroll(sc).displayCutoutPadding().padding(horizontal = 30.dp)) {
                Spacer(Modifier.height(high * .36f))
                Text(text, style = T.hero.copy(fontWeight = FontWeight.Medium, fontSize = size.sp, lineHeight = (size * 1.34f).sp), color = Color.White)
                Spacer(Modifier.height(high * .64f))
            }
            // the line to read from
            Canvas(Modifier.fillMaxWidth().height(high * .46f)) {
                val y = this.size.height
                val u = 11.dp.toPx()
                for (s in listOf(0f to 1f, this.size.width to -1f)) drawPath(Path().apply { moveTo(s.first, y - u); lineTo(s.first + s.second * u * 1.3f, y); lineTo(s.first, y + u); this.close() }, C.cyan)
            }
        }
        if (count > 0) Text("$count", Modifier.align(Alignment.Center), style = T.hero.copy(fontWeight = FontWeight.Bold, fontSize = 150.sp, lineHeight = 160.sp), color = C.cyan)
        AnimatedVisibility(!on, Modifier.align(Alignment.BottomCenter), enter = fadeIn(tween(180)), exit = fadeOut(tween(180))) {
            Tools(speed, mirror, Prompter.words(text), close) { writing = true }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Tools(speed: Int, mirror: Boolean, words: Int, close: () -> Unit, write: () -> Unit) = Column(
    Modifier.fillMaxWidth().background(androidx.compose.ui.graphics.Brush.verticalGradient(0f to Color.Transparent, .2f to Color(0xE603060B), .42f to Color(0xFC03060B), 1f to C.void)).displayCutoutPadding().navigationBarsPadding().padding(start = 16.dp, end = 16.dp, top = 40.dp, bottom = 18.dp),
    horizontalAlignment = Alignment.CenterHorizontally
) {
    val s = words * 60 / speed
    Text("Докоснете екрана, за да тръгне. $speed думи в минута, ${if (s >= 60) "${s / 60} мин ${s % 60} сек" else "$s сек"}", style = T.small, color = C.dim, textAlign = TextAlign.Center)
    Gap(12.dp)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Round(Ico.CLOSE, "Затвори", size = 48.dp, tint = C.dim, onClick = close)
        Pill("По-бавно") { Prompter.pace(-10) }
        Pill("По-бързо") { Prompter.pace(10) }
        Pill("А−") { Prompter.grow(-4) }
        Pill("А+") { Prompter.grow(4) }
        Pill("Отначало") { Prompter.top.value++ }
        Pill(if (mirror) "Огледално: да" else "Огледално") { Prompter.turn() }
        Pill("Текст", onClick = write)
    }
}

@Composable
private fun ColumnScope.Field(t: String, set: (String) -> Unit) = Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 18.dp).glass().padding(16.dp)) {
    if (t.isEmpty()) Text("Напишете или поставете текста. Или кажете: „Джарвис, напиши ми тридесет секунди за кафене на морето и го пусни на суфльора“.", style = T.body, color = C.faint)
    BasicTextField(t, set, Modifier.fillMaxSize().verticalScroll(rememberScrollState()), textStyle = T.body.copy(fontSize = 18.sp, lineHeight = 26.sp, color = C.ink), cursorBrush = SolidColor(C.cyan))
}

@Composable
private fun Writing(start: String, done: (String?) -> Unit) {
    val ctx = LocalContext.current
    var t by remember { mutableStateOf(start) }
    Column(Modifier.fillMaxSize().displayCutoutPadding().navigationBarsPadding().imePadding().padding(top = 8.dp)) {
        TopBar("Суфльор", { done(null) })
        Field(t) { t = it }
        Row(Modifier.padding(18.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Pill("Постави") { t = (t.trimEnd() + "\n" + clipboard(ctx)).trim() }
            Pill("Готово", Modifier.weight(1f), strong = true, enabled = t.isNotBlank()) { done(t) }
        }
    }
}
