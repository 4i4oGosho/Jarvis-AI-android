package bg.gerdjika.jarvis.ui

import android.content.Intent
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import bg.gerdjika.jarvis.BuildConfig
import bg.gerdjika.jarvis.audio.Who
import bg.gerdjika.jarvis.brain.Claude
import bg.gerdjika.jarvis.brain.Wit
import bg.gerdjika.jarvis.core.Bus
import bg.gerdjika.jarvis.core.Diary
import bg.gerdjika.jarvis.core.JLog
import bg.gerdjika.jarvis.core.Lines
import bg.gerdjika.jarvis.core.Prefs
import bg.gerdjika.jarvis.core.Vault
import bg.gerdjika.jarvis.service.JarvisService
import bg.gerdjika.jarvis.service.Rooster
import bg.gerdjika.jarvis.tools.Apps
import bg.gerdjika.jarvis.tools.Music
import bg.gerdjika.jarvis.tools.Kit
import bg.gerdjika.jarvis.tools.Radio
import bg.gerdjika.jarvis.tools.Recorder
import bg.gerdjika.jarvis.tools.Road
import bg.gerdjika.jarvis.tools.Store
import bg.gerdjika.jarvis.tools.Things
import bg.gerdjika.jarvis.tools.Tv
import bg.gerdjika.jarvis.voice.Premium
import bg.gerdjika.jarvis.voice.Voice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun SettingsPage(resumes: Int, go: (Page) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var v by remember { mutableIntStateOf(0) }              // everything below re-reads the settings when this moves
    fun changed() { v++ }
    val missing = remember(resumes, v) { Steps.missing(ctx) }

    Sheet {
        Column(Modifier.fillMaxSize()) {
            TopBar("Настройки", { go(Page.HOME) })
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 18.dp)) {
                Fresh(v) {
                    val stopped: @Composable () -> Unit = {
                        Tap("Джарвис е спрян", "Не слуша, не говори и не тръгва сам. Докоснете, за да го пуснете.", C.amber, end = { Icon(Ico.POWER, size = 18.dp, color = C.amber) }) { JarvisService.back(ctx); changed() }
                    }
                    Panel {
                        if (Prefs.off) stopped()
                        Tap("Разрешения и първа настройка", if (missing.isEmpty()) "Всичко важно е готово" else "Остават: ${missing.joinToString { it.title.lowercase() }}", if (missing.isEmpty()) C.ink else C.amber) { go(Page.SETUP) }
                    }

                    Heading("Мозък")
                    Panel { Thinker(::changed) }
                    Gap(11.dp)
                    Panel {
                        Text("Gemini, безплатният", style = T.title.copy(fontSize = 17.sp), color = C.ink)
                        Text(if (Claude.on) "Чува Ви и записва думите. Мисли само когато Claude не може." else "Чува Ви и мисли.", style = T.small, color = C.dim)
                        Gap(12.dp)
                        KeyBox { changed() }
                        Gap(16.dp)
                        Choice("Как Ви слуша", listOf("gemini" to "Gemini", "google" to "Google диктовка"), Prefs.recognizer) { Prefs.recognizer = it; changed() }
                        Note(if (Prefs.recognizer == "gemini") "Разбира български и английски смесено и помни какво сте казали веднага след „Джарвис“." else "Думите се появяват, докато говорите. Микрофонът се сменя за миг, затова изчакайте „Yes, sir?“.")
                        Row2("Жив разговор", "Говорите си без паузи с гласа на Gemini. Ако лимитът свърши, минава сам на обикновения режим.", Prefs.liveMode) { Prefs.liveMode = it; changed() }
                        if (Prefs.liveMode) Choice("Глас в живия разговор", listOf("Charon" to "Charon", "Orus" to "Orus", "Algieba" to "Algieba", "Iapetus" to "Iapetus"), Prefs.liveVoice) { Prefs.liveVoice = it; changed() }
                    }

                    Heading("Глас")
                    Panel { VoicePicker(resumes, ::changed) }

                    Heading("Характер")
                    Panel { Character(::changed) }

                    Heading("Слушане")
                    Panel {
                        Row2("Отзовава се на „Джарвис“", "И при изключен екран. Микрофонът остава отворен, затова харчи батерия.", Prefs.listening && !Prefs.off) { Prefs.listening = it; Prefs.pausedUntil = 0; if (Prefs.off) JarvisService.back(ctx) else JarvisService.live?.applyListening() ?: JarvisService.start(ctx); changed() }
                        if (Prefs.listening && !Prefs.off) {
                            Row2("Само докато се зарежда", "Пести батерия. Бутонът работи винаги.", Prefs.onlyCharging) { Prefs.onlyCharging = it; JarvisService.live?.applyListening(); changed() }
                            Sensitivity()
                            OnlyHim(go, ::changed) { t, s, on, set -> Row2(t, s, on, set) }
                            Tap("Научете го на гласа си", if (Who.taught) "Познава Ви. Може и наново, ако понякога не Ви чува." else "Препоръчително: „Джарвис“ пет пъти и едно изречение") { go(Page.TEACH) }
                        }
                        Row2("Казва „Yes, sir?“", "Ако е изключено, направо слуша.", Prefs.askYesSir) { Prefs.askYesSir = it; changed() }
                        Row2("Слуша още малко след отговора", "За да продължите, без да го викате пак.", Prefs.followUp) { Prefs.followUp = it; changed() }
                        ClapsChoice(go, ::changed)
                        LockedSwitch(::changed)
                        Row2("Леко вибрира, когато Ви чуе", "", Prefs.vibrateOnWake) { Prefs.vibrateOnWake = it; changed() }
                        Row2("Без постоянно известие", "„Джарвис е на линия“ не се вижда никъде. Появява се само при запис, на пауза или ако не може да слуша.", Prefs.hideNotice) { Prefs.hideNotice = it; JarvisService.live?.applyListening(); changed() }
                        var seen by remember { mutableStateOf(false) }
                        LaunchedEffect(resumes) {
                            delay(900)                                   // it takes the phone a moment to put it away
                            seen = Prefs.hideNotice && Prefs.listening && JarvisService.live != null && Steps.noticeSeen(ctx)
                        }
                        if (seen) Tap("Още се вижда?", "Това право Android дава само на Вас. На следващия екран изключете „Джарвис е на линия“.", C.amber) { Steps.noticePage(ctx) }
                    }

                    Heading("Уиджет")
                    Panel { BoardTap(go) }

                    Heading("Над другите приложения")
                    Panel {
                        IslandChoice(::changed)
                        OrbSwitch(go, ::changed)
                    }

                    Heading("Обажда се сам")
                    Panel {
                        RoosterSwitch(::changed)
                        WakeSwitch(::changed)
                        Row2("„Good morning, sir“", "При първото отключване сутрин: часът, времето и какво Ви чака. Мълчи, ако телефонът е на вибрация или „Не безпокойте“.", Prefs.morning) { Prefs.morning = it; changed() }
                        Row2("Казва, когато батерията свършва", "", Prefs.lowBattery) { Prefs.lowBattery = it; changed() }
                        DrivingSwitch(::changed)
                        CallsSwitch(::changed)
                        Row2("Казва от кого е съобщението", "Само името и приложението, не и текста.", Prefs.announceMessages) { Prefs.announceMessages = it; changed() }
                    }

                    Heading("За Вас")
                    Panel {
                        Field("Име", "Как да Ви представя", Prefs.ownerName) { Prefs.ownerName = it }
                        Gap(10.dp)
                        Field("Град", "За времето, когато няма местоположение", Prefs.homeTown) { Prefs.homeTown = it }
                        Gap(14.dp)
                        Choice("Навигация", listOf("waze" to "Waze", "maps" to "Google Maps"), Prefs.navApp) { Prefs.navApp = it; changed() }
                    }

                    Heading("Музика")
                    Panel {
                        Choice("Плейър", listOf("auto" to "Каквото има", "spotify" to "Spotify", "ytmusic" to "YT Music", "youtube" to "YouTube"), Prefs.musicApp) { Prefs.musicApp = it; changed() }
                        LockedMusic(go, ::changed)
                        Playlists()
                    }

                    Heading("Телевизор")
                    Panel { Tap(if (Tv.paired) Prefs.tvName.ifEmpty { "Свързан" } else "Свържи телевизора", if (Tv.paired) "Свързан. Тук е и дистанционното му." else "Android TV или Google TV в същата Wi-Fi мрежа. Джарвис ще пуска клипове и ще го управлява.") { go(Page.TV) } }

                    Heading("Памет")
                    Panel {
                        Tap("Записки", Recorder.notes().size.let { if (it == 0) "Лекции и срещи, които Джарвис е записал" else if (it == 1) "1 запис" else "$it записа" }) { go(Page.NOTES) }
                        val facts = Store.facts()
                        if (facts.isEmpty()) Note("Още нищо. Кажете например „Запомни, че пия кафето без захар“.")
                        for (f in facts.reversed()) Tap(f, end = { Icon(Ico.TRASH, size = 18.dp, color = C.faint) }) { Store.forgetExact(f); changed() }
                        for (t in Things.all().reversed().take(12)) Tap(t.name.replaceFirstChar { it.uppercase() }, t.where, end = { Icon(Ico.TRASH, size = 18.dp, color = C.faint) }) { Things.forget(t.name); changed() }
                        for ((n, l) in Store.lists()) Tap("Списък „$n“", l.joinToString(", ").take(140), end = { Icon(Ico.TRASH, size = 18.dp, color = C.faint) }) { Store.setList(n, emptyList()); changed() }
                    }

                    Heading("Протоколи")
                    Panel {
                        Note("Поредица от действия с едно изречение. Кажете „Джарвис, създай протокол Кино: изключи звука, намали яркостта, пусни Netflix“.")
                        for (p in Store.protocols()) {
                            val own = Store.presets.none { it.name == p.name }
                            Tap(p.local.ifEmpty { p.name }, p.about.ifEmpty { p.steps }.take(170), end = { Icon(if (own) Ico.TRASH else Ico.PLAY, size = 18.dp, color = C.faint) }) {
                                if (own) { Store.deleteProtocol(p.name); changed() } else { go(Page.HOME); JarvisService.call(ctx, JarvisService.TEXT) { putExtra("text", "Run the protocol ${p.name}") } }
                            }
                        }
                    }

                    Heading("Поддръжка")
                    Panel {
                        val st by Updates.status.collectAsState()
                        val up by Updates.found.collectAsState()
                        Tap("Версия ${BuildConfig.VERSION_NAME}", st.ifEmpty { "Докоснете, за да проверите за нова" }, if (up != null) C.cyan else C.ink) {
                            up?.let { Apps.view(it.url) } ?: scope.launch { Updates.check(ctx, force = true) }
                        }
                        var told by remember { mutableStateOf("") }
                        fun diary(f: () -> String) {
                            scope.launch { told = withContext(Dispatchers.IO) { runCatching(f).getOrElse { JLog.w("diary", "not handed over", it); "Не стана: ${it.message}" } } }
                        }
                        Tap("Изпрати дневника", "Ако нещо не работи, пратете този файл на Claude. В него няма ключове и текстове на съобщения.") { diary { Diary.share(ctx); "" } }
                        Tap("Запиши дневника в Изтегляния", told.ifEmpty { "Същият файл. Оттам се прикачва във всеки чат." }, if (told.isEmpty()) C.ink else C.cyan) { diary { "Готово. Файлът се казва ${Diary.save(ctx)}" } }
                        if (Prefs.off) stopped()
                        else Tap("Спри Джарвис напълно", "Не слуша, не говори и не тръгва сам, докато не го пуснете оттук", C.red, end = { Icon(Ico.POWER, size = 18.dp, color = C.red) }) {
                            JarvisService.away(ctx)
                            android.widget.Toast.makeText(ctx, "Джарвис е спрян", android.widget.Toast.LENGTH_SHORT).show()
                            changed()
                        }
                    }
                    Gap(16.dp)
                    Note("Разпознаване на името: openWakeWord ембединги. Английски глас: Piper, корпус OpenSLR 83 (CC BY-SA 4.0), eSpeak NG (GPL-3.0). Български глас: bgmtts2 от Mony Dochev (MIT). Познаване на гласа Ви: ERes2Net от 3D-Speaker (Apache 2.0). Време: Open-Meteo, а когато откаже, MET Norway (CC BY 4.0). Списъкът с лицензи е в GitHub.")
                    Gap(30.dp)
                }
            }
            Box(Modifier.navigationBarsPadding())
        }
    }
}

