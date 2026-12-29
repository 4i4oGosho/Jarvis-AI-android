package bg.gerdjika.jarvis.ui

import android.Manifest
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import bg.gerdjika.jarvis.core.Bus
import bg.gerdjika.jarvis.core.Prefs
import bg.gerdjika.jarvis.service.Board
import bg.gerdjika.jarvis.tools.Kit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** So wide and so high it is on a home screen of four by five; the widest one fills the page. */
private val shapes = listOf(Triple("4 × 2", 344, 196), Triple("4 × 1", 344, 86), Triple("4 × 3", 344, 306), Triple("2 × 2", 166, 188), Triple("1 × 1", 80, 86))

/** The board for his home screen: it hangs here as it will hang there, and every touch works. Below it he chooses what is on it. */
@Composable
fun BoardPage(go: (Page) -> Unit, back: () -> Unit) {
    val ctx = LocalContext.current
    var v by remember { mutableIntStateOf(0) }
    var n by rememberSaveable { mutableIntStateOf(0) }
    var hangs by remember { mutableStateOf(Board.hangs) }
    val phase by Bus.phase.collectAsState()
    fun changed() { v++; Board.soon() }
    LaunchedEffect(Unit) {
        withContext(Dispatchers.Default) { Board.look() }
        v++
        while (true) { delay(1500); hangs = Board.hangs }                // the home screen asks him in a window of its own and does not say what he has answered
    }
    Sheet {
        Column(Modifier.fillMaxSize().navigationBarsPadding()) {
            TopBar("Уиджет за екрана", back)
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp)) {
                val (_, w, h) = shapes[n]
                BoxWithConstraints(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(30.dp)).background(Brush.linearGradient(listOf(Color(0xFF3A4A70), Color(0xFF2A2F4C), Color(0xFF6B4A44)), Offset.Zero, Offset.Infinite)).padding(vertical = 16.dp, horizontal = 8.dp),
                    contentAlignment = Alignment.Center
                ) {
                    val wide = min(w.dp, maxWidth)
                    key(v, n, phase) {
                        AndroidView({ c -> FrameLayout(c).apply { addView(Board.sample(c, this, wide.value, h.toFloat()), ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)) } }, Modifier.size(wide, h.dp))
                    }
                }
                Gap(12.dp)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    for ((i, s) in shapes.withIndex()) Size(s.first, i == n, Modifier.weight(1f)) { n = i }
                }
                Gap(4.dp)
                Note("Така изглежда в различни размери. На екрана задръжте уиджета и дръпнете ръба му.")

                Heading("Бутони")
                Panel {
                    Note("До четири. Подреждат се, както ги докосвате.")
                    Gap(6.dp)
                    Buttons(v, ::changed)
                }
                Heading("Какво да показва")
                Panel {
                    Row2("Следващото от деня", "Лекции и срещи от календара, алармата и напомнянията Ви. Ще ги вижда всеки, който погледне отключения телефон.", Prefs.boardDay) { Prefs.boardDay = it; changed() }
                    if (Prefs.boardDay && !Kit.may(Manifest.permission.READ_CALENDAR)) Tap("Календарът", "Още няма достъп до него", C.amber) { go(Page.SETUP) }
                    Choice("Фон", listOf("solid" to "Плътен", "glass" to "Прозрачен", "none" to "Без фон"), Prefs.boardBack) { Prefs.boardBack = it; changed() }
                }
                Gap(18.dp)
            }
            Pill(if (hangs) "Сложи още един" else "Сложи го на екрана", Modifier.fillMaxWidth().padding(18.dp), strong = !hangs) {
                if (!Board.pin()) Toast.makeText(ctx, "Този начален екран не го приема сам. Задръжте пръст на празно място, изберете „Уиджети“ и потърсете Jarvis.", Toast.LENGTH_LONG).show()
            }
        }
    }
}

@Composable
private fun Size(t: String, on: Boolean, modifier: Modifier, click: () -> Unit) {
    val sh = RoundedCornerShape(50)
    Box(modifier.height(38.dp).clip(sh).background(if (on) C.cyan else C.glass).border(1.dp, if (on) Color.Transparent else C.glassEdge, sh).clickable(role = Role.RadioButton, onClick = click), contentAlignment = Alignment.Center) {
        Text(t, style = T.small.copy(fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal), color = if (on) C.void else C.ink, maxLines = 1)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Buttons(v: Int, changed: () -> Unit) {
    val now = remember(v) { Board.keys }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (k in Board.Key.entries) {
            val on = k in now
            val sh = RoundedCornerShape(50)
            val c = if (on) C.void else C.ink
            Row(
                Modifier.clip(sh).background(if (on) C.cyan else C.glass).border(1.dp, if (on) Color.Transparent else C.glassEdge, sh).clickable(role = Role.Checkbox) { Board.toggle(k); changed() }.semantics { selected = on }.padding(start = 12.dp, end = 15.dp, top = 9.dp, bottom = 9.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Image(painterResource(k.icon), null, Modifier.size(18.dp), colorFilter = ColorFilter.tint(c))
                GapW(8.dp)
                Text(k.title, style = T.small.copy(fontSize = 14.sp, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal), color = c)
            }
        }
    }
}
