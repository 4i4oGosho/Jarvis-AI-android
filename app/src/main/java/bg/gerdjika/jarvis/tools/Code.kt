package bg.gerdjika.jarvis.tools

/** What a QR code or a barcode says, and what can be done with it. */
class Code(val text: String, private val stripes: Boolean = false) {
    enum class Kind { LINK, WIFI, GOODS, TEXT }

    private fun field(k: String) = Regex("(?:^WIFI:|;)$k:((?:\\\\.|[^;\\\\])*)").find(text)?.groupValues?.get(1)?.replace(Regex("\\\\(.)"), "$1").orEmpty()

    val kind = when {
        Regex("^https?://\\S+$", RegexOption.IGNORE_CASE).matches(text) -> Kind.LINK
        text.startsWith("WIFI:", ignoreCase = true) && field("S").isNotEmpty() -> Kind.WIFI
        stripes && text.length in 8..14 && text.all { it.isDigit() } -> Kind.GOODS
        else -> Kind.TEXT
    }
    val network get() = field("S")
    val password get() = field("P")
    val open get() = field("T").let { it.isEmpty() || it.equals("nopass", true) }

    /** The part of an address that tells whose it is. */
    val site get() = Regex("^https?://([^/?#\\s]+)", RegexOption.IGNORE_CASE).find(text)?.groupValues?.get(1)?.substringAfterLast('@')?.lowercase()?.removePrefix("www.").orEmpty()

    /** For the screen. */
    val label get() = when (kind) { Kind.LINK -> site; Kind.WIFI -> "Wi-Fi „$network“"; Kind.GOODS -> "Баркод $text"; Kind.TEXT -> text.replace('\n', ' ').take(48) }

    /** For the brain: everything but the password of a network, which is nobody's business. */
    val told get() = when (kind) {
        Kind.LINK -> "a QR code that leads to $text"
        Kind.WIFI -> "a QR code for the Wi-Fi network \"$network\"; camera_view with action=open_code connects the phone to it"
        Kind.GOODS -> "a barcode of goods, number $text; web_search finds what it is and what it costs"
        Kind.TEXT -> "a code that says: ${text.take(700)}"
    }
}
