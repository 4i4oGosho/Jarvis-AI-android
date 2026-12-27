package bg.gerdjika.jarvis.voice

import bg.gerdjika.jarvis.core.Words

/** Turns written answers into something that sounds right when read aloud. */
object Speech {
    private val emoji = Regex("[\\x{1F000}-\\x{1FAFF}\\x{2600}-\\x{27BF}\\x{2B00}-\\x{2BFF}\\x{FE0F}\\x{200D}]")

    /** [names]: the voice has been taught Bulgarian sounds; the phone's own English voice has not, and gets Latin letters. */
    fun clean(raw: String, english: Boolean, names: Boolean = false): String {
        var s = raw.replace(emoji, "")
            .replace(Regex("```[\\s\\S]*?```"), " ")
            .replace(Regex("\\[([^\\]]+)]\\([^)]*\\)"), "$1")
            .replace(Regex("https?://\\S+"), if (english) "the link" else "линка")
            .replace(Regex("[*_`#>|]+"), "")
            .replace(Regex("^\\s*[-•]\\s+", RegexOption.MULTILINE), "")
            .replace('„', '"').replace('“', '"').replace('”', '"').replace('’', '\'')
        if (english) {
            s = s.replace("°C", " degrees").replace("° C", " degrees").replace("°", " degrees")
                .replace("km/h", " kilometres per hour").replace("%", " percent")
                .replace(Regex("€\\s?(\\d+(?:[.,]\\d+)?)"), "$1 euros").replace("€", " euros").replace("&", " and ")
            if (Words.hasCyrillic(s)) s = if (names) Names.say(s) else Words.latin(s)
        }
        return s.replace(Regex("\\s+"), " ").trim()
    }

    // ---- one and two are the only figures that care what they count

    private val figure = Regex("(?<![\\p{L}\\d.,:/№-])(\\d{1,6}) (\\p{L}+)(?: (\\p{L}+))?")
    private val months = setOf("януари", "февруари", "март", "април", "май", "юни", "юли", "август", "септември", "октомври", "ноември", "декември")
    private val his = setOf("час", "часа", "дни", "ден", "дена", "пъти", "път", "лев", "лева", "евроцента")
    private val her = setOf("песен", "вечер", "сутрин", "нощ", "част", "реч", "пролет", "есен", "помощ")
    private val its = setOf("неща", "места", "писма", "деца", "села", "числа", "вина", "лица", "тела", "видеа")
    private val small = setOf("или", "без", "към", "при", "над", "под", "след", "преди", "през", "още", "пак", "сър", "дали", "нали", "ли", "и", "до", "на", "за", "от", "в", "с")

    /** 'm', 'f' or 'n' for what [n] things called [w] are, or null when that cannot be told. */
    private fun gender(w: String, n: Int): Char? = when {
        w in his -> 'm'
        w in her || w.endsWith("ост") -> 'f'
        w in its || w.endsWith("ета") || n > 1 && w.endsWith("ия") -> 'n'
        w.endsWith("а") || w.endsWith("я") -> if (n == 1) 'f' else 'm'                    // "една минута", but "две" and more of "часа" and "процента"
        w.endsWith("и") -> 'f'
        w.last() in "оеу" -> 'n'
        w.last() in "ьъюй" || w.last() in 'а'..'я' -> if (n == 1) 'm' else null
        else -> null
    }

    /** "21 градуса" is "двайсет и един", "2 минути" are "две": what reads the figures does not know what they stand for. */
    internal fun agreed(s: String): String = figure.replace(s) { m ->
        val n = m.groupValues[1].toInt()
        val w = m.groupValues[2].lowercase()
        val rest = m.value.substring(m.groupValues[1].length)
        val last = if (n % 100 == 11 || n % 100 == 12) 0 else n % 10
        if (w == "души" && n in 2..6) return@replace listOf("двама", "трима", "четирима", "петима", "шестима")[n - 2] + rest
        if (last !in 1..2 || w in months || n > 100 && n % 100 > 20) return@replace m.value
        if (w in small) return@replace if (n < 3 && w in setOf("без", "и")) (if (n == 1) "един" else "два") + rest else m.value        // the clock: "един без десет"
        // "2 нови клипа": what comes after the adjective knows better
        val g = (if (w.endsWith("и") && w !in his && m.groupValues[3].let { it.endsWith("а") && it.lowercase() !in its && !it.endsWith("ета") }) 'm' else gender(w, n)) ?: return@replace m.value
        (if (n > 2) "${n - last} и " else "") + (if (last == 2) (if (g == 'm') "два" else "две") else if (g == 'm') "един" else if (g == 'f') "една" else "едно") + rest
    }

    class Part(val text: String, val bulgarian: Boolean)

    private val run = Regex("[А-Яа-яѝ][А-Яа-яѝ'’-]*(?:[\\s,;:.!?…()–—-]+(?:[А-Яа-яѝ][А-Яа-яѝ'’-]*|\\d+(?:[:.,]\\d+)*(?=[\\s,.:;!?]+[А-Яа-я])))*[.!?…]*")
    private val word = Regex("[А-Яа-яѝ]{2,}")
    private val latin = Regex("[A-Za-z]{2,}")
    private fun bulgarian(s: String) = word.findAll(s).map { it.value }.toList()

    /** What stands in quotation marks is what somebody has written, unless it is only a name. [whole]: they open and close within this piece. */
    private fun written(s: String, whole: Boolean): Boolean {
        val w = bulgarian(s)
        return w.size > latin.findAll(s).count() && (!whole || w.size > 1 && w.any { it[0].isLowerCase() })
    }

