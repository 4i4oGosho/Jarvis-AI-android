package bg.gerdjika.jarvis.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import bg.gerdjika.jarvis.brain.Gemini
import bg.gerdjika.jarvis.core.Card
import bg.gerdjika.jarvis.tools.Apps
import bg.gerdjika.jarvis.tools.Music
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** The answer for the eyes: weather, music, lists, pictures, numbers. */
@Composable
fun CardView(c: Card, modifier: Modifier = Modifier) {
    when (c) {
        is Card.Sky -> SkyCard(c, modifier)
        is Card.Tune -> TuneCard(c, modifier)
        is Card.Rows -> RowsCard(c, modifier)
        is Card.Picture -> Column(modifier.fillMaxWidth().glass().padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Image(c.image.asImageBitmap(), c.title, Modifier.heightIn(max = 230.dp).clip(RoundedCornerShape(14.dp)), contentScale = ContentScale.Fit)
            Text(c.title, Modifier.padding(top = 9.dp), style = T.small, color = C.dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        is Card.Ask -> Column(modifier.fillMaxWidth().glass(tint = C.green).padding(horizontal = 18.dp, vertical = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(c.title, style = T.small, color = C.dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(c.big, style = T.hero.copy(fontSize = 28.sp, lineHeight = 38.sp), color = C.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (c.sub.isNotEmpty()) Text(c.sub, style = T.small, color = C.dim, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Row(Modifier.padding(top = 13.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Pill(c.no, tint = C.red) { c.answer(false) }
                Pill(c.yes, strong = true, tint = C.green) { c.answer(true) }
            }
        }
        is Card.Figure -> Column(
            modifier.fillMaxWidth().glass().then(if (c.tap != null) Modifier.clickable(role = Role.Button) { c.tap.invoke() } else Modifier).padding(horizontal = 18.dp, vertical = 15.dp), horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(c.title, style = T.small, color = C.dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(c.big, style = T.hero.copy(fontSize = if (c.big.length > 12) 28.sp else 38.sp, lineHeight = 46.sp), color = C.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(c.sub, style = T.small, color = C.dim, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun RowsCard(c: Card.Rows, modifier: Modifier) = Column(modifier.fillMaxWidth().glass().padding(horizontal = 16.dp, vertical = 13.dp)) {
    Hud(c.title, color = C.cyan)
    Gap(6.dp)
    val lead = c.rows.maxOf { it.lead.length }.let { if (it > 6) 96.dp else if (it > 2) 62.dp else 30.dp }              // one column for all of them
    for (r in c.rows) Row(
        Modifier.fillMaxWidth().then(if (r.tap != null) Modifier.clickable(role = Role.Button) { r.tap.invoke() } else Modifier).padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically
    ) {
        if (r.lead.isNotEmpty()) Text(r.lead, Modifier.width(lead), style = T.hud.copy(fontSize = 12.sp), color = C.cyan, maxLines = 1)
        Column(Modifier.weight(1f)) {
            Text(r.text, style = T.body.copy(fontSize = 15.sp, lineHeight = 20.sp), color = C.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (r.sub.isNotEmpty()) Text(r.sub, style = T.small.copy(fontSize = 12.5.sp, lineHeight = 16.sp), color = C.dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (r.tap != null) Icon(Ico.CHEVRON, size = 16.dp, color = C.faint)
    }
}

// ---------------------------------------------------------------------- music

@Composable
private fun picture(url: String, given: Bitmap?): Bitmap? {
    val b by produceState(given, url, given) {
        if (value == null && url.startsWith("https://")) value = withContext(Dispatchers.IO) {
            runCatching { Gemini.http.newCall(Request.Builder().url(url).build()).execute().use { r -> r.body!!.bytes().let { BitmapFactory.decodeByteArray(it, 0, it.size) } } }.getOrNull()
        }
    }
    return b
}

@Composable
private fun TuneCard(c: Card.Tune, modifier: Modifier) {
    val art = picture(c.art, c.pic)
    Row(
        modifier.fillMaxWidth().glass().clickable(role = Role.Button) { Music.names.entries.firstOrNull { it.value == c.app }?.let { e -> Apps.byPackage(e.key)?.let { Apps.launch(it) } } }.padding(13.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(64.dp).clip(RoundedCornerShape(13.dp)).background(Brush.linearGradient(listOf(C.blue.copy(alpha = .5f), Color(0xFF0A141F)))), contentAlignment = Alignment.Center) {
            if (art != null) Image(art.asImageBitmap(), null, Modifier.size(64.dp), contentScale = ContentScale.Crop) else Icon(Ico.PLAY, size = 24.dp, color = C.ink)
        }
        GapW(14.dp)
        Column(Modifier.weight(1f)) {
            Text(c.title, style = T.title.copy(fontSize = 17.sp), color = C.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (c.artist.isNotEmpty()) Text(c.artist, style = T.small.copy(fontSize = 14.sp), color = C.dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (c.app.isNotEmpty()) Hud(c.app, Modifier.padding(top = 3.dp), C.faint)
        }
        GapW(10.dp)
        Bars()
    }
}

/** A small equaliser; it only says "this is sound". */
@Composable
private fun Bars() {
    val t by rememberInfiniteTransition(label = "bars").animateFloat(0f, (2 * PI).toFloat(), infiniteRepeatable(tween(2400, easing = LinearEasing), RepeatMode.Restart), label = "t")
    Canvas(Modifier.size(26.dp, 22.dp)) {
        val w = size.width / 7
        for (i in 0..3) {
            val h = size.height * (.32f + .30f * (1 + sin(t * (i + 2) + i * 1.7f)) * .9f)
            drawRoundRect(C.cyan, Offset(i * w * 2, size.height - h), Size(w, h), androidx.compose.ui.geometry.CornerRadius(w / 2))
        }
    }
}

// ---------------------------------------------------------------------- weather

val SKY_BG = mapOf(
    0 to "ясно", 1 to "почти ясно", 2 to "разкъсана облачност", 3 to "облачно", 45 to "мъгла", 48 to "мъгла", 51 to "слабо ръмене", 53 to "ръмене", 55 to "силно ръмене", 56 to "леден дъжд", 57 to "леден дъжд",
    61 to "слаб дъжд", 63 to "дъжд", 65 to "силен дъжд", 66 to "леден дъжд", 67 to "леден дъжд", 68 to "дъжд със сняг", 69 to "дъжд със сняг", 71 to "слаб сняг", 73 to "сняг", 75 to "силен сняг", 77 to "снежни зърна", 80 to "превалявания", 81 to "превалявания",
    82 to "порой", 85 to "снежни превалявания", 86 to "силни снеговалежи", 95 to "гръмотевици", 96 to "буря с град", 99 to "буря с град"
)

@Composable
private fun SkyCard(c: Card.Sky, modifier: Modifier) = Column(modifier.fillMaxWidth().glass().padding(horizontal = 16.dp, vertical = 14.dp)) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        SkyIcon(c.code, c.night, 62.dp, alive = true)
        GapW(12.dp)
        Text(if (c.focus == 1) "${c.temp}°" else "${c.temp}°", style = T.hero.copy(fontSize = 44.sp, lineHeight = 48.sp), color = C.ink)
        GapW(14.dp)
        Column(Modifier.weight(1f)) {
            Text(c.place.ifEmpty { "Навън" } + when (c.focus) { 1 -> ", утре"; -1 -> ", тази седмица"; else -> "" }, style = T.title.copy(fontSize = 16.sp, lineHeight = 20.sp), color = C.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(SKY_BG[c.code] ?: "", style = T.small, color = C.dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(if (c.focus == 1) "сутринта ${c.feels}°" else "усеща се ${c.feels}°, вятър ${c.wind} км/ч", style = T.small.copy(fontSize = 12.5.sp), color = C.dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
    Gap(10.dp)
    if (c.focus == -1) Week(c.days) else Hours(c.hours)
}

@Composable
private fun Hours(l: List<Card.Hour>) {
    if (l.size < 3) return
    Canvas(Modifier.fillMaxWidth().height(34.dp)) {
        val lo = l.minOf { it.temp }
        val hi = maxOf(l.maxOf { it.temp }, lo + 1)
        val step = size.width / l.size
        fun p(i: Int) = Offset(step * (i + .5f), size.height * (.12f + .72f * (1 - (l[i].temp - lo).toFloat() / (hi - lo))))
        val line = Path().apply {
            moveTo(p(0).x, p(0).y)
            for (i in 1 until l.size) {
                val a = p(i - 1)
                val b = p(i)
                cubicTo((a.x + b.x) / 2, a.y, (a.x + b.x) / 2, b.y, b.x, b.y)
            }
        }
        val under = Path().apply { addPath(line); lineTo(p(l.size - 1).x, size.height); lineTo(p(0).x, size.height); close() }
        drawPath(under, Brush.verticalGradient(listOf(C.cyan.copy(alpha = .26f), Color.Transparent)))
        drawPath(line, C.cyan, style = Stroke(1.8.dp.toPx(), cap = StrokeCap.Round))
        for (i in l.indices) drawCircle(C.ink, 2.2.dp.toPx(), p(i))
    }
    Row(Modifier.fillMaxWidth()) {
        for (h in l) Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("${h.temp}°", style = T.small.copy(fontSize = 13.sp, fontWeight = FontWeight.Medium), color = C.ink)
            SkyIcon(h.code, h.time.take(2).toIntOrNull()?.let { it !in 7..18 } == true, 21.dp)
            Text(h.time.take(2), style = T.hud.copy(fontSize = 10.sp), color = C.faint)
        }
    }
    val wet = l.maxOf { it.rain }
    if (wet >= 25) Text("Вероятност за валежи до $wet%", Modifier.padding(top = 7.dp), style = T.small.copy(fontSize = 12.5.sp), color = C.dim)
}

@Composable
private fun Week(l: List<Card.Day>) {
    val lo = l.minOf { it.low }
    val hi = maxOf(l.maxOf { it.high }, lo + 1)
    for (d in l) Row(Modifier.fillMaxWidth().padding(vertical = 2.5.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(d.name, Modifier.width(34.dp), style = T.small, color = C.dim)
        SkyIcon(d.code, false, 20.dp)
        Text("${d.low}°", Modifier.width(38.dp), style = T.small, color = C.faint, textAlign = TextAlign.End)
        Canvas(Modifier.weight(1f).height(5.dp).padding(horizontal = 9.dp)) {
            val a = size.width * (d.low - lo) / (hi - lo)
            val b = size.width * (d.high - lo) / (hi - lo)
            drawRoundRect(C.glass, size = size, cornerRadius = androidx.compose.ui.geometry.CornerRadius(size.height))
            drawRoundRect(Brush.horizontalGradient(listOf(C.blue, C.cyan, C.amber)), Offset(a, 0f), Size(maxOf(b - a, size.height), size.height), androidx.compose.ui.geometry.CornerRadius(size.height))
        }
        Text("${d.high}°", Modifier.width(30.dp), style = T.small, color = C.ink)
        Text(if (d.rain >= 20) "${d.rain}%" else "", Modifier.width(38.dp), style = T.hud, color = C.cyan, textAlign = TextAlign.End)
    }
}

/** Drawn, not a font or a picture, so that it belongs to the hologram: sun, moon, cloud, rain, snow, fog, lightning. */
@Composable
fun SkyIcon(code: Int, night: Boolean, size: Dp, alive: Boolean = false) {
    val t = if (alive) rememberInfiniteTransition(label = "sky").animateFloat(0f, 1f, infiniteRepeatable(tween(9000, easing = LinearEasing), RepeatMode.Restart), label = "t").value else .15f
    Canvas(Modifier.size(size)) {
        val clear = code <= 1
        val some = code == 2
        val cloudy = code >= 3
        val u = this.size.width / 24f
        if (clear || some) {
            val c = if (some) Offset(15.4f * u, 8.6f * u) else Offset(12 * u, 12 * u)
            val r = if (some) 3.6f * u else 4.6f * u
            if (night) moon(c, r * 1.25f) else sun(c, r, t, u)
        }
        if (some) cloud(1.2f, 12.4f, .82f, u, t)
        if (cloudy) cloud(2f, if (code in 51..99) 9.4f else 11.6f, 1f, u, t)
        when (code) {
            45, 48 -> for (i in 0..2) drawLine(C.dim, Offset((4 + i) * u, (18.2f + i * 2) * u), Offset((19 - i) * u, (18.2f + i * 2) * u), 1.3f * u, StrokeCap.Round)
            in 51..69, in 80..82 -> for (i in 0..2) {
                val f = (t * 6 + i * .33f) % 1f
                drawLine(C.cyan.copy(alpha = 1 - f * .7f), Offset((8.2f + i * 4) * u - f * u, (16.6f + f * 3.4f) * u), Offset((7.4f + i * 4) * u - f * u, (18.6f + f * 3.4f) * u), 1.4f * u, StrokeCap.Round)
            }
            in 71..77, 85, 86 -> for (i in 0..2) {
                val f = (t * 2.4f + i * .37f) % 1f
                drawCircle(C.ink.copy(alpha = 1 - f * .7f), .95f * u, Offset((7.8f + i * 4.2f + sin(f * 6f) * .5f) * u, (17f + f * 5f) * u))
            }
            in 95..99 -> drawPath(Path().apply { moveTo(12.6f * u, 14.6f * u); lineTo(9.6f * u, 19f * u); lineTo(12f * u, 19f * u); lineTo(10.8f * u, 22.8f * u); lineTo(14.8f * u, 17.6f * u); lineTo(12.4f * u, 17.6f * u); close() }, C.amber)
        }
    }
}

private fun DrawScope.sun(c: Offset, r: Float, t: Float, u: Float) {
    drawCircle(Brush.radialGradient(listOf(C.amber.copy(alpha = .45f), Color.Transparent), c, r * 2.6f), r * 2.6f, c)
    drawCircle(Brush.radialGradient(listOf(Color(0xFFFFE3A8), C.amber), c, r), r, c)
    rotate(t * 45, c) {
        for (i in 0 until 8) {
            val a = i * PI / 4
            val x = cos(a).toFloat()
            val y = sin(a).toFloat()
            drawLine(C.amber, Offset(c.x + x * r * 1.45f, c.y + y * r * 1.45f), Offset(c.x + x * r * 1.95f, c.y + y * r * 1.95f), 1.25f * u, StrokeCap.Round)
        }
    }
}

private fun DrawScope.moon(c: Offset, r: Float) {
    drawCircle(Brush.radialGradient(listOf(C.cyan.copy(alpha = .28f), Color.Transparent), c, r * 2.2f), r * 2.2f, c)
    val p = Path().apply {
        fillType = PathFillType.EvenOdd
        addOval(androidx.compose.ui.geometry.Rect(c, r))
    }
    val bite = Path().apply { addOval(androidx.compose.ui.geometry.Rect(Offset(c.x + r * .55f, c.y - r * .32f), r * .88f)) }
    drawPath(Path().apply { op(p, bite, androidx.compose.ui.graphics.PathOperation.Difference) }, Color(0xFFDCEBFF))
}

private fun DrawScope.cloud(x: Float, y: Float, k: Float, u: Float, t: Float) {
    val dx = sin(t * 2 * PI).toFloat() * .35f * u
    fun c(cx: Float, cy: Float, r: Float) = androidx.compose.ui.geometry.Rect(Offset((x + cx * k) * u + dx, (y + cy * k) * u), r * k * u)
    val p = Path()
    for (o in listOf(c(5f, 3.2f, 3.4f), c(10f, 0f, 5f), c(15.4f, 2.2f, 4.2f))) p.op(p, Path().apply { addOval(o) }, androidx.compose.ui.graphics.PathOperation.Union)
    val base = Path().apply {
        addRoundRect(androidx.compose.ui.geometry.RoundRect((x + 1.6f * k) * u + dx, (y + 2.4f * k) * u, (x + 19.6f * k) * u + dx, (y + 6.6f * k) * u, androidx.compose.ui.geometry.CornerRadius(2.1f * k * u)))
    }
    p.op(p, base, androidx.compose.ui.graphics.PathOperation.Union)
    drawPath(p, Brush.verticalGradient(listOf(Color(0xFFDFEEFA), Color(0xFF7F9DB5)), (y - 5 * k) * u, (y + 7 * k) * u))
}

@Composable
fun Dot(color: Color, size: Dp = 8.dp) = Box(Modifier.size(size).clip(CircleShape).background(color))

@Composable
fun Spread(content: @Composable () -> Unit) = Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) { content() }
