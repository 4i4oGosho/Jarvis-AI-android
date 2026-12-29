package bg.gerdjika.jarvis.ui

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import bg.gerdjika.jarvis.service.JarvisService
import bg.gerdjika.jarvis.tools.Recorder
import bg.gerdjika.jarvis.tools.Takes
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private class Skill(val title: String, val about: String, val say: List<String>)

/** What he can do, in the words one would say to him. Touching a line is the same as saying it. */
private val skills = listOf(
    Skill("Музика", "Намира точното изпълнение, пуска го и проверява дали свири. Вашите плейлисти помни по име и не ги заменя с друго.", listOf("Следващата песен", "Пусни Back in Black на AC/DC", "Пусни моя плейлист Summer Vibes от Spotify", "Запомни плейлистите ми", "Пробвай плейърите", "Пусни любимите ми песни", "Пусни песента от началото", "Превърти я на минута и половина", "Повтаряй тази песен", "Спри музиката след половин час", "Каква е тази песен?")),
    Skill("Радио", "Без приложение и без акаунт. Свири и при изключен екран.", listOf("Пусни БГ радио", "Пусни Energy", "Пусни джаз радио", "Друга станция", "Спри радиото")),
    Skill("Споделете с Джарвис", "В което и да е приложение натиснете „Сподели“ и изберете Джарвис, или маркирайте текст. После кажете какво да направи: да преведе, да обобщи статия или клип в YouTube, да напише отговор. Споделен плейлист се помни по име.", emptyList()),
    Skill("Обаждания и съобщения", "Винаги пита, преди да звънне или да изпрати.", listOf("Прочети ми известията", "Обади се на мама", "Обади се на Рени по Viber", "Прати на Рени във Viber, че закъснявам", "Отговори на последното съобщение, че идвам", "Напиши имейл до клиента, че видеото е готово")),
    Skill("Кой звъни", "Мелодията утихва, казва името и чака дума. Може и с бутоните на екрана.", listOf("Вдигни", "Откажи", "Откажи и му пиши, че ще звънна после")),
    Skill("Ставане", "Когато алармата на телефона засвири, говори над песента: часът, времето, какво Ви чака. После слуша какво ще му отговорите.", listOf("Направи ми аларма за осем", "Станах", "Още пет минути", "Не говори над алармата")),
    Skill("Къде го оставих", "Казвате къде сте сложили нещо и питате, когато потрябва.", listOf("Ключовете са в синьото яке", "Къде са ми ключовете?", "Паспортът е в горното чекмедже")),
    Skill("Вашият глас", "Научете го и повече не отговаря на телевизора и на други хора. Познава Ви самият телефон.", listOf("Научи гласа ми", "Слушай само мен", "Слушай всички")),
    Skill("Език", "Говори на английски или на български. Разбира Ви и на двата.", listOf("Говори на български", "Говори на английски")),
    Skill("Характер", "От безупречен иконом до Тони Старк в понеделник. Има и плъзгач в Настройки.", listOf("Бъди по-саркастичен", "По-малко шеги", "Скрий кълбото", "Покажи кълбото")),
    Skill("Лекции и срещи", "Записва звука и после пише конспект: основни точки, понятия, въпроси за изпита или задачи.", listOf("Запиши лекцията по микроикономика", "Спри записа", "Какво пише в последния конспект?", "Изпитай ме по записките")),
    Skill("Снимане", "Светлина, клапа с опис на дублите, суфльор и бърз поглед към кадъра.", listOf("Кога е златният час днес?", "Кога залязва слънцето в Несебър утре?", "Клапа, сцена 1, дубъл 1", "Последният дубъл беше добър", "Напиши ми 30 секунди за кафене и го пусни на суфльора", "Какво мислиш за последната ми снимка?", "Снимачна площадка")),
    Skill("Път и места", "Без трафик, но с посока.", listOf("За колко време се стига до Бургас?", "Къде е най-близката бензиностанция?", "Закарай ме до Стария град", "Запомни къде паркирах", "Къде ми е колата?")),
    Skill("Режими", "Траят, докато ги спрете.", listOf("Шофирам", "Изключи режим шофиране", "Искам да уча 50 минути", "Превеждай ми с един италианец", "Спри режима за учене")),
    Skill("Времето и светът", "Отговаря веднага, а останалото търси в интернет.", listOf("Какво е времето?", "Как ще е тази седмица?", "Какви са новините?", "Колко е 20 процента от 1450?", "Колко лева са 300 евро?")),
    Skill("Телевизорът", "За Android TV и Google TV в същата Wi-Fi мрежа. Първия път телевизорът показва код, който въвеждате веднъж.", listOf("Пусни трейлъра на Iron Man на телевизора", "Отвори Netflix на телевизора", "Намали телевизора", "Изключи телевизора")),
    Skill("Телефонът", "Настройки, приложения и всичко на екрана.", listOf("Пусни фенерчето", "Намали яркостта на 30 процента", "Изключи Wi-Fi", "Отвори Instagram", "Какво пише на екрана?", "Къде си, Джарвис?")),
    Skill("Когато …, направи …", "Правила, които чакат нещо да се случи: зарядно, слушалки, колата, Wi-Fi, съобщение, приложение, батерия, място.", listOf("Щом си сложа слушалките, пусни моя плейлист Summer Vibes 2023", "Запомни, че тук е вкъщи", "Когато стигна вкъщи, напомни ми да заредя батериите на камерата", "Когато ми пише Димитър, кажи ми", "Ако батерията падне под 20 процента, намали яркостта", "Всяка нощ, като включа зарядното след десет, пусни не безпокойте", "Какви правила имам?")),
    Skill("Ден и задачи", "Календар, напомняния, списъци и доклад.", listOf("Дай ми доклада за деня", "Какво имам утре?", "Напомни ми в шест да заредя батериите", "Добави мляко в списъка за пазаруване", "Всяка сутрин в осем ми казвай времето")),
    Skill("Очи", "Камерата остава отворена и питате колкото искате: „а това вдясно?“, „приближи“, „светни“, „снимай го“, „затвори“.", listOf("Какво виждам?", "Как изглеждам?", "Какво има на екрана?", "Покажи QR код за моя Instagram")),
    Skill("Памет и протоколи", "Помни каквото му кажете и изпълнява цели поредици с едно изречение. „Прибрах се“ може и с две пляскания.", listOf("Прибрах се", "Тест за пляскането", "Запомни, че пия кафето без захар", "Протокол Учене", "Протокол Лека нощ", "Създай протокол Кино: изключи звука, намали яркостта, пусни Netflix")),
)

