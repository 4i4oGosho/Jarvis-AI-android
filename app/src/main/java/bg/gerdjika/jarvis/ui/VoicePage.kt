package bg.gerdjika.jarvis.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleStartEffect
import bg.gerdjika.jarvis.audio.Timbre
import bg.gerdjika.jarvis.audio.Who
import bg.gerdjika.jarvis.core.Bus
import bg.gerdjika.jarvis.core.JLog
import bg.gerdjika.jarvis.core.Prefs
import bg.gerdjika.jarvis.service.JarvisService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

private const val LINE = "Джарвис, пусни ми музика, виж какво ще е времето утре и ми напомни да се обадя вкъщи."

private enum class Lesson { NAME, SENTENCE, WORK, DONE, AGAIN }

/** Five times the name and one sentence, and he knows whom he belongs to. */
@Composable
fun Teach(back: () -> Unit) {
    val ctx = LocalContext.current
    val score by Bus.wakeScore.collectAsState()
    val seen by Who.seen.collectAsState()
    val peaks = remember { mutableStateListOf<Float>() }                 // how clearly he said it, for every time that is of use
    val names = remember { ArrayList<Timbre.Speech>() }
    var sentence by remember { mutableStateOf<ShortArray?>(null) }
    var twice by remember { mutableStateOf(false) }                      // the sentence has already sounded like somebody else once
    var loud by remember { mutableStateOf(false) }                       // a car, the wind, a crowd: learnt all the same, but not as well
    var step by remember { mutableStateOf(Lesson.NAME) }
    var hint by remember { mutableStateOf("") }
    var tries by remember { mutableIntStateOf(0) }
    var from by remember { mutableStateOf(0L) }

    // a lesson lasts only as long as this page is in front of him; whoever leaves it by the home button is answered again as always
    var here by remember { mutableStateOf(false) }
    LifecycleStartEffect(Unit) {
        Bus.calibrating = true
        here = true
        if (Prefs.off) JarvisService.back(ctx) else if (JarvisService.live?.hearing != true) JarvisService.start(ctx)
        onStopOrDispose {
            Bus.calibrating = false
            here = false
            JarvisService.live?.let { s -> kotlin.concurrent.thread { s.mic.stopRecording(send = false); s.mic.release("teach"); s.applyListening() } }
        }
    }
    LaunchedEffect(here) {
        while (here && JarvisService.live?.hearing != true) delay(100)
        if (here) JarvisService.live?.mic?.let { m -> withContext(Dispatchers.IO) { m.hold("teach") }; m.wakeOn = true }
    }
    LaunchedEffect(step, tries, here) {
        if (!here) return@LaunchedEffect
        when (step) {
            Lesson.NAME -> {
                val heard = Channel<Pair<Float, ShortArray>>(Channel.UNLIMITED)
                while (JarvisService.live?.mic == null) delay(100)
                JarvisService.live?.mic?.lesson = { score, sound -> heard.trySend(score to sound) }
                var heardIt = 0
                try {
                    // a circle lights up only for a name that is of use, so what is missing is known at once and not only at the end
                    while (names.size < 5 && heardIt < 15) {
                        val (top, sound) = heard.receive()
                        val n = if (top > .25f) { heardIt++; withContext(Dispatchers.Default) { runCatching { Timbre.name(sound) }.getOrNull() } } else null
                        JLog.i("teach", "${"%.2f".format(top)}: ${if (top <= .25f) "not the name" else if (n == null) "the name, but it drowns in the noise" else "the name, ${n.ms} ms, ${n.over.toInt()} dB above the rest${if (n.mixed) ", among other sounds" else ""}"}")
                        if (n != null) { names += n; peaks += top; hint = "" }
                        else if (top > .25f) hint = "Чух Ви, но тук е шумно и гласът Ви се губи. Още веднъж, по-близо до телефона."
                        else if (names.isEmpty()) hint = "Това не прозвуча като „Джарвис“. Още веднъж."        // later it is more likely the radio
                    }
                } finally { JarvisService.live?.mic?.lesson = null }
                loud = names.isNotEmpty() && names.map { it.over }.sorted()[names.size / 2] < Timbre.CALM
                if (names.size < 3) {
                    hint = "Тук е прекалено шумно. Чувам името, но гласът Ви се губи в шума. Опитайте на по-тихо място или с телефона по-близо до Вас."
                    step = Lesson.AGAIN
                    return@LaunchedEffect
                }
                val good = peaks.sortedDescending().take(4)
                // what is hard to hear on the road is easy to hear at home: a lesson in the noise does not make him any more credulous there
                val t = (good.min() - .12f).coerceIn(.45f, .80f).let { if (loud) maxOf(it, Prefs.wakeThreshold) else it }
                Prefs.wakeThreshold = t
                Prefs.wakeCalibrated = true
                JLog.i("teach", "peaks ${peaks.joinToString { "%.2f".format(it) }} -> threshold ${"%.2f".format(t)}")
                hint = ""
                delay(500)
                step = Lesson.SENTENCE
            }
            Lesson.SENTENCE -> {
                var said = ShortArray(0)
                var times = 0
                while (sentence == null) {
                    val m = JarvisService.live?.mic ?: run { delay(200); return@run null } ?: continue
                    val rec = m.record(300, 60_000, if (loud) 2000 else 1300, 500, open = true)
                    val a = try { rec.result.await() } finally { if (!rec.result.isCompleted) rec.cancel() } ?: continue
                    said += a                                            // on the road he is easily taken to have finished in the middle; then the rest counts as well
                    val ms = withContext(Dispatchers.Default) { runCatching { Timbre.sentence(said)?.ms }.getOrNull() ?: 0 }
                    JLog.i("teach", "the sentence: ${a.size / 16} ms, so far $ms ms of speech")
                    // nobody is made to read it for ever: after the third time whatever is there has to do, or else it goes on without it
                    if (ms >= Timbre.SENTENCE || ++times >= 3) { sentence = said; step = Lesson.WORK }
                    else hint = "Чух само част от него. Прочетете го още веднъж, до края."
                }
            }
            Lesson.WORK -> {
                suspend fun learn(s: ShortArray?) = withContext(Dispatchers.Default) { runCatching { Who.teach(names.toList(), s) }.onFailure { JLog.w("teach", "learning", it) }.getOrNull() }
                var l = learn(sentence)
                if (l?.apart == true && !twice) {
                    twice = true
                    sentence = null
                    hint = "Изречението прозвуча като някой друг. Прочетете го още веднъж, само Вие."
                    step = Lesson.SENTENCE
                    return@LaunchedEffect
                }
                if (l?.apart == true) l = learn(null)                    // the five names are one man's, and he has said them here; that is enough
                if (l?.ok == true) {
                    Prefs.onlyHim = true
                    from = System.currentTimeMillis()
                    step = Lesson.DONE
                } else {
                    hint = if (l == null || l.good < 3) "Нещо се обърка при мен, не при Вас. Опитайте още веднъж." else "Петте пъти звучат твърде различно. Опитайте на по-тихо място, на една ръка разстояние, с обикновения си глас."
                    step = Lesson.AGAIN
                }
            }
            else -> Unit
        }
    }
    fun again() { peaks.clear(); names.clear(); sentence = null; twice = false; loud = false; hint = ""; step = Lesson.NAME; tries++ }

    Sheet {
        Column(Modifier.fillMaxSize().navigationBarsPadding()) {
            TopBar("Научете го на гласа си", back)
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 26.dp, vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                if (step == Lesson.WORK || step == Lesson.DONE) {
                    Emblem(if (step == Lesson.DONE) Who.emblem() else null, 190.dp)
                    Gap(26.dp)
                }
                Text(
                    when (step) { Lesson.NAME -> "Кажете „Джарвис“"; Lesson.SENTENCE -> "Сега прочетете на глас"; Lesson.WORK -> "Запомням гласа Ви"; Lesson.DONE -> "Познавам Ви, сър"; Lesson.AGAIN -> "Не се получи" },
                    style = T.hero.copy(fontSize = 30.sp, lineHeight = 36.sp), color = C.ink, textAlign = TextAlign.Center
                )
                Gap(10.dp)
                Text(
                    when (step) {
                        Lesson.NAME -> hint.ifEmpty { "Пет пъти. След всяко изчакайте кръгчето да светне. С нормален глас, все едно викате приятел." }
                        Lesson.SENTENCE -> hint.ifEmpty { "С обикновеното си темпо. Така Ви познава и в дълги изречения." }
                        Lesson.WORK -> "Още секунда. Упражнявам се да Ви чувам и от другия край на стаята."
                        Lesson.DONE -> if (loud) "Научих Ви, макар че тук е шумно. Когато сте на тихо, минете урока още веднъж и ще различавам чуждите гласове по-добре." else "Вече не се отзовавам на телевизора и на други хора. Опитайте: кажете „Джарвис“, после помолете и някой друг."
                        Lesson.AGAIN -> hint
                    }, style = T.body, color = C.dim, textAlign = TextAlign.Center
                )
                if (step == Lesson.SENTENCE) {
                    Gap(24.dp)
                    Box(Modifier.fillMaxWidth().glass().padding(horizontal = 20.dp, vertical = 22.dp)) { Text("„$LINE“", style = T.title.copy(fontSize = 21.sp, lineHeight = 30.sp), color = C.ink, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth()) }
                }
                if (step == Lesson.NAME || step == Lesson.SENTENCE) {
                    Gap(32.dp)
                    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        for (i in 0 until 5) {
                            val v = peaks.getOrNull(i)
                            Box(Modifier.size(46.dp).clip(CircleShape).background(if (v == null) C.glass else if (v > .5f) C.green.copy(alpha = .28f) else C.amber.copy(alpha = .28f)), contentAlignment = Alignment.Center) {
                                if (v != null) Text("${(v * 100).toInt()}", style = T.small.copy(fontWeight = FontWeight.SemiBold), color = C.ink) else Text("${i + 1}", style = T.small, color = C.faint)
                            }
                        }
                    }
                }
                if (step == Lesson.SENTENCE) { Gap(30.dp); Pulse(C.cyan, 90.dp, 34.dp) }
                if (step == Lesson.NAME) {
                    Gap(34.dp)
                    val w by animateFloatAsState(score.coerceIn(0f, 1f), label = "meter")
                    Box(Modifier.fillMaxWidth().height(8.dp).clip(CircleShape).background(C.glass)) { Box(Modifier.fillMaxWidth(w).fillMaxHeight().background(Brush.horizontalGradient(listOf(C.blue, C.cyan)))) }
                    Gap(8.dp)
                    Hud("Колко прилича на „Джарвис“", color = C.faint)
                }
                if (step == Lesson.DONE) {
                    Gap(22.dp)
                    Calls(seen.filter { it.at > from })
                    Gap(14.dp)
                    Text("Гласът Ви остава само в този телефон, като числа, а не като запис. Ако сте настинали и не Ви познае, кажете името още веднъж.", style = T.small, color = C.faint, textAlign = TextAlign.Center)
                }
            }
            Row(Modifier.fillMaxWidth().padding(18.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                when (step) {
                    Lesson.DONE -> { Pill("Отначало", Modifier.weight(1f)) { again() }; Pill("Готово", Modifier.weight(1f), strong = true, onClick = back) }
                    Lesson.AGAIN -> { Pill("Откажи", Modifier.weight(1f), onClick = back); Pill("Отначало", Modifier.weight(1f), strong = true) { again() } }
                    Lesson.SENTENCE -> { Pill("Откажи", Modifier.weight(1f), onClick = back); Pill("Без изречение", Modifier.weight(1f)) { JarvisService.live?.mic?.stopRecording(send = false); step = Lesson.WORK } }
                    else -> Pill("Откажи", Modifier.fillMaxWidth(), onClick = back)
                }
            }
        }
    }
}

