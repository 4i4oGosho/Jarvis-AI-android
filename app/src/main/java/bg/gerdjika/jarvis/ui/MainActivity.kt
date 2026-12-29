package bg.gerdjika.jarvis.ui

import android.content.ClipboardManager
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import bg.gerdjika.jarvis.BuildConfig
import bg.gerdjika.jarvis.core.Bus
import bg.gerdjika.jarvis.core.Diary
import bg.gerdjika.jarvis.core.JLog
import bg.gerdjika.jarvis.core.Line
import bg.gerdjika.jarvis.core.Phase
import bg.gerdjika.jarvis.core.Prefs
import bg.gerdjika.jarvis.core.Vault
import bg.gerdjika.jarvis.service.JarvisService
import bg.gerdjika.jarvis.tools.Apps
import bg.gerdjika.jarvis.tools.Kit
import bg.gerdjika.jarvis.tools.PhoneTools
import bg.gerdjika.jarvis.tools.Recorder
import bg.gerdjika.jarvis.tools.World
import bg.gerdjika.jarvis.voice.Voice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : ComponentActivity() {
    private val resumes = mutableIntStateOf(0)

    override fun onCreate(b: Bundle?) {
        enableEdgeToEdge(SystemBarStyle.dark(0), SystemBarStyle.dark(0))
        super.onCreate(b)
        if (!Prefs.off) Voice.prepare()                                  // somebody who has been sent away need not clear his throat
        show()
    }

    private fun show() = setContent { JarvisTheme { androidx.compose.runtime.key(intent) { Root(resumes.intValue, intent?.getStringExtra("page"), intent?.getStringExtra("note"), intent?.getBooleanExtra("write", false) == true) } } }

    /** A notification may ask for one particular page while the app is already open. */
    override fun onNewIntent(i: Intent) {
        super.onNewIntent(i)
        if (!i.hasExtra("page")) return
        intent = i
        show()
    }

    override fun onResume() {
        super.onResume()
        resumes.intValue++
        // the microphone may only be opened from a visible screen, so every visit is a chance to bring him back
        if (JarvisService.live?.hearing != true) JarvisService.start(this) else JarvisService.live?.applyListening()
        Voice.stir()                                                     // whoever opens this screen is about to ask for something
    }

    override fun onStart() {
        super.onStart()
        Bus.screenOpen.value = true
        Bus.inApp.value = true
    }

    override fun onStop() {
        super.onStop()
        Bus.screenOpen.value = false
        Bus.inApp.value = false
    }
}

enum class Page { HOME, SETUP, SETTINGS, TEACH, CLAPS, BOARD, GUIDE, NOTES, TV, NEWS }

@Composable
fun Root(resumes: Int, start: String?, opened: String? = null, write: Boolean = false) {
    val ctx = LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var page by rememberSaveable { mutableStateOf(if (start != null) Page.valueOf(start) else if (!Prefs.setupSeen) Page.SETUP else Page.HOME) }
    BackHandler(page != Page.HOME) { page = if (page == Page.TEACH || page == Page.CLAPS || page == Page.BOARD) Page.SETTINGS else Page.HOME }
    BoxWithConstraints(Modifier.fillMaxSize().background(C.void)) {
        val narrow = maxHeight < 680.dp
        val card by Bus.card.collectAsState()
        AndroidView({ OrbView(it, opaque = true, centerY = if (narrow) .63f else .615f, radius = if (narrow) .23f else .262f) }, Modifier.fillMaxSize(), update = {
            it.covered = page != Page.HOME
            if (card != null) it.moveTo(if (narrow) .74f else .735f, .165f) else it.moveTo(if (narrow) .63f else .615f, if (narrow) .23f else .262f)
        })
        AnimatedContent(page, transitionSpec = { (fadeIn(tween(260)) + slideInVertically(tween(320)) { it / 18 }) togetherWith fadeOut(tween(160)) }, label = "page") { p ->
            when (p) {
                Page.HOME -> Home(resumes, write) { page = it }
                Page.SETUP -> Setup(resumes, first = !Prefs.setupSeen, go = { page = it }) {
                    if (!Prefs.setupSeen) scope.launch { Voice.say("Jarvis is online, sir. Simply say my name.") }
                    Prefs.setupSeen = true
                    page = Page.HOME
                }
                Page.SETTINGS -> SettingsPage(resumes, go = { page = it })
                Page.TEACH -> Teach { page = Page.SETTINGS }
                Page.CLAPS -> ClapPage({ page = it }) { page = Page.SETTINGS }
                Page.BOARD -> BoardPage({ page = it }) { page = Page.SETTINGS }
                Page.GUIDE -> Guide({ page = it }) { page = Page.HOME }
                Page.NOTES -> Notes(opened) { page = Page.HOME }
                Page.TV -> Television { page = Page.HOME }
                Page.NEWS -> NewsPage(resumes) { page = it }
            }
        }
    }
    LaunchedEffect(page, resumes) { Bus.screenOpen.value = page == Page.HOME || page == Page.TEACH || page == Page.CLAPS }      // elsewhere the answers appear in the floating panel
    LaunchedEffect(Unit) { Updates.check(ctx) }
}