@Composable
fun Guide(go: (Page) -> Unit, back: () -> Unit) {
    val ctx = LocalContext.current
    Sheet {
        Column(Modifier.fillMaxSize()) {
            TopBar("Какво умее", back)
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 18.dp).navigationBarsPadding(), verticalArrangement = Arrangement.spacedBy(11.dp)) {
                Text("Кажете „Джарвис“ и после каквото искате, със свои думи. Това са само примери. Докоснете някой, за да го опитате.", Modifier.padding(horizontal = 6.dp, vertical = 4.dp), style = T.body.copy(fontSize = 15.sp), color = C.dim)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    Door(Ico.NOTE, "Записки", Modifier.weight(1f)) { go(Page.NOTES) }
                    Door(Ico.CLAP, "Клапа", Modifier.weight(1f)) { Takes.open("SLATE") }
                    Door(Ico.ROLL, "Суфльор", Modifier.weight(1f)) { Takes.open("PROMPTER") }
                    Door(Ico.TV, "Телевизор", Modifier.weight(1f)) { go(Page.TV) }
                }
                for (s in skills) Column(Modifier.fillMaxWidth().glass().padding(horizontal = 17.dp, vertical = 14.dp)) {
                    Text(s.title, style = T.title.copy(fontSize = 17.sp), color = C.ink)
                    Text(s.about, style = T.small, color = C.dim)
                    Gap(6.dp)
                    for (l in s.say) Row(
                        Modifier.fillMaxWidth().clickable(role = Role.Button) {
                            back()
                            JarvisService.call(ctx, JarvisService.TEXT) { putExtra("text", l) }
                        }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("„$l“", Modifier.weight(1f), style = T.body.copy(fontSize = 15.sp, lineHeight = 20.sp), color = C.cyan)
                        Icon(Ico.PLAY, size = 14.dp, color = C.faint)
                    }
                }
                Gap(20.dp)
            }
        }
    }
}

