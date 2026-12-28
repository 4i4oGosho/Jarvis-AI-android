package bg.gerdjika.jarvis.tools

import android.os.Environment
import android.os.StatFs
import bg.gerdjika.jarvis.BuildConfig
import bg.gerdjika.jarvis.brain.Claude
import bg.gerdjika.jarvis.brain.Gemini
import bg.gerdjika.jarvis.core.Bus
import bg.gerdjika.jarvis.core.Card
import bg.gerdjika.jarvis.core.Diary
import bg.gerdjika.jarvis.core.JLog
import bg.gerdjika.jarvis.core.Lines
import bg.gerdjika.jarvis.core.Prefs
import bg.gerdjika.jarvis.core.Vault
import bg.gerdjika.jarvis.service.JarvisAccessibility
import bg.gerdjika.jarvis.service.JarvisNotifications
import bg.gerdjika.jarvis.service.JarvisService
import bg.gerdjika.jarvis.ui.Steps
import bg.gerdjika.jarvis.ui.Updates
import bg.gerdjika.jarvis.voice.Voice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

/** "Run a diagnostic": measures himself on this very phone and says what is not as it should be. */
object Health {
    private fun secs(ms: Long) = "%.1f".format(Locale("bg"), ms / 1000.0) + " сек."

    suspend fun diary(how: String): Out? = when (how) {
        "save" -> runCatching { withContext(Dispatchers.IO) { Diary.save(Kit.ctx) } }.fold({ ok("Saved in Downloads as $it.", "The log is in your downloads, sir.") }, { fail("The file could not be saved: ${it.message}") })
        "send" -> runCatching { withContext(Dispatchers.IO) { Diary.share(Kit.ctx) } }.fold({ Out(true, "The list of apps to send it with is open.", "Choose where, sir.", end = true) }, { fail("It could not be sent: ${it.message}") })
        else -> null
    }