@Composable
private fun Home(resumes: Int, write: Boolean, go: (Page) -> Unit) {
    val ctx = LocalContext.current
    val phase by Bus.phase.collectAsState()
    val lines by Bus.lines.collectAsState()
    val note by Bus.note.collectAsState()
    val pending by Bus.pending.collectAsState()
    val panel by Bus.panel.collectAsState()
    val update by Updates.found.collectAsState()
    val card by Bus.card.collectAsState()
    val tape by Recorder.tape.collectAsState()
    var typing by remember { mutableStateOf(write) }
    var history by remember { mutableStateOf(false) }
    val missing = remember(resumes) { Steps.missing(ctx) }
    val up by Bus.serviceUp.collectAsState()
    val off = remember(resumes, up) { Prefs.off }                                                    // sent away with the red button
    val now = lines.filter { it.at > System.currentTimeMillis() - 15 * 60_000 }                       // yesterday's words belong on their own page
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var fell by remember { mutableStateOf(System.currentTimeMillis() - Prefs.fellAt < 24 * 3600_000L) }
    val tint by animateColorAsState(C.of(phase), tween(500), label = "tint")
    val keyboard = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    BackHandler(history) { history = false }
    BackHandler(card != null && !history) { Bus.card.value = null }
    LaunchedEffect(card) {
        if (card == null) return@LaunchedEffect
        delay(180_000)                                                   // yesterday's weather is of no use to anybody
        Bus.card.value = null
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
            Row(Modifier.fillMaxWidth().padding(start = 22.dp, end = 14.dp, top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(7.dp).background(tint, CircleShape))
                GapW(10.dp)
                Text("J.A.R.V.I.S.", style = T.hud.copy(fontFamily = Exo, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, letterSpacing = 3.2.sp), color = C.ink)
                Spacer(Modifier.weight(1f))
                Round(Ico.SPARK, "Какво умее", size = 44.dp, tint = C.dim) { go(Page.GUIDE) }
                GapW(9.dp)
                Round(Ico.GEAR, "Настройки", size = 44.dp, tint = C.dim) { go(Page.SETTINGS) }
            }
            if (!keyboard) Telemetry(resumes)
            Spacer(Modifier.weight(1f))

            // what is going on
            if (!keyboard) Column(Modifier.fillMaxWidth().padding(horizontal = 26.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                val head = when {
                    off -> "Джарвис е спрян"
                    note.isNotEmpty() -> note
                    phase == Phase.IDLE -> "Кажете „Джарвис“"
                    phase == Phase.OFF && missing.any { it.key == "mic" } -> "Нужен е микрофон"
                    phase == Phase.OFF -> "Докоснете, за да говорите"
                    else -> caption(phase)
                }
                AnimatedContent(head, transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(120)) }, label = "head") {
                    Text(it, style = T.hero, color = if (phase == Phase.IDLE || phase == Phase.OFF) C.ink else tint, textAlign = TextAlign.Center)
                }
            }
            Gap(12.dp)

            Words(now, Modifier.padding(horizontal = 24.dp).heightIn(max = if (keyboard) 180.dp else if (card != null) 112.dp else 210.dp)) { history = true }
            if (!keyboard) AnimatedVisibility(card != null, enter = fadeIn(tween(260)) + slideInVertically(tween(320)) { it / 6 }, exit = fadeOut(tween(140))) {
                var kept by remember { mutableStateOf(card) }
                if (card != null) kept = card
                kept?.let { CardView(it, Modifier.padding(horizontal = 20.dp).padding(top = 12.dp)) }
            }

            tape?.let { Taping(it.title, it.since) }
            pending?.let { p -> Ask(p.id, p.detail) }
            AnimatedVisibility(now.isEmpty() && !typing && pending == null && !off, enter = fadeIn(), exit = fadeOut()) { Ideas(missing.isEmpty()) }
            if (!typing && off) Banner("Не слуша, не говори и не тръгва сам", "Пусни го", C.cyan) { if (!JarvisService.back(ctx)) go(Page.SETUP) }
            else if (!typing && !panel) {
                update?.let { u -> Banner("Има нова версия ${u.name}", "Изтегли", C.cyan) { Apps.view(u.url) } }
                    ?: if (fell) Banner("Преди малко се затворих заради моя грешка. Дневникът ще покаже каква.", "Изпрати", C.amber) {
                        Prefs.fellAt = 0
                        fell = false
                        scope.launch(Dispatchers.IO) { runCatching { Diary.share(ctx) }.onFailure { JLog.w("diary", "not handed over", it) } }
                    } else if (missing.isNotEmpty()) Banner(if (missing.size == 1) "Остава една настройка: ${missing[0].title.lowercase()}" else "Остават ${missing.size} настройки, за да може всичко", "Довърши", C.amber) { go(Page.SETUP) } else if (Prefs.newsSeen < NEWS) Banner("Ново: уиджет за началния екран", "Виж", C.cyan) { go(Page.NEWS) } else Unit
            }

            Gap(10.dp)
            if (typing) Composer(if (write) "Напишете, отговарям писмено" else "Напишете на Джарвис", onClose = { typing = false }) { t ->
                JarvisService.call(ctx, JarvisService.TEXT) { putExtra("text", t).putExtra("mute", write) }
            } else Row(Modifier.fillMaxWidth().padding(start = 34.dp, end = 34.dp, bottom = 18.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Round(Ico.KEYS, "Напишете", size = 52.dp, tint = C.dim) { typing = true }
                TalkButton(phase, tint, off) {
                    val s = JarvisService.live
                    if (Prefs.off) { if (!JarvisService.back(ctx)) go(Page.SETUP) } else if (s != null) s.poke() else if (!JarvisService.start(ctx, JarvisService.TALK)) go(Page.SETUP)
                }
                Round(Ico.LIST, "Разговорът", size = 52.dp, tint = C.dim) { history = true }
            }
        }
        AnimatedVisibility(history, enter = fadeIn(tween(200)) + slideInVertically { it / 10 }, exit = fadeOut(tween(160)) + slideOutVertically { it / 10 }) { History(lines) { history = false } }
    }
}

