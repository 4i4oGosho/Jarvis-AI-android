package bg.gerdjika.jarvis.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import bg.gerdjika.jarvis.R
import bg.gerdjika.jarvis.core.Phase

object C {
    val void = Color(0xFF03060B)
    val ink = Color(0xFFEAF6FF)
    val dim = Color(0xFF8FA9BC)
    val faint = Color(0xFF5A7083)
    val cyan = Color(0xFF4FD8FF)
    val blue = Color(0xFF1FA2FF)
    val amber = Color(0xFFFFB347)
    val red = Color(0xFFFF6B6B)
    val green = Color(0xFF5BE3B0)
    val glass = Color(0x14A8DCFF)
    val glassEdge = Color(0x2E8FD6FF)

    fun of(p: Phase) = when (p) {
        Phase.THINKING -> amber
        Phase.ERROR -> red
        Phase.OFF -> faint
        Phase.LISTENING -> Color(0xFF6FF0FF)
        else -> cyan
    }
}

@OptIn(ExperimentalTextApi::class)
private fun exo(w: Int) = Font(R.font.exo2, FontWeight(w), variationSettings = FontVariation.Settings(FontVariation.weight(w)))

@OptIn(ExperimentalTextApi::class)
private fun mono(w: Int) = Font(R.font.jbmono, FontWeight(w), variationSettings = FontVariation.Settings(FontVariation.weight(w)))

val Exo = FontFamily(exo(300), exo(400), exo(500), exo(600), exo(700))
val Mono = FontFamily(mono(400), mono(600))

object T {
    val hero = TextStyle(fontFamily = Exo, fontWeight = FontWeight.Light, fontSize = 27.sp, lineHeight = 34.sp, letterSpacing = 0.2.sp)
    val title = TextStyle(fontFamily = Exo, fontWeight = FontWeight.Medium, fontSize = 18.sp, lineHeight = 24.sp)
    val body = TextStyle(fontFamily = Exo, fontWeight = FontWeight.Normal, fontSize = 16.sp, lineHeight = 23.sp)
    val small = TextStyle(fontFamily = Exo, fontWeight = FontWeight.Normal, fontSize = 13.5.sp, lineHeight = 19.sp)
    val hud = TextStyle(fontFamily = Mono, fontWeight = FontWeight.Normal, fontSize = 10.5.sp, lineHeight = 15.sp, letterSpacing = 0.8.sp)
}

@Composable
fun JarvisTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = C.cyan, onPrimary = C.void, background = C.void, onBackground = C.ink, surface = C.void, onSurface = C.ink,
            secondary = C.blue, error = C.red, surfaceVariant = Color(0xFF0D1A26), onSurfaceVariant = C.dim, outline = C.glassEdge
        )
    ) { CompositionLocalProvider(LocalContentColor provides C.ink, content = content) }
}

/** Thin lit glass: the one surface everything in the interface is made of. */
fun Modifier.glass(shape: RoundedCornerShape = RoundedCornerShape(22.dp), strength: Float = 1f, tint: Color = C.cyan): Modifier = this
    .clip(shape)
    .background(Brush.verticalGradient(listOf(Color(0xFF16283A).copy(alpha = .62f * strength), Color(0xFF0A141F).copy(alpha = .72f * strength))))
    .border(1.dp, Brush.verticalGradient(listOf(tint.copy(alpha = .34f), tint.copy(alpha = .08f))), shape)

@Composable
fun Panel(modifier: Modifier = Modifier, pad: PaddingValues = PaddingValues(18.dp), content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().glass().padding(pad), content = content)
}

@Composable
fun Hud(text: String, modifier: Modifier = Modifier, color: Color = C.dim) = Text(text.uppercase(), modifier, color = color, style = T.hud, maxLines = 1)

