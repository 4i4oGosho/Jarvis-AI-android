package bg.gerdjika.jarvis.brain

import bg.gerdjika.jarvis.core.Bus
import bg.gerdjika.jarvis.core.Lines
import bg.gerdjika.jarvis.core.Prefs
import bg.gerdjika.jarvis.core.Words
import bg.gerdjika.jarvis.tools.Guard
import bg.gerdjika.jarvis.tools.Kit
import bg.gerdjika.jarvis.tools.Out
import bg.gerdjika.jarvis.tools.People
import bg.gerdjika.jarvis.tools.PhoneTools
import bg.gerdjika.jarvis.tools.Toolbox
import bg.gerdjika.jarvis.tools.Tv
import org.json.JSONObject
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Understands everyday commands without any network model: before the key is added, offline, or when the free limit is spent. */
object LocalBrain {
    /** [lost]: this is more than he can do by himself. */
    class Answer(val say: String, val asks: Boolean = false, val end: Boolean = true, val lost: Boolean = false)

    /** What a sentence means, apart from doing it, so that it can be tested without a phone. */
    internal sealed class Plan {
        class Use(val tool: String, val args: Map<String, Any>, val quiet: Boolean = false) : Plan() {
            override fun toString() = tool + args.entries.joinToString("") { " ${it.key}=${it.value}" }
        }
        class Say(val line: String, val asks: Boolean = false) : Plan() { override fun toString() = "say $line" }
        object Clock : Plan() { override fun toString() = "clock" }
        object Day : Plan() { override fun toString() = "day" }
        object Battery : Plan() { override fun toString() = "battery" }
        object Weather : Plan() { override fun toString() = "weather" }
        /** What lies in front of him is the camera's business; [front]: he himself. */
        class Look(val front: Boolean) : Plan() { override fun toString() = if (front) "look at himself" else "look" }
        /** "Do you know who I am?" */
        object Known : Plan() { override fun toString() = "known" }
        object Lost : Plan() { override fun toString() = "lost" }
    }

    private fun rx(s: String) = Regex(s, RegexOption.IGNORE_CASE)
    private fun use(tool: String, vararg a: Pair<String, Any>, quiet: Boolean = false) = Plan.Use(tool, a.toMap(), quiet)

    // ------------------------------------------------------------------ numbers and moments

    private val numbers = mapOf(
        "една" to 1, "един" to 1, "едно" to 1, "две" to 2, "два" to 2, "три" to 3, "четири" to 4, "пет" to 5, "шест" to 6, "седем" to 7, "осем" to 8, "девет" to 9, "десет" to 10,
        "единадесет" to 11, "единайсет" to 11, "дванадесет" to 12, "дванайсет" to 12, "петнадесет" to 15, "петнайсет" to 15, "двадесет" to 20, "двайсет" to 20, "тридесет" to 30, "трийсет" to 30,
        "четиридесет" to 40, "четирийсет" to 40, "четиресет" to 40, "петдесет" to 50, "шестдесет" to 60, "шейсет" to 60, "седемдесет" to 70, "осемдесет" to 80, "деветдесет" to 90, "сто" to 100,
        "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6, "seven" to 7, "eight" to 8, "nine" to 9, "ten" to 10, "fifteen" to 15, "twenty" to 20, "thirty" to 30, "forty" to 40, "fifty" to 50, "sixty" to 60, "hundred" to 100
    )

    private fun number(t: String): Int? = Regex("\\d+").find(t)?.value?.toIntOrNull()
        ?: t.lowercase().split(' ', ',', '.', '%').mapNotNull { numbers[it] }.takeIf { it.isNotEmpty() }?.sum()

    /** "минута и половина", "половин час", "2 часа", "десет минути", in seconds. */
    internal fun span(l: String): Int? {
        val half = rx("половин(а|ка)?|half").containsMatchIn(l)
        val hours = rx("час|hour").containsMatchIn(l)
        val minutes = rx("минут|minute").containsMatchIn(l)
        val seconds = rx("секунд|second").containsMatchIn(l)
        val unit = if (hours) 3600 else if (seconds && !minutes) 1 else 60
        if (rx("половин(ка)?\\s+(час|минут)|half (an |a )?(hour|minute)").containsMatchIn(l)) return unit / 2
        val n = number(l) ?: if (hours || minutes || seconds) 1 else return null
        if (minutes && seconds) {
            val m = rx("(\\S+)\\s+минут\\S*\\s+(?:и\\s+)?(\\S+)\\s+секунд").find(l) ?: return n * 60
            return (number(m.groupValues[1]) ?: 1) * 60 + (number(m.groupValues[2]) ?: 0)
        }
        return n * unit + if (half) unit / 2 else 0
    }

    internal fun clock(l: String): LocalTime? {
        val late = rx("вечер|следобед|( |\\d)pm").containsMatchIn(l)
        fun at(h: Int, m: Int) = runCatching { LocalTime.of(if (late && h in 1..11) h + 12 else h, m) }.getOrNull()
        Regex("(\\d{1,2})\\s*[:.]\\s*(\\d{2})").find(l)?.let { return at(it.groupValues[1].toInt(), it.groupValues[2].toInt()) }
        val words = l.lowercase().split(' ', ',').filter { it.isNotEmpty() }
        val figures = words.mapNotNull { w -> w.toIntOrNull() ?: numbers[w] }
        if (figures.isEmpty()) return null
        val half = rx("и половина|half past").containsMatchIn(l)
        val without = rx("без").containsMatchIn(l) && figures.size > 1
        return when {
            half -> at(figures[0], 30)
            without -> at((figures[0] + 23) % 24, 60 - figures[1])
            // "седем и двайсет"; but "двайсет и три" is one hour
            figures.size > 1 && figures[0] in 1..24 && figures[1] in 5..59 -> at(figures[0] % 24, figures[1] + figures.drop(2).take(1).sumOf { if (it < 10) it else 0 })
            figures.size > 1 && figures[0] == 20 && figures[1] < 4 -> at(20 + figures[1], 0)
            else -> at(figures[0] % 24, 0)
        }
    }

    private fun later(l: String, now: LocalDateTime): LocalDateTime? {
        rx("(?:след|in)\\s+(.*?(?:секунд|минут|час|hour|minute)\\S*(?:\\s+и половина)?)").find(l)?.let { m -> span(m.groupValues[1])?.let { return now.plusSeconds(it.toLong()) } }
        val t = rx("(?:^|\\s)(?:в|във|at)\\s+([\\d:.]+|\\S+(?:\\s+и\\s+\\S+)?)(?:\\s+(?:часа?|вечерта|следобед|сутринта|pm))?").findAll(l).firstNotNullOfOrNull { clock(it.value) }
        val tomorrow = rx("утре|tomorrow").containsMatchIn(l)
        if (t == null) return if (tomorrow) now.toLocalDate().plusDays(1).atTime(9, 0) else null
        val d = now.toLocalDate().atTime(t)
        return if (tomorrow) d.plusDays(1) else if (d.isAfter(now)) d else d.plusDays(1)
    }

    // ------------------------------------------------------------------ what he means

    private val PLACE = "(?:от|в|във|на|през|from|on|in)\\s+(spotify|спотифай|спотифи|youtube music|ютуб мюзик|yt music|youtube|ютуб)"
    private fun place(s: String) = if ("music" in s || "мюзик" in s) "youtube_music" else if (s.startsWith("sp") || s.startsWith("сп")) "spotify" else "youtube"

