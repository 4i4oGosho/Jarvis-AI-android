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

    private fun words(s: String) = s.split(' ').toSet()
    private val agree = words("да yes yep yeah yup давай добре ок окей okay ok sure може потвърждавам естествено непременно разбира")
    private val calling = words("обади звънни звъни набери набирай call")
    private val sending = words("изпрати изпращай изпрате прати пращай send съобщението")
    private val refuse = words("не no nope недей недейте отказ откажи отказвам отмени cancel остави спри stop забрави")
    private val around = words("се го я ги им му ѝ й ми си ти те ви моля моляте please it do go ahead him her them the that точно така сега веднага бе де ами е сър джарвис jarvis sir благодаря мерси thanks thank you няма нужда нужно")

    /**
     * A yes or a no and nothing else. Whoever adds a condition, a correction or both at once wants to be listened to, and gets null.
     * [call]: what he has been asked is whether to call somebody; false when it is about sending something, null when it is about neither.
     * "Звъни му" is a yes to the first question and a change of mind after the second.
     */
    fun plainly(text: String, call: Boolean?): Boolean? {
        val w = text.lowercase().split(Regex("[^\\p{L}\\d']+")).filter { it.isNotEmpty() }
        val verb = if (call == null) emptySet() else if (call) calling else sending
        if (w.isEmpty() || w.size > 7 || w.any { it !in agree && it !in refuse && it !in around && it !in verb }) return null
        val yes = w.any { it in agree || it in verb }
        val no = w.any { it in refuse } || "няма" in w && "нужда" in w
        return if (yes == no) null else yes
    }

    /** For answers that arrive as text without passing through the model. */
    fun consent(text: String): Boolean? {
        val t = " " + Words.norm(text) + " "
        if (no.any { " ${Words.norm(it)} " in t }) return false
        if (yes.any { " ${Words.norm(it)} " in t }) return true
        return null
    }
}