/** The pages that can also be opened by hand. */
@Composable
private fun Door(i: Ico, name: String, modifier: Modifier, open: () -> Unit) = Column(
    modifier.glass(RoundedCornerShape(20.dp)).clickable(role = Role.Button, onClick = open).padding(vertical = 14.dp), horizontalAlignment = Alignment.CenterHorizontally
) {
    Icon(i, size = 25.dp, color = C.cyan)
    Gap(7.dp)
    Text(name, style = T.small.copy(fontSize = 12.5.sp), color = C.ink, maxLines = 1)
}

/** The shelf of lectures, meetings and memos. */
@Composable
fun Notes(opened: String?, back: () -> Unit) {
    val ctx = LocalContext.current
    val moved by Recorder.shelf.collectAsState()
    val all = remember(moved) { Recorder.notes() }
    var id by remember { mutableStateOf(opened) }
    val note = all.firstOrNull { it.id == id }
    LaunchedEffect(Unit) { Recorder.resume() }
    BackHandler(note != null) { id = null }
    val day = remember { SimpleDateFormat("d MMMM, HH:mm", Locale("bg")) }
    Sheet {
        Column(Modifier.fillMaxSize()) {
            TopBar(if (note == null) "Записки" else Recorder.kind(note.kind), { if (note != null) id = null else back() }) {
                if (note != null && note.text.isNotEmpty()) Round(Ico.SEND, "Сподели", size = 44.dp) {
                    val i = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_SUBJECT, note.title).putExtra(Intent.EXTRA_TEXT, note.text)
                    runCatching { ctx.startActivity(Intent.createChooser(i, note.title).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                }
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 18.dp).navigationBarsPadding().animateContentSize(), verticalArrangement = Arrangement.spacedBy(11.dp)) {
                if (note != null) {
                    Hud("${day.format(Date(note.at))}, ${note.minutes} мин", Modifier.padding(start = 6.dp), C.dim)
                    SelectionContainer { Paper(note.text.ifEmpty { "Още се пише. Нужни са интернет и свободен лимит на Gemini; звукът е запазен." }) }
                    Pill("Изтрий записа и конспекта", tint = C.red) { Recorder.delete(note.id); id = null }
                } else if (all.isEmpty()) Box(Modifier.fillMaxWidth().padding(top = 90.dp), contentAlignment = Alignment.Center) {
                    Text("Още няма записи.\nКажете „Джарвис, запиши лекцията“ и после „спри записа“. Конспектът се появява тук.", style = T.body, color = C.dim, textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 26.dp))
                } else for (n in all) Column(Modifier.fillMaxWidth().glass().clickable(role = Role.Button) { id = n.id }.padding(horizontal = 17.dp, vertical = 14.dp)) {
                    Text(n.title, style = T.title.copy(fontSize = 16.5.sp), color = C.ink)
                    Text("${Recorder.kind(n.kind)}, ${day.format(Date(n.at))}, ${n.minutes} мин" + if (n.ready) "" else ". Пише се", style = T.small, color = if (n.ready) C.dim else C.amber)
                }
                Gap(20.dp)
            }
        }
    }
}

/** Plain notes with their section names made to stand out. */
@Composable
private fun Paper(text: String) = Column(Modifier.fillMaxWidth().glass().padding(horizontal = 18.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
    var first = true
    for (raw in text.lines()) {
        val l = raw.trim()
        if (l.isEmpty()) { Gap(4.dp); continue }
        val head = first || l.length < 46 && l.endsWith(":") && !l.startsWith("-")
        Text(
            if (l.startsWith("- ")) "•  " + l.drop(2) else l,
            style = if (first) T.title.copy(fontSize = 19.sp, lineHeight = 25.sp) else if (head) T.title.copy(fontSize = 16.sp, fontWeight = FontWeight.SemiBold) else T.body.copy(fontSize = 15.5.sp),
            color = if (head && !first) C.cyan else C.ink, modifier = Modifier.padding(top = if (head && !first) 6.dp else 0.dp)
        )
        first = false
    }
}