/** Who has called lately, and how much it sounded like him. */
@Composable
private fun Calls(l: List<Who.Seen>) = Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
    for (s in l.take(4)) Row(Modifier.fillMaxWidth().glass(tint = if (s.his) C.green else C.amber).padding(horizontal = 16.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(if (s.his) Ico.CHECK else Ico.MUTE, size = 18.dp, color = if (s.his) C.green else C.amber, weight = 2.1f)
        GapW(12.dp)
        Text(if (s.his) "Вашият глас" else "Чужд глас, не му отговарям", Modifier.weight(1f), style = T.small.copy(fontSize = 14.5.sp), color = C.ink)
        Hud("${s.percent}%", color = if (s.his) C.green else C.amber)
    }
}

/** His voice as nobody else's would look: every stroke is a few of the numbers it comes down to. Null: it is still being learnt. */
@Composable
fun Emblem(v: FloatArray?, size: Dp, still: Boolean = false) {
    val t = rememberInfiniteTransition(label = "emblem")
    val turn by if (still || Prefs.qaCalm) remember { mutableStateOf(0f) } else t.animateFloat(0f, 360f, infiniteRepeatable(tween(90_000, easing = LinearEasing)), label = "turn")
    val beat by if (still || Prefs.qaCalm) remember { mutableStateOf(.5f) } else t.animateFloat(0f, 1f, infiniteRepeatable(tween(if (v == null) 700 else 2600), RepeatMode.Reverse), label = "beat")
    Canvas(Modifier.size(size)) {
        val c = Offset(this.size.width / 2, this.size.height / 2)
        val r = this.size.minDimension / 2
        drawCircle(Brush.radialGradient(listOf(C.cyan.copy(alpha = .20f + .10f * beat), Color.Transparent), c, r * .62f), r * .62f, c)
        drawCircle(C.cyan.copy(alpha = .35f), r * .40f, c, style = androidx.compose.ui.graphics.drawscope.Stroke(r * .010f))
        val n = v?.size ?: 72
        for (i in 0 until n) {
            val a = (i * 360f / n + turn) * PI.toFloat() / 180f
            val h = v?.get(i) ?: (.5f + .5f * sin(i * .9f + beat * 9f) * cos(i * .37f - beat * 5f))
            val from = r * .46f
            val to = from + r * (.07f + .42f * h * (.93f + .07f * beat))
            val col = lerp(C.blue, Color(0xFF8CF2FF), h)
            drawLine(col.copy(alpha = .35f + .65f * h), Offset(c.x + cos(a) * from, c.y + sin(a) * from), Offset(c.x + cos(a) * to, c.y + sin(a) * to), r * .020f, StrokeCap.Round)
        }
        // his sign in the middle: three strokes like a voice
        for ((k, h) in listOf(-2 to .09f, -1 to .17f, 0 to .25f, 1 to .15f, 2 to .08f)) {
            val x = c.x + k * r * .085f
            val y = r * h * (.85f + .15f * if (k % 2 == 0) beat else 1 - beat)
            drawLine(Color(0xFFCFF6FF), Offset(x, c.y - y), Offset(x, c.y + y), r * .035f, StrokeCap.Round)
        }
    }
}