    suspend fun check(): Out = coroutineScope {
        Kit.tell("Running a diagnostic, sir.")
        val ctx = Kit.ctx
        val rows = ArrayList<Card.Row>()
        val ill = ArrayList<String>()                                    // for the report aloud, in English
        val aloud = ArrayList<String>()                                  // and in Bulgarian, where the card has the words already
        fun row(name: String, how: String, bad: String? = null) {
            rows += Card.Row(name, how)
            if (bad != null) { ill += bad; aloud += "$name: ${how.replaceFirstChar { it.lowercase() }}" }
        }

        val news = async { withTimeoutOrNull(6000) { Updates.check(ctx, force = true) } }
        val claude = Claude.hasKey && Prefs.claude
        if (claude) {
            val t0 = System.currentTimeMillis()
            val r = if (!Claude.ready) null else withTimeoutOrNull(15_000) { runCatching { Claude.quick("Reply with the single word: ready") } }
            val ms = System.currentTimeMillis() - t0
            val good = r?.isSuccess == true
            row(
                "Claude", if (good) "Отговаря за ${secs(ms)}" else if (!Claude.ready) Claude.state() else if (r == null) "Мълчи повече от 15 сек." else "Няма връзка",
                if (good) (if (ms > 5000) "the connection to Claude is slow" else null) else if (Claude.capped) "Claude has reached the limit you have set" else "Claude is not answering, and Gemini is standing in"
            )
            row("Похарчено", "${Claude.price(Claude.spent)} от ${Prefs.claudeCap} €")
            JLog.i("health", "claude ${if (good) "$ms ms" else "failed"}")
        }
        val name = if (claude) "Gemini" else "Мозък"                      // with Claude to think he is the ears, and the one who stands in
        if (Vault.geminiKeys.isEmpty()) { if (claude) row(name, "Няма ключ, слуша Google диктовката") else row(name, "Няма ключ", "I have no key to my mind") }
        else {
            val t0 = System.currentTimeMillis()
            val r = withTimeoutOrNull(15_000) { runCatching { Gemini.quick("Reply with the single word: ready") } }
            val ms = System.currentTimeMillis() - t0
            val e = r?.exceptionOrNull()
            when {
                r == null -> row(name, "Мълчи повече от 15 сек.", "my mind did not answer in fifteen seconds")
                e is Gemini.Failure && e.quota -> row(name, "Безплатният лимит е изчерпан", "today's free allowance is spent")
                e is Gemini.Failure && e.badKey -> row(name, "Google отказва ключа", "Google refuses my key")
                e != null -> row(name, "Няма връзка", "I cannot reach my mind over the network")
                else -> row(name, "Отговаря за ${secs(ms)}", if (ms > 4000) "the connection to my mind is slow" else null)
            }
            JLog.i("health", "mind ${if (r?.isSuccess == true) "$ms ms" else "failed"}")
        }
        val work = (Voice.effort * 1000).toInt()
        row(
            "Глас", if (!Bus.voiceReady.value) "Още се зарежда" else if (Voice.lastGap > 0) "Първи звук след ${secs(Voice.lastGap)}" else "$work мс работа за секунда реч",
            if (!Bus.voiceReady.value) "my voice is still loading" else if (Voice.effort > .75f) "this phone is slow at preparing my voice" else null
        )
        withTimeoutOrNull(4000) { Voice.speaks("bg") }?.let { row("Български глас", if (!it) "Няма. Изтегля се от Настройки → Глас" else if (Prefs.bgVoice == "android") "Този на телефона" else Voice.bulgarians.firstOrNull { b -> b.first == Prefs.bgVoice }?.second ?: "Симеон") }
        val ear = JarvisService.live
        row(
            "Слух", if (ear?.hearing != true) "Android не дава микрофона. Отворете Jarvis" else if (!Prefs.listening) "Само с бутона" else if (ear.mic.wakeOn) "Чака „Джарвис“" else "На пауза",
            if (ear?.hearing != true) "Android is keeping the microphone from me" else null
        )
        if (BuildConfig.FULL) {
            row("Ръце", if (JarvisAccessibility.self != null) "Управлява екрана" else "Без достъп до екрана", if (JarvisAccessibility.self == null) "I have no access to the screen" else null)
            row("Известия", if (JarvisNotifications.self != null) "Чете ги" else "Без достъп", if (JarvisNotifications.self == null) "I cannot see the notifications" else null)
        }
        val left = Steps.missing(ctx).filter { it.key !in setOf("key", "hands", "notes") }
        if (left.isNotEmpty()) row("Разрешения", "Липсват: ${left.joinToString { it.title.lowercase() }}", "${left.size} permission${if (left.size > 1) "s are" else " is"} missing")
        val players = Music.names.filter { Apps.has(it.key) }.values
        row("Музика", players.joinToString().ifEmpty { "Няма плеър" }, if (players.isEmpty()) "there is no music player" else null)
        if (Tv.paired) row("Телевизор", Prefs.tvName)
        val (bat, chg, heat) = PhoneTools.battery()
        row("Батерия", "$bat%${if (chg) ", зарежда се" else ""}, ${"%.0f".format(heat)}°", if (bat < 15 && !chg) "the battery is at $bat percent" else if (heat > 42) "the phone is running hot" else null)
        Clock.nextAt()?.let { at ->
            val weak = Clock.tooLittle(at)
            val hm = java.text.SimpleDateFormat("EEE HH:mm", Locale("bg")).format(java.util.Date(at))
            row("Аларма", hm + if (weak != null) ", батерията няма да стигне дотогава" else if (Prefs.rooster) ", ще говоря над нея" else "", if (weak != null) "the battery will not last until your alarm" else null)
        }
        val gb = StatFs(Environment.getDataDirectory().path).availableBytes / 1_000_000_000
        row("Място", "$gb GB свободни", if (gb < 3) "only $gb gigabytes are free" else null)
        news.await()
        val u = Updates.found.value
        row("Версия", BuildConfig.VERSION_NAME + if (u != null) ", има нова ${u.name}" else "", if (u != null) "a newer version of me is waiting" else null)

        Bus.card.value = Card.Rows("Самопроверка", rows)
        JLog.i("health", "ill: ${ill.joinToString("; ").ifEmpty { "nothing" }}; voice $work ms/s, gap ${Voice.lastGap}; ${PhoneTools.status().take(400)}")
        val line = if (Lines.bulgarian && ill.isNotEmpty()) (if (ill.size == 1) "Едно нещо иска вниманието Ви, сър. " else "${ill.size} неща искат вниманието Ви, сър. ") + aloud.take(3).joinToString(". ") + "."
        else when (ill.size) {
            0 -> "All systems are operational, sir."
            1 -> "One thing needs your attention, sir: ${ill[0]}."
            else -> "${ill.size} things need your attention, sir: ${ill.take(3).let { l -> l.dropLast(1).joinToString(", ") + " and " + l.last() }}."
        }
        ok(rows.joinToString("\n") { "${it.lead}: ${it.text}" }, if (Kit.tell(line, line.takeIf { ill.isNotEmpty() })) "" else line)
    }
}

val healthTools = listOf(
    Tool("self_check", "Jarvis examines himself: how fast mind and voice answer, whether he hears, sees and may touch the screen, players, storage, version, and what Claude has cost so far. For \"run a diagnostic\", \"провери се\", \"всичко наред ли е с теб\". With log it does none of that and only hands over his diary, the file in which he notes what went wrong: \"запази дневника\", \"запиши дневника\", \"изпрати дневника\".",
        schema(str("log", "Only when he asks for the diary, the log: save puts the file into Downloads, send opens the list of apps to send it with", false, listOf("save", "send")))
    ) { a -> Health.diary(a.s("log")) ?: Health.check() },
)