/** Raised when there is something new worth a page. */
const val NEWS = 9

/** What has been added lately, each thing with its own switch, so that nobody has to look for it. */
@Composable
fun NewsPage(resumes: Int, go: (Page) -> Unit) {
    val ctx = LocalContext.current
    var v by remember { mutableIntStateOf(0) }
    fun changed() { v++ }
    LaunchedEffect(Unit) { Prefs.newsSeen = NEWS }
    Sheet {
        Column(Modifier.fillMaxSize()) {
            TopBar("Ново", { go(Page.HOME) })
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 18.dp)) {
                Fresh(v + resumes) {
                    Heading("Уиджет за началния екран")
                    Panel {
                        Note("Часът, времето, следващото от деня и четири бутона по Ваш избор. Докосвате кълбото и Ви слуша. Докато мисли, то светва в оранжево. По ръба му върви часовник: оранжевото е часът, бялото минутите, точката секундите.")
                        BoardTap(go)
                    }
                    Heading("Тест за пляскането")
                    Panel {
                        Note("Пляскате и веднага виждате чува ли Ви, а ако не, защо: твърде бързо, само едно, шумно, телефонът се движи. От три сполучливи запомня как пляскате Вие, и ги чува и от другия край на стаята.")
                        ClapsChoice(go, ::changed)
                    }
                    Heading("Музика при заключен телефон")
                    Panel { LockedMusic(go, ::changed) }
                    Heading("Черният бар")
                    Panel {
                        Note("Повикайте го, докато сте в друго приложение: горе, под камерата, се появява черен бар. Показва, че Ви слуша, какво е чул, какво върши и какво отговаря, а накрая слага отметка. Докоснете го, за да се разгъне. Плъзнете го нагоре, за да го приберете.")
                        IslandChoice(::changed)
                    }
                    Heading("Claude Haiku 5.5")
                    Panel { Thinker(::changed) }
                    Heading("Само Вашият глас")
                    Panel {
                        Note("Научете го на гласа си и повече не се отзовава, когато телевизорът или някой друг каже „Джарвис“. А Вас чува по-добре, докато върви филм. Познава Ви самият телефон, без интернет.")
                        OnlyHim(go, ::changed) { t, s, on, set -> Row2(t, s, on, set) }
                        Tap("Научете го на гласа си", if (Who.taught) "Познава Ви" else "„Джарвис“ пет пъти и едно изречение") { go(Page.TEACH) }
                    }
                    Heading("Очите му остават отворени")
                    Panel { Note("„Джарвис, какво виждам?“ отваря камерата и тя остава отворена. Питате направо: „а това вдясно?“, „какво пише там?“, „колко струва?“. Слуша и „приближи“, „светни“, „снимай го“, „обърни камерата“ и „затвори“. QR кодовете и баркодовете ги чете сам: „отвори го“, „свържи се“. За екрана на телефона кажете „какво има на екрана“.") }
                    Heading("Български")
                    Panel {
                        Tongue(::changed)
                        Note("Говори и на български, с мъжки глас, правен само за този език. Всичко останало работи по същия начин.")
                        Bulgarians(resumes, ::changed)
                    }
                    Heading("Веднага")
                    Panel { Note("Простите команди тръгват направо от думите Ви: „отвори Instagram“, „пусни фенерчето“, „таймер за 10 минути“, „назад“, „намали звука“, „колко е часът“. За тях вече не чака Google.") }
                    Heading("Нищо не се губи")
                    Panel { Note("Когато Google се бави, Джарвис казва, че работи, и пита и друг модел. Повикате ли го междувременно, командата продължава. А ако никой не отговори, стига „Джарвис, пробвай пак“, без да повтаряте всичко.") }
                    Heading("„Прибрах се“")
                    Panel {
                        Note("Кажете „Джарвис, прибрах се“: посреща Ви, казва какво сте пропуснали и пуска Back in Black. Ако искате, и с две пляскания: изберете го най-горе на тази страница.")
                    }
                    Heading("Слухът")
                    Panel { Note("Всяко изречение вече го записва и отделен модел, който знае имената на Вашите плейлисти, хора и места. Ако нещо не съвпада с думите Ви, Джарвис пита пак, вместо да гадае. Аларма слага само когато сте я поискали. Ако не Ви чуе в шума, повторете „Джарвис“.") }
                    Heading("Зад волана")
                    Panel {
                        Note("„Шофирам“ отваря Waze и чете съобщенията на глас. След музика или съобщение картата се връща сама. „Закарай ме в Равда“ тръгва направо по маршрута.")
                        DrivingSwitch(::changed)
                    }
                    Heading("Музиката")
                    Panel { Note("„Следваща“, „превърти песента“, „дай друга“, „предишната“ и „пауза“ отиват направо при плейъра. Плейлистите ги помни по име, след като веднъж е минал през библиотеката.")
                        Playlists()
                    }
                    Heading("На заключен екран")
                    Panel {
                        Note("Песни, аларми, обаждания, SMS, фенерче и въпроси вървят, без да отключвате нищо. Когато нещо трябва да се види или е лично, той иска пръст веднъж и после довършва сам. Не го повтаряте.")
                        LockedSwitch(::changed)
                        Note("Без пръст и за приложенията: в настройките на самия телефон потърсете „Extend Unlock“ и добавете дома си, слушалките или часовника. Докато сте до тях, телефонът не иска нищо, до четири часа след последното отключване.")
                    }
                    Heading("Сутрин")
                    Panel { RoosterSwitch(::changed); WakeSwitch(::changed) }
                    Heading("Когато звънят")
                    Panel { CallsSwitch(::changed) }
                    Heading("Характер")
                    Panel { Character(::changed) }
                    Heading("Кълбото")
                    Panel { OrbSwitch(go, ::changed) }
                    Heading("Къде го оставих")
                    Panel { Note("„Джарвис, ключовете са в синьото яке“. После: „Къде са ми ключовете?“") }
                    Heading("Имената")
                    Panel { Note("Когато говори на английски, българските имена ги казва с български звуци. Съобщение на български го чете българският глас.") }
                    Gap(14.dp)
                    Pill("Разбрах", Modifier.fillMaxWidth(), strong = true) { go(Page.HOME) }
                    Gap(30.dp)
                }
            }
            Box(Modifier.navigationBarsPadding())
        }
    }
}