/** Whether he listens to one man only, and what is known about that man. */
@Composable
fun OnlyHim(go: (Page) -> Unit, changed: () -> Unit, switch: @Composable (String, String, Boolean, (Boolean) -> Unit) -> Unit) {
    val taught = Who.taught
    val seen by Who.seen.collectAsState()
    switch(
        "Слуша само мен", if (taught) "Не се отзовава на телевизора и на други хора. С копчето работи винаги, който и да говори." else "Първо трябва да Ви чуе: „Джарвис“ пет пъти и едно изречение, около половин минута.", Who.on
    ) { on ->
        if (on && !taught) go(Page.TEACH) else { Prefs.onlyHim = on; if (on) Who.warm() else Who.rest(); changed() }
    }
    if (taught) {
        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Emblem(Who.emblem(), 74.dp, still = true)
            GapW(16.dp)
            Column(Modifier.weight(1f)) {
                Text("Вашият глас", style = T.body, color = C.ink)
                val l = seen.firstOrNull()
                Text(if (l == null) "Стои само в този телефон, като числа." else if (l.his) "Последното повикване: Вие, ${l.percent}%." else "Последното повикване: чужд глас, ${l.percent}%.", style = T.small, color = C.dim)
            }
        }
        Tap("Забрави гласа ми", "Изтрива го от телефона. После отговаря на всички.", end = { Icon(Ico.TRASH, size = 18.dp, color = C.faint) }) { Who.forget(); changed() }
    }
}
