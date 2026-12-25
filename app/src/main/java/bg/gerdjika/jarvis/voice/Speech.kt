package bg.gerdjika.jarvis.voice

import bg.gerdjika.jarvis.core.Words

/** Turns written answers into something that sounds right when read aloud. */
object Speech {
    private val emoji = Regex("[\\x{1F000}-\\x{1FAFF}\\x{2600}-\\x{27BF}\\x{2B00}-\\x{2BFF}\\x{FE0F}\\x{200D}]")

    fun clean(raw: String, english: Boolean): String {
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
            if (Words.hasCyrillic(s)) s = Words.latin(s)
        }
        return s.replace(Regex("\\s+"), " ").trim()
    }

    private val abbr = Regex("(?i)\\b(mr|mrs|ms|dr|st|vs|e\\.g|i\\.e|etc|no|a\\.m|p\\.m|j\\.a\\.r\\.v\\.i\\.s|г|ул|бул|т\\.е|др)\\.$")

    /** Cuts complete sentences off the front of [buf]; what is left is still being written. */
    fun sentences(buf: StringBuilder, flush: Boolean): List<String> {
        val out = ArrayList<String>()
        var start = 0
        var i = 0
        while (i < buf.length) {
            val ch = buf[i]
            val next = if (i + 1 < buf.length) buf[i + 1] else ' '
            val endMark = ch == '\n' || ((ch == '.' || ch == '!' || ch == '?' || ch == '…') && (next.isWhitespace() || next == '"' || next == '\''))
            val known = i + 1 < buf.length || flush
            if (endMark && known) {
                val piece = buf.substring(start, i + 1).trim()
                val decimal = ch == '.' && i > 0 && buf[i - 1].isDigit() && next.isDigit()
                if (!decimal && !abbr.containsMatchIn(piece) && piece.length > 1) {
                    out += piece
                    start = i + 1
                }
            } else if ((ch == ',' || ch == ';' || ch == ':') && i - start > 170) {
                out += buf.substring(start, i + 1).trim()
                start = i + 1
            }
            i++
        }
        buf.delete(0, start)
        if (flush && buf.isNotBlank()) {
            out += buf.toString().trim()
            buf.setLength(0)
        }
        return out.filter { s -> s.any { it.isLetterOrDigit() } }
    }
}