/** One walk through his libraries at home saves many on the road. */
@Composable
private fun Playlists() {
    val shelf = Music.lists()
    Tap("Запомни плейлистите ми", if (shelf.isEmpty()) "Минава веднъж през YouTube Music и Spotify и запомня имената. Трае половин минута, без да пипате екрана." else "Знам ${shelf.size}: ${shelf.take(4).joinToString()}${if (shelf.size > 4) "…" else ""}") {
        Kit.scope.launch {
            val o = Music.browse()
            runCatching { Kit.ctx.startActivity(Intent(Kit.ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)) }
            JarvisService.live?.interject(if (o.ok) o.speak.orEmpty() else "I could not read your playlists, sir.", if (o.ok) "Плейлисти: ${Music.lists().size} по име" else o.data, always = true)
        }
    }
}

/** A song while the phone is locked: he puts it on himself or waits for a finger; and which of the players would do it without either. */
@Composable
private fun LockedMusic(go: (Page) -> Unit, changed: () -> Unit) {
    val ctx = LocalContext.current
    Choice("Песен при заключен телефон", listOf("now" to "Тръгва веднага", "wait" to "Чака да отключа"), if (Prefs.jukebox) "now" else "wait") { Prefs.jukebox = it == "now"; changed() }
    if (Prefs.jukebox) Note("Отключване не трябва. Ако песента е файл в телефона, свири и на тъмен екран. Иначе я пуска плейърът на YouTube върху заключения екран, докато екранът свети: такова е тяхното условие.")
    if (!Radio.mayRead) Tap("Песните в телефона", "Още няма достъп до тях", C.amber) { go(Page.SETUP) }
    Tap("Пробвай плейърите", Music.behindLock()) {
        JarvisService.live?.tryPlayers()
        android.widget.Toast.makeText(ctx, "Заключете телефона и го оставете. След минута ще Ви кажа кой ме слуша и на тъмно.", android.widget.Toast.LENGTH_LONG).show()
    }
}