/** Real numbers from the phone, set like instrument readouts on both sides of the orb. */
@Composable
private fun Telemetry(resumes: Int) {
    var bat by remember { mutableStateOf(PhoneTools.battery()) }
    var sky by remember { mutableStateOf<JSONObject?>(null) }
    var day by remember { mutableStateOf("") }
    var net by remember { mutableStateOf("") }
    val voice by Bus.voiceReady.collectAsState()
    LaunchedEffect(resumes) {
        while (true) {
            bat = PhoneTools.battery()
            net = PhoneTools.network()
            day = SimpleDateFormat("EEE d MMM", Locale("bg")).format(Date())
            delay(20_000)
        }
    }
    LaunchedEffect(resumes) { sky = runCatching { World.weather("", show = false).takeIf { it.ok }?.let { JSONObject(it.data) } }.getOrNull() }
    Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        Column {
            Hud(day)
            sky?.let {
                val n = it.getJSONObject("now")
                Hud("${n.getInt("temperature_c")}°C ${SKY[n.getString("sky")] ?: ""}", color = C.ink)
                it.optString("label").takeIf { c -> c.isNotEmpty() }?.let { c -> Hud(c.take(18), color = C.faint) }
            }
        }
        Column(horizontalAlignment = Alignment.End) {
            Hud("Батерия ${bat.first}%" + if (bat.second) " +" else "", color = if (bat.first <= 15 && !bat.second) C.amber else C.ink)
            Hud("%.1f°C".format(Locale.US, bat.third), color = C.faint)
            Hud(if (voice) net else "Гласът се зарежда", color = if (voice && net == "Без интернет") C.amber else C.faint)
        }
    }
}

private val SKY = mapOf(
    "clear" to "ясно", "mostly clear" to "ясно", "partly cloudy" to "разк. облачност", "overcast" to "облачно", "fog" to "мъгла", "freezing fog" to "мъгла", "light drizzle" to "ръми", "drizzle" to "ръми",
    "heavy drizzle" to "ръми", "light rain" to "слаб дъжд", "rain" to "дъжд", "heavy rain" to "силен дъжд", "light snow" to "слаб сняг", "snow" to "сняг", "heavy snow" to "силен сняг",
    "light showers" to "превалявания", "showers" to "превалявания", "violent showers" to "порой", "thunderstorm" to "гръмотевици", "freezing rain" to "леден дъжд"
)

