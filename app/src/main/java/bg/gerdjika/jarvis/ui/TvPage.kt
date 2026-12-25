package bg.gerdjika.jarvis.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import bg.gerdjika.jarvis.core.Prefs
import bg.gerdjika.jarvis.tools.Tv

/** Introducing the television, and afterwards its remote control. */
@Composable
fun Television(back: () -> Unit) {
    val step by Tv.step.collectAsState()
    val moved by Tv.known.collectAsState()
    val mine = remember(moved, step) { Tv.paired }
    DisposableEffect(Unit) { onDispose { Tv.leave() } }
    Sheet {
        Column(Modifier.fillMaxSize().imePadding()) {
            TopBar("Телевизор", back)
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 18.dp).navigationBarsPadding().animateContentSize(),
                verticalArrangement = Arrangement.spacedBy(13.dp), horizontalAlignment = Alignment.CenterHorizontally
            ) {
                val s = step
                when {
                    s is Tv.Step.Code -> CodeBox(s)
                    s is Tv.Step.Looking -> Say("Търся телевизора", "Трябва да е включен и в същата Wi-Fi мрежа.")
                    s is Tv.Step.Wait -> Say(s.text, "Сега ще покаже код на екрана си.")
                    s is Tv.Step.Pick -> {
                        Say("Кой от тях?", "Изберете го и на неговия екран ще излезе код.")
                        for (f in s.list) Pill("${f.name}  ${f.host.substringAfterLast('.')}", Modifier.fillMaxWidth()) { Tv.greet(f) }
                    }
                    mine -> {
                        Say(Prefs.tvName.ifEmpty { "Телевизорът" }, if (s is Tv.Step.Failed) s.why else "Свързан", if (s is Tv.Step.Failed) C.amber else C.green)
                        Buttons()
                        Text("Кажете „Джарвис, пусни трейлъра на Iron Man на телевизора“, „отвори Netflix на телевизора“ или „намали телевизора“.", style = T.small, color = C.dim, textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp))
                        Pill("Забрави този телевизор", tint = C.red) { Tv.forget() }
                    }
                    else -> {
                        Say(if (s is Tv.Step.Failed) "Не стана" else "Още не се познаваме", if (s is Tv.Step.Failed) s.why else "Работи с телевизори с Android TV и Google TV. Включете телевизора, натиснете „Намери го“ и въведете кода, който ще се покаже на екрана му. Прави се веднъж.", if (s is Tv.Step.Failed) C.amber else C.dim)
                        Pill(if (s is Tv.Step.Failed) "Опитай пак" else "Намери го", Modifier.fillMaxWidth(), strong = true) { Tv.look() }
                    }
                }
                Gap(20.dp)
            }
        }
    }
}

@Composable
private fun Say(title: String, sub: String, tint: Color = C.dim) = Column(Modifier.fillMaxWidth().glass().padding(horizontal = 20.dp, vertical = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
    Icon(Ico.TV, size = 38.dp, color = C.cyan, weight = 1.3f)
    Gap(10.dp)
    Text(title, style = T.title.copy(fontSize = 20.sp), color = C.ink, textAlign = TextAlign.Center)
    if (sub.isNotEmpty()) {
        Gap(4.dp)
        Text(sub, style = T.small.copy(fontSize = 14.sp), color = tint, textAlign = TextAlign.Center)
    }
}

@Composable
private fun CodeBox(s: Tv.Step.Code) {
    var t by remember(s) { mutableStateOf("") }
    val f = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { f.requestFocus() } }
    fun go() { if (t.length == 6) Tv.code(t) }
    Column(Modifier.fillMaxWidth().glass(tint = if (s.wrong) C.amber else C.cyan).padding(horizontal = 20.dp, vertical = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text("Кодът от екрана на ${s.name.ifEmpty { "телевизора" }}", style = T.title.copy(fontSize = 18.sp), color = C.ink, textAlign = TextAlign.Center)
        Gap(4.dp)
        Text(if (s.wrong) "Този не е същият. Погледнете го пак: шест знака, цифри и буквите от A до F." else "Шест знака, цифри и буквите от A до F.", style = T.small, color = if (s.wrong) C.amber else C.dim, textAlign = TextAlign.Center)
        Gap(16.dp)
        BasicTextField(
            t, { v -> t = v.uppercase().filter { it in "0123456789ABCDEF" }.take(6); if (t.length == 6) go() }, Modifier.fillMaxWidth().focusRequester(f), singleLine = true,
            textStyle = T.hero.copy(color = Color.Transparent, fontSize = 1.sp),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false, keyboardType = KeyboardType.Password, imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { go() }),
            decorationBox = {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
                    for (i in 0 until 6) Box(
                        Modifier.size(42.dp, 54.dp).clip(RoundedCornerShape(13.dp)).background(Color(0x33000000)).border(1.dp, if (i == t.length) C.cyan else C.glassEdge, RoundedCornerShape(13.dp)), contentAlignment = Alignment.Center
                    ) { Text(t.getOrNull(i)?.toString().orEmpty(), style = T.hero.copy(fontWeight = FontWeight.Medium, fontSize = 25.sp), color = C.ink) }
                }
                Box(Modifier.size(1.dp)) { it() }
            }
        )
        if (Tv.choice) {
            Gap(16.dp)
            Pill("Кодът излезе другаде", tint = C.dim) { Tv.back() }
        }
    }
}

@Composable
private fun Buttons() = Column(Modifier.fillMaxWidth().glass().padding(vertical = 22.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
    @Composable
    fun line(content: @Composable () -> Unit) = Row(horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.CenterVertically) { content() }
    line { Key(Ico.POWER, "Включи или изключи", "power", C.amber); Key(Ico.UP, "Нагоре", "up"); Key(Ico.HOUSE, "Начало", "home", C.dim) }
    line {
        Key(Ico.BACK, "Наляво", "left")
        Box(
            Modifier.size(72.dp).clip(CircleShape).background(Brush.verticalGradient(listOf(C.cyan, Color(0xFF2E9BFF)))).clickable(role = Role.Button, onClickLabel = "Избери") { Tv.button("ok") }, contentAlignment = Alignment.Center
        ) { Text("OK", style = T.title.copy(fontWeight = FontWeight.SemiBold), color = C.void) }
        Key(Ico.CHEVRON, "Надясно", "right")
    }
    line { Key(Ico.RETURN, "Назад", "back", C.dim); Key(Ico.DOWN, "Надолу", "down"); Key(Ico.PLAY, "Пусни или спри", "play_pause", C.dim) }
    Gap(2.dp)
    line { Key(Ico.MINUS, "По-тихо", "volume_down"); Key(Ico.MUTE, "Без звук", "mute", C.dim); Key(Ico.PLUS, "По-силно", "volume_up") }
}

@Composable
private fun Key(i: Ico, label: String, key: String, tint: Color = C.cyan) = Round(i, label, size = 64.dp, tint = tint) { Tv.button(key) }