@Composable
private fun BoardTap(go: (Page) -> Unit) = Tap("Уиджет за екрана", if (bg.gerdjika.jarvis.service.Board.hangs) "На екрана Ви е. Тук сменяте бутоните и фона." else "Вижте го, изберете бутоните и го сложете с едно докосване.") { go(Page.BOARD) }

@Composable
private fun DrivingSwitch(changed: () -> Unit) =
    Row2("Режим шофиране", "Чете новите съобщения на глас и пита дали да отговори, а навигацията остава отпред. Включва се и с „шофирам“, а щом пътуването свърши, се изключва сам.", Road.driving) { Road.mark(it); changed() }

@Composable
private fun LockedSwitch(changed: () -> Unit) =
    Row2("Личните неща и при заключен екран", "Чете и праща съобщения, гледа календара, списъците и снимките без отключване. Всеки наблизо може да ги поиска на глас. Изключено: иска пръст и продължава сам.", Prefs.openWhenLocked) { Prefs.openWhenLocked = it; changed() }

@Composable
private fun ClapsChoice(go: (Page) -> Unit, changed: () -> Unit) {
    ClapsMean(changed)
    Tap("Тест за пляскането", if (Prefs.clapTaught) "Познава как пляскате. Може и наново, ако понякога не Ви чува." else "Пляскате и веднага виждате чува ли Ви, а ако не, защо.") { go(Page.CLAPS) }
    if (Prefs.claps != "off") Note("Плеснете два пъти, с половин секунда между тях, докато телефонът лежи на нещо твърдо. В ръка, в джоб и в кола не важи, нито докато от телефона свири нещо.")
}

