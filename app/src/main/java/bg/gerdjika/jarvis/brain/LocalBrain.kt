package bg.gerdjika.jarvis.brain

import bg.gerdjika.jarvis.core.Bus
import bg.gerdjika.jarvis.core.Prefs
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

    /** What the player can do with the song that is on. */
    private fun transport(l: String): Plan? = when {
        rx("(коя|каква) (е )?(тази|тая) песен|какво (свири|звучи)|коя песен (свири|е това)|what('s| is) (playing|this song)").containsMatchIn(l) -> use("media", "action" to "whats_playing")
        rx("(спри|изключи|stop).*(след|after|in) ").containsMatchIn(l) && rx("музик|песн|всичко|music|(спри|изключи) (я )?след").containsMatchIn(l) -> span(l)?.let { use("media", "action" to "stop_after", "minutes" to maxOf(1, it / 60)) }
        rx("^(следващ(а|ата|о|ото)|смени (я|песента)|next|skip)( ?(песен|песента|song|one))?$|^(пусни |дай )?следващата( песен)?$").containsMatchIn(l) -> use("media", "action" to "next", quiet = true)
        rx("^(пусни |върни |дай )?(предишн|предходн|предн)(а|ата)( песен)?$|^(the )?previous( song)?$").containsMatchIn(l) -> use("media", "action" to "previous", quiet = true)
        rx("от начало(то)?|отначало|from the (beginning|start)|start (it )?over").containsMatchIn(l) && !rx("приложени|app").containsMatchIn(l) -> use("media", "action" to "restart", quiet = true)
        rx("превърти|прескочи|върни (я )?с |forward|rewind|skip (ahead|back)").containsMatchIn(l) -> when {
            rx("(^|\\s)(на|до|to) ").containsMatchIn(l) && !rx("назад|back").containsMatchIn(l) -> moment(l)?.let { use("media", "action" to "seek_to", "seconds" to it) }
            else -> use("media", "action" to if (rx("назад|върни|back|rewind").containsMatchIn(l)) "rewind" else "forward", "seconds" to (span(l) ?: number(l) ?: 15), quiet = true)
        }
        rx("^(повтаряй|повтори) (я|песента|тази песен)|^repeat( (it|this song))?$").containsMatchIn(l) -> use("media", "action" to "repeat_song")
        rx("^(разбъркай|разбъркано|shuffle)").containsMatchIn(l) -> use("media", "action" to "shuffle_on")
        rx("^(харесай|like) (я|песента|тази песен|it|this( song)?)|^харесвам (я|тази песен)").containsMatchIn(l) -> use("media", "action" to "like")
        rx("^(пауза|паузирай|на пауза|стоп|pause|stop|спри|спри (я|го|музиката|песента|видеото|филма|сериала|клипа|всичко)|stop (it|the (music|song|video)))$").containsMatchIn(l) ->
            use("media", *listOfNotNull("action" to "pause", if (rx("видео|филм|сериал|клип|video").containsMatchIn(l)) "what" to "video" else null).toTypedArray(), quiet = true)
        rx("^(продължи|пусни|resume|play)( (я|го|музиката|песента|видеото|филма|сериала|нататък|it|the music))?$").containsMatchIn(l) -> use("media", "action" to "play", quiet = true)
        else -> null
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
            has("усили|увеличи|намали|по-?\\s?силно|по-?\\s?тихо|звук|volume|louder|quieter|turn it (up|down)") && !has("телевизор|без звук") -> {
                val which = if (has("звънен|мелоди|ring")) "ring" else if (has("аларма|alarm")) "alarm" else "media"
                number(l)?.let { use("volume", "percent" to it.coerceIn(0, 100), "which" to which) }
                    ?: if (has("усили|увеличи|силно|louder|up")) use("volume", "change" to "up", "which" to which) else if (has("намали|тихо|quieter|down")) use("volume", "change" to "down", "which" to which) else Plan.Lost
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
            has("^(отиди (на|в) )?(начало|начален екран|началния екран|home|go home)$") -> use("navigate", "action" to "home", quiet = true)
            has("^(назад|върни се( назад)?|back|go back)$") -> use("navigate", "action" to "back", quiet = true)
            has("снимка на екрана|скрийншот|screenshot") -> use("navigate", "action" to "screenshot")
            has("^(заключи|lock)( (телефона|екрана|the phone|the screen))?$") -> use("navigate", "action" to "lock_screen", quiet = true)
            has("^(отключи|unlock)( (телефона|екрана|the phone|the screen))?$") -> use("navigate", "action" to "unlock")
            has("(скрий|махни|покажи|върни|пусни) (ми )?(кълбото|топката|орба|orb)|(hide|show) the orb") -> use("adjust_jarvis", "setting" to "floating_orb", "value" to if (has("скрий|махни|hide")) "off" else "on")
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
        val line = o.speak?.takeIf { it.isNotBlank() } ?: plain(o.data)
        return Answer(line, asks = line.endsWith("?"), end = !line.endsWith("?"))
    }

    private fun plain(s: String) = s.lineSequence().firstOrNull { it.isNotBlank() }?.take(220) ?: "Done, sir."
    private fun args(m: Map<String, Any?>) = JSONObject().apply { m.forEach { put(it.key, it.value) } }

    suspend fun handle(raw: String): Answer {
        val t = raw.trim().replace(rx("^(хей|ей|hey|ok|okay)?[ ,]*(джарвис|jarvis|жарвис|джарвиз)[ ,.!]*"), "").trim().trimEnd('.', '!', '?').replace(rx("^(моля( те)?|please|можеш ли да|би ли)\\s+"), "")

        Kit.heard = t
        Bus.pending.value?.let { p ->
            when (Guard.consent(t)) {
                true -> return tool("confirm", args(mapOf("id" to p.id, "approve" to true))).let { Answer(if (it.say.length < 60) it.say else "Done, sir.") }
                false -> return tool("confirm", args(mapOf("id" to p.id, "approve" to false)))
                null -> Unit
            }
        }
        if (t.isNotEmpty() && Bus.pending.value == null) People.reply(t)?.let { return said(it) }
        val at = if (Bus.ringing.value.isNotEmpty()) "call" else if (bg.gerdjika.jarvis.service.Rooster.asking) "" else if (bg.gerdjika.jarvis.voice.Voice.over) "alarm" else ""
        return when (val p = plan(t, Tv.paired, at = at)) {
            is Plan.Use -> tool(p.tool, args(p.args)).let { if (p.quiet) Answer("") else it }
            is Plan.Say -> Answer(p.line, asks = p.asks, end = !p.asks)
            Plan.Clock -> Answer("It is ${LocalTime.now().format(DateTimeFormatter.ofPattern("h:mm a", Locale.UK))}, sir.")
            Plan.Day -> Answer("It is ${LocalDateTime.now().format(DateTimeFormatter.ofPattern("EEEE, d MMMM", Locale.ENGLISH))}, sir.")
            Plan.Battery -> PhoneTools.battery().let { Answer("The battery is at ${it.first} percent${if (it.second) " and charging" else ""}, sir.") }
            Plan.Weather -> weather()
            Plan.Lost -> Answer(if (Prefs.replyLanguage == "bg") "Това не мога без връзка с Gemini, сър." else "That is beyond me without my connection to Gemini, sir.", lost = true)
        }
    }

    private suspend fun weather(): Answer {
        val o = Toolbox.run("weather", args(mapOf("day" to "today", "plain" to false)))
        if (!o.ok) return Answer("I cannot get the weather, sir. ${plain(o.data)}")
        val j = JSONObject(o.data)
        val n = j.getJSONObject("now")
        val d = j.getJSONArray("days").getJSONObject(0)
        return Answer("It is ${n.getInt("temperature_c")} degrees and ${n.getString("sky")}, sir. The high today is ${d.getInt("max_c")}, with a ${d.getInt("rain_chance_percent")} percent chance of rain.")
    }
}