    /** "пусни моя плейлист Summer Vibes от Spotify": what, which kind, where. */
    private fun tune(t: String): Plan? {
        val m = rx("^(?:пусни|play)(?:\\s+ми)?\\s+(.+)$").find(t) ?: return null
        val at = rx("\\s+$PLACE\\s*$").find(m.groupValues[1])
        val app = at?.groupValues?.get(1)?.lowercase()?.let { place(it) } ?: "auto"
        val what = m.groupValues[1].let { if (at != null) it.substring(0, at.range.first) else it }.trim()
        val list = rx("^(?:(?:моя(?:т|та)?|моите|my)\\s+)?(?:плейлист(?:а|ът)?|playlist)\\s+(.+)$").find(what)
        return when {
            list != null -> use("play_music", "query" to list.groupValues[1].trim().trim('"', '„', '“'), "kind" to "my_playlist", "app" to app)
            rx("^(любимите|харесаните)( ми)?( песни)?$|^my (liked|favou?rite) songs$").containsMatchIn(what) -> use("play_music", "query" to "", "kind" to "liked", "app" to app)
            rx("^(някаква |малко )?музика$|^(some )?music$").containsMatchIn(what) -> use("play_music", "query" to "", "kind" to "song", "app" to app)
            else -> use("play_music", "query" to what.replace(rx("^(?:песента|песен|the song)\\s+"), ""), "kind" to "song", "app" to app)
        }
    }

    private fun set(s: String) = s.split(' ').toSet()
    private val nextWords = set("следваща следващата следващо следващото следващия следващият друга другата друго другото нататък next another other")
    private val previousWords = set("предишна предишната предишно предишното предишния предна предната предно предното предходна предходната миналата previous")
    private val songWords = set("песен песента песни песните песничка песничката парче парчето парчета тракът трак song songs track tracks tune")
    private val thisWords = set("тази тая това я го нея него този тоя it this that one the")
    private val skipWords = set("превърти превъртиш превъртай превъртаме превъртва прескочи прескочиш прескачай пропусни пропуснеш пропускай скипни скипнеш скипвай скип смени смениш сменяй премини мини минеш минавай превъртял прескочил сменил skip change")
    private val putWords = set("пусни пуснеш пускай пусне пуснал дай дайте давай сложи искам включи хайде айде ай аре play put give")
    private val little = set("ми си се моля те ви сега веднага бе де ма малко още пак на към с със да ако обичаш някоя някаква някое просто напред след вече от а едно една един едната може ли можеш бързо директно направо тука така отиди иди отивай продължи продължавай прехвърли прехвърляй please now to for i want on after и")
    private val backWords = set("върни върнеш назад преди обратно back go before")
    private val counts = mapOf("две" to 2, "два" to 2, "три" to 3, "четири" to 4, "пет" to 5, "шест" to 6, "седем" to 7, "осем" to 8, "девет" to 9, "десет" to 10, "two" to 2, "three" to 3, "four" to 4, "five" to 5)

    private val every by lazy { (nextWords + previousWords + songWords + thisWords + skipWords + putWords + little + backWords + counts.keys + "махни") }
    private val long by lazy { every.filter { it.length > 4 } }

    /** Whoever writes down what he says may be out by a letter: "следващта", "песена". */
    private fun mend(w: String) = if (w.length < 5 || w in every || w.any { it.isDigit() }) w else long.map { it to Words.score(w, it) }.maxByOrNull { it.second }?.takeIf { it.second > .86 }?.first ?: w

    /** "Следващата", "дай друга песен", "превърти две песни", "песента след тази": one press of a button, whatever words he finds for it. */
    private fun skip(l: String): Plan? {
        // "the next one from the playlist" is still the next one
        val w = l.replace(rx("^не(,| (тази|тая|тоя|този|това))\\s*,?\\s*"), "").replace(rx("\\s(от|в|на|from|in|on)\\s+(моя |тоя |този |същия |my |the )?(плейлист(а|ът)?|списъка|листата|опашката|албума|playlist|queue|spotify|спотифай|youtube music|ютуб мюзик)(?![\\p{L}])"), " ").split(Regex("[^\\p{L}\\d]+")).filter { it.isNotEmpty() }.map { mend(it) }
        if (w.isEmpty() || w.size > 9 || "нататък" in w && w.any { it.startsWith("продълж") } || "малко" in w && w.none { it in songWords || it in nextWords }) return null
        fun any(s: Set<String>) = w.any { it in s }
        val n = w.firstNotNullOfOrNull { counts[it] ?: it.toIntOrNull()?.takeIf { x -> x in 2..20 } } ?: 1
        if (w.any { it !in every && it.toIntOrNull() == null }) return null
        if (if (n > 1) w.none { it in songWords } else w.any { x -> x.any { it.isDigit() } }) return null            // thirty what? seconds, most likely
        val times = if (n > 1) listOf("times" to n) else emptyList()
        fun go(a: String) = Plan.Use("media", (listOf("action" to a) + times).toMap(), quiet = true)
        val song = any(songWords)
        val one = any(setOf("една", "един", "едно", "one"))
        return when {
            any(previousWords) || any(backWords) && (song && (n > 1 || one || "преди" in w) || one && any(skipWords)) -> go("previous")
            any(backWords) -> null
            "махни" in w -> if (song && any(thisWords)) go("next") else null
            any(nextWords) && (song || w.size <= 4 || any(skipWords)) -> go("next")
            any(skipWords) && (song && "напред" !in w || n > 1 && song || one || w.size in 2..3 && any(thisWords) || w[0] in set("скип скипни skip") && w.size == 1) -> go("next")
            song && "след" in w && any(thisWords) || one && "още" in w && "напред" in w -> go("next")
            else -> null
        }
    }

    private const val TUNE = "музиката|музика|песента|парчето|плейлиста|(тая|тази|таз) песен|the (music|song|playlist)|music"
    private const val FILM = "видеото|филма|сериала|клипа|епизода|the (video|movie|clip)"
    private val hush = rx("^(пауза|(сложи |дай |пусни |натисни )?(я |го |($TUNE|$FILM) )?(на )?пауза|(спри|спирай|спреш|паузирай|паузни|стопирай|стопни|стоп|pause|stop)( (ми|я|го|it))*( ($TUNE|$FILM|всичко))?|(изключи|изгаси|махни|угаси|загаси|прекрати)( ми)? ($TUNE))( (сега|веднага|моля|за малко|малко))*$")

