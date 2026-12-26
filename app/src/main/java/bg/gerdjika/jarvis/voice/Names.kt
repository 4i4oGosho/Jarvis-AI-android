package bg.gerdjika.jarvis.voice

/**
 * Bulgarian names in the mouth of a British voice. The voice finds the sound of a word from its English spelling, so a Bulgarian word is
 * written for it in letters that no English word contains; its dictionary (ci/espeak) has exactly one sound for each of them.
 */
object Names {
    private const val STRESS = 'ħ'
    private const val VOWELS = "аъоеиу"
    private val strong = mapOf('а' to 'ā', 'ъ' to 'ą', 'о' to 'ō', 'е' to 'ē', 'и' to 'ī', 'у' to 'ū')
    private val weak = mapOf('а' to 'ă', 'ъ' to 'ė', 'о' to 'ŏ', 'е' to 'ĕ', 'и' to 'ĭ', 'у' to 'ŭ')
    /** One sound, one letter; 5 stands for дж. */
    private val rest = mapOf(
        'б' to 'ŵ', 'в' to 'ŷ', 'г' to 'ĝ', 'д' to 'ď', 'ж' to 'ż', 'з' to 'ź', 'й' to 'ĵ', 'к' to 'ķ', 'л' to 'ĺ', 'н' to 'ň', 'м' to 'ń', 'р' to 'ř', 'с' to 'ś', 'ш' to 'ŝ', 'т' to 'ť', 'х' to 'ĥ',
        'п' to 'ł', 'ф' to 'ŧ', 'ч' to 'ĉ', '5' to 'ġ'
    )
    private val soften = mapOf('б' to 'п', 'в' to 'ф', 'г' to 'к', 'д' to 'т', 'ж' to 'ш', 'з' to 'с', '5' to 'ч')
    private val harden = mapOf('п' to 'б', 'к' to 'г', 'т' to 'д', 'ш' to 'ж', 'с' to 'з', 'ч' to '5', 'ф' to 'в')