@Composable
private fun Words(lines: List<Line>, modifier: Modifier, more: () -> Unit) {
    val mine = lines.lastOrNull { it.mine }
    val his = lines.lastOrNull { !it.mine }?.takeIf { mine == null || it.at >= mine.at }
    if (mine == null && his == null) return
    val sc = rememberScrollState()
    LaunchedEffect(his?.text) { sc.animateScrollTo(sc.maxValue) }
    Column(modifier.fillMaxWidth().clickable(remember { MutableInteractionSource() }, null, onClickLabel = "Целият разговор", onClick = more), horizontalAlignment = Alignment.CenterHorizontally) {
        mine?.let { Text(it.text, color = C.dim, style = T.small, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis) }
        his?.let {
            Gap(8.dp)
            Text(it.text, color = C.ink, style = T.title.copy(fontWeight = FontWeight.Normal, lineHeight = 26.sp), textAlign = TextAlign.Center, maxLines = 6, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun Ask(id: String, detail: String) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp).glass(tint = C.amber).padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(detail, style = T.body, color = C.ink, textAlign = TextAlign.Center)
        Gap(12.dp)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Pill("Не", tint = C.dim) { Kit.byHand(id, false) }
            Pill("Да, давай", strong = true, tint = C.amber) { Kit.byHand(id, true) }
        }
    }
}

/** A red light and a clock while a lecture or a meeting is being recorded. */
@Composable
private fun Taping(title: String, since: Long) {
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(since) { while (true) { now = System.currentTimeMillis(); delay(1000) } }
    val s = (now - since) / 1000
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp).glass(RoundedCornerShape(18.dp), tint = C.red).padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Dot(if (s % 2 == 0L) C.red else C.red.copy(alpha = .35f), 10.dp)
        GapW(11.dp)
        Text(title, Modifier.weight(1f), style = T.small, color = C.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%02d:%02d".format(s / 60, s % 60), style = T.hud.copy(fontSize = 13.sp), color = C.ink)
        GapW(8.dp)
        Round(Ico.STOP, "Спри записа", size = 42.dp, tint = C.red) { Recorder.stop() }
    }
}

@Composable
private fun Ideas(ready: Boolean) {
    val ctx = LocalContext.current
    val all = if (ready) listOf("Пусни Back in Black на AC/DC", "Какво е времето?", "Пусни БГ радио", "Дай ми доклада за деня", "Кога е златният час днес?", "Прочети ми известията", "Запиши лекцията", "Провери се")
    else listOf("Колко е часът?", "Пусни фенерчето", "Колко батерия имам?", "Какво е времето?")
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(9.dp)) {
        for (t in all) Text(
            t, style = T.small.copy(fontSize = 14.sp), color = C.ink,
            modifier = Modifier.glass(RoundedCornerShape(50), .8f).clickable(role = Role.Button) { JarvisService.call(ctx, JarvisService.TEXT) { putExtra("text", t) } }.padding(horizontal = 16.dp, vertical = 10.dp)
        )
    }
}

@Composable
private fun Banner(text: String, act: String, tint: Color, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp).glass(RoundedCornerShape(18.dp), tint = tint).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text, Modifier.weight(1f), style = T.small, color = C.ink)
        GapW(12.dp)
        Text(act, style = T.small.copy(fontWeight = FontWeight.SemiBold), color = tint)
    }
}

@Composable
private fun TalkButton(phase: Phase, tint: Color, off: Boolean, onClick: () -> Unit) {
    val src = remember { MutableInteractionSource() }
    val down by src.collectIsPressedAsState()
    val s by animateFloatAsState(if (down) .93f else 1f, tween(110), label = "press")
    val inf = rememberInfiniteTransition(label = "ring")
    val pulse by inf.animateFloat(0f, 1f, infiniteRepeatable(tween(2600), RepeatMode.Restart), label = "pulse")
    val busy = phase == Phase.LISTENING || phase == Phase.SPEAKING || phase == Phase.THINKING
    val does = if (off) "Пусни Джарвис" else if (busy) "Спри" else "Говори"
    Box(
        Modifier.size(92.dp).scale(s).drawBehind {
            val r = size.minDimension / 2
            drawCircle(Brush.radialGradient(listOf(tint.copy(alpha = .38f), Color.Transparent), radius = r * 1.25f), r * 1.25f)
            drawCircle(tint.copy(alpha = (1 - pulse) * .5f), r * (.80f + .34f * pulse), style = Stroke(1.4.dp.toPx()))
        }.clickable(src, null, role = Role.Button, onClickLabel = does, onClick = onClick).semantics { contentDescription = does },
        contentAlignment = Alignment.Center
    ) {
        Box(
            Modifier.size(74.dp).clip(CircleShape).background(Brush.verticalGradient(listOf(tint, tint.copy(alpha = .62f)))),
            contentAlignment = Alignment.Center
        ) { Icon(if (off) Ico.POWER else if (phase == Phase.SPEAKING || phase == Phase.THINKING) Ico.STOP else if (phase == Phase.LISTENING) Ico.SEND else Ico.MIC, size = 32.dp, color = C.void, weight = 2f) }
    }
}