    /** What the player can do with the song that is on. */
    private fun transport(l: String): Plan? = when {
        rx("(коя|каква) (е )?(тази|тая) песен|какво (свири|звучи)|коя песен (свири|е това)|what('s| is) (playing|this song)").containsMatchIn(l) -> use("media", "action" to "whats_playing")
        rx("(спри|изключи|stop).*(след|after|in) ").containsMatchIn(l) && rx("музик|песн|всичко|music|(спри|изключи) (я )?след").containsMatchIn(l) -> span(l)?.let { use("media", "action" to "stop_after", "minutes" to maxOf(1, it / 60)) }
        skip(l) != null -> skip(l)
        l.length < 60 && rx("не (ми|я|го) харесва(м)?|омръзна ми|писна ми").containsMatchIn(l) && rx("(^|\\s)(тази|тая|таз|песен|песента|я)([\\s,]|$)").containsMatchIn(l) -> use("media", "action" to "next", quiet = true)
        rx("от начало(то)?|отначало|^(върни|превърти|започни)( се)?( я| го| песента)? (на|в|до|от) (самото )?начало(то)?|from the (beginning|start)|start (it )?over").containsMatchIn(l) && !rx("приложени|app").containsMatchIn(l) -> use("media", "action" to "restart", quiet = true)
        rx("превърти|прескочи|върни (я )?с |^върни( (ми|я|го|песента|малко))* (с )?(\\S+ )(секунд|минут)|^върни( (я|го|песента|малко))* назад( малко)?$|forward|rewind|skip (ahead|back)").containsMatchIn(l) -> when {
            rx("(^|\\s)(на|до|to) ").containsMatchIn(l) && !rx("назад|back").containsMatchIn(l) -> moment(l)?.let { use("media", "action" to "seek_to", "seconds" to it) }
            rx("песен|песн|парче|song|track").containsMatchIn(l) && !rx("напред|назад|върни|back|rewind|forward|секунд|минут|second|minute|\\d").containsMatchIn(l) -> use("media", "action" to "next", quiet = true)
            else -> use("media", "action" to if (rx("назад|върни|back|rewind").containsMatchIn(l)) "rewind" else "forward", "seconds" to (span(l) ?: number(l) ?: 15), quiet = true)
        }
        rx("^(повтаряй|повтори) (я|песента|тази песен)|^repeat( (it|this song))?$").containsMatchIn(l) -> use("media", "action" to "repeat_song")
        rx("^(разбъркай|разбъркано|shuffle)").containsMatchIn(l) -> use("media", "action" to "shuffle_on")
        rx("^(харесай|like) (я|песента|тази песен|it|this( song)?)|^харесвам (я|тази песен)").containsMatchIn(l) -> use("media", "action" to "like")
        hush.containsMatchIn(l) -> use("media", *listOfNotNull("action" to "pause", if (rx(FILM).containsMatchIn(l)) "what" to "video" else null).toTypedArray(), quiet = true)
        rx("^(продължи|пусни|resume|play)( (я|го|музиката|песента|видеото|филма|сериала|клипа|нататък|it|the music))?$|^(продължи|пусни)( (пак|отново|обратно))? (музиката|песента)( (пак|отново|нататък))?$").containsMatchIn(l) -> use("media", "action" to "play", quiet = true)
        else -> null
    }

    private val several = rx("(^|[\\s,])(и|and|после|then|след това|а)\\s+(усил|намал|увелич|пусн|спр|отвор|каж|обад|звънн|прат|пиш|изключ|включ|напомн|слож|направ|смен|превърт|open|play|stop|call|tell|send|turn|set|skip)")
    private val elsewhere = rx("телевизор|(^|\\s)(tv|тв)($|\\s)|радио|radio|филм|сериал|епизод|таймер|аларм|запис|презентац|телефона|обаждан|разкаж|прочети|обясн")
    private val louder = rx("^((още|малко|и)\\s+)*((пусни|дай|направи|сложи)\\s+((я|го|музиката|звука|песента|малко|още)\\s+)*(?=по))?(по-?\\s?(силно|силна|силен|тихо|тиха|тих)|усили|усилвай|намали|намалявай|увеличи|надуй|louder|quieter|turn (it|the (music|volume)) (up|down))(\\s+(го|я|звука|звук|музиката|песента|малко|още|пак|now|the music|the volume|моля))*$")
    private val loud = rx("силн|усил|увелич|надуй|louder|up")
    private val exactly = rx("^(усили|намали|увеличи|надуй)(\\s+(го|я|звука|музиката|песента))*\\s+(на|до)\\s+(\\S+)(\\s+(и\\s+)?(\\S+))?\\s*(%|процента?|на сто)?$|^(звука?|музиката|силата)\\s+(на|до)\\s+(\\S+)\\s*(%|процента?|на сто)?$")
    /** Why he wants it changes nothing about what he wants. */
    private val reason = rx("[,\\s]+(че|щото|защото|понеже|щот|because)\\s.*$")

    private val polite = rx("^(моля( те| ви)?|please|можеш ли да|може ли да|би ли|искам да)[\\s,]+|[\\s,]+(моля( те| ви)?|please|бе|сър)$")
    /** Without his name and the courtesies at either end. */
    private fun clean(s: String): String {
        val t = s.trim().replace(rx("^((хей|ей|hey|ok|okay|абе|добре|окей|ок|ало)[ ,]+)?(джарвис|jarvis|жарвис|джарвиз)[ ,.!]*|[ ,]+(джарвис|jarvis)[.!?]*$"), "").trim().trimEnd('.', '!', '?', ',').trim()
        return polite.replace(t, "").trim()
    }

    // ------------------------------------------------------------------ whole sentences that can only mean one thing

    private const val LIGHT = "фенерчето|фенера|фенер|прожектора|(the )?(flashlight|torch)"
    private const val WIRE = "wi-?\\s?fi|уай-?\\s?фая?|вай-?\\s?фая?|безжичн(ия|ата)( интернет| мрежа)?|bluetooth|блутуу?[тд]а?|мобилните данни|самолетен режим|самолетния режим|mobile data|airplane mode"
    private const val NUM = "(\\d{1,3}|[а-я]+(\\s+и\\s+[а-я]+)?)"
    private val certain = listOf(
        "(пусни|включи|светни|запали|спри|изключи|изгаси|загаси|угаси|turn on|turn off)( ми)? ($LIGHT)",
        "колко е час(а|ът)?( сега| в момента)?|what time is it( now)?|what(\\'s| is) the time",
        "кой ден (е|сме)( днес)?|коя дата (сме|е)( днес)?|каква дата (сме|е)( днес)?|what day is it( today)?|what(\\'s| is) the date( today)?",
        "(колко|как) (ми )?е батерията( ми)?|колко (процента )?батерия (имам|имаме|ми остава|остава|ми е останала|има)|батерията|how much battery (do i have|is left)",
        "((малко|още) )?(усили|намали|увеличи|надуй)( ми)?( малко| още)? (звука|звук)( малко| още| на телефона)?|(изключи|спри|махни|заглуши|включи) звука( на телефона)?|(усили|намали|увеличи)( звука)? (на|до) $NUM( процента?| ?%)?|звука? на $NUM( процента?| ?%)?",
        "(намали|увеличи|усили)( ми)?( малко| още)? яркостта( малко| още)?|яркост(та)?( на)? $NUM( процента?| ?%)?|(намали|увеличи|усили|сложи) яркостта (на|до) $NUM( процента?| ?%)?",
        "(включи |сложи |пусни |мини на )?((телефона|го) на )?(тих режим|безшумен режим|режим без звук|на вибрация|режим вибрация)",
        "(включи |пусни )?(режим )?[„\"]?не ме безпокой(те)?[“\"]?", "(включи|изключи|спри|пусни|активирай|turn on|turn off)( ми)? ($WIRE)",
        "(отиди |върни се |излез )?(на |в |към )?(началния екран|начален екран|начало)|home|go home", "назад|върни се( назад)?|back|go back",
        "(направи )?(ми )?(снимка на екрана|скрийншот|screenshot)|take a screenshot", "(заключи|lock)( (телефона|екрана|the phone|the screen))?",
        "(спри|изключи|изгаси)( ми)? радиото|(пусни|включи)( ми)? радио( [\\p{L}\\d]+){0,3}", "(пусни|включи)( ми)? радиото",
        "(запомни|научи)( ми| всички| моите)? плейлистите( ми)?", "(вдигни|приеми)( телефона| обаждането)?|(затвори|прекъсни|край на) (телефона|разговора|обаждането)",
        "(къде си|къде е телефонът( ми)?|намери (ми )?телефона( ми)?)"
    ).map { rx("^($it)$") }

