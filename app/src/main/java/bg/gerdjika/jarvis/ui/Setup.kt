package bg.gerdjika.jarvis.ui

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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import bg.gerdjika.jarvis.brain.Claude
import bg.gerdjika.jarvis.brain.Gemini
import bg.gerdjika.jarvis.core.Bus
import bg.gerdjika.jarvis.core.JLog
import bg.gerdjika.jarvis.core.Prefs
import bg.gerdjika.jarvis.core.Vault
import bg.gerdjika.jarvis.service.JarvisService
import bg.gerdjika.jarvis.tools.Apps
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
    // with Claude alone he gets along, but his ears are Gemini's: on this page that one is missing until it is there
    val steps = remember(resumes, tick) { Steps.all.map { it to if (it.key == "key") Vault.geminiKeys.isNotEmpty() else it.done(ctx) } }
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
                for ((s, ok) in steps) Card(s, ok, { tick++ }) { if (s.perms.isNotEmpty()) ask.launch(s.perms.toTypedArray()) else s.open(ctx) }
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
    val ok = remember(tick) { bg.gerdjika.jarvis.audio.Who.taught }
    Column(Modifier.fillMaxWidth().glass(tint = if (ok) C.green else C.cyan).padding(16.dp)) {
        Head("Научете го на гласа си", ok, false)
        Gap(5.dp)
        Text("Казвате „Джарвис“ пет пъти и прочитате едно изречение. После не се отзовава на телевизора и на други хора. По желание.", style = T.small, color = C.dim)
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
private fun Card(s: Step, ok: Boolean, given: () -> Unit, act: () -> Unit) {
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
            if (s.key == "key") KeyBox(given) else if (s.key == "claude") ClaudeBox(given) else if (!ok) Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Pill(if (s.perms.isNotEmpty()) "Разреши" else "Отвори", strong = s.need, onClick = act)
                if (s.gated && android.os.Build.VERSION.SDK_INT >= 33) Pill("Отключи") { Steps.details(ctx) }
            }
        }
    }
}

/**
 * Paste, check, done. [looks]: what is wrong with it at first sight; [test]: what those who have given it say about it, null when all is well. Only a key
 * that works is kept, encrypted, on this phone.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun KeyField(
    has: Boolean, looks: (String) -> String?, test: suspend (String) -> String?, keep: (String) -> Unit, foot: String, onDone: () -> Unit, elsewhere: (suspend (String) -> String?)? = null, more: @Composable () -> Unit
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var k by remember { mutableStateOf("") }
    var msg by remember { mutableStateOf("") }
    var good by remember { mutableStateOf(has) }
    var busy by remember { mutableStateOf(false) }
    var moved by remember { mutableStateOf(false) }                       // it was the key for somebody else, and he has it now
    val hidden = remember { PasswordVisualTransformation() }              // from the first letter on: a field that changes its face half-way swallows what is being typed at that moment
    fun save(v: String) {
        if (elsewhere != null && v.trim().startsWith("sk-ant-")) {        // the right key at the wrong door
            busy = true
            msg = "Проверявам ключа"
            scope.launch {
                val e = elsewhere(v.trim())
                moved = e == null
                msg = e ?: "Това е ключ за Claude и работи. Записах го на мястото му, в полето на Claude. Тук трябва безплатният, от Google."
                k = ""
                good = has
                busy = false
            }
            return
        }
        moved = false
        looks(v)?.let {
            msg = it
            good = false
            return
        }
        busy = true
        msg = "Проверявам ключа"
        scope.launch {
            val e = test(v)
            busy = false
            good = e == null
            msg = e ?: "Ключът работи."
            if (e == null) {
                keep(v)
                k = ""
                onDone()
            }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Color(0x33000000)).padding(horizontal = 16.dp, vertical = 14.dp)) {
            BasicTextField(
                k, { k = it }, Modifier.fillMaxWidth(), textStyle = T.body.copy(fontFamily = Mono, fontSize = 13.5.sp, color = C.ink), cursorBrush = SolidColor(C.cyan), maxLines = 3,
                visualTransformation = hidden, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password)
            ) { field ->                                                  // the hint belongs to the field: beside it, it would not exist for a screen reader
                Box {
                    if (k.isEmpty()) Text(if (good) "Ключът е записан" else "Поставете ключа тук", style = T.body.copy(fontFamily = Mono, fontSize = 13.5.sp), color = C.faint)
                    field()
                }
            }
        }
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (k.isBlank()) Pill("Постави", strong = !good, enabled = !busy) { clipboard(ctx).let { k = it; save(it) } } else Pill("Провери", strong = true, enabled = !busy) { save(k) }
            more()
        }
        if (msg.isNotEmpty()) Text(msg, style = T.small, color = if (busy) C.dim else if (moved) C.cyan else if (good) C.green else C.red)
        Text(foot, style = T.small.copy(fontSize = 12.sp), color = C.faint)
    }
}

/** Letters, figures and signs of the kind that keys are made of; a page address in Cyrillic would not even get through the wire. */
private fun plain(k: String) = k.all { it.code in 33..126 }
private fun keysIn(v: String) = v.split('\n', ',', ' ').map { it.trim() }.filter { it.length > 15 && plain(it) }

@Composable
fun KeyBox(onDone: () -> Unit = {}) = KeyField(
    Vault.geminiKeys.isNotEmpty(),
    looks = { v -> if (keysIn(v).isEmpty()) "Това не прилича на ключ. Копирайте го целия от Google AI Studio." else null },
    test = { Gemini.check(keysIn(it).first()) },
    keep = { Vault.put("gemini", keysIn(it).joinToString("\n")) },
    foot = "Пази се криптиран в телефона и се праща само на Google. При безплатния план Google може да използва разговорите, за да подобрява услугите си.",
    onDone = onDone,
    elsewhere = { v -> wrongForClaude(v) ?: Claude.check(v) ?: run { Vault.put("claude", v); Prefs.claude = true; onDone(); null } }
) { Pill("Вземи безплатен ключ") { Apps.view("https://aistudio.google.com/apikey") } }

private fun wrongForClaude(k: String): String? =
    if (k.startsWith("sk-ant-admin")) "Това е администраторски ключ. Трябва обикновен, от „Create key“."
    else if (k.startsWith("AIza") || k.startsWith("AQ.")) "Това е ключ за Gemini. Мястото му е в полето за Gemini."
    else if (!k.startsWith("sk-ant-") || k.length < 40 || !plain(k)) "Това не прилича на ключ за Claude. Започва с „sk-ant-“ и се вижда само веднъж, когато го създадете."
    else null

/** The key for Claude. Behind this one there is money. */
@Composable
fun ClaudeBox(onDone: () -> Unit = {}) = KeyField(
    Claude.hasKey,
    looks = { wrongForClaude(it.trim()) },
    test = { Claude.check(it.trim()) },
    keep = { Vault.put("claude", it.trim()); Prefs.claude = true },
    foot = "Пази се криптиран в телефона и се праща само на Anthropic. На страницата „Зареди“ оставете автоматичното зареждане (auto-reload) изключено: тогава няма как да се похарчи повече, отколкото сте внесли.",
    onDone = onDone
) {
    Pill("Вземи ключ") { Apps.view("https://platform.claude.com/keys/api-keys") }
    Pill("Зареди") { Apps.view("https://platform.claude.com/spending/billing") }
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