    /** Where the stress falls cannot be seen from the spelling, so the usual names are written down here, the stressed vowel as a capital. */
    private val known: Map<String, Int> by lazy {
        """
        адАм алексАндър алексАндра Алекс Ангел андОн андрЕй антОн антОния антоанЕта анЕлия анЕта алИса Ана Анна Ани Анка асЕн атанАс благОй благовЕст бОби бОго богдАн богомИл божидАр бОжо бОйко борИс борислАв борислАва боЯн боЯна борЯна билЯна
        бранимИр валентИн валентИна валЕри валЕрия вАньо вАня васИл василЕна васИлка веселИн веселИна вЕсела вЕси велИна велизАр вЕнци венцислАв венелИн венЕта вЕра вИктор виктОрия вИки виолЕта вИли владимИр владислАв влАди влАдо
        гАби габриЕла габриЕл галИн галИна гАля гАльо геОрги гергАна гЕри герАсим гОшо гОго григОр дамЯн даниЕл даниЕла дАни данАил дарИна даЯна дЕни денИс денИца дЕси десислАва деЯн димИтър димитрИна дИма дИди диЯн диЯна диАна дОбри
        добромИр дОнка дОра Ева елЕна елеонОра елИца Ели емИл емИлия Еми жАна жАни жЕни жЕня жИвко здрАвко здрАвка златИна злАтко зорнИца Ива Иво ивАн ивАна ивАнка ивАйло ивелИн ивелИна илИя илиЯн илиЯна Илко Ина ирЕна ирИна Искра
        йоАн йоАна йордАн йордАнка йОсиф йОско калИн калИна калоЯн кАмен камЕлия катерИна кАтя кАти кирИл кИро кОко кОльо костадИн константИн крАсен красимИр красимИра крАси кремЕна кристиЯн кристиЯна кристИна крИси
        лазАр лИдия лИли лилЯна лОра любЕн любомИр любомИра любослАв любОв лЮбо лъчезАр людмИл людмИла магдалЕна мАги мадлЕн манОл марИн марИна марИя мариЕла мариЕта мАрио мариЯн мариЯна мАрко мАрта мАртин мартИна маргарИта мАя
        метОди мИла милЕн милЕна мИлко мИма мИми мИра мирЕла мИро мирослАв мирослАва мИтко мИто михаИл михаЕла михАйл мИшо мишЕл момчИл мОни мОника нАдя надЕжда нАйден нАско натАлия натАша недЯлко недЯлка нЕли невЕна нИки никОла николАев николАева николАй николЕта николИна
        нИна нИя нОра огнЯн Олга Оги орлИн пАвел павлИна панайОт пЕнчо пЕнка пЕтко пЕтър пЕтра пЕтя пЕпи пЕшо плАмен пламЕна пОли полИна пОля преслАв преслАва рАда рАди рАдка рАдо радослАв радостИна радостИн рАйко рАлица рАли рангЕл рАя
        рЕни ренЕта рОсен росИца рОси рУмен румЯна рУми рУжа сАнди сАшо сАшка самуИл светлИн светлАна свЕтла светослАв светослАва сЕвда севдалИн сИлвия сИсо симеОн симОна снежАна снЕжка сОня спАска спАс станимИр станимИра станислАв станислАва
        стЕфан стЕфани стефАния стЕфка стЕла стилиЯн стОил стОйко стоЯн стоЯнка страхИл тАньо тАня татЯна тЕди теодОра теодОр тЕрвел тихомИр тОдор тОни тОнка тОшо фИли филИп фАни хрИсто христИна христиАна цвЕта цвЕти цвЕтко цветАн цветАнка цветелИн цветелИна цветомИр цветомИра
        чавдАр чАво Явор Яна янИца янислАв Яни Янко ясмИна Ясен юлиЯн юлиЯна Юлия Юли
        петрОв петрОва димитрОв димитрОва попОв попОва лАзаров михАйлов михАйлова цветкОв цветкОва христОзов нЕдев жИвков грУев дОнев дОнчев дрАгиев
        сОфия плОвдив вАрна бургАс рУсе стАра загОра плЕвен слИвен дОбрич шУмен пЕрник хАсково Ямбол пАзарджик пАзарджишко благОевград велИко тЪрново врАца гАброво асЕновград вИдин казанлЪк кЪрджали кюстендИл монтАна димитрОвград търгОвище лОвеч силИстра рАзград дУпница
        несЕбър рАвда слЪнчев помОрие созОпол примОрско цАрево обзОр балчИк кавАрна бАнско смолЯн пампОрово бОровец сАмоков вЕлинград кАрлово сОпот кАлофер хисАря чепелАре дЕвин сандАнски пЕтрич гОце дЕлчев рАзлог цИгов чАрк батАк овОщник капАна трАкия кършиЯка смИрненски
        марИца родОпи рИла пИрин вИтоша бългАрия кИтен лозенЕц ахтопОл Айтос карнОбат нОва пЕщера ракИтово сЕлото
        мАма тАтко тАти бАба дЯдо лЕля чИчо вУйчо вУйна кАка бАте бАтко стрИнко брАт сестрА мАйка бащА любОв шЕфа докторА дОктор зъболЕкар учИтелка учИтел госпожА клиЕнт клиЕнта
        кафЕ кафЕто хотЕл хотЕла ресторАнт Улица площАд магазИн магазИна бОлница университЕт унивЕрситета кАса лА механА барА пицарИя братЯта сЪнчо лЮлин младОст дрУжба надЕжда цЕнтър цЕнтъра грАда морЕто плАжа
        здрАсти здравЕй здравЕйте добрЕ добрО Утро дОбър вЕчер лЕка нОщ благодарЯ мерсИ Утре днЕс вчЕра сегА пОсле минУти минУтки чАса закъснЯвам Идвам къдЕ когА защО каквО всИчко нИщо мОля обадИ снИмаме снИмане вИдеото вИдео кАмерата
        дЕсет дЕвет Едно единАйсет дванАйсет двАйсет трИйсет половИна кАменица глАдстон бОтев лЕвски вАзов вАйбър Инстаграм телефОн телефОна мАлко хУбаво прЕди слЕдобед вЕчерта сУтрин сутринтА довЕчера
        господИн грУев стОйчев григОров елхОво кОтел тЕтевен трОян трЯвна дряновО бЕлоградчик вълчЕдръм рАдомир бОжурище нОви Искър капитАн влАс свЕти слЪнчо тАнев тАнева кИрчо
        """.split(Regex("\\s+")).filter { it.isNotEmpty() }.associate { w -> w.lowercase() to w.filter { it.lowercaseChar() in "аъоеиуюя" }.indexOfFirst { it.isUpperCase() } }.filter { it.value >= 0 }
    }