@Composable
private fun Composer(hint: String, onClose: () -> Unit, send: (String) -> Unit) {
    var t by remember { mutableStateOf("") }
    val f = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        f.requestFocus()
        JLog.i("page", "the writing field is open")
        Voice.stir()
        kotlinx.coroutines.withContext(Dispatchers.IO) { bg.gerdjika.jarvis.brain.Mind.warm() }
    }
    BackHandler { onClose() }
    fun go() {
        if (t.isBlank()) return
        send(t.trim())
        t = ""
        onClose()
    }
    Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Round(Ico.CLOSE, "Затвори", size = 46.dp, tint = C.dim, onClick = onClose)
        Box(Modifier.weight(1f).glass(RoundedCornerShape(24.dp)).padding(horizontal = 18.dp, vertical = 14.dp)) {
            if (t.isEmpty()) Text(hint, style = T.body, color = C.faint)
            BasicTextField(
                t, { t = it }, Modifier.fillMaxWidth().focusRequester(f), textStyle = T.body.copy(color = C.ink), cursorBrush = SolidColor(C.cyan), maxLines = 5,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send), keyboardActions = KeyboardActions(onSend = { go() })
            )
        }
        Round(Ico.SEND, "Изпрати", size = 46.dp) { go() }
    }
}

@Composable
private fun History(lines: List<Line>, close: () -> Unit) {
    val st = rememberLazyListState()
    LaunchedEffect(lines.size) { if (lines.isNotEmpty()) st.scrollToItem(lines.size - 1) }
    Column(Modifier.fillMaxSize().background(Color(0xF003060B)).statusBarsPadding().navigationBarsPadding()) {
        var sure by remember { mutableStateOf(false) }
        LaunchedEffect(sure) { if (sure) { delay(4000); sure = false } }
        TopBar(if (sure) "Още веднъж, за да изтрия" else "Разговорът", close) {
            if (lines.isNotEmpty()) Round(Ico.TRASH, "Изтрий разговора", size = 44.dp, tint = if (sure) C.red else C.dim) { if (sure) JarvisService.forgetTalk() else sure = true }
        }
        if (lines.isEmpty()) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("Още не сте говорили.\nТук ще остава записано какво сте казали и какво е отговорил Джарвис.", style = T.body, color = C.dim, textAlign = TextAlign.Center, modifier = Modifier.padding(40.dp)) }
        SelectionContainer {
            LazyColumn(Modifier.fillMaxSize(), st, PaddingValues(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                items(lines) { l ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (l.mine) Arrangement.End else Arrangement.Start) {
                        Column(Modifier.widthIn(max = 310.dp).then(if (l.mine) Modifier.clip(RoundedCornerShape(20.dp)).background(C.cyan.copy(alpha = .14f)) else Modifier.glass(RoundedCornerShape(20.dp))).padding(horizontal = 16.dp, vertical = 11.dp)) {
                            Text(l.text, style = T.body, color = C.ink)
                            Hud(SimpleDateFormat(if (System.currentTimeMillis() - l.at < 18 * 3600_000L) "HH:mm" else "d MMM, HH:mm", Locale("bg")).format(Date(l.at)), Modifier.padding(top = 4.dp), C.faint)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun TopBar(title: String, back: () -> Unit, end: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Round(Ico.BACK, "Назад", size = 44.dp, tint = C.dim, onClick = back)
        GapW(14.dp)
        Text(title, style = T.title.copy(fontSize = 21.sp), color = C.ink, modifier = Modifier.weight(1f))
        end()
    }
}

fun clipboard(ctx: android.content.Context): String =
    ctx.getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString()?.trim().orEmpty()