    // ------------------------------------------------------------------ the camera and the screen

    private const val NOW = "сега|в момента|тук|тука|там|оттук|пред мен|пред себе си|пред нас|пред теб|наоколо|около мен|през камерата|с камерата|от камерата|(през|с|от) (предната|задната|другата) камера|през очите си"
    private const val TELL = "(?:(?:я |а |е |ей )?(?:кажи|виж|погледни|гледай|опиши|обясни)(?: ми)?(?:,)? )?"
    /** "What do I see" is a question about the world. The screen is meant only when he says so. */
    private val sight = listOf(
        "(а |и |е |я )?${TELL}(какво|що)( е това,? което)?( точно)? (виждам|виждаш|виждаме)( ли)?( ($NOW))*", "${TELL}какво (има|стои|се намира|е|лежи|е това) (пред мен|пред нас|пред телефона|пред камерата|(в|на) (ръката|ръцете|дланта) ми|на масата( пред мен)?)( ($NOW))*",
        "какво (държа|показвам|соча)( ти| ви)?( ($NOW|в ръката си|в ръцете си|с пръст))*", "(сканирай|прочети|разчети)( ми)?( (този|тоя|това|един|qr|кю ар|бар|на стената|на масата))* ?(код(а|ът)?|баркод(а|ът)?|qr|кюар)( ($NOW))*", "scan (this|the|a)?( qr| bar)? ?code|scan (this|it)", "(погледни|гледай|виж)( ми)?( малко)?( ($NOW|това|насам|през камерата|какво държа|какво има тук))+", "(отвори|включи|пусни|използвай)( си)?( ги)? очите( си)?",
        "(прочети|виж|кажи)( ми)? какво пише (($NOW)|(на|в|върху|по) (листа|листчето|етикета|кутията|табелата|бележката|менюто|опаковката|бутилката|страницата|книгата|касовата бележка|писмото|вратата|знака))( ($NOW))*",
        "(включи|пусни|отвори|използвай) камерата и (ми )?(кажи|виж|погледни|опиши)( ми)?( какво)?( (виждаш|виждам|има|е това|гледаш))?( ($NOW))*",
        "what (am i|are you|are we) (seeing|looking at)( (right )?now| here)?", "what (do|can) (i|you|we) see( (right )?now| here| in front of (me|you|us))?", "what(\\'s| is) (in front of (me|us)|in my hand|this in front of me|this in my hand)", "(open|use) your eyes", "(take a )?look (at this|around|through the camera)"
    ).map { rx("^($it)$") }
    /** These may just as well be about what has been said a moment ago. */
    private val that = rx("^($TELL)?какво (има )?тук(а)?$|^($TELL)?какво е това( (нещо|тук|тука|тука пред мен|което държа|дето държа))*$|^(виж|погледни) (това|го|я)$|^what(\\'s| is) (this|that)( thing| here)?$")
    private val mirror = rx("^(кажи( ми)? )?как (изглеждам|съм облечен|ми стои)( (днес|сега|тази вечер|според теб|според вас))*$|^how do i look( today| tonight| now)?$")
    private const val SCREEN = "екрана|екранът|дисплея|телефона|монитора"
    private val screen = rx(
        "^(${TELL}(какво|що) (има|пише|се вижда|виждам|виждаш|става|стои|показва|излезе|излиза|е това)( (сега|в момента|тук))* (на|по|в|от) ($SCREEN)( ми)?( (сега|в момента))*|какво показва ($SCREEN)( ми)?|(погледни|виж|гледай|опиши)( ми)?( малко)? (екрана|дисплея)( ми)?|" +
            "прочети( ми)? (екрана|какво пише на (екрана|дисплея))( ми)?|what(\\'s| is) on (my|the) screen|(look at|read|describe) (my|the) screen)$"
    )

    /** [fresh]: nothing has been talked about that "this" could be. */
    private fun look(l: String, t: String, fresh: Boolean): Plan? = when {
        screen.matches(l) -> use("look_at_screen", "question" to t, "aloud" to true)
        mirror.matches(l) -> Plan.Look(front = true)
        sight.any { it.matches(l) } || fresh && that.matches(l) -> Plan.Look(front = rx("предната|селфи|front camera").containsMatchIn(l))
        else -> null
    }

    /** What he says to the camera while it is open. */
    internal fun toCamera(said: String): Plan? {
        val l = clean(said).lowercase()
        fun has(s: String) = rx("^($s)$").matches(l)
        fun act(a: String) = use("camera_view", "action" to a)
        return when {
            l.isEmpty() || l.length > 60 -> null
            has("(затвори|изключи|спри|махни|прибери|изгаси|остави|скрий)( (я|го|вече|камерата|очите( си)?))*|(стига|достатъчно|край|излез|готово|това е|това беше|това е всичко|нищо повече)( (толкова|вече|благодаря|мерси|за сега|засега|е))*|затвори си очите|(close|stop|enough|that\\'s (all|it)|done)( (it|the camera|your eyes))?") -> act("close")
            has("(обърни|смени|завърти|превключи)( (я|го|на))?( (камерата|другата|предната|задната|обратно))*|(дай |пусни |включи |мини на |с )?(предната|задната|другата)( камера)?|селфи|(flip|switch)( (it|the camera))?|(the )?(front|back|other) camera") -> act("other_side")
            has("светни|светни (ми|малко|тук)|(включи|пусни|запали|дай|сложи)( ми)?( малко)? (светкавица(та)?|светлина(та)?|фенерче(то)?|фенера?|лампа(та)?)|(много |доста )?(ми )?е? ?тъмно( е| ми е)?|(turn on the |more )?light( on)?") -> act("light_on")
            has("(изключи|спри|загаси|изгаси|угаси|махни)( ми)? (светкавицата|светлината|фенерчето|фенера|лампата|я)|light off|turn off the light") -> act("light_off")
            has("((още|малко|хайде)\\s+)*(приближи|увеличи|зумни|зуум|зум|по-?\\s?близо|zoom( in)?|closer)( (го|я|се|още|малко|повече|това|картината|образа))*") -> act("closer")
            has("((още|малко|хайде)\\s+)*(отдалечи|намали|по-?\\s?(далече?|надалече?)|zoom out|further)( (го|я|се|още|малко|повече|картината|образа))*") -> act("further")
            has("(отвори|пусни|зареди|последвай)( ми)? (го|я|линка|линкът|връзката|адреса|сайта|кода|страницата|менюто)|(свържи|закачи) (се|ме)( с| към| в)?( мрежата| wi-?fi| уай ?фая?| нета| интернета)?|open (it|the link|the code|the site)|connect( to it| me)?") -> act("open_code")
            has("(снимай|щракни|запази|запомни|направи( ми)?( една)? снимка|(take|make) a (photo|picture)|capture)( (го|я|това|тук|сега|ми|снимката|на това|it|this))*") -> act("photo")
            else -> null
        }
    }