@Composable
private fun RoosterSwitch(changed: () -> Unit) =
    Row2("Говори над алармата Ви", "Песента и картината остават от часовника на телефона. Няколко секунди след нея Джарвис казва „Good morning, sir“, часа и времето и чака дума: „станах“ я спира, „още пет минути“ я отлага. Ако не станете, става все по-малко учтив.", Prefs.rooster) { Prefs.rooster = it; Rooster.arm(); changed() }

@Composable
private fun WakeSwitch(changed: () -> Unit) {
    if (Prefs.rooster) Row2("Проверява дали сте станали", "Само когато спрете алармата с глас. Ако до пет минути телефонът още е заключен, пита. Без отговор връща песента.", Prefs.wakeCheck) { Prefs.wakeCheck = it; Rooster.alive(); changed() }
}

@Composable
private fun CallsSwitch(changed: () -> Unit) =
    Row2("Казва кой звъни", "Мелодията утихва, чувате името, после казвате „вдигни“ или „откажи“. Може и „откажи и му пиши, че ще звънна после“.", Prefs.announceCalls) { Prefs.announceCalls = it; changed() }

/** How he shows himself while one talks to him above another app. */
@Composable
private fun IslandChoice(changed: () -> Unit) {
    Choice("Докато говорите с него", listOf("bar" to "Черен бар горе", "orb" to "Голямо кълбо долу"), if (Prefs.island) "bar" else "orb") { Prefs.island = it == "bar"; changed() }
}

