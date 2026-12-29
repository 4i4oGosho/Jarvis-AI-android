package bg.gerdjika.jarvis.ui

import android.media.AudioManager
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleStartEffect
import bg.gerdjika.jarvis.audio.Claps
import bg.gerdjika.jarvis.audio.Claps.Kind
import bg.gerdjika.jarvis.audio.Lesson
import bg.gerdjika.jarvis.core.Bus
import bg.gerdjika.jarvis.core.JLog
import bg.gerdjika.jarvis.core.Prefs
import bg.gerdjika.jarvis.service.JarvisService
import bg.gerdjika.jarvis.service.Still
import bg.gerdjika.jarvis.tools.Music
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * What has come of two claps, or of one, in words that help him do it better the next time. [left]: so many more, and he is known by them;
 * [odd]: they did not sound like those before.
 */
internal fun verdict(h: Claps.Heard?, left: Int = 0, odd: Boolean = false): Pair<String, String> {
    fun sec(ms: Int) = String.format(Locale.US, "%.2f", ms / 1000f).replace('.', ',')
    return when (h?.kind) {
        null -> "Пляснете два пъти" to "Както Ви е удобно, и после секунда тишина. Телефонът да лежи на масата, а Вие да сте там, откъдето ще го викате."
        Kind.ONE -> "Едно…" to "Чух го. Сега второто."
        Kind.TWO -> "Чух Ви, сър" to "Две пляскания, ${sec(h.gap)} сек между тях."
        Kind.ALONE -> "Само едно" to "Второто не дойде или беше съвсем тихо. Нужни са точно две."
        Kind.DULL -> "Това не беше пляскане" to "Прозвуча като глас или нещо друго, което не секва веднага."
        Kind.QUICK -> "Твърде бързо" to "Между двете имаше ${sec(h.gap)} сек. Оставете малко повече."
        Kind.SLOW -> "Твърде бавно" to "Между двете имаше ${sec(h.gap)} сек. Нужна е около половин."
        Kind.MANY -> "Бяха повече от две" to "Точно две, а после тишина."
        Kind.UNEVEN -> "Двете са твърде различни" to "Едното беше много по-силно от другото."
        Kind.NOISE -> "Тук е шумно" to "Чух ги, но преди, между или след тях имаше и друг шум."
        Kind.OTHER, Kind.FAINT, Kind.ECHO -> when {
            odd -> "Чух двете, но другояче" to "Не звучаха като предишните. Още веднъж по същия начин, и ще запомня и тях."
            left == 0 -> "Готово, сър" to "Нататък ги познавам и така."
            left == 1 -> "Чух двете" to "Още веднъж така, и ще Ви познавам по тях."
            else -> "Чух двете" to "Още $left пъти така, и ще Ви познавам по тях."
        }
    }
}

