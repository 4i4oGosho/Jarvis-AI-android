package bg.gerdjika.jarvis.brain

import bg.gerdjika.jarvis.core.Words

/**
 * The light models hear well, but now and then they write down something that nobody has said, or do something that nobody has asked for.
 * Here his words are held against what is about to be done. Nothing in this file needs the network or the phone.
 */
object Ears {
    private fun rx(s: String) = Regex(s, RegexOption.IGNORE_CASE)

    // ------------------------------------------------------------------ is that what he has said?

    /** What goes along with every recording. It stands in front of the sound and is an order, so that nobody takes it for his words. */
    const val NOTE = "Listen to the recording and follow your instructions: first the # line with what is really said in it, then act."

    private val bracketed = Regex("^\\s*[(\\[<*][^)\\]>*]*[)\\]>*][\\s.!?…]*$")
    private val about = rx(
        "spoken words|exact words|listen to the recording|follow your instructions|audio follows|(may|might) be (continuing|talking)|talking to some(one|body) else|television or other people|" +
            "(no|unclear|inaudible|indistinct|unintelligible|undecipherable|garbled|muffled) (words?|speech|audio|sound|voices?|recording)|background (noise|music|speech|voices?)|" +
            "^\\W*(the |an? )?(audio|recording|transcript(ion)?)( (clip|file|recording))?( (is|contains|has|holds)\\b.*)?\\W*$|^\\W*(the )?sound (is|contains|has|holds)\\b.*$|^\\W*(the )?(user|owner|speaker|man)( (is|says|said|speaks|calls|asks)\\b.*)\\W*$"
    )
    private val unclear = rx("^\\W*(unclear|inaudible|indistinct|unintelligible|undecipherable|noise|speech|n/?a|none|null|empty)\\W*$")
    private val неясно = rx("^\\W*((неясн|неразбираем|нечленоразделн|неясен|нечуваем)\\p{L}*( (реч|говор|думи|звук|запис|текст))?|няма (ясни )?(думи|реч|говор|звук|глас)|неговите думи|фонов шум|шум)\\W*$")

    /** Not his words at all: whoever wrote this has not heard him, and what it does next is guesswork. */
    fun echo(h: String): Boolean {
        val t = h.trim()
        if (t.isEmpty()) return false
        if (bracketed.matches(t)) return true
        return if (Words.hasCyrillic(t)) неясно.matches(t) else unclear.matches(t) || about.containsMatchIn(t)
    }

    private val call = rx("(^|[^\\p{L}])((хей|ей|абе|ало|хайде|добре|окей|ок|hey|ok|okay)[\\s,]+)?(джарвис|жарвис|джарвиз|джарви|чарвис|дарвис|джервис|джарвиш|гарвис|jarvis|jarviz|jervis|jarvi|travis|harvis)(?![\\p{L}])")
    private val courtesy = rx("(^|[^\\p{L}])(моля( те| ви)?|please|би ли|можеш ли( да)?|може ли( да)?|искам( да)?|бе|ма|де|ми|ъ+м*|а+м*|хм+|мм+)(?![\\p{L}])")

    /** What is left when his name, a cough and good manners are taken away. */
    fun bare(h: String): String = courtesy.replace(courtesy.replace(call.replace(h, " "), " "), " ").replace(Regex("[^\\p{L}\\d]+"), " ").trim()

    /** He has only called. */
    fun onlyName(h: String): Boolean = h.isNotBlank() && call.containsMatchIn(h) && bare(h).length < 2

    // ------------------------------------------------------------------ does he ask for that?

    private const val COUNT = "един|една|едно|два|две|три|четири|пет|шест|седем|осем|девет|десет|единайсет|единадесет|дванайсет|дванадесет|тринайсет|четиринайсет|петнайсет|петнадесет|шестнайсет|седемнайсет|осемнайсет|деветнайсет|" +
        "двайсет|двадесет|двайсе|трийсет|тридесет|трийсе|четирийсет|четиридесет|четирсет|петдесет|шейсет|шестдесет|половин|половина|четвърт|" +
        "one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|fifteen|twenty|thirty|forty|forty-five|fifty|sixty|half|quarter"
    private val time = rx("(^|[^\\p{L}])(\\d{1,4}|$COUNT|полунощ|среднощ|обед|обяд|midnight|noon)(ч|h|am|pm|м|мин)?(?![\\p{L}])|(^|[^\\p{L}])(нула|нулата|zero)(?![\\p{L}])")
    /** "As always", "the same one", "the first lecture": he names no hour, but he means one. */
    private val meantTime = rx("пак|същ|обичайн|както|винаги|вчера|предишн|последн|лекци|изгрев|залез|начал|преди|след|again|same|usual|always|yesterday|before|after|sunrise|sunset")
    private const val DAYS = "утре|довечера|сутрин|вечер|следобед|вдругиден|днес|всек|ежедневн|понеделник|вторник|сряда|четвъртък|петък|събота|неделя|tomorrow|tonight|morning|evening|afternoon|today|every|daily|monday|tuesday|wednesday|thursday|friday|saturday|sunday"

