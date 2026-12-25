package bg.gerdjika.jarvis.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import bg.gerdjika.jarvis.brain.Gemini
import bg.gerdjika.jarvis.core.Bus
import bg.gerdjika.jarvis.core.JLog
import bg.gerdjika.jarvis.core.Prefs
import bg.gerdjika.jarvis.core.Vault
import bg.gerdjika.jarvis.service.JarvisService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val scrim = Brush.verticalGradient(0f to Color(0xE603060B), .3f to Color(0xF203060B), 1f to Color(0xFA03060B))

@Composable
fun Sheet(content: @Composable () -> Unit) = Box(Modifier.fillMaxSize().background(scrim).statusBarsPadding().imePadding()) { content() }

@Composable
fun Setup(resumes: Int, first: Boolean, go: (Page) -> Unit, finish: () -> Unit) {
    val ctx = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { got ->
        tick++
        JLog.i("setup", "permissions ${got.count { it.value }}/${got.size}")
        JarvisService.start(ctx)
        // a refusal Android has made permanent shows no dialog at all: the only way left is the settings page
        if (got.isNotEmpty() && got.none { it.value }) Steps.details(ctx)
    }
    val steps = remember(resumes, tick) { Steps.all.map { it to it.done(ctx) } }
    val need = steps.filter { it.first.need }
    val left = remember(resumes, tick) { Steps.runtime(ctx) }

    Sheet {
        Column(Modifier.fillMaxSize()) {
            if (first) Column(Modifier.padding(start = 26.dp, end = 26.dp, top = 30.dp)) {
                Text(when (java.time.LocalTime.now().hour) { in 5..10 -> "Добро утро, сър."; in 11..17 -> "Добър ден, сър."; else -> "Добър вечер, сър." }, style = T.hero.copy(fontSize = 32.sp), color = C.ink)
                Gap(6.dp)
                Text("Нужни са ми няколко разрешения, преди да поема задълженията си.", style = T.body, color = C.dim)
            } else TopBar("Настройка", back = { go(Page.HOME) })
            Gap(14.dp)
            Row(Modifier.padding(horizontal = 26.dp), verticalAlignment = Alignment.CenterVertically) {
                val done = need.count { it.second }
                val p by animateFloatAsState(done.toFloat() / need.size, label = "progress")
                Box(Modifier.weight(1f).height(5.dp).clip(CircleShape).background(C.glass)) { Box(Modifier.fillMaxWidth(p).fillMaxHeight().background(Brush.horizontalGradient(listOf(C.blue, C.cyan)))) }
                GapW(14.dp)
                Hud("$done от ${need.size}", color = C.ink)
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(11.dp)) {
                if (left.size > 2) Pill("Разреши основните наведнъж", Modifier.fillMaxWidth(), strong = true) { ask.launch(left.toTypedArray()) }
                for ((s, ok) in steps) Card(s, ok) { if (s.perms.isNotEmpty()) ask.launch(s.perms.toTypedArray()) else s.open(ctx) }
                Teaching(tick) { go(Page.TEACH) }
                Gap(8.dp)
            }
            Box(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 18.dp, vertical = 12.dp)) {
                val all = need.all { it.second }
                Pill(if (all) "Готово, започваме" else "Продължи, останалото после", Modifier.fillMaxWidth(), strong = all, onClick = finish)
            }
        }
    }
}

@Composable
private fun Teaching(tick: Int, open: () -> Unit) {
    val ok = remember(tick) { Prefs.wakeCalibrated }
    Column(Modifier.fillMaxWidth().glass(tint = if (ok) C.green else C.cyan).padding(16.dp)) {
        Head("Научете го на гласа си", ok, false)
        Gap(5.dp)
        Text("Казвате „Джарвис“ пет пъти и той се настройва към Вас. По желание, но помага.", style = T.small, color = C.dim)
        Gap(12.dp)
        Pill(if (ok) "Повтори" else "Започни", onClick = open)
    }
}

