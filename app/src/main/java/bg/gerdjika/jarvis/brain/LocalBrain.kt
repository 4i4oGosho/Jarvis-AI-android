package bg.gerdjika.jarvis.brain

import bg.gerdjika.jarvis.core.Bus
import bg.gerdjika.jarvis.core.Prefs
import bg.gerdjika.jarvis.tools.Guard
import bg.gerdjika.jarvis.tools.Out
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
    class Answer(val say: String, val asks: Boolean = false, val end: Boolean = true)

    private fun rx(s: String) = Regex(s, RegexOption.IGNORE_CASE)
    private fun args(vararg p: Pair<String, Any?>) = JSONObject().apply { p.forEach { put(it.first, it.second) } }

    private val numbers = mapOf(
        "една" to 1, "един" to 1, "едно" to 1, "две" to 2, "два" to 2, "три" to 3, "четири" to 4, "пет" to 5, "шест" to 6, "седем" to 7, "осем" to 8, "девет" to 9, "десет" to 10,
        "единадесет" to 11, "единайсет" to 11, "дванадесет" to 12, "дванайсет" to 12, "петнадесет" to 15, "петнайсет" to 15, "двадесет" to 20, "двайсет" to 20, "тридесет" to 30, "трийсет" to 30,
        "четиридесет" to 40, "четирийсет" to 40, "петдесет" to 50, "шестдесет" to 60, "сто" to 100, "половин" to 30,
        "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6, "seven" to 7, "eight" to 8, "nine" to 9, "ten" to 10, "fifteen" to 15, "twenty" to 20, "thirty" to 30, "fifty" to 50, "hundred" to 100
    )

    private fun number(t: String): Int? = Regex("\\d+").find(t)?.value?.toIntOrNull()
        ?: t.lowercase().split(' ', ',', '.').mapNotNull { numbers[it] }.takeIf { it.isNotEmpty() }?.sum()

    private suspend fun tool(name: String, a: JSONObject = JSONObject()): Answer {
        val o: Out = Toolbox.run(name, a)
        val p = Bus.pending.value
        if (p != null && o.data.startsWith("NOT DONE")) return Answer(p.question, asks = true, end = false)
        return Answer(o.speak?.takeIf { it.isNotBlank() } ?: if (o.ok) plain(o.data) else plain(o.data))
    }

    private fun plain(s: String) = s.lineSequence().firstOrNull { it.isNotBlank() }?.take(220) ?: "Done, sir."

    suspend fun handle(raw: String): Answer {
        val t = raw.trim().replace(rx("^(хей|ей|hey|ok|okay)?[ ,]*(джарвис|jarvis|жарвис|джарвиз)[ ,.!]*"), "").trim().trimEnd('.', '!', '?')
        val l = t.lowercase()
        val on = !rx("изключ|изгас|спри|загас|угас| off|turn off|disable").containsMatchIn(l)

        Bus.pending.value?.let { p ->
            when (Guard.consent(t)) {
                true -> return tool("confirm", args("id" to p.id, "approve" to true)).let { Answer(if (it.say.length < 60) it.say else "Done, sir.") }
                false -> return tool("confirm", args("id" to p.id, "approve" to false))
                null -> Unit
            }
        }
        return when {
            l.isEmpty() -> Answer("Yes, sir?", asks = true, end = false)
            rx("^(благодаря|мерси|това е всичко|чао|довиждане|нищо|thanks|thank you|goodbye|never ?mind|that's all)").containsMatchIn(l) -> Answer("Always a pleasure, sir.")
            rx("колко е час|what time|time is it").containsMatchIn(l) -> Answer("It is ${LocalTime.now().format(DateTimeFormatter.ofPattern("h:mm a", Locale.UK))}, sir.")
            rx("коя дата|кой ден|дата сме|what day|what date|today's date").containsMatchIn(l) -> Answer("It is ${LocalDateTime.now().format(DateTimeFormatter.ofPattern("EEEE, d MMMM", Locale.ENGLISH))}, sir.")
            rx("батери|battery|заряд").containsMatchIn(l) && !rx("пест|saver").containsMatchIn(l) -> PhoneTools.battery().let { Answer("The battery is at ${it.first} percent${if (it.second) " and charging" else ""}, sir.") }
            rx("фенер|фенерче|прожектор|flashlight|torch|светни|светлина").containsMatchIn(l) -> tool("flashlight", args("on" to on))
            rx("къде си|намери телефон|where are you|find my phone").containsMatchIn(l) -> tool("find_phone")
            rx("телевизор|\\btv\\b").containsMatchIn(l) && Tv.paired && television(l) != null -> tool("tv", television(l)!!)
            rx("(усили|увеличи|по-силно|louder|volume up|turn it up)").containsMatchIn(l) && !rx("ярк|bright").containsMatchIn(l) -> tool("volume", args("change" to "up"))
            rx("(намали|по-тихо|quieter|volume down|turn it down)").containsMatchIn(l) && !rx("ярк|bright").containsMatchIn(l) -> tool("volume", args("change" to "down"))
            rx("(звук|volume|сила).*").containsMatchIn(l) && number(l) != null -> tool("volume", args("percent" to number(l)))
            rx("ярк|bright").containsMatchIn(l) -> number(l)?.let { tool("brightness", args("percent" to it)) } ?: tool("brightness", args("change" to if (rx("намали|down|по-тъм").containsMatchIn(l)) "down" else "up"))
            rx("безшумен|без звук|тих режим|silent").containsMatchIn(l) -> tool("sound_mode", args("mode" to "silent"))
            rx("вибрац|вибрира|vibrate").containsMatchIn(l) -> tool("sound_mode", args("mode" to "vibrate"))
            rx("не ме безпокой|не безпокой|do not disturb").containsMatchIn(l) -> tool("do_not_disturb", args("on" to on))
            rx("(следващ|next)").containsMatchIn(l) -> tool("media", args("action" to "next")).let { Answer("") }
            rx("(предишн|previous)").containsMatchIn(l) -> tool("media", args("action" to "previous")).let { Answer("") }
            rx("^(пауза|паузирай|спри (музиката|песента|видеото)|pause|stop the music)").containsMatchIn(l) -> tool("media", args("action" to "pause")).let { Answer("") }
            rx("^(продължи|пусни (музиката|песента)$|resume|play$)").containsMatchIn(l) -> tool("media", args("action" to "play")).let { Answer("") }
            rx("(уай ?фай|wi-?fi|вайфай|безжичн)").containsMatchIn(l) -> tool("switch_setting", args("what" to "wifi", "on" to on))
            rx("(блутут|bluetooth)").containsMatchIn(l) -> tool("switch_setting", args("what" to "bluetooth", "on" to on))
            rx("(мобилни данни|mobile data)").containsMatchIn(l) -> tool("switch_setting", args("what" to "mobile_data", "on" to on))
            rx("(самолетен|airplane)").containsMatchIn(l) -> tool("switch_setting", args("what" to "airplane_mode", "on" to on))
            rx("(аларма|събуди ме|alarm|wake me)").containsMatchIn(l) -> clock(l)?.let { tool("set_alarm", args("hour" to it.hour, "minute" to it.minute)) } ?: Answer("For what time, sir?", asks = true, end = false)
            rx("(таймер|timer|засечи|отброй)").containsMatchIn(l) -> span(l)?.let { tool("set_timer", args("seconds" to it)) } ?: Answer("For how long, sir?", asks = true, end = false)
            rx("^(обади се на|звънни на|набери|call|phone)\\s+").containsMatchIn(t) -> tool("call", args("who" to t.replace(rx("^(обади се на|звънни на|набери|call|phone)\\s+"), "")))
            rx("(вдигни|приеми).*(телефон|обаждан)|answer").containsMatchIn(l) -> tool("call_control", args("action" to "answer"))
            rx("(затвори|откажи).*(телефон|обаждан|разговор)|hang up|decline").containsMatchIn(l) -> tool("call_control", args("action" to "hang_up"))
            rx("(времето|температур|дъжд|weather|rain)").containsMatchIn(l) && !rx("колко").containsMatchIn(l.take(5)) -> weather()
            rx("(навигация|навигирай|заведи ме|карай)( до| към)?|navigate to|directions to").containsMatchIn(l) -> tool("navigate_to", args("place" to t.replace(rx(".*?(навигация|навигирай|заведи ме|карай)( до| към)?|navigate to|directions to"), "").trim()))
            rx("(известия|съобщения).*|notifications|messages").containsMatchIn(l) && rx("прочети|какви|има ли|нови|read|any|new").containsMatchIn(l) -> tool("read_notifications", args("limit" to 3))
            rx("^(начало|начален екран|home)").containsMatchIn(l) -> tool("navigate", args("action" to "home")).let { Answer("") }
            rx("^(назад|back|върни се)").containsMatchIn(l) -> tool("navigate", args("action" to "back")).let { Answer("") }
            rx("(снимка на екрана|скрийншот|screenshot)").containsMatchIn(l) -> tool("navigate", args("action" to "screenshot"))
            rx("(заключи|lock)").containsMatchIn(l) -> tool("navigate", args("action" to "lock_screen")).let { Answer("") }
            rx("^(пусни|play)\\s+").containsMatchIn(t) -> tool("play_music", args("query" to t.replace(rx("^(пусни|play)\\s+(песента |ми )?"), "")))
            rx("^(отвори|стартирай|пусни|open|launch|start)\\s+").containsMatchIn(t) -> tool("open_app", args("name" to t.replace(rx("^(отвори|стартирай|пусни|open|launch|start)\\s+(ми )?"), "")))
            rx("^(потърси|търси|search|google)\\s+").containsMatchIn(t) -> tool("search_in_app", args("app" to "google", "query" to t.replace(rx("^(потърси|търси|search|google)\\s+(за |for )?"), "")))
            rx("дневника|\\blog\\b").containsMatchIn(l) -> tool("self_check", args("log" to if (rx("изпрати|прати|сподели|send|share").containsMatchIn(l)) "send" else "save"))
            rx("(какво можеш|what can you do|помощ)").containsMatchIn(l) -> Answer("Without my full mind I can open apps, call people, set alarms, control the sound and the light. With a Gemini key I can do considerably more, sir.")
            else -> Answer(
                if (Prefs.replyLanguage == "bg") "Това не мога без връзка с Gemini, сър." else "That is beyond me without my connection to Gemini, sir."
            )
        }
    }

    private fun television(l: String): JSONObject? = when {
        rx("усили|увеличи|louder|volume up").containsMatchIn(l) -> args("action" to "volume_up")
        rx("намали|по-тихо|quieter|volume down").containsMatchIn(l) -> args("action" to "volume_down")
        rx("без звук|заглуши|mute").containsMatchIn(l) -> args("action" to "mute")
        rx("изключ|изгас|спри|угас|turn off").containsMatchIn(l) -> args("action" to "off")
        rx("включ|turn on").containsMatchIn(l) -> args("action" to "on")
        rx("пауза|pause").containsMatchIn(l) -> args("action" to "pause")
        rx("^(пусни|отвори|play|open)\\s").containsMatchIn(l) -> l.replace(rx("^(пусни|отвори|play|open)\\s+|\\s*(на|on) (the )?(телевизора?|tv)"), "").trim().let { w ->
            if (w.isEmpty()) null else if (rx("^(отвори|open)").containsMatchIn(l)) args("action" to "open", "what" to w) else args("action" to "play", "what" to w)
        }
        else -> null
    }

    private suspend fun weather(): Answer {
        val o = Toolbox.run("weather", args("day" to "today", "plain" to false))
        if (!o.ok) return Answer("I cannot get the weather, sir. ${plain(o.data)}")
        val j = JSONObject(o.data)
        val n = j.getJSONObject("now")
        val d = j.getJSONArray("days").getJSONObject(0)
        return Answer("It is ${n.getInt("temperature_c")} degrees and ${n.getString("sky")}, sir. The high today is ${d.getInt("max_c")}, with a ${d.getInt("rain_chance_percent")} percent chance of rain.")
    }

    private fun clock(l: String): LocalTime? {
        val m = Regex("(\\d{1,2})[:. ](\\d{2})").find(l)
        if (m != null) return runCatching { LocalTime.of(m.groupValues[1].toInt(), m.groupValues[2].toInt()) }.getOrNull()
        val n = number(l) ?: return null
        var h = n
        var min = 0
        if (rx("(и половина|half past)").containsMatchIn(l)) { min = 30; if (n > 30) h = n - 30 }
        if (rx("(вечер|следобед| pm)").containsMatchIn(l) && h < 12) h += 12
        return runCatching { LocalTime.of(h, min) }.getOrNull()
    }

    private fun span(l: String): Int? {
        val n = number(l) ?: return null
        return when {
            rx("час|hour").containsMatchIn(l) -> if (rx("половин").containsMatchIn(l)) 1800 else n * 3600
            rx("секунд|second").containsMatchIn(l) -> n
            else -> n * 60
        }
    }
}