    private val spanWords by lazy { numbers.keys + set("и половина половин половинка минута минути минутка минутки мин секунда секунди сек час часа часове за от на an a half minute minutes second seconds hour hours and for of") }
    private fun onlySpan(s: String) = s.split(' ').filter { it.isNotEmpty() }.let { w -> w.isNotEmpty() && w.all { it.toIntOrNull() != null || it in spanWords } } && span(s) != null
    private val timing = rx("^((сложи|пусни|нагласи|направи|настрой|засечи|отброй|set)( ми)? )?((един |a )?(таймер|timer)|(засечи|отброй)( ми)?)( )(.+)$")
    private val closing = rx("^(много )?(благодаря( ти| ви)?( много)?|мерси( много)?)$|^(това (е|беше|е всичко|беше всичко)|чао|довиждане|нищо( друго)?|нямам? (нищо )?друго|няма нужда|стига толкова|остави|забрави|откажи се)$|^(thanks|thank you|goodbye|that(\\'s| is) all|never ?mind|nothing)$")
    private val sky = rx("^(какво|как) (е|ще е|ще бъде) времето( навън| днес| сега| утре| в момента)?$|^(колко градуса е|каква е температурата)( навън| днес| сега| в момента)*$|^what(\\'s| is) the weather( like)?( today| tomorrow| now)?$")
    private val opening = rx("^(?:отвори|стартирай|влез в|open|launch|start)\\s+(?:ми\\s+|the\\s+)?(?:(?:приложението|програмата|app)\\s+)?(.+?)(?:\\s+(?:приложението|app))?$")
    private val tongue = rx("^(говори|отговаряй|отговори|премини|мини|минавай|превключи)( ми)?( вече| сега)?( на)? (български|английски)( език)?$|^(speak|switch to|answer in) (english|bulgarian)$")
    private val tidy = rx("^(изчисти|изтрий|махни|прибери|разчисти)( ми)?( всички(те)?)? (известия(та)?|нотификации(те)?)( ми)?$")
    private val lasting = rx("^(изключи|спри|край на|излез от|махни|стига)( от)?( режим(а|ът)?)?( за| на)? (фокус(а|ът)?|преводача?|превода|превеждане(то)?)$")

    private val known = rx(
        "^(а )?(ти )?(познаваш|познаеш|разпознаваш|познали|позна) ли (ме|гласа ми|ме по гласа|кой съм)( вече| сега| по гласа)?$|^(знаеш|познаваш|можеш ли да познаеш|кажи( ми)?|познай) (ли )?(кой|коя) (съм|говори|ти говори)( аз| с теб| сега)?$|" +
            "^кой (съм аз|съм|говори|ти говори)( сега| с теб)?$|^do you (know|recogni[sz]e) (me|my voice|who i am)$|^who am i$"
    )

    /** Whom he is to listen to. */
    private val mine = rx(
        "^(слушай|отговаряй|отзовавай се|обаждай се|реагирай|обръщай внимание)( ми)?( вече| сега)?( само)?( (на|и на|и|само|само на))* (мен|мене|моя глас|гласа ми|всички|всеки|другите|другите хора|гостите|който и да е)$|^(само )?моят глас$|^(вече )?слушай само мен( вече)?$|" +
            "^не (слушай|отговаряй на|се отзовавай на|реагирай на|обръщай внимание на) (други|другите|другите хора|никой друг|никого другиго|чужди|чужди хора|телевизора)( хора| гласове)?$|^(научи|запомни|разучи)( ми)?( пак| наново| отново)? (гласа|гласът|моя глас)( ми)?$|^забрави( ми)? (гласа|моя глас)( ми)?$|" +
            "^(listen|answer|talk)( only)?( to)?( only)? (to )?(me|my voice|everybody|everyone|others|the others)( only)?$|^(learn|forget) my voice( again)?$"
    )

    /** After a question these may just as well be the answer to it. */
    private val loose = rx("^(назад|върни се( назад)?|back|go back|home|начало|батерията|(вдигни|приеми)( .*)?|(затвори|прекъсни|край на) .*|заключи|lock)$")

    /**
     * [app]: the name of an installed app when exactly one can be meant; [person]: somebody whom he can call without having to ask who that is.
     * [free]: nothing has been asked that this could be the answer to.
     */
    private fun quick(t: String, l: String, app: (String) -> String?, person: (String) -> Boolean, free: Boolean): Plan? {
        if (!free && (closing.matches(l) || loose.matches(l))) return null
        tongue.find(l)?.let { return use("adjust_jarvis", "setting" to "language", "value" to if (rx("българ|bulgar").containsMatchIn(l)) "bg" else "en") }
        if (closing.matches(l)) return Plan.Say("Always a pleasure, sir.")
        if (known.matches(l)) return Plan.Known
        if (mine.matches(l)) return use("adjust_jarvis", "setting" to "only_my_voice", "value" to if (rx("забрав|forget").containsMatchIn(l)) "forget" else if (rx("науч|запомн|разуч|learn").containsMatchIn(l)) "learn" else if (rx("всич|друг|всек|гост|every|other").containsMatchIn(l) && !rx("^(не|don)").containsMatchIn(l)) "off" else "on")
        if (tidy.matches(l)) return use("clear_notifications")
        trial(l)?.let { return it }
        if (lasting.matches(l)) return use("mode", "which" to if ("фокус" in l) "focus" else "interpreter", "on" to false)
        if (sky.matches(l)) return use("weather", "day" to if (rx("утре|tomorrow").containsMatchIn(l)) "tomorrow" else "today", "plain" to true)
        timing.find(l)?.let { m -> m.groupValues.last().let { s -> if (onlySpan(s)) return use("set_timer", "seconds" to span(s)!!) } }
        opening.find(t)?.let { m -> app(m.groupValues[1].trim())?.let { return use("open_app", "name" to it, "more" to false) } }
        if (rx("^(обади се|звънни)( на)? ").containsMatchIn(l)) (phone(t) as? Plan.Use)?.let { p -> if (person(p.args["who"].toString())) return p }
        if (certain.none { it.matches(l) }) return null
        return plan(t).takeIf { it !is Plan.Lost && it !is Plan.Say }
    }

    /** The two things that he can try out: whether his clapping is heard, and which players listen while the phone is locked. And the board, which he would otherwise have to look for in the menus of his home screen. */
    private fun trial(l: String): Plan? = when {
        rx("^(сложи|добави|закачи|постави|покажи|пусни|искам|add|put|show)( ми)?( (твоя|един|нов|нея|the|your|a|jarvis))? (у[иъ]джет(а|ът|че|чето)?|widget)( на джарвис)?( ми)?( (на|върху|on|to) ((the|my) )?(екрана|началния екран|началния|телефона|(home )?screen|phone))?( ми)?$").matches(l) -> use("adjust_jarvis", "setting" to "widget", "value" to "on")
        rx("^(джарвис,? )?((пусни|отвори|направи|start|open|run)( ми)? )?((за)?почни )?(тест(а|вай|ване)?|проба(та)?|проверк?а?(та|и)?|test)( (за|на|дали|my|the))?( (ми|моето|моите|чуваш))*( ми)? (пляскан(е|ето|ия|ията)|как пляскам|clap(ping|s)?)( ми)?$").matches(l) ||
            rx("^(научи|запомни|разучи|learn) (как пляскам|пляскането ми|моето пляскане|how i clap)$").matches(l) -> use("adjust_jarvis", "setting" to "two_claps", "value" to "test")
        rx("^(пробвай|провери|тествай|изпробвай|test|try)( (кои|дали))?( (ми|моите|my|the))? (плейърите|плейърите ми|плеърите|плеърите ми|players?)( ми)?( (те )?слушат)?( при заключен (телефон|екран))?$").matches(l) -> use("play_music", "query" to "", "kind" to "audition", "app" to "auto")
        else -> null
    }

