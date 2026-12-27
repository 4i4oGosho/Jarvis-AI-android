package bg.gerdjika.jarvis.tools

import android.app.NotificationManager
import android.content.pm.ApplicationInfo
import bg.gerdjika.jarvis.core.Bus
import bg.gerdjika.jarvis.core.Card
import bg.gerdjika.jarvis.core.JLog
import bg.gerdjika.jarvis.core.Lines
import bg.gerdjika.jarvis.core.Prefs
import bg.gerdjika.jarvis.core.Words
import bg.gerdjika.jarvis.service.JarvisAccessibility
import bg.gerdjika.jarvis.service.JarvisService
import bg.gerdjika.jarvis.voice.Voice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** States that last longer than one command: interpreting for a guest, working in peace, driving. */
object Modes {
    class Language(val code: String, val name: String, val own: String)

    /** Set while Jarvis stands between his owner and somebody who speaks another language. */
    @Volatile var interpreting: Language? = null

    private val languages = listOf(
        Language("en", "English", "английски"), Language("de", "German", "немски"), Language("it", "Italian", "италиански"), Language("es", "Spanish", "испански"), Language("fr", "French", "френски"), Language("ro", "Romanian", "румънски"), Language("ru", "Russian", "руски"),
        Language("el", "Greek", "гръцки"), Language("tr", "Turkish", "турски"), Language("sr", "Serbian", "сръбски"), Language("mk", "Macedonian", "македонски"), Language("pl", "Polish", "полски"), Language("cs", "Czech", "чешки"), Language("uk", "Ukrainian", "украински"),
        Language("nl", "Dutch", "нидерландски"), Language("pt", "Portuguese", "португалски"), Language("hu", "Hungarian", "унгарски"), Language("sv", "Swedish", "шведски"), Language("da", "Danish", "датски"), Language("fi", "Finnish", "фински"), Language("ar", "Arabic", "арабски"),
        Language("he", "Hebrew", "иврит"), Language("zh", "Chinese", "китайски"), Language("ja", "Japanese", "японски"), Language("ko", "Korean", "корейски"), Language("hi", "Hindi", "хинди")
    )

    fun language(s: String) = languages.firstOrNull { it.code.equals(s, true) } ?: Words.best(s, languages, .8) { listOf(it.name, it.own) }.firstOrNull()?.first

    suspend fun interpret(to: String): Out {
        val l = language(to.ifEmpty { "en" }) ?: return fail("Jarvis does not know the language \"$to\". Ask which one.")
        interpreting = l
        val voices = listOf(l.code, "bg").filter { !Voice.speaks(it) }
        JLog.i("modes", "interpreting ${l.code}${if (voices.isEmpty()) "" else ", the phone has no voice for $voices"}")
        val note = if (voices.isEmpty()) "" else " The phone has no voice for ${voices.joinToString { if (it == "bg") "Bulgarian" else l.name }}, so those translations will only be written on the screen."
        val mute = if (voices.isEmpty()) "" else " За ${voices.joinToString(" и ") { if (it == "bg") "български" else l.own }} телефонът няма глас, затова тези преводи ще са само на екрана."
        return ok("Interpreting between Bulgarian and ${l.name}.$note", if (Lines.bulgarian) "Превеждам между български и ${l.own}, сър. Заповядайте.$mute" else "I shall interpret between Bulgarian and ${l.name}, sir. Please, go ahead.$note")
    }

    // ------------------------------------------------------------------ working in peace

    /** Marks the alarm that ends it, so that it is not mistaken for a reminder of his own. */
    const val FOCUS_OVER = "#focus-over"

    private val tempting = setOf(
        "com.instagram.android", "com.instagram.barcelona", "com.zhiliaoapp.musically", "com.ss.android.ugc.trill", "com.facebook.katana", "com.google.android.youtube", "com.snapchat.android",
        "com.twitter.android", "com.netflix.mediaclient", "com.reddit.frontpage", "com.discord", "com.pinterest", "tv.twitch.android.app", "com.mojang.minecraftpe", "com.amazon.avod.thirdpartyclient"
    )

    val focusing get() = Prefs.focusUntil > System.currentTimeMillis()
    fun left() = ((Prefs.focusUntil - System.currentTimeMillis() + 59_000) / 60_000).toInt().coerceAtLeast(0)