/** Where he tries out his clapping: he sees at once whether it was heard, why not, and what else has to be so. After three alike he is known by them, whatever his hands sound like. */
@Composable
fun ClapPage(go: (Page) -> Unit, back: () -> Unit) {
    val ctx = LocalContext.current
    val tries = remember { mutableStateListOf<Claps.Heard>() }            // the newest first
    val said = remember { mutableStateMapOf<Claps.Heard, Pair<String, String>>() }
    var last by remember { mutableStateOf<Claps.Heard?>(null) }
    var beats by remember { mutableIntStateOf(0) }                        // so many noises, each sends out a ring
    var lit by remember { mutableIntStateOf(0) }                          // which of the two he has just heard
    var steps by remember { mutableIntStateOf(if (Prefs.clapKnown) Lesson.WANTED else 0) }
    var shake by remember { mutableStateOf<Float?>(null) }
    var music by remember { mutableStateOf(false) }
    var call by remember { mutableStateOf(false) }
    var hears by remember { mutableStateOf(true) }
    var v by remember { mutableIntStateOf(0) }
    var here by remember { mutableStateOf(false) }

    // it lasts only as long as this page is in front of him, and for so long nobody comes when he claps
    LifecycleStartEffect(Unit) {
        Bus.calibrating = true
        here = true
        if (Prefs.off) JarvisService.back(ctx) else if (JarvisService.live?.hearing != true) JarvisService.start(ctx)
        onStopOrDispose {
            Bus.calibrating = false
            here = false
            JarvisService.live?.let { s -> s.mic.clapTest = null; kotlin.concurrent.thread { s.mic.release("claps"); s.applyListening() } }
            Bus.level = 0f
        }
    }
    LaunchedEffect(here) {
        if (!here) return@LaunchedEffect
        val still = Still(ctx)
        val am = ctx.getSystemService(AudioManager::class.java)
        try {
            while (true) {                                                // what else has to be so
                still.watch()
                shake = still.tremble()
                music = am.isMusicActive && !Music.screenElsewhere()
                call = am.mode != AudioManager.MODE_NORMAL
                hears = JarvisService.live?.hearing == true
                delay(400)
            }
        } finally { still.rest() }
    }
    LaunchedEffect(here) {
        if (!here) return@LaunchedEffect
        while (JarvisService.live?.hearing != true) delay(100)
        val m = JarvisService.live?.mic ?: return@LaunchedEffect
        withContext(Dispatchers.IO) { m.hold("claps") }
        val heard = Channel<Claps.Heard>(Channel.UNLIMITED)
        m.clapTest = { heard.trySend(it) }
        var thud: Job? = null
        var read = 0L                                                    // a verdict stays long enough to be read
        steps = withContext(Dispatchers.IO) { m.clapLesson.steps }
        while (true) {
            val h = heard.receive()
            val now = System.currentTimeMillis()
            if (h.gap == 0 && h.loud <= Claps.FLOOR - 4) continue        // far too soft to be meant for him
            if (h.gap == 0 && h.kind == Kind.DULL) {                      // a word, a step, a cup: only worth a remark when nothing else comes of it
                beats++
                thud?.cancel()
                if (lit == 0 && now - read > 2500) thud = launch { delay(900); last = h }
                continue
            }
            thud?.cancel()
            if (h.kind == Kind.ONE) { beats++; lit = if (lit == 1) 2 else 1; last = h; continue }
            lit = 0
            val two = h.two()
            var odd = false
            if (two != null) {
                val known = Prefs.clapKnown
                val l = withContext(Dispatchers.Default) { m.learnClaps(two); m.clapLesson }
                steps = l.steps
                odd = two !in l.good && l.all.size > 1
                if (l.done && !known) JLog.i("claps", "learnt how he claps, from ${l.good.size} of ${l.all.size}: down to ${l.floor.toInt()} dB, fades ${"%.1f".format(l.fade)}, ${l.good.joinToString { "${it.gap}" }} ms apart")
            }
            said[h] = verdict(h, Lesson.WANTED - steps, odd)
            last = h
            read = now
            tries.add(0, h)
            JLog.i("claps", "tried: ${h.kind.name.lowercase()}, ${h.knocks.joinToString(" and ") { "${it.peak.toInt()} dB fading ${it.fade.toInt()}" }}, ${h.gap} ms apart, hands ${"%.2f".format(h.hands)} and ${"%.2f".format(h.least)}, lesson $steps${if (odd) ", unlike the others" else ""}, trembles ${shake?.let { "%.3f".format(it) } ?: "?"}: ${h.figures()}")
        }
    }
    val words = rememberCoroutineScope()
    fun again() { tries.clear(); said.clear(); last = null; lit = 0; steps = 0; words.launch(Dispatchers.Default) { JarvisService.live?.mic?.learnClaps(null) } }

    Sheet {
        Column(Modifier.fillMaxSize().navigationBarsPadding()) {
            TopBar("Тест за пляскането", back)
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Hands(beats, lit, last, 176.dp)
                val x = last
                val done = steps >= Lesson.WANTED
                val moves = (shake ?: 0f) > if (done) Still.BED else Still.LIMIT
                val (head, own) = x?.let { said[it] } ?: verdict(x)
                val good = x?.kind == Kind.TWO || head.startsWith("Готово")
                val sub = if (good && moves) "Но телефонът се движи. Оставете го на масата, иначе няма да дойда." else own
                Column(Modifier.fillMaxWidth().heightIn(min = 118.dp).padding(horizontal = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(head, style = T.hero.copy(fontSize = 28.sp), color = if (good) C.green else C.ink, textAlign = TextAlign.Center)
                    Gap(8.dp)
                    Text(sub, style = T.body, color = C.dim, textAlign = TextAlign.Center)
                }
                Gap(10.dp)
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    for (i in 0 until Lesson.WANTED) {
                        Box(Modifier.size(40.dp).clip(CircleShape).background(if (i >= steps) C.glass else (if (done) C.green else C.cyan).copy(alpha = .28f)), contentAlignment = Alignment.Center) {
                            if (i < steps) Icon(Ico.CHECK, size = 18.dp, color = C.ink, weight = 2.2f) else Text("${i + 1}", style = T.small, color = C.faint)
                        }
                    }
                }
                Gap(10.dp)
                val off = remember(v) { Prefs.claps == "off" }
                Text(
                    if (!done) "Три пъти по същия начин, и Ви познавам по тях." else "Познавам как пляскате Вие. " + if (off) "Остава да изберете какво да правят." else "Всяко следващо тук ме учи още.",
                    style = T.small.copy(fontWeight = if (done) FontWeight.SemiBold else FontWeight.Normal), color = if (done) C.green else C.faint, textAlign = TextAlign.Center
                )
                if (tries.isNotEmpty()) {
                    Gap(16.dp)
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(7.dp)) { for (h in tries.take(3)) Try(h, (said[h] ?: verdict(h)).first) }
                }

                Heading("Какво да правят и кога")
                Panel {
                    androidx.compose.runtime.key(v) {
                        val paused = Prefs.pausedUntil > System.currentTimeMillis()
                        ClapsMean { v++ }
                        Gap(8.dp)
                        Condition(!off, "Включено е", "Изключено е: и да Ви чуе, няма да дойде.")
                        Condition(hears && Prefs.listening && !paused, "Джарвис слуша", if (!hears) "Още няма микрофон." else "Слушането е спряно от настройките.")
                        Condition(!moves, "Телефонът лежи неподвижно", "Телефонът се движи. В ръка, в джоб и в кола не важи.")
                        Condition(!music, "От телефона не свири нищо", "От телефона свири нещо. Във всяка песен има пляскане, затова тогава не важи.")
                        Condition(!call, "Не говорите по телефона", "Говорите по телефона.")
                        Gap(4.dp)
                        Note("Екранът може да е тъмен или светнат, стига телефонът да не е в ръка.")
                    }
                }
                Gap(18.dp)
            }
            Row(Modifier.fillMaxWidth().padding(18.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (!hears && !Prefs.off) Pill("Микрофон", Modifier.weight(1f), tint = C.amber) { go(Page.SETUP) }
                Pill("Отначало", Modifier.weight(1f)) { again() }
                Pill("Готово", Modifier.weight(1f), strong = true, onClick = back)
            }
        }
    }
}