    /** The line for what needs no tool. */
    internal fun tell(p: Plan, now: LocalDateTime = LocalDateTime.now()): String = when (p) {
        is Plan.Say -> Lines.his(p.line)
        Plan.Known -> Lines.his(bg.gerdjika.jarvis.audio.Who.verdict())
        Plan.Clock -> if (Lines.bulgarian) "Часът е ${bg.gerdjika.jarvis.service.Herald.час(now.toLocalTime())}, сър." else "It is ${now.format(DateTimeFormatter.ofPattern("h:mm a", Locale.UK))}, sir."
        Plan.Day -> if (Lines.bulgarian) "Днес е ${now.format(DateTimeFormatter.ofPattern("EEEE, d MMMM", Locale("bg", "BG")))}, сър." else "It is ${now.format(DateTimeFormatter.ofPattern("EEEE, d MMMM", Locale.ENGLISH))}, sir."
        Plan.Battery -> PhoneTools.battery().let {
            Lines.counted(Lines.either("The battery is at ${it.first} percent${if (it.second) " and charging" else ""}, sir.", "Батерията е на ${it.first} процента${if (it.second) " и се зарежда" else ""}, сър."))
        }
        else -> ""
    }

    /** When what he wanted before has come to nothing for want of an answer: "пробвай пак". */
    internal fun again(said: String) = rx("^((хайде|айде|давай|е|ами|я) )?((пробвай|опитай|направи го|кажи го|хайде|try|do it)( го| it)? )?(пак|отново|още веднъж|още един път|again|once more)$|^(пробвай|опитай|повтори)$").matches(clean(said).lowercase())

    /**
     * Things that one says in two or three words and that leave no room for doubt. Whatever the model makes of them, they are done as he has said
     * them: the next song is one press of a button and no reason to go through his library. [music]: there is something they can be about.
     * [free]: he has not been asked anything. As an answer "back" or "nothing" may mean something else; "open Spotify" may not.
     * [fresh]: they have not been talking, so "what is this" can only be what lies in front of him.
     */
    internal fun reflex(
        said: String, music: Boolean, app: (String) -> String? = { bg.gerdjika.jarvis.tools.Apps.surely(it) }, person: (String) -> Boolean = { People.surely(it) }, free: Boolean = true,
        fresh: Boolean = free, kept: (String) -> String? = { bg.gerdjika.jarvis.tools.Music.kept(it)?.name }
    ): Plan? {
        val t = clean(said)
        val l = t.lowercase().replace(reason, "")
        if (l.length <= 80) look(l, t, fresh)?.let { return it }
        if (l.isEmpty() || l.length > 80 || several.containsMatchIn(l)) return null
        Ears.driving(t)?.let { on -> return if (on && bg.gerdjika.jarvis.tools.Store.ownDriving()) null else use("mode", "which" to "driving", "on" to on) }
        // while music is playing a number of percent would only talk over it; there the same words are done in silence, further down
        if (!(music && (louder.matches(l) || exactly.matches(l)))) quick(t, l, app, person, free)?.let { return it }
        if (elsewhere.containsMatchIn(l)) return null
        if (Ears.listIn(t).let { it.isNotEmpty() } && rx("^(\\S+\\s+){0,5}?(пусни|пускай|включи|дай|искам|сложи|play|put on)|^(моят|моя|моята)?\\s*плейлист").containsMatchIn(l)) kept(Ears.listIn(t))?.let { return use("play_music", "query" to it, "kind" to "my_playlist", "app" to "auto", "more" to false) }
        if (!music) return null
        if (louder.matches(l)) return use("volume", "change" to if (loud.containsMatchIn(l)) "up" else "down", "which" to "media", quiet = true)
        if (exactly.matches(l)) number(l)?.takeIf { it in 0..100 }?.let { return use("volume", "percent" to it, "which" to "media", quiet = true) }
        val p = transport(l) as? Plan.Use ?: return null
        return when (p.args["action"]) {
            "next", "previous", "seek_to", "forward", "rewind" -> p
            "pause" -> p.takeIf { l != "стоп" && l != "спри" && l != "stop" || bg.gerdjika.jarvis.core.Bus.musicWasOn }
            "restart" -> p.takeIf { rx("песен|песн|парче|музик|пусни|превърти|върни|song|play").containsMatchIn(l) || bg.gerdjika.jarvis.core.Bus.musicWasOn && l.length < 16 }
            // "put the song on again": it is on, so he wants to hear it once more
            "play" -> if (bg.gerdjika.jarvis.core.Bus.musicWasOn && rx("песента").containsMatchIn(l) && rx("(^|\\s)(пак|отново)(\\s|$)").containsMatchIn(l)) use("media", "action" to "restart", quiet = true)
                else p.takeIf { rx("музик|песен|песн|music|song").containsMatchIn(l) }
            "whats_playing", "like", "repeat_song", "shuffle_on", "stop_after" -> p.takeIf { bg.gerdjika.jarvis.core.Bus.musicWasOn }
            else -> null                                                       // "go on" may just as well mean the story he was telling
        }
    }

    /** "на минута и половина", "на 1:30", "на 45 секунда": the moment inside the song, in seconds. */
    private fun moment(l: String): Int? =
        Regex("(\\d{1,2})\\s*:\\s*(\\d{2})").find(l)?.let { it.groupValues[1].toInt() * 60 + it.groupValues[2].toInt() } ?: span(l)

    private fun reminder(t: String, now: LocalDateTime): Plan? {
        if (!rx("^(напомни ми|подсети ме|remind me)").containsMatchIn(t)) return null
        val what = rx("(?:^|\\s)(?:да|че|to|that)\\s+(.+)$").find(t)?.groupValues?.get(1) ?: return Plan.Say("Of what, sir?", asks = true)
        val at = later(t.substring(0, t.length - what.length), now) ?: later(what, now) ?: return Plan.Say("When, sir?", asks = true)
        // the moment may stand at the end as well: "напомни ми да пия вода след 10 минути"
        val clean = what.replace(rx("\\s+(?:след|в|във|утре|in|at|tomorrow)\\s+(?:[\\d:.]+|\\S+\\s+(?:секунд|минут|час)\\S*|в\\s+\\S+|половин час)(?:\\s+(?:часа?|вечерта|следобед|сутринта))?\\s*$"), "").trim()
        return use("set_reminder", "text" to clean, "at" to at.withSecond(0).withNano(0).plusMinutes(if (at.second > 30) 1 else 0).toString().take(16))
    }

    private fun television(l: String): Plan? = when {
        rx("усили|увеличи|по-?\\s?силно|louder|volume up").containsMatchIn(l) -> use("tv", "action" to "volume_up")
        rx("намали|по-?\\s?тихо|quieter|volume down").containsMatchIn(l) -> use("tv", "action" to "volume_down")
        rx("без звук|заглуши|mute").containsMatchIn(l) -> use("tv", "action" to "mute")
        rx("изключ|изгас|спри|угас|turn off").containsMatchIn(l) -> use("tv", "action" to "off")
        rx("включ|turn on").containsMatchIn(l) -> use("tv", "action" to "on")
        rx("пауза|pause").containsMatchIn(l) -> use("tv", "action" to "pause")
        rx("^(пусни|отвори|play|open)\\s").containsMatchIn(l) -> l.replace(rx("^(пусни|отвори|play|open)\\s+|\\s*(на|on) (the )?(телевизора?|tv)"), "").trim().let { w ->
            if (w.isEmpty()) null else use("tv", "action" to if (rx("^(отвори|open)").containsMatchIn(l)) "open" else "play", "what" to w)
        }
        else -> null
    }