@Composable
private fun Head(title: String, ok: Boolean, need: Boolean) = Row(verticalAlignment = Alignment.CenterVertically) {
    Text(title, Modifier.weight(1f), style = T.title.copy(fontSize = 16.5.sp), color = C.ink)
    if (ok) Icon(Ico.CHECK, size = 20.dp, color = C.green, weight = 2.2f)
    else Hud(if (need) "Важно" else "По желание", color = if (need) C.amber else C.faint)
}

@Composable
private fun Card(s: Step, ok: Boolean, act: () -> Unit) {
    var open by remember(ok) { mutableStateOf(!ok) }
    Column(
        Modifier.fillMaxWidth().glass(tint = if (ok) C.green else if (s.need) C.amber else C.cyan)
            .clickable(remember { MutableInteractionSource() }, null, enabled = ok) { open = !open }.padding(16.dp).animateContentSize()
    ) {
        Head(s.title, ok, s.need)
        if (open) {
            Gap(5.dp)
            Text(s.why, style = T.small, color = C.dim)
            if (s.help.isNotEmpty() && !ok) {
                Gap(8.dp)
                Text(s.help, style = T.small.copy(fontSize = 12.8.sp), color = C.faint)
            }
            Gap(12.dp)
            val ctx = LocalContext.current
            if (s.key == "key") KeyBox() else if (!ok) Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Pill(if (s.perms.isNotEmpty()) "Разреши" else "Отвори", strong = s.need, onClick = act)
                if (s.gated && android.os.Build.VERSION.SDK_INT >= 33) Pill("Отключи") { Steps.details(ctx) }
            }
        }
    }
}