/** Claude: his key, what he has cost so far, and where he has to stop. */
@Composable
private fun Thinker(changed: () -> Unit) {
    val has = Claude.hasKey
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 14.dp)) {
            Text("Claude Haiku 5.5", style = T.title.copy(fontSize = 17.sp), color = C.ink)
            Text(
                if (has) Claude.state() else "По-бърз и по-сигурен мозък с Ваш ключ. Платен е, но евтин: около 0,002 € за команда. Без него отговаря безплатният Gemini.",
                style = T.small, color = if (!has || !Prefs.claude) C.dim else if (Claude.ready) C.green else C.amber
            )
        }
        if (has) Switch(Prefs.claude) { Prefs.claude = it; if (it) Claude.forgive(); changed() }
    }
    Gap(12.dp)
    if (!has) return ClaudeBox(changed)
    val part = (Claude.spent / Prefs.claudeCap).toFloat().coerceIn(0f, 1f)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("Похарчени ${Claude.price(Claude.spent)}", Modifier.weight(1f), style = T.body.copy(fontSize = 15.sp), color = C.ink)
        Text("от ${Prefs.claudeCap} €", style = T.small, color = C.dim)
    }
    Gap(7.dp)
    Box(Modifier.fillMaxWidth().height(5.dp).clip(CircleShape).background(C.glass)) { Box(Modifier.fillMaxWidth(part).fillMaxHeight().background(Brush.horizontalGradient(listOf(C.blue, if (part > .85f) C.amber else C.cyan)))) }
    val n = Prefs.claudeAsked
    if (n >= 5) {
        val each = Claude.spent / n
        Note("$n въпроса, средно ${if (each < .0005) "под 0,001 €" else "по ${Claude.price(each)}"}." + if (each > 0 && !Claude.capped) " Остават за още около ${((Prefs.claudeCap - Claude.spent) / each).toInt().let { if (it > 100) it / 100 * 100 else it }}." else "")
    }
    Choice("Спира сам при", listOf("2", "5", "10", "20").map { it to "$it €" }, "${Prefs.claudeCap}") { Prefs.claudeCap = it.toInt(); changed() }
    if (Prefs.claude && !Claude.ready && !Claude.capped) Pill("Опитай пак", tint = C.amber) { Claude.forgive(); changed() }
    Tap("Започни сметката отначало", "След като внесете още при Anthropic", end = {}) { Claude.newBook(); changed() }
    var other by remember { mutableStateOf(false) }
    if (other) {
        ClaudeBox(changed)
        Tap("Махни ключа", "Нататък отговаря само безплатният Gemini", C.red, end = { Icon(Ico.TRASH, size = 18.dp, color = C.red) }) { Vault.put("claude", ""); changed() }
    } else Tap("Смени или махни ключа") { other = true }
    Note("Чува Ви Google, безплатно, а Claude получава само думите. Не отговори ли, или стигне ли тавана, поема Gemini.")
}

@Composable
private fun OrbSwitch(go: (Page) -> Unit, changed: () -> Unit) {
    val ctx = LocalContext.current
    Row2("Малко кълбо над другите приложения", "Докосвате го и той слуша. Задържате го и си пишете, без звук. Мести се с пръст, скрива се, като го пуснете върху кръстчето. В банковите приложения го няма.", Prefs.orb) { Prefs.orb = it; JarvisService.live?.orb(); changed() }
    if (Prefs.orb && !android.provider.Settings.canDrawOverlays(ctx)) Tap("Още не може да се покаже", "Трябва разрешението „Показване над други приложения“.", C.amber) { go(Page.SETUP) }
}

@Composable
private fun Character(changed: () -> Unit) {
    val scope = rememberCoroutineScope()
    var w by remember { mutableFloatStateOf(Prefs.wit.toFloat()) }
    val k = Wit.kinds[w.roundToInt().coerceIn(1, 4) - 1]
    Text(k.name, style = T.title, color = C.ink)
    Text(k.about, style = T.small, color = C.dim)
    Slider(
        w, { w = it }, valueRange = 1f..4f, steps = 2,
        onValueChangeFinished = {
            val was = Prefs.wit
            Prefs.wit = w.roundToInt().coerceIn(1, 4)
            if (Prefs.wit != was) {
                Voice.refresh()
                changed()
                scope.launch { Voice.say(listOf("Good evening, sir. How may I be of service?", "At your service, sir. As always, whether you deserve it or not.", "Ah, sir. I was beginning to enjoy the quiet.", "Oh, splendid. A slider for my personality. What could possibly go wrong, sir?")[Prefs.wit - 1]) }
            }
        },
        colors = SliderDefaults.colors(thumbColor = C.ink, activeTrackColor = C.cyan, inactiveTrackColor = C.glassEdge, activeTickColor = C.void, inactiveTickColor = C.faint)
    )
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { Hud("Иконом", color = C.faint); Hud("Тони в понеделник", color = C.faint) }
    Gap(6.dp)
    Note("Мени само приказките. Работата я върши еднакво и пак пита, преди да звънне или да изпрати.")
}