    /**
     * Parts the English of a sentence from the Bulgarian in it. A name stays where it is, the same voice says it; a whole phrase, such
     * as what somebody has written, is for a Bulgarian voice. [open]: the piece before this one has ended inside a quotation.
     */
    fun tongues(s: String, open: Boolean = false): Pair<List<Part>, Boolean> {
        if (!Words.hasCyrillic(s)) return listOf(Part(s, false)) to s.fold(open, ::quoted)
        val theirs = ArrayList<IntRange>()
        var inside = open
        var begun = !open
        var from = 0
        for (i in 0..s.length) {
            val next = if (i < s.length) quoted(inside, s[i]) else inside
            if (i < s.length && next == inside) continue
            val part = s.substring(from, i)
            if (inside) { if (written(part, whole = begun && i < s.length)) theirs += from until i }
            else for (m in run.findAll(part)) if (bulgarian(m.value).let { w -> w.size > 5 && w.any { it[0].isLowerCase() } }) theirs += from + m.range.first..from + m.range.last
            begun = true
            inside = next
            from = i + 1
        }
        if (theirs.isEmpty()) return listOf(Part(s, false)) to inside
        val out = ArrayList<Part>()
        var at = 0
        for (r in theirs) {
            out += Part(s.substring(at, r.first), false)
            out += Part(s.substring(r.first, r.last + 1), true)
            at = r.last + 1
        }
        out += Part(s.substring(at), false)
        val marks = "„“”\"«» "
        return out.map { Part(it.text.trimStart { c -> c in marks || c in ".,;:!?…" }.trimEnd { c -> c in marks }, it.bulgarian) }.filter { p -> p.text.any { it.isLetterOrDigit() } } to inside
    }

    private fun quoted(open: Boolean, c: Char) = when (c) { '„', '«' -> true; '“', '”', '»' -> !open && c == '“'; '"' -> !open; else -> open }

    private val abbr = Regex("(?i)\\b(mr|mrs|ms|dr|st|vs|e\\.g|i\\.e|etc|no|a\\.m|p\\.m|j\\.a\\.r\\.v\\.i\\.s|г|ул|бул|т\\.е|др)\\.$")

    /** Words before which a speaker may draw breath without a comma. */
    private val joints = Regex("\\s(?=(?:and|but|with|while|because|which|though|although|и|но|а|като|докато|защото)\\s)", RegexOption.IGNORE_CASE)
    const val LONG = 170

    /** Everything in [buf] that can already be spoken, in whole sentences; what is left is still being written. */
    fun sentences(buf: StringBuilder, flush: Boolean): List<String> = generateSequence { next(buf, flush, LONG) }.toList()

    /**
     * Takes the next piece to be spoken off the front of [buf], or returns null when there is nothing complete yet.
     * A sentence as a rule; one longer than [limit] letters is parted where a person would breathe, because the owner
     * is waiting for a sound and a short piece takes a fraction of the time to prepare.
     */
    fun next(buf: StringBuilder, flush: Boolean, limit: Int): String? {
        while (buf.isNotEmpty()) {
            val end = ending(buf, flush)
            val whole = end != null
            val s = if (end != null) buf.substring(0, end) else buf.toString()
            val lead = s.length - s.trimStart().length
            val body = s.trim()
            if (body.length > limit) breath(body, whole, limit)?.let { at ->
                buf.delete(0, lead + at)
                return voiced(body.substring(0, at))
            }
            if (end == null) return null
            buf.delete(0, end)
            if (body.any { it.isLetterOrDigit() }) return body
        }
        return null
    }

    /** The end of the first sentence, if it is known to be over. */
    private fun ending(buf: StringBuilder, flush: Boolean): Int? {
        for (i in buf.indices) {
            val ch = buf[i]
            val next = if (i + 1 < buf.length) buf[i + 1] else ' '
            val mark = ch == '\n' || ((ch == '.' || ch == '!' || ch == '?' || ch == '…') && (next.isWhitespace() || next == '"' || next == '\''))
            if (!mark || i + 1 >= buf.length && !flush) continue
            val piece = buf.substring(0, i + 1).trim()
            if (piece.length > 1 && (ch == '\n' || !abbr.containsMatchIn(piece))) return i + 1
        }
        return if (flush) buf.length else null
    }

    /** A piece that ends without a mark would sound like the end of the story; a comma keeps the voice up. */
    private fun voiced(s: String): String {
        val t = s.trim().trimEnd('—', '–', '-', ' ')
        return if (t.isNotEmpty() && t.last().isLetterOrDigit()) "$t," else t
    }

    /** Where [s] can be parted so that both halves sound natural, or null. [whole] - nothing more will be added to it. */
    private fun breath(s: String, whole: Boolean, limit: Int): Int? {
        val reach = limit * 13 / 10
        val commas = ArrayList<Int>()
        for (i in 12 until s.length - 12) {
            val mark = (s[i] == ',' || s[i] == ';' || s[i] == ':') && s[i + 1].isWhitespace() || (s[i] == '—' || s[i] == '–') && s[i - 1].isWhitespace()
            if (!mark) continue
            val then = s.substring(i + 1).trimStart()
            if (!then.startsWith("sir", true) && !then.startsWith("сър", true)) commas += i + 1        // "in Plovdiv, sir" belongs together
        }
        (commas.lastOrNull { it <= limit } ?: commas.firstOrNull { it <= reach })?.let { return it }
        val gaps = joints.findAll(s).map { it.range.first }.filter { it >= 14 && s.length - it > 14 }.toList()
        (gaps.lastOrNull { it <= limit } ?: gaps.firstOrNull { it <= reach })?.let { return it }
        if (!whole && s.length < reach + 30) return null                                              // a better place may still come
        return (commas + gaps).minOrNull()?.takeIf { it in commas || s.length >= 62 }
    }
}