/** What they are to do. */
@Composable
fun ClapsMean(changed: () -> Unit) =
    Choice("Две пляскания", listOf("off" to "Нищо", "call" to "Викат Джарвис", "home" to "Протокол „Прибрах се“"), Prefs.claps) { Prefs.claps = it; JarvisService.live?.applyListening(); changed() }

@Composable
private fun Condition(ok: Boolean, yes: String, no: String) = Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
    Icon(if (ok) Ico.CHECK else Ico.CLOSE, size = 18.dp, color = if (ok) C.green else C.amber, weight = 2.1f)
    GapW(12.dp)
    Text(if (ok) yes else no, Modifier.weight(1f), style = T.small.copy(fontSize = 14.5.sp), color = if (ok) C.ink else C.amber)
}

@Composable
private fun Try(h: Claps.Heard, said: String) {
    val yes = h.kind == Kind.TWO
    val near = !yes && h.pair
    val tint = if (yes) C.green else if (near) C.cyan else C.amber
    Row(Modifier.fillMaxWidth().glass(tint = tint).padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(if (yes || near) Ico.CHECK else Ico.CLOSE, size = 17.dp, color = tint, weight = 2.1f)
        GapW(12.dp)
        Text(said, Modifier.weight(1f), style = T.small.copy(fontSize = 14.5.sp), color = C.ink)
        Hud(if (h.gap == 0) "" else String.format(Locale.US, "%.2f сек", h.gap / 1000f).replace('.', ','), color = C.dim)
    }
}

/** Two lamps for two claps. Every noise sends out a ring, and between them one sees how loud the room is. */
@Composable
private fun Hands(beats: Int, lit: Int, h: Claps.Heard?, size: androidx.compose.ui.unit.Dp) {
    val ring = remember { Animatable(1f) }
    LaunchedEffect(beats) { if (beats > 0) { ring.snapTo(0f); ring.animateTo(1f, tween(620, easing = LinearOutSlowInEasing)) } }
    var room by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) { while (true) { room += (Bus.level - room) * .35f; delay(if (Prefs.qaCalm) 400 else 40) } }
    val both = h != null && h.pair
    val tint by animateColorAsState(if (h?.kind == Kind.TWO) C.green else if (h != null && h.kind != Kind.ONE && !both) C.amber else C.cyan, tween(260), label = "tint")
    Canvas(Modifier.size(size)) {
        val c = Offset(this.size.width / 2, this.size.height / 2)
        val r = this.size.minDimension / 2
        drawCircle(Brush.radialGradient(listOf(tint.copy(alpha = .10f + .30f * room), Color.Transparent), c, r), r, c)
        drawCircle(C.glassEdge, r * .56f, c, style = Stroke(1.2f * density))
        drawCircle(tint.copy(alpha = .75f), r * (.56f + .10f * room), c, style = Stroke(2f * density))
        if (ring.value < 1f) drawCircle(tint.copy(alpha = (1 - ring.value) * .8f), r * (.56f + .42f * ring.value), c, style = Stroke(2.4f * density))
        for (k in 1..2) {
            val x = c.x + (if (k == 1) -1 else 1) * r * .20f
            val on = both || lit >= k
            if (on) drawCircle(Brush.radialGradient(listOf(tint.copy(alpha = .55f), Color.Transparent), Offset(x, c.y), r * .26f), r * .26f, Offset(x, c.y))
            drawCircle(if (on) tint else C.faint.copy(alpha = .55f), r * .105f, Offset(x, c.y))
        }
    }
}