    private val APPS = mapOf("вайбър" to "viber", "viber" to "viber", "уотсап" to "whatsapp", "whatsapp" to "whatsapp", "телеграм" to "telegram", "telegram" to "telegram")

    private fun phone(t: String): Plan? {
        val m = rx("^(?:обади се на|звънни на|набери|call|phone)\\s+(.+)$").find(t) ?: return null
        val by = rx("\\s+(?:по|през|във|в|on|via)\\s+(вайбър|viber|уотсап|whatsapp|телеграм|telegram)\\s*$").find(m.groupValues[1])
        val who = if (by != null) m.groupValues[1].substring(0, by.range.first) else m.groupValues[1]
        return if (by != null) use("call", "who" to who, "app" to APPS.getValue(by.groupValues[1].lowercase())) else use("call", "who" to who)
    }

    private const val OFF = "изключ|изгас|спри|загас|угас|махни| off|turn off|disable"

    /** "ключовете са в синьото яке": the thing and the place. */
    private fun thing(t: String): Plan? {
        rx("^(?:къде|где)\\s+(?:ли\\s+)?(?:(?:съм|си|са|е|ми|сложих|оставих|прибрах|оставил[аи]?|сложил[аи]?|прибрал[аи]?|дянах)\\s+)+(.+)$").find(t)?.let { m ->
            val what = m.groupValues[1].trim()
            return if (rx("кола(та)?|паркирал|телефон").containsMatchIn(what)) null else use("things", "action" to "find", "thing" to what)
        }
        val m = rx("^(?:запомни,?\\s+(?:че\\s+)?)?(?:(?:оставих|сложих|прибрах)\\s+)?((?:[\\p{L}\\d-]+\\s+){0,4}?[\\p{L}\\d-]+)\\s+(?:(?:ми|си)\\s+)?(?:(?:е|са)\\s+)?((?:в|във|на|под|зад|до|при|върху|зад|между|над)\\s+.+)$").find(t) ?: return null
        val said = rx("^(запомни|оставих|сложих|прибрах)|\\s(е|са)\\s+(в|във|на|под|зад|до|при|върху|между|над)\\s").containsMatchIn(t)
        if (!said || rx("^(пусни|отвори|спри|включи|изключи|кол|какво|кой|коя|кога|как|защо|има|обади|звънни|напомни|прати|кажи|покажи)").containsMatchIn(t) || rx("кола(та)?(\\s|$)|вкъщи|тук").containsMatchIn(m.groupValues[1])) return null
        return use("things", "action" to "put", "thing" to m.groupValues[1].trim(), "where" to m.groupValues[2].trim())
    }

    /** [at]: what is ringing at this moment, "call" or "alarm". */
    internal fun plan(t: String, tv: Boolean = false, now: LocalDateTime = LocalDateTime.now(), at: String = ""): Plan {
        val l = t.lowercase()
        val on = !rx(OFF).containsMatchIn(l)
        fun has(s: String) = rx(s).containsMatchIn(l)
        when (at) {                                                    // something is ringing, and that is what he is talking about
            "call" -> if (has("^(джарвис,? )?(вдигни|приеми|да|отговори|ало|добре|answer|yes|pick up)")) return use("call_control", "action" to "answer") else if (has("^(джарвис,? )?(откажи|не|затвори|отхвърли|остави|decline|no|reject)")) return use("call_control", "action" to "decline")
            "alarm" -> if (has("още|дрям|отложи|малко|snooze|later")) return use("wake_alarm", "action" to "snooze", "minutes" to (span(l)?.div(60)?.coerceIn(1, 60) ?: 5)) else if (has("стана|ставам|спри|стига|буден|будна|събуди|изключи|добро утро|добре|да|ок|stop|awake|up|morning")) return use("wake_alarm", "action" to "stop")
        }
        return when {
            l.isEmpty() -> Plan.Say("Yes, sir?", asks = true)
            has("^(благодаря|мерси|това е всичко|чао|довиждане|нищо|thanks|thank you|goodbye|never ?mind|that's all)") -> Plan.Say("Always a pleasure, sir.")
            reminder(t, now) != null -> reminder(t, now)!!
            Ears.driving(t) != null -> use("mode", "which" to "driving", "on" to Ears.driving(t)!!)
            has("^(обади се на|звънни на|набери|call |phone )") -> phone(t) ?: Plan.Lost
            tv && has("телевизор|(^|\\s)tv($|\\s)") && television(l) != null -> television(l)!!
            has("радио|radio") -> when {
                has("друга|следващ|next|another") -> use("radio", "action" to "next")
                !on || has("^stop") -> use("radio", "action" to "stop")
                else -> use("radio", "action" to "play", "station" to t.replace(rx("^(пусни|включи|play|turn on)( ми)?\\s+|^(the )?(радио|radio)$"), "").replace(rx("^(радио|radio|радиото)$"), "").trim())
            }
            has("^(запиши|записвай|започни да записваш).*(лекци|среща|разговор)|^record (the|this) (lecture|meeting)") -> use("recorder", "action" to "start", "kind" to if (has("лекци|lecture")) "lecture" else "meeting")
            has("^(спри|край на) (записа|записването|да записваш)|^stop recording") -> use("recorder", "action" to "stop")
            has("дневника|(^|\\s)log($|\\s)") -> use("self_check", "log" to if (has("изпрати|прати|сподели|send|share")) "send" else "save")
            has("колко е час|what time|time is it") -> Plan.Clock
            has("коя дата|кой ден|дата сме|what day|what date|today's date") -> Plan.Day
            has("батери|battery|заряд") && !has("пест|saver|зарядно") -> Plan.Battery
            has("фенер|прожектор|flashlight|torch|^(пусни |включи |спри |изключи )?светлината$") -> use("flashlight", "on" to on)
            has("къде си$|намери (ми )?телефон|where are you|find my phone") -> use("find_phone")
            transport(l) != null -> transport(l)!!
            has("ярк|bright") -> number(l)?.let { use("brightness", "percent" to it) } ?: use("brightness", "change" to if (has("намали|down|по-?\\s?тъм|по-?\\s?слаб")) "down" else "up")
            has("включи звука|unmute|със звук") && !has("изключи") -> use("volume", "change" to "unmute")
            has("(изключи|спри|махни) звука|заглуши|(^|\\s)mute") -> use("volume", "change" to "mute")
            has("усили|увеличи|намали|надуй|по-?\\s?силн|по-?\\s?тих|звук|volume|louder|quieter|turn it (up|down)") && !has("телевизор|без звук") -> {
                val which = if (has("звънен|мелоди|ring")) "ring" else if (has("аларма|alarm")) "alarm" else "media"
                number(l)?.let { use("volume", "percent" to it.coerceIn(0, 100), "which" to which) }
                    ?: if (has("усили|увеличи|надуй|силн|louder|up")) use("volume", "change" to "up", "which" to which) else if (has("намали|тих|quieter|down")) use("volume", "change" to "down", "which" to which) else Plan.Lost
            }
            has("безшумен|без звук|тих режим|silent") -> use("sound_mode", "mode" to if (on) "silent" else "normal")
            has("вибрац|вибрира|vibrate") -> use("sound_mode", "mode" to if (on) "vibrate" else "normal")
            has("не ме безпокой|не безпокой|do not disturb") -> use("do_not_disturb", "on" to on)
            has("уай ?фа|wi-?\\s?fi|вайфа|безжичн") -> use("switch_setting", "what" to "wifi", "on" to on)
            has("блутут|блутуут|bluetooth") -> use("switch_setting", "what" to "bluetooth", "on" to on)
            has("мобилни(те)? данни|mobile data") -> use("switch_setting", "what" to "mobile_data", "on" to on)
            has("самолетен|airplane") -> use("switch_setting", "what" to "airplane_mode", "on" to on)
            has("аларма|събуди ме|alarm|wake me") -> clock(l)?.let { use("set_alarm", "hour" to it.hour, "minute" to it.minute) } ?: Plan.Say("For what time, sir?", asks = true)
            has("таймер|timer|засечи|отброй") -> span(l)?.let { use("set_timer", "seconds" to it) } ?: Plan.Say("For how long, sir?", asks = true)
            has("(вдигни|приеми)( (телефона|обаждането))?$|^answer") -> use("call_control", "action" to "answer")
            has("(затвори|откажи).*(телефон|обаждан|разговор)|hang up|decline") -> use("call_control", "action" to "hang_up")
            has("(какво|как).*времето|времето (навън|днес|утре)|колко градуса|температурата навън|ще вали|weather|will it rain") -> Plan.Weather
            has("навигация|навигирай|(закарай|заведи|откарай) ме|navigate to|directions to|take me") ->
                use("navigate_to", "place" to t.replace(rx(".*?(навигация|навигирай|(закарай|заведи|откарай) ме|navigate to|directions to|take me)(\\s+(до|към|в|във|to)(?=\\s))?\\s*"), "").trim())
            has("известия|съобщения|notifications|messages") && has("прочети|какви|има ли|имам ли|нови|read|any|new") -> use("read_notifications", "limit" to 3)
            has("^(отиди (на|в) )?(начало|начален екран|началния екран|home|go home)$") -> use("phone_button", "action" to "home", quiet = true)
            has("^(назад|върни се( назад)?|back|go back)$") -> use("phone_button", "action" to "back", quiet = true)
            has("снимка на екрана|скрийншот|screenshot") -> use("phone_button", "action" to "screenshot")
            has("^(заключи|lock)( (телефона|екрана|the phone|the screen))?$") -> use("phone_button", "action" to "lock_screen", quiet = true)
            has("^(отключи|unlock)( (телефона|екрана|the phone|the screen))?$") -> use("phone_button", "action" to "unlock")
            has("(скрий|махни|покажи|върни|пусни) (ми )?(кълбото|топката|орба|orb)|(hide|show) the orb") -> use("adjust_jarvis", "setting" to "floating_orb", "value" to if (has("скрий|махни|hide")) "off" else "on")
            has("(скрий|махни|покажи|върни|пусни|включи|изключи) (ми )?(черния|горния) бар|(hide|show) the (black )?bar") -> use("adjust_jarvis", "setting" to "black_bar", "value" to if (has("скрий|махни|изключи|hide")) "off" else "on")
            trial(l) != null -> trial(l)!!
            has("^(запомни|научи|прочети|виж)( (ми|какви|кои|всички|моите))*.*плейлисти") -> use("play_music", "query" to "", "kind" to "names_only", "app" to "auto")
            thing(t) != null -> thing(t)!!
            tune(t) != null -> tune(t)!!
            has("^(отвори|стартирай|open|launch|start)\\s+") -> use("open_app", "name" to t.replace(rx("^(отвори|стартирай|open|launch|start)\\s+(ми )?"), ""))
            has("^(потърси|търси|search|google)\\s+") -> use("search_in_app", "app" to "google", "query" to t.replace(rx("^(потърси|търси|search|google)\\s+(ми )?(за |for )?"), ""))
            has("какво можеш|what can you do|помощ") -> Plan.Say("Without my full mind I can play music, open apps, call people, remind you of things, set alarms and control the sound and the light. The rest has to wait for my connection, sir.")
            else -> Plan.Lost
        }
    }