@Composable
fun Pill(text: String, modifier: Modifier = Modifier, strong: Boolean = false, tint: Color = C.cyan, enabled: Boolean = true, onClick: () -> Unit) {
    val src = remember { MutableInteractionSource() }
    val down by src.collectIsPressedAsState()
    val s by animateFloatAsState(if (down) .965f else 1f, tween(110), label = "press")
    val shape = RoundedCornerShape(50)
    Box(
        modifier.scale(s).defaultMinSize(minHeight = 46.dp).clip(shape)
            .background(
                if (strong) Brush.horizontalGradient(listOf(tint, Color(0xFF2E9BFF).takeIf { tint == C.cyan } ?: tint.copy(alpha = .8f)))
                else Brush.verticalGradient(listOf(tint.copy(alpha = .13f), tint.copy(alpha = .06f)))
            )
            .border(1.dp, tint.copy(alpha = if (strong) 0f else .34f), shape)
            .clickable(src, null, enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 11.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(text, color = (if (strong) C.void else C.ink).copy(alpha = if (enabled) 1f else .45f), style = T.body.copy(fontWeight = FontWeight.Medium, fontSize = 15.sp), maxLines = 1)
    }
}

@Composable
fun Switch(on: Boolean, onChange: (Boolean) -> Unit) {
    val x by animateDpAsState(if (on) 23.dp else 3.dp, tween(200), label = "knob")
    val c by animateColorAsState(if (on) C.cyan else C.faint, tween(200), label = "track")
    Box(
        Modifier.size(50.dp, 30.dp).clip(CircleShape).background(c.copy(alpha = if (on) .28f else .16f)).border(1.dp, c.copy(alpha = .6f), CircleShape)
            .clickable(remember { MutableInteractionSource() }, null, role = Role.Switch) { onChange(!on) }
    ) {
        Box(Modifier.offset(x, 3.dp).size(24.dp).drawBehind { if (on) drawCircle(Brush.radialGradient(listOf(C.cyan.copy(alpha = .55f), Color.Transparent), radius = size.width), size.width) }.clip(CircleShape).background(if (on) C.ink else C.dim))
    }
}

enum class Ico { MIC, STOP, KEYS, GEAR, BACK, CHECK, WARN, CLOSE, LIST, SEND, CHEVRON, PLAY, COPY, TRASH, LINK, NOTE, SPARK, TV, POWER, HOUSE, PLUS, MINUS, UP, DOWN, RETURN, MUTE, CLAP, ROLL, LIGHT, EYE, FLIP }

/** Icons drawn as strokes, so they match the hairlines of the hologram. */
@Composable
fun Icon(i: Ico, modifier: Modifier = Modifier, size: Dp = 22.dp, color: Color = LocalContentColor.current, weight: Float = 1.7f) {
    Canvas(modifier.size(size)) {
        val u = this.size.width / 24f
        val st = Stroke(weight * u, cap = StrokeCap.Round, join = StrokeJoin.Round)
        fun o(x: Float, y: Float) = Offset(x * u, y * u)
        fun line(vararg p: Float) {
            val path = Path()
            path.moveTo(p[0] * u, p[1] * u)
            var k = 2
            while (k < p.size) { path.lineTo(p[k] * u, p[k + 1] * u); k += 2 }
            drawPath(path, color, style = st)
        }
        when (i) {
            Ico.MIC -> {
                drawRoundRect(color, o(9f, 3f), androidx.compose.ui.geometry.Size(6 * u, 11 * u), androidx.compose.ui.geometry.CornerRadius(3 * u), style = st)
                drawArc(color, 0f, 180f, false, o(5.5f, 5f), androidx.compose.ui.geometry.Size(13 * u, 13 * u), style = st)
                line(12f, 18f, 12f, 21f); line(9f, 21f, 15f, 21f)
            }
            Ico.STOP -> drawRoundRect(color, o(7f, 7f), androidx.compose.ui.geometry.Size(10 * u, 10 * u), androidx.compose.ui.geometry.CornerRadius(2.4f * u))
            Ico.KEYS -> {
                drawRoundRect(color, o(2.5f, 6f), androidx.compose.ui.geometry.Size(19 * u, 12 * u), androidx.compose.ui.geometry.CornerRadius(2.6f * u), style = st)
                for (x in listOf(6.5f, 10.2f, 13.9f, 17.6f)) drawCircle(color, .95f * u, o(x, 10.2f))
                line(8f, 14.4f, 16f, 14.4f)
            }
            Ico.GEAR -> {
                line(4f, 7f, 20f, 7f); line(4f, 12f, 20f, 12f); line(4f, 17f, 20f, 17f)
                for ((x, y) in listOf(15f to 7f, 8f to 12f, 13f to 17f)) { drawCircle(C.void, 2.7f * u, o(x, y)); drawCircle(color, 2.1f * u, o(x, y), style = st) }
            }
            Ico.BACK -> line(14.5f, 5f, 7.5f, 12f, 14.5f, 19f)
            Ico.CHEVRON -> line(9.5f, 5.5f, 16f, 12f, 9.5f, 18.5f)
            Ico.CHECK -> line(5f, 12.5f, 10f, 17.5f, 19.5f, 7f)
            Ico.WARN -> { line(12f, 4f, 21f, 19.5f, 3f, 19.5f, 12f, 4f); line(12f, 10f, 12f, 14f); drawCircle(color, 1f * u, o(12f, 16.8f)) }
            Ico.CLOSE -> { line(6f, 6f, 18f, 18f); line(18f, 6f, 6f, 18f) }
            Ico.LIST -> { line(9f, 7f, 20f, 7f); line(9f, 12f, 20f, 12f); line(9f, 17f, 20f, 17f); for (y in listOf(7f, 12f, 17f)) drawCircle(color, 1.2f * u, o(4.6f, y)) }
            Ico.SEND -> { line(12f, 20f, 12f, 4.5f); line(5.5f, 11f, 12f, 4.5f, 18.5f, 11f) }
            Ico.PLAY -> { val p = Path(); p.moveTo(8 * u, 5.5f * u); p.lineTo(18.5f * u, 12 * u); p.lineTo(8 * u, 18.5f * u); p.close(); drawPath(p, color) }
            Ico.COPY -> {
                drawRoundRect(color, o(8f, 8f), androidx.compose.ui.geometry.Size(12 * u, 12 * u), androidx.compose.ui.geometry.CornerRadius(2.4f * u), style = st)
                line(16f, 4.5f, 6.5f, 4.5f, 4.5f, 6.5f, 4.5f, 16f)
            }
            Ico.TRASH -> { line(4.5f, 7f, 19.5f, 7f); line(9f, 7f, 10f, 4f, 14f, 4f, 15f, 7f); line(6.5f, 7f, 7.5f, 20f, 16.5f, 20f, 17.5f, 7f) }
            Ico.NOTE -> { line(6f, 3.5f, 14.5f, 3.5f, 19f, 8f, 19f, 20.5f, 6f, 20.5f, 6f, 3.5f); line(14f, 4f, 14f, 8.5f, 18.5f, 8.5f); line(9.5f, 12.5f, 15.5f, 12.5f); line(9.5f, 16f, 15.5f, 16f) }
            Ico.SPARK -> {
                val p = Path()
                p.moveTo(11 * u, 3.5f * u); p.quadraticTo(11.8f * u, 11.2f * u, 19 * u, 12 * u); p.quadraticTo(11.8f * u, 12.8f * u, 11 * u, 20.5f * u); p.quadraticTo(10.2f * u, 12.8f * u, 3 * u, 12 * u); p.quadraticTo(10.2f * u, 11.2f * u, 11 * u, 3.5f * u); p.close()
                drawPath(p, color, style = st)
                line(19f, 3.5f, 19f, 7f); line(17.25f, 5.25f, 20.75f, 5.25f)
            }
            Ico.TV -> { drawRoundRect(color, o(3f, 5f), androidx.compose.ui.geometry.Size(18 * u, 12 * u), androidx.compose.ui.geometry.CornerRadius(2.2f * u), style = st); line(8.5f, 20.5f, 15.5f, 20.5f) }
            Ico.POWER -> { drawArc(color, -58f, 296f, false, o(4.5f, 5.5f), androidx.compose.ui.geometry.Size(15 * u, 15 * u), style = st); line(12f, 3f, 12f, 11.5f) }
            Ico.HOUSE -> { line(3.5f, 11.5f, 12f, 4f, 20.5f, 11.5f); line(6f, 9.8f, 6f, 20f, 18f, 20f, 18f, 9.8f) }
            Ico.CLAP -> {
                drawRoundRect(color, o(3.5f, 11f), androidx.compose.ui.geometry.Size(17 * u, 9.5f * u), androidx.compose.ui.geometry.CornerRadius(1.8f * u), style = st)
                line(3.8f, 10.6f, 19.6f, 5.4f, 18.6f, 2.6f, 2.9f, 7.8f, 3.8f, 10.6f); line(8.2f, 6.1f, 9.8f, 8.6f); line(13f, 4.5f, 14.6f, 7f)
            }
            Ico.ROLL -> { line(5f, 6f, 19f, 6f); line(5f, 11f, 19f, 11f); line(5f, 16f, 12f, 16f); line(17.5f, 14f, 17.5f, 21f); line(14.8f, 18.4f, 17.5f, 21f, 20.2f, 18.4f) }
            Ico.LIGHT -> { line(13.5f, 3f, 6f, 13.5f, 11.5f, 13.5f, 10.5f, 21f, 18f, 10.5f, 12.5f, 10.5f, 13.5f, 3f) }
            Ico.EYE -> {
                val p = Path()
                p.moveTo(2.8f * u, 12 * u); p.quadraticTo(12 * u, 2.6f * u, 21.2f * u, 12 * u); p.quadraticTo(12 * u, 21.4f * u, 2.8f * u, 12 * u); p.close()
                drawPath(p, color, style = st)
                drawCircle(color, 3 * u, o(12f, 12f), style = st)
            }
            Ico.FLIP -> {
                drawArc(color, 200f, 130f, false, o(4.5f, 4.5f), androidx.compose.ui.geometry.Size(15 * u, 15 * u), style = st)
                drawArc(color, 20f, 130f, false, o(4.5f, 4.5f), androidx.compose.ui.geometry.Size(15 * u, 15 * u), style = st)
                line(19.6f, 4.6f, 18.9f, 8.9f, 14.6f, 8.2f); line(4.4f, 19.4f, 5.1f, 15.1f, 9.4f, 15.8f)
            }
            Ico.PLUS -> { line(12f, 5f, 12f, 19f); line(5f, 12f, 19f, 12f) }
            Ico.MINUS -> line(5f, 12f, 19f, 12f)
            Ico.UP -> line(5f, 15f, 12f, 8f, 19f, 15f)
            Ico.DOWN -> line(5f, 9f, 12f, 16f, 19f, 9f)
            Ico.RETURN -> { line(8.5f, 4.5f, 4f, 9f, 8.5f, 13.5f); val p = Path(); p.moveTo(4 * u, 9 * u); p.lineTo(14.5f * u, 9 * u); p.cubicTo(21.5f * u, 9 * u, 21.5f * u, 19 * u, 14.5f * u, 19 * u); p.lineTo(9 * u, 19 * u); drawPath(p, color, style = st) }
            Ico.MUTE -> { line(4f, 9.5f, 7.5f, 9.5f, 12f, 5.5f, 12f, 18.5f, 7.5f, 14.5f, 4f, 14.5f, 4f, 9.5f); line(15.5f, 9.5f, 20.5f, 14.5f); line(20.5f, 9.5f, 15.5f, 14.5f) }
            Ico.LINK -> { line(13f, 5f, 19f, 5f, 19f, 11f); line(19f, 5f, 11f, 13f); line(16f, 14f, 16f, 19f, 5f, 19f, 5f, 8f, 10f, 8f) }
        }
    }
}

@Composable
fun Round(i: Ico, label: String, modifier: Modifier = Modifier, size: Dp = 50.dp, tint: Color = C.cyan, onClick: () -> Unit) {
    val src = remember { MutableInteractionSource() }
    val down by src.collectIsPressedAsState()
    val s by animateFloatAsState(if (down) .92f else 1f, tween(110), label = "press")
    Box(
        modifier.scale(s).size(size).glass(RoundedCornerShape(50), tint = tint)
            .clickable(src, null, onClickLabel = label, role = Role.Button, onClick = onClick).semantics { contentDescription = label },      // for those who listen to the screen
        contentAlignment = Alignment.Center
    ) { Icon(i, size = size * .44f, color = C.ink) }
}

@Composable
fun Heading(text: String) {
    Row(Modifier.fillMaxWidth().padding(top = 26.dp, bottom = 10.dp, start = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(text, style = T.title.copy(fontSize = 17.sp), color = C.ink)
        Spacer(Modifier.weight(1f).height(1.dp).background(Brush.horizontalGradient(listOf(C.glassEdge, Color.Transparent))))
    }
}

@Composable
fun Gap(h: Dp) = Spacer(Modifier.height(h))

@Composable
fun GapW(w: Dp) = Spacer(Modifier.width(w))