@Composable
private fun Fresh(v: Int, content: @Composable () -> Unit) = androidx.compose.runtime.key(v) { Column { content() } }

@Composable
internal fun Note(t: String) = Text(t, style = T.small, color = C.dim, modifier = Modifier.padding(vertical = 4.dp))

@Composable
internal fun Row2(title: String, sub: String, on: Boolean, set: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(role = Role.Switch) { set(!on) }.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 14.dp)) {
            Text(title, style = T.body, color = C.ink)
            if (sub.isNotEmpty()) Text(sub, style = T.small, color = C.dim)
        }
        Switch(on, set)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun Choice(title: String, opts: List<Pair<String, String>>, now: String, set: (String) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 7.dp)) {
        Text(title, style = T.small, color = C.dim)
        Gap(8.dp)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { for ((k, n) in opts) Chip(n, k == now) { set(k) } }
    }
}

@Composable
private fun Chip(t: String, on: Boolean, click: () -> Unit) {
    val sh = RoundedCornerShape(50)
    Text(
        t, style = T.small.copy(fontSize = 14.sp, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal), color = if (on) C.void else C.ink,
        modifier = Modifier.clip(sh).background(if (on) C.cyan else C.glass).border(1.dp, if (on) Color.Transparent else C.glassEdge, sh).clickable(role = Role.RadioButton, onClick = click).padding(horizontal = 15.dp, vertical = 9.dp)
    )
}

@Composable
private fun Field(title: String, hint: String, start: String, save: (String) -> Unit) {
    var t by remember { mutableStateOf(start) }
    Column {
        Text(title, style = T.small, color = C.dim)
        Gap(6.dp)
        Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Color(0x33000000)).padding(horizontal = 14.dp, vertical = 12.dp)) {
            if (t.isEmpty()) Text(hint, style = T.body.copy(fontSize = 15.sp), color = C.faint)
            BasicTextField(t, { t = it; save(it.trim()) }, Modifier.fillMaxWidth(), textStyle = T.body.copy(fontSize = 15.sp, color = C.ink), cursorBrush = SolidColor(C.cyan), singleLine = true)
        }
    }
}

@Composable
private fun Bar(value: Float, range: ClosedFloatingPointRange<Float>, done: () -> Unit = {}, move: (Float) -> Unit) = Slider(
    value, move, valueRange = range, onValueChangeFinished = done,
    colors = SliderDefaults.colors(thumbColor = C.ink, activeTrackColor = C.cyan, inactiveTrackColor = C.glassEdge)
)

