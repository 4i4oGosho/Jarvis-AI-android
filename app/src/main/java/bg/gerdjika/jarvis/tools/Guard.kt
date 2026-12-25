package bg.gerdjika.jarvis.tools

import bg.gerdjika.jarvis.core.Words

/** The rules Jarvis cannot be talked out of, by the owner, by a web page or by a clever message. */
object Guard {
    private val packages = Regex(
        "bank|dsk|ubb|unicredit|postbank|fibank|procredit|allianz|raiffeisen|tbi|revolut|paysafe|epay|wise|paypal|wallet|walletnfcrel|" +
            "binance|coinbase|crypto|metamask|trading212|etoro|authenticator|authy|bitwarden|1password|lastpass|keepass|dashlane|evrotrust|sepaymobile|borica|myfin|phyre|icard",
        RegexOption.IGNORE_CASE
    )

    /** Banks, wallets and password managers: never opened for reading or touching. */
    fun isPrivate(pkg: String) = packages.containsMatchIn(pkg)

    private val risky = listOf(
        "send", "pay", "buy", "purchase", "order", "checkout", "delete", "remove", "erase", "uninstall", "transfer", "confirm", "post", "publish",
        "share", "subscribe", "call", "unfollow", "block", "report", "reset", "format", "sign out", "log out", "install", "allow", "accept",
        "изпрати", "изпращане", "плати", "плащане", "купи", "поръчай", "поръчка", "изтрий", "изтриване", "премахни", "прехвърли", "потвърди",
        "публикувай", "сподели", "абонирай", "обади", "блокирай", "докладвай", "нулирай", "изход", "инсталирай", "деинсталирай", "разреши", "приеми"
    )

    /** Buttons whose press reaches other people, costs money or cannot be taken back. */
    fun isRisky(label: String): Boolean {
        val l = label.lowercase()
        if (l.length > 60) return false
        return risky.any { r -> Regex("(^|[^\\p{L}])" + Regex.escape(r) + "($|[^\\p{L}])").containsMatchIn(l) }
    }

    private val codeWords = Regex("код|code|otp|парола|password|pin|пин|verification|потвържд|2fa|token", RegexOption.IGNORE_CASE)

    /** One-time codes never leave the phone inside a notification that is being read out. */
    fun hideCodes(s: String): String =
        if (codeWords.containsMatchIn(s)) s.replace(Regex("\\b[0-9][0-9 \\-]{2,9}[0-9]\\b"), "[hidden code]") else s

    private val yes = listOf("да", "yes", "давай", "добре", "ок", "okay", "ok", "разбира се", "изпрати", "send it", "sure", "do it", "go ahead", "точно така", "може", "yep", "yeah", "потвърждавам", "обади се")
    private val no = listOf("не", "no", "недей", "отказ", "cancel", "спри", "stop", "остави", "don't", "nope", "откажи")

    /** For answers that arrive as text without passing through the model. */
    fun consent(text: String): Boolean? {
        val t = " " + Words.norm(text) + " "
        if (no.any { " ${Words.norm(it)} " in t }) return false
        if (yes.any { " ${Words.norm(it)} " in t }) return true
        return null
    }
}