    private class Ask(words: String, val orTime: Boolean) { val words = rx(words) }

    /** Things that stay behind when the conversation is over, and the words without which nobody asks for them. */
    private val lasting = mapOf(
        "set_alarm" to Ask("ал[ая]рм|събуд|събужд|будилник|(^|[^\\p{L}])(раз)?буди|наспя|ставам|(да|ще) стана|вдигн|(да|ще) звънн?и|alarm|wake|get (me )?up", true),
        "set_timer" to Ask("таймер|хронометър|отброй|отбройва|засеч|засича|timer|count ?down|stopwatch", true),
        "set_reminder" to Ask("напомн|напомня|подсе(ти|щ|т)|(не|да не) забрав|remind|don'?t (let me )?forget", true),
        "schedule_command" to Ask("$DAYS|(^|[^\\p{L}])(в|след|кога(то)?|at|in|when) |автоматичн|schedule", true),
        "create_event" to Ask("календар|график|срещ|събити|ангажимент|уговорк|запис|запиш|впиш|добав|слож|насроч|рожден|отбележ|calendar|event|meeting|appointment|schedule|(^|\\W)(add|put|book)(\\W|$)|$DAYS", true),
    )

    fun lasts(tool: String) = tool in lasting

    /**
     * Whether his words can have led to this. Only what stays behind is looked at; for the rest the model's word is good enough.
     * [before] is what he has said just before, and the question he is answering. "Да" alone is fine after "Shall I set it for eight?".
     */
    fun asks(tool: String, heard: String, before: String = "", hour: Int = 7, minute: Int = 0): Boolean {
        val ask = lasting[tool] ?: return true
        val all = "$heard | $before"
        val nought = tool == "set_alarm" && hour == 0 && minute < 5
        if (nought && !time.containsMatchIn(all)) return false                 // the hour that stands for nothing at all
        if (ask.words.containsMatchIn(all)) return true
        return ask.orTime && !nought && time.containsMatchIn(heard)           // "and another one at eight"
    }

    /** He wants an alarm, but there is no hour in what he has said. */
    fun hourMissing(heard: String, before: String = ""): Boolean = "$heard | $before".let { !time.containsMatchIn(it) && !meantTime.containsMatchIn(it) }

    private const val WRITE = "прат|изпр|пиш|пис|съобщ|каж|кажи|отговор|предай|питай|попитай|поздрав|смс|sms|есемес|чат|вайбър|viber|месинджър|messenger|инстаграм|instagram|whats|уотсап|message|text|send|tell|write|reply|answer|ask|пак|отново"
    /** Words without one of which nobody means a thing like this. A tool that is not here may be meant by anything. */
    private val needs = mapOf(
        "play_music" to rx("пусн|пуск|посвир|свири|слуша|чуя|чуем|гледа|включи|сложи|дай|искам|песен|песн|музик|парче|плейлист|албум|клип|видео|хит|play|watch|listen|put|music|song|video|още|пак|друг|същ|spotify|youtube|спотифа|ютуб|ютюб"),
        "call" to rx("обад|обажд|звън|набер|набир|свърж|телефон|говор|чуя|вдигни|call|phone|ring|dial|talk|пак|отново"),
        "send_message" to rx(WRITE), "reply_to_message" to rx(WRITE),
        "navigate_to" to rx("навиг|закар|завед|откар|кара|път|отив|отид|стиг|тръгв|шофир|waze|уейз|вейз|карт|maps|navig|direct|take me|drive|go |way|route|адрес|(^|[^\\p{L}])(до|към|за) "),
        "driving" to rx("шоф|кара|път|тръгв|кола|волан|driv|waze|уейз|вейз|режим|протокол|(^|\\W)(car|road|mode)(\\W|$)"),
        "end_conversation" to rx("благодар|мерси|чао|довижд|това е|нищо|стига|край|остави|няма|добре|супер|спри|достатъч|лека|приятн|млъкни|тихо|ясно|разбрах|готово|(^|[^\\p{L}])(не|да|ок|окей|аха|айде|хайде)([^\\p{L}]|$)|thank|bye|mind|that'?s all|nothing|stop|enough|good ?night|(^|\\W)(ok|okay|no|yes|fine|great)(\\W|$)"),
    )
    private val winds = rx("(^|[^\\p{L}])(превърт|прескоч|скипн|скипва|пропусн)")
    private val opens = rx("отвор|пусн|покаж|стартир|включ|влез|виж|дай|уейз|вейз|open|start|launch|show|go")