    private fun vowels(w: String) = w.count { it in "аъоеиуюя" }

    /** Which of its vowels carries the stress, counted from zero. */
    internal fun stress(word: String): Int {
        val w = word.lowercase()
        val n = vowels(w)
        if (n < 2) return 0
        known[w]?.let { return it }
        // a family name keeps the stress of the name inside it: Иванов, Георгиева
        Regex("^(.{2,}?)(ов|ев|ова|ева|ови|еви|овци|евци)$").find(w)?.let { m ->
            val base = m.groupValues[1]
            for (b in listOf(base, base + "о", base + "а", base + "и", base + "я", base + "й", base + "е", base.dropLast(1).takeIf { base.endsWith("ч") }?.let { it + "ко" } ?: base)) known[b]?.let { if (it < vowels(base) || base == b) return minOf(it, vowels(base) - 1).coerceAtLeast(0) }
            return (vowels(base) - 1).coerceAtLeast(0)
        }
        if (w.endsWith("ът") || w.endsWith("ят")) return n - 2
        // with an article or in an old case form: Рени -> Рената, Иване
        for (end in listOf("ът", "ят", "та", "то", "те", "а", "я", "е", "о")) if (w.endsWith(end)) known[w.removeSuffix(end)]?.let { return it }
        return when {
            Regex("(ски|ска|ско|ските|ската)$").containsMatchIn(w) -> maxOf(0, vowels(w.substring(0, w.lastIndexOf("ск"))) - 1).let { if (it > 1) it - 1 else it }
            Regex("(ица|ина|ена|ева|ана|яна|ела|ета)$").containsMatchIn(w) -> n - 2
            w.endsWith("ия") -> if (n >= 4) n - 3 else n - 2
            w.last() in "аъоеиуюя" -> n - 2
            Regex("(ър|ел|ор|ер|ен|ик)$").containsMatchIn(w) -> n - 2
            else -> n - 1
        }
    }

    /** The sounds of one word, still in Bulgarian letters: я is йа, щ is шт, and what is written with a voice may be said without one. */
    private fun sounds(word: String): List<Pair<Char, Boolean>> {
        val w = word.lowercase()
        val at = stress(w)
        val out = ArrayList<Pair<Char, Boolean>>()
        var v = 0
        var i = 0
        while (i < w.length) {
            val c = w[i]
            when {
                c in "юя" -> { out += 'й' to false; out += (if (c == 'ю') 'у' else 'а') to (v++ == at) }
                c in VOWELS -> out += c to (v++ == at)
                c == 'ѝ' -> out += 'и' to (v++ == at)
                c == 'щ' -> { out += 'ш' to false; out += 'т' to false }
                c == 'ц' -> { out += 'т' to false; out += 'с' to false }
                c == 'ь' -> out += 'й' to false
                c == 'д' && i + 1 < w.length && w[i + 1] == 'ж' -> { out += '5' to false; i++ }
                c == 'ы' -> out += 'и' to (v++ == at)
                c == 'э' -> out += 'е' to (v++ == at)
                rest.containsKey(c) -> out += c to false
            }
            i++
        }
        // the last consonant decides about the ones before it
        var next: Char? = null
        for (k in out.indices.reversed()) {
            val (c, s) = out[k]
            val x = when {
                next == null && soften.containsKey(c) -> soften.getValue(c)                       // Пловдив ends in ф
                next != null && next in "пфктшсчх" && soften.containsKey(c) -> soften.getValue(c)
                next != null && next in "бгджз5" && harden.containsKey(c) -> harden.getValue(c)
                else -> c
            }
            out[k] = x to s
            next = x
        }
        return out
    }

    private val word = Regex("[А-Яа-яѝЍ]+(?:-[А-Яа-я]+)*")

    /** Every Bulgarian word of [text] in the letters that the voice's dictionary knows; everything else stays as it is. */
    fun say(text: String): String = word.replace(text) { m ->
        m.value.split('-').joinToString("-") { w ->
            buildString {
                for ((c, s) in sounds(w)) {
                    if (s) append(STRESS)
                    append(strong[c]?.takeIf { s } ?: weak[c] ?: rest[c] ?: continue)
                }
            }
        }
    }
}