    // ------------------------------------------------------------------ doing it

    private suspend fun tool(name: String, a: JSONObject = JSONObject()): Answer = said(Toolbox.run(name, a))

    private fun said(o: Out): Answer {
        val p = Bus.pending.value
        if (p != null && o.data.startsWith("NOT DONE")) return Answer(p.question, asks = true, end = false)
        val line = o.speak?.takeIf { it.isNotBlank() } ?: if (Lines.bulgarian) Lines.his(if (o.ok) "Done, sir." else "That did not work, sir.") else plain(o.data)
        return Answer(line, asks = line.endsWith("?"), end = !line.endsWith("?"))
    }

    private fun plain(s: String) = s.lineSequence().firstOrNull { it.isNotBlank() }?.take(220) ?: "Done, sir."
    private fun args(m: Map<String, Any?>) = JSONObject().apply { m.forEach { put(it.key, it.value) } }

    suspend fun handle(raw: String): Answer {
        val t = clean(raw)
        Kit.heard = t
        Bus.pending.value?.let { p ->
            when (Guard.consent(t)) {
                true -> return tool("confirm", args(mapOf("id" to p.id, "approve" to true))).let { Answer(if (it.say.length < 60) it.say else Lines.his("Done, sir.")) }
                false -> return tool("confirm", args(mapOf("id" to p.id, "approve" to false)))
                null -> Unit
            }
        }
        if (t.isNotEmpty() && Bus.pending.value == null) People.reply(t)?.let { return said(it) }
        val at = if (Bus.ringing.value.isNotEmpty()) "call" else if (bg.gerdjika.jarvis.service.Rooster.asking) "" else if (bg.gerdjika.jarvis.voice.Voice.over) "alarm" else ""
        val asked = at.isEmpty() && t.isNotEmpty() && !bg.gerdjika.jarvis.service.Rooster.asking
        return when (val p = (if (asked) reflex(t, music = bg.gerdjika.jarvis.tools.Music.any()) else null) ?: plan(t, Tv.paired, at = at)) {
            is Plan.Use -> tool(p.tool, args(p.args)).let { if (p.quiet) Answer("") else it }
            is Plan.Say -> Answer(tell(p), asks = p.asks, end = !p.asks)
            Plan.Clock, Plan.Day, Plan.Battery, Plan.Known -> Answer(tell(p))
            Plan.Weather -> weather()
            is Plan.Look -> Answer(Lines.his("I see nothing without my connection to Gemini, sir."), lost = true)
            Plan.Lost -> Answer(Lines.his("That is beyond me without my connection to Gemini, sir."), lost = true)
        }
    }

    private suspend fun weather(): Answer {
        val o = Toolbox.run("weather", args(mapOf("day" to "today", "plain" to false)))
        if (!o.ok) return Answer(Lines.his("I cannot get the weather, sir. ${plain(o.data)}"))
        if (Lines.bulgarian) return Answer(bg.gerdjika.jarvis.tools.World.brief() ?: Lines.his("That did not work, sir."))
        val j = JSONObject(o.data)
        val n = j.getJSONObject("now")
        val d = j.getJSONArray("days").getJSONObject(0)
        return Answer("It is ${n.getInt("temperature_c")} degrees and ${n.getString("sky")}, sir. The high today is ${d.getInt("max_c")}, with a ${d.getInt("rain_chance_percent")} percent chance of rain.")
    }
}