    /**
     * Whether [tool] can be what he wants, going by his own [words]. When it cannot, the question is put once more, this time in writing.
     * An answer to a question of mine ([before] holds it) may be as short and as odd as it likes. [name]: the app that is to be opened.
     */
    fun fits(tool: String, words: String, before: String = "", hour: Int = 7, minute: Int = 0, name: String = ""): Boolean = when {
        lasts(tool) -> asks(tool, words, before, hour, minute)
        "?" in before -> true
        tool == "play_music" && winds.containsMatchIn(words) && !opens.containsMatchIn(words) -> false          // the song that is on is to be wound or skipped, and nobody has to look for one
        tool == "open_app" -> opens.containsMatchIn(words) || name.isNotEmpty() && among(words, listOf(name), .6) { it } != null
        else -> needs[tool]?.containsMatchIn(words) ?: true
    }

    /** Too short to stand alone: "по-рано", "не, утре" go on with what he has just asked for. */
    fun leans(words: String): Boolean = bare(words).split(' ').size <= 5 && !rx("пусн|отвор|обад|звънн|прат|пиш|спри|какво|колко|кога|къде|кой|защо|навиг|закар|шофир|каж|play|open|call|send|what|when|where|how").containsMatchIn(words)

    // ------------------------------------------------------------------ on the road

    private val drive = listOf("шофирам", "шофиране", "шофирай", "шофьор", "шофьора", "шофьорски", "шофьорът", "driving", "drive")
    private val also = setOf("карам", "караме", "тръгвам", "тръгваме", "пътувам", "пътуваме")
    private val little = rx("(^|[^\\p{L}])(протокол(а|ът)?|режим(а|ът)?|мод|пусни|включи|стартирай|активирай|започвам|започни|започваме|сега|вече|в|момента|почвам|тръгвам|аз|да|съм|колата|кола|на|за|protocol|mode|start|turn|on|run|the|i|am|i'm|im|now|with|car)(?![\\p{L}])")
    private val halt = rx("(^|[^\\p{L}])(изключи|спри|спирам|спрях|край|стига|приключих|махни|пристигна\\p{L}*|пристигнахме|off|stop|end|arrived)(?![\\p{L}])")
    private val notDrive = rx("обади|звънн|набери|номер|съобщени|пиши|прати|кажи|питай|музик|песен|плейлист|call|text|message|music|number|playlist|\\?")

    /** "Шофирам", "протокол шофиране", "режим шофьор", however it has come out: true to start, false to stop, null when it is about something else or needs more than that. */
    fun driving(heard: String): Boolean? {
        if (notDrive.containsMatchIn(heard)) return null
        val b = bare(heard).lowercase()
        if (b.isEmpty() || b.length > 60) return null
        if (rx("(^| )(не (съм )?(шофир|кара)\\p{L}+|stopped driving|not driving)( |$)").containsMatchIn(b)) return false
        val stops = halt.containsMatchIn(b)
        val core = little.replace(little.replace(halt.replace(b, " "), " "), " ").replace(Regex("\\s+"), " ").trim().split(' ').filter { it.length > 1 }
        if (core.size in 2..3 && core.joinToString("").let { j -> drive.any { Words.score(j, it) > .9 && j.length <= it.length + 1 } }) return !stops            // "шо фирам"
        val said = core.firstOrNull { w -> drive.any { Words.score(w, it) > .74 } }
        if (said == null) {
            if (stops || core.isNotEmpty() && core.any { it !in also }) return null
            return if (b.split(' ').any { it in also } && rx("карам|пътувам|пътуваме|караме|кола").containsMatchIn(b)) true else null
        }
        if (core.any { it != said && drive.none { d -> Words.score(it, d) > .74 } }) return null            // "Шофирам за Равда" takes more than a switch
        return !stops
    }

    /** "Find the driver" is what a model makes of "I am driving". */
    fun soundsLikeDriving(name: String) = name.isNotBlank() && name.trim().split(' ').size <= 2 && drive.any { Words.score(name.trim(), it) > .8 }

    // ------------------------------------------------------------------ the name of a list