@Composable
private fun Sensitivity() {
    var s by remember { mutableFloatStateOf(1f - Prefs.wakeThreshold) }
    val score by Bus.wakeScore.collectAsState()
    Column(Modifier.padding(vertical = 8.dp)) {
        Text("Чувствителност", style = T.body, color = C.ink)
        Text("Надясно се отзовава по-лесно, но и по-често погрешка.", style = T.small, color = C.dim)
        Bar(s, .05f.. .60f) { s = it; Prefs.wakeThreshold = 1f - it }
        Box(Modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(C.glass)) {
            Box(Modifier.fillMaxWidth(score.coerceIn(0f, 1f)).fillMaxHeight().background(Brush.horizontalGradient(listOf(C.blue, if (score >= Prefs.wakeThreshold) C.green else C.cyan))))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VoicePicker(resumes: Int, changed: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val err by Bus.voiceError.collectAsState()
    val prog by Premium.progress.collectAsState()
    val pmsg by Premium.message.collectAsState()
    var speed by remember { mutableFloatStateOf(Prefs.voiceSpeed) }
    val engine = Prefs.voiceEngine

    fun pick(kind: String, id: Int) {
        Prefs.voiceEngine = kind
        if (kind == "local") Prefs.voiceId = id else if (kind == "premium") Prefs.premiumId = id
        Voice.refresh()
        changed()
        scope.launch { Voice.say("At your service, sir. All systems are operational.") }
    }

    Column(Modifier.animateContentSize()) {
        Tongue(changed)
        Note("Разбира Ви и на двата езика. Сменя се и с глас: „Джарвис, говори на български“, „Джарвис, говори на английски“.")
        Gap(14.dp)
        Text("Българският глас", style = T.small, color = C.dim)
        Bulgarians(resumes, changed)
        Note("Правен само за български, с отделен модел за ударенията. Работи без интернет. С него се четат и българските съобщения, докато иначе отговаря на английски.")
        Gap(14.dp)
        Text("Британският глас", style = T.small, color = C.dim)
        for (a in Voice.actors) VoiceRow(a.name, a.about, engine == "local" && Prefs.voiceId == a.id) { pick("local", a.id) }
        if (Voice.hasPremium()) for (a in Voice.premium) VoiceRow(a.name, a.about, engine == "premium" && Prefs.premiumId == a.id) { pick("premium", a.id) }
        else {
            Gap(8.dp)
            when (val p = prog) {
                null -> Pill("Изтегли по-естествен глас (около 105 MB)", Modifier.fillMaxWidth()) { Premium.start(ctx) }
                else -> {
                    Hud("Изтеглям ${(p * 100).toInt()}%", color = C.cyan)
                    Gap(6.dp)
                    Box(Modifier.fillMaxWidth().height(5.dp).clip(CircleShape).background(C.glass)) { Box(Modifier.fillMaxWidth(p.coerceAtMost(1f)).fillMaxHeight().background(C.cyan)) }
                }
            }
            if (pmsg.isNotEmpty()) Text(pmsg, style = T.small, color = C.red)
        }
        VoiceRow("Системният глас", "Гласът на телефона", engine == "android") { pick("android", 0) }
        if (err.isNotEmpty()) Text(if (err.startsWith("по-ест")) err.replaceFirstChar { it.uppercase() } + "." else "Гласът не се зареди: $err", style = T.small, color = C.amber)
        Gap(10.dp)
        Text("Скорост ${"%.2f".format(Locale.US, speed)}×", style = T.small, color = C.dim)
        Bar(speed, .75f..1.35f, done = { Prefs.voiceSpeed = speed; Voice.refresh(); scope.launch { Voice.say("This is how fast I shall speak, sir.") } }) { speed = it }
        Row2("Ефект „холограма“", "По-плътен глас с лек отзвук на зала.", Prefs.hologram) { Prefs.hologram = it; Voice.refresh(); changed(); scope.launch { Voice.say("Is this more to your liking, sir?") } }
        if (Voice.lastGap > 0) Note("Последният отговор прозвуча ${if (Voice.lastGap < 100) "веднага след" else "${"%.1f".format(Locale("bg"), Voice.lastGap / 1000f)} сек. след"} написания.")
    }
}

/** Which language he answers in. */
@Composable
private fun Tongue(changed: () -> Unit) {
    val scope = rememberCoroutineScope()
    Choice("Говори на", listOf("en" to "Английски, британски", "bg" to "Български"), Prefs.replyLanguage) {
        if (it != Prefs.replyLanguage) { Prefs.replyLanguage = it; Voice.refresh() }
        changed()
        scope.launch { Voice.say("At your service, sir. All systems are operational.") }
    }
}

/** Who speaks Bulgarian. */
@Composable
private fun Bulgarians(resumes: Int, changed: () -> Unit) {
    val scope = rememberCoroutineScope()
    fun pick(id: String) {
        Prefs.bgVoice = id
        Voice.refresh()
        changed()
        scope.launch { Voice.open().run { language = "bg"; feed("На Вашите услуги, сър. Всички системи работят."); end(); await() } }
    }
    for ((id, name, about) in Voice.bulgarians) VoiceRow(name, about, Prefs.bgVoice == id) { pick(id) }
    VoiceRow("Системният глас", "Гласът на телефона за български", Prefs.bgVoice == "android") { pick("android") }
    if (Prefs.bgVoice == "android") BulgarianVoice(resumes)
}

/** The phone's own Bulgarian voice: to be fetched when it has none. */
@Composable
private fun BulgarianVoice(resumes: Int) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var has by remember { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(resumes) { Voice.lookAgain("bg"); has = withContext(Dispatchers.IO) { Voice.speaks("bg") } }
    if (has == false) Note("Телефонът още няма глас за български.")
    if (has == false) Pill("Изтегли български глас (безплатен, на Google)", Modifier.fillMaxWidth()) {
        listOf(
            Intent(android.speech.tts.TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA).setPackage("com.google.android.tts"), Intent("com.android.settings.TTS_SETTINGS"),
            Intent(Intent.ACTION_VIEW, android.net.Uri.parse("market://details?id=com.google.android.tts"))
        ).firstOrNull { runCatching { ctx.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess }
    }
}

@Composable
private fun VoiceRow(name: String, about: String, on: Boolean, click: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(role = Role.RadioButton, onClick = click).padding(vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(38.dp).clip(CircleShape).background(if (on) C.cyan else C.glass).border(1.dp, C.glassEdge, CircleShape), contentAlignment = Alignment.Center) {
            Icon(if (on) Ico.CHECK else Ico.PLAY, size = 17.dp, color = if (on) C.void else C.ink, weight = 2.2f)
        }
        GapW(14.dp)
        Column {
            Text(name, style = T.body, color = C.ink)
            Text(about, style = T.small, color = C.dim)
        }
    }
}