    fun focus(minutes: Int, what: String, allow: String): Out {
        if (JarvisAccessibility.self == null) return PhoneTools.noHands()
        val m = minutes.coerceIn(5, 240)
        cancelAlarm()
        val now = System.currentTimeMillis()
        Prefs.focusFrom = now
        Prefs.focusUntil = now + m * 60_000L
        Prefs.focusWhat = what
        Prefs.focusTries = 0
        Prefs.focusLoud = Kit.ctx.getSystemService(android.media.AudioManager::class.java).ringerMode == android.media.AudioManager.RINGER_MODE_NORMAL
        Prefs.sp.edit().putString("focusAllow", allow).apply()
        val nm = Kit.ctx.getSystemService(NotificationManager::class.java)
        if (nm.isNotificationPolicyAccessGranted && nm.currentInterruptionFilter == NotificationManager.INTERRUPTION_FILTER_ALL) {
            nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY)
            Prefs.focusDnd = true
        }
        val end = LocalDateTime.now().plusMinutes(m.toLong())
        Reminders.add(FOCUS_OVER, end, "none", true)
        Bus.card.value = Card.Figure("Фокус" + if (what.isEmpty()) "" else ": $what", "$m мин", "до ${end.format(DateTimeFormatter.ofPattern("HH:mm"))}. Instagram, TikTok, YouTube и игрите почакват.")
        JLog.i("modes", "focus for $m minutes")
        return Out(true, "Focus mode is on for $m minutes. Distracting apps are sent away and do not disturb is on.", "$m minutes of peace, sir. I shall turn away Instagram and its friends.", end = true)
    }

    private fun cancelAlarm() = Reminders.all().filter { it.text == FOCUS_OVER }.forEach { Reminders.remove(it.id) }

    /** What he says when it is over, or null when there was nothing to end. */
    fun unfocus(early: Boolean): String? {
        if (Prefs.focusUntil == 0L) return null
        val done = ((minOf(System.currentTimeMillis(), Prefs.focusUntil) - Prefs.focusFrom) / 60_000).toInt()
        val tries = Prefs.focusTries
        Prefs.focusUntil = 0
        cancelAlarm()
        if (Prefs.focusDnd) {
            Prefs.focusDnd = false
            runCatching { Kit.ctx.getSystemService(NotificationManager::class.java).setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL) }
        }
        val slips = when (tries) {
            0 -> "Not a single lapse. Impressive."
            1 -> "One small lapse, which I have already forgotten."
            in 2..5 -> "You reached for your apps $tries times. It stays between us."
            else -> "You tried to escape $tries times, sir. I kept count."
        }
        return if (early) "As you wish, sir. $done minutes is still better than none." else "Time is up, sir. $done minutes of honest work. $slips"
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @Volatile private var scolded = 0L
    private val remarks = listOf(
        "I believe we had an agreement, sir. %d minutes left.", "%s will survive without you for %d more minutes, sir.", "Not yet, sir. %d minutes to go.",
        "With respect, sir, put the phone down.", "Nothing has happened on %s that cannot wait %d minutes."
    )

    /** Called whenever another app comes to the front. */
    fun appeared(pkg: String, hands: JarvisAccessibility) {
        if (Prefs.focusUntil == 0L || !focusing) return
        val allowed = Prefs.sp.getString("focusAllow", "").orEmpty()
        val label = Apps.byPackage(pkg)?.label ?: return
        if (allowed.isNotEmpty() && allowed.split(',', ';').any { Words.score(it.trim(), label) > .8 }) return
        val game = runCatching { Kit.ctx.packageManager.getApplicationInfo(pkg, 0).category == ApplicationInfo.CATEGORY_GAME }.getOrDefault(false)
        if (pkg !in tempting && !game) return
        hands.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME)
        if (System.currentTimeMillis() - scolded < 4000) return                // one visit, however many windows it opens
        scope.launch {                                                         // some come back with a question of their own
            repeat(5) {
                delay(500)
                val a = hands.app()
                if (focusing && (a == pkg || a.endsWith(".permissioncontroller"))) hands.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME)
            }
        }
        scolded = System.currentTimeMillis()
        Prefs.focusTries++
        JLog.i("modes", "sent $label away")
        val r = remarks[(Prefs.focusTries - 1) % remarks.size]
        val name = label
        val line = if ("%s" in r && "%d" in r) r.replace("%s", name).replace("%d", "${left()}") else r.replace("%d", "${left()}").replace("%s", name)
        JarvisService.live?.interject(line, "Фокус: още ${left()} мин", always = Prefs.focusLoud)
    }

    // ------------------------------------------------------------------ one tool for all of them

    suspend fun switch(which: String, on: Boolean, language: String, minutes: Int, what: String, allow: String, place: String = ""): Out = when (which) {
        "interpreter" -> if (on) interpret(language) else {
            interpreting = null
            Out(true, "Interpreting is over.", "Very well, sir. I speak only for myself again.")
        }
        "focus" -> if (on) focus(minutes, what, allow) else ok("Focus mode is off.", unfocus(early = true) ?: "It was not on, sir.")
        "driving" -> if (on) Road.start(place) else Road.stop()
        else -> fail("Unknown mode.")
    }
}

val modeTools = listOf(
    Tool(
        "mode", "Turn a lasting mode on or off. interpreter: stand between him and somebody who speaks another language and translate both ways aloud. focus: study or work in peace, distracting apps are sent away for a while. driving (шофирам, карам, протокол шофиране, режим шофьор): opens the navigation, messages are read aloud as they arrive.",
        schema(
            str("which", "Which mode", true, listOf("interpreter", "focus", "driving")), flag("on", "true to start, false to stop", true),
            str("language", "interpreter: the other person's language, in English"), int("minutes", "focus: how long, default 45"),
            str("what", "focus: what he is working on, short, in Bulgarian"), str("allow", "focus: apps that stay allowed, comma separated"),
            str("place", "driving: where he is going, only if he has said so")
        )
    ) { a -> Modes.switch(a.s("which"), a.b("on", true), a.s("language"), a.i("minutes", 45), a.s("what"), a.s("allow"), a.s("place")) },
)