    private fun words(vararg w: String) = w.map { Words.norm(it) }.toSet()
    private val listWord = words("плейлист", "плейлиста", "плейлистът", "плейлисти", "плейлистите", "плейлисто", "playlist", "playlists", "плелист", "плейлис", "плейлъст", "плейлести", "пейлист", "плейлиз")
    private val order = words(
        "пусни", "пуснеш", "пусне", "пускай", "пускаш", "пусна", "посне", "посни", "пусти", "пуси", "пушни", "включи", "включиш", "дай", "искам", "сложи", "отвори", "намери", "търся", "ми", "ме", "моя", "моят", "моята", "мойта", "мой", "моите", "онзи", "оня", "този", "тоя", "тази",
        "тая", "листата", "лист", "листа", "списък", "списъка", "с", "със", "на", "да", "името", "име", "казва", "се", "дето", "който", "която", "песните", "музиката", "музика", "play", "put", "on", "start", "open", "my", "the", "please", "called", "named", "with", "name"
    ) + listWord
    private val from = rx("[\\s,]+(от|в|във|на|през|from|on|in|via)\\s+(my\\s+)?(spotify|спотифай|спотифи|спотифая|youtube music|youtube|ютуб мюзик|ютуб музика|ютуб|ютюб|yt music|yt|телефона)\\s*[.!?]*\\s*$")

    private fun small(w: String) = Words.norm(w).let { it.isEmpty() || it in order }

    /** What is left of "Posne playlist funk" when the command has been taken out of it. Empty for "my_playlist" and the like. */
    fun listName(q: String): String {
        var t = q.replace('_', ' ').replace(Regex("[„“”\"«»]"), " ")
        t = from.replace(call.replace(t, " "), "").trim().trim('.', '!', '?', ',').trim()
        val w = t.split(Regex("[\\s,]+")).filter { it.isNotEmpty() }
        // the word for "playlist" parts the command from the name; what is garbled before it is still the command
        val at = w.indexOfLast { Words.norm(it) in listWord }
        val after = if (at >= 0) w.drop(at + 1).dropWhile { small(it) } else emptyList()
        if (after.isNotEmpty()) return after.joinToString(" ")
        val before = (if (at >= 0) w.take(at) else w).dropWhile { small(it) }
        return before.dropLastWhile { Words.norm(it) in words("моя", "ми", "my", "мой", "моят") }.joinToString(" ")
    }

    /** The same from his own sentence, when there is a list in it at all. */
    fun listIn(heard: String): String = if (heard.split(Regex("[^\\p{L}\\d]+")).none { Words.norm(it) in listWord }) "" else listName(heard)

    /**
     * The one of his lists that is named somewhere in [heard], however much else is in there. Every word of its name has to be there, for
     * "Summer" alone is another list; and when he has said a number, it has to be that number.
     */
    fun listAmong(heard: String, names: List<String>, min: Double = .86): String? {
        val said = Words.norm(bare(heard)).split(' ').filter { it.isNotEmpty() }
        val numbers = said.filter { w -> w.all { it.isDigit() } }
        fun fit(n: String): Double {
            val own = Words.norm(n).split(' ').filter { it.isNotEmpty() }
            val dates = own.filter { w -> w.all { it.isDigit() } }
            val letters = own - dates.toSet()
            if (letters.isEmpty() || dates.isNotEmpty() && numbers.isNotEmpty() && dates.none { d -> numbers.any { it == d || it.length == 2 && d.endsWith(it) } }) return 0.0
            val each = letters.map { w -> said.filter { it !in order }.maxOfOrNull { if (w.length < 3 || it.length < 3) (if (it == w) 1.0 else 0.0) else Words.score(it, w) } ?: 0.0 }
            return if (each.any { it < min - .1 }) 0.0 else each.average() + (if (dates.isNotEmpty() && numbers.isNotEmpty()) .03 else 0.0) + letters.size * .001
        }
        return names.map { it to fit(it) }.filter { it.second >= min }.maxByOrNull { it.second }?.first
    }

    /** Any run of up to three words in [heard] that could be one of [names]; the best one, with what it was heard as. */
    fun <T> among(heard: String, names: List<T>, min: Double = .8, name: (T) -> String): Pair<T, Double>? {
        val w = bare(heard).split(' ').filter { it.isNotEmpty() }
        val runs = (1..3).flatMap { n -> w.windowed(n) }.filter { r -> r.any { !small(it) } }.map { it.joinToString(" ") }.filter { it.length > 2 }
        return names.mapNotNull { n -> runs.maxOfOrNull { Words.score(it, name(n)) }?.let { n to it } }.filter { it.second >= min }.maxByOrNull { it.second }
    }
}