/** Paste, check, done. The key is encrypted on the phone and sent only to Google. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun KeyBox(onDone: () -> Unit = {}) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var k by remember { mutableStateOf("") }
    var msg by remember { mutableStateOf("") }
    var good by remember { mutableStateOf(Vault.geminiKeys.isNotEmpty()) }
    var busy by remember { mutableStateOf(false) }
    fun save(v: String) {
        val keys = v.split('\n', ',', ' ').map { it.trim() }.filter { it.length > 15 }
        if (keys.isEmpty()) {
            msg = "Това не прилича на ключ. Копирайте го целия от Google AI Studio."
            good = false
            return
        }
        busy = true
        msg = "Проверявам ключа"
        scope.launch {
            val e = Gemini.check(keys.first())
            busy = false
            good = e == null
            msg = e ?: "Ключът работи."
            if (e == null) {
                Vault.put("gemini", keys.joinToString("\n"))
                k = ""
                onDone()
            }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Color(0x33000000)).padding(horizontal = 16.dp, vertical = 14.dp)) {
            if (k.isEmpty()) Text(if (good) "Ключът е записан" else "Поставете ключа тук", style = T.body.copy(fontFamily = Mono, fontSize = 13.5.sp), color = C.faint)
            BasicTextField(
                k, { k = it }, Modifier.fillMaxWidth(), textStyle = T.body.copy(fontFamily = Mono, fontSize = 13.5.sp, color = C.ink), cursorBrush = SolidColor(C.cyan), maxLines = 3,
                visualTransformation = if (k.length > 12) PasswordVisualTransformation() else VisualTransformation.None, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password)
            )
        }
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (k.isBlank()) Pill("Постави", strong = !good, enabled = !busy) { clipboard(ctx).let { k = it; save(it) } } else Pill("Провери", strong = true, enabled = !busy) { save(k) }
            Pill("Вземи безплатен ключ") { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://aistudio.google.com/apikey")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
        if (msg.isNotEmpty()) Text(msg, style = T.small, color = if (busy) C.dim else if (good) C.green else C.red)
        Text("Пази се криптиран в телефона и се праща само на Google. При безплатния план Google може да използва разговорите, за да подобрява услугите си.", style = T.small.copy(fontSize = 12.sp), color = C.faint)
    }
}

/** Five spoken names set how easily he wakes up. */
@Composable
fun Teach(back: () -> Unit) {
    val ctx = LocalContext.current
    val score by Bus.wakeScore.collectAsState()
    val peaks = remember { mutableStateListOf<Float>() }
    var top by remember { mutableFloatStateOf(0f) }
    var calm by remember { mutableIntStateOf(0) }
    var up by remember { mutableStateOf(false) }
    val done = peaks.size >= 5

    DisposableEffect(Unit) {
        Bus.calibrating = true
        if (JarvisService.live?.hearing != true) JarvisService.start(ctx)
        onDispose {
            Bus.calibrating = false
            JarvisService.live?.let { s -> kotlin.concurrent.thread { s.mic.release("teach"); s.applyListening() } }
        }
    }
    LaunchedEffect(Unit) {
        while (JarvisService.live?.hearing != true) delay(100)
        JarvisService.live?.mic?.let { m -> withContext(Dispatchers.IO) { m.hold("teach") }; m.wakeOn = true }
    }
    LaunchedEffect(done) {
        while (!done) {
            delay(80)
            val s = Bus.wakeScore.value
            if (!up && s > .10f) { up = true; top = s; calm = 0 }
            else if (up) {
                top = maxOf(top, s)
                calm = if (s < .06f) calm + 1 else 0
                if (calm > 8) {
                    up = false
                    peaks += top
                    top = 0f
                }
            }
        }
        val good = peaks.sortedDescending().take(4)
        val t = (good.min() - .12f).coerceIn(.45f, .80f)
        Prefs.wakeThreshold = t
        Prefs.wakeCalibrated = true
        JLog.i("teach", "peaks ${peaks.joinToString { "%.2f".format(it) }} -> threshold ${"%.2f".format(t)}")
    }
    Sheet {
        Column(Modifier.fillMaxSize().navigationBarsPadding()) {
            TopBar("Научете го на гласа си", back)
            Column(Modifier.weight(1f).fillMaxWidth().padding(26.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                Text(if (done) "Запомних Ви, сър." else "Кажете „Джарвис“", style = T.hero.copy(fontSize = 32.sp), color = C.ink, textAlign = TextAlign.Center)
                Gap(10.dp)
                Text(
                    if (done) { if (peaks.average() > .75) "Чувам Ви отлично." else "Чувам Ви, но малко трудно. Ако понякога не отговарям, говорете по-близо или повторете в тиха стая." }
                    else "Пет пъти, с по секунда пауза. С нормален глас, все едно викате приятел.",
                    style = T.body, color = C.dim, textAlign = TextAlign.Center
                )
                Gap(34.dp)
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    for (i in 0 until 5) {
                        val v = peaks.getOrNull(i)
                        Box(Modifier.size(46.dp).clip(CircleShape).background(if (v == null) C.glass else if (v > .5f) C.green.copy(alpha = .28f) else C.amber.copy(alpha = .28f)), contentAlignment = Alignment.Center) {
                            if (v != null) Text("${(v * 100).toInt()}", style = T.small.copy(fontWeight = FontWeight.SemiBold), color = C.ink) else Text("${i + 1}", style = T.small, color = C.faint)
                        }
                    }
                }
                Gap(34.dp)
                val w by animateFloatAsState(score.coerceIn(0f, 1f), label = "meter")
                Box(Modifier.fillMaxWidth().height(8.dp).clip(CircleShape).background(C.glass)) { Box(Modifier.fillMaxWidth(w).fillMaxHeight().background(Brush.horizontalGradient(listOf(C.blue, C.cyan)))) }
                Gap(8.dp)
                Hud("Колко прилича на „Джарвис“", color = C.faint)
            }
            Row(Modifier.fillMaxWidth().padding(18.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (done) {
                    Pill("Отначало", Modifier.weight(1f)) { peaks.clear() }
                    Pill("Готово", Modifier.weight(1f), strong = true, onClick = back)
                } else Pill("Откажи", Modifier.fillMaxWidth(), onClick = back)
            }
        }
    }
}

@Composable
fun Tap(text: String, sub: String = "", tint: Color = C.ink, end: @Composable () -> Unit = { Icon(Ico.CHEVRON, size = 18.dp, color = C.faint) }, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).padding(vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(text, style = T.body, color = tint)
            if (sub.isNotEmpty()) Text(sub, style = T.small, color = C.dim)
        }
        end()
    }
}
