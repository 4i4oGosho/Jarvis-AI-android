package bg.gerdjika.jarvis.service

import android.Manifest
import bg.gerdjika.jarvis.brain.Wit
import bg.gerdjika.jarvis.core.JLog
import bg.gerdjika.jarvis.core.Lines
import bg.gerdjika.jarvis.core.Prefs
import bg.gerdjika.jarvis.core.Words
import bg.gerdjika.jarvis.tools.Agenda
import bg.gerdjika.jarvis.tools.Kit
import bg.gerdjika.jarvis.tools.PhoneTools
import bg.gerdjika.jarvis.tools.World
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The things a good butler says without being asked, and no more than those. Composed on the phone, without the model. */
object Herald {

    /** The first time the phone is unlocked in the morning. Null when it is not the moment, or has been said already. */
    suspend fun morning(force: Boolean = false, rousing: Boolean = false): String? {
        val now = LocalTime.now()
        val today = LocalDate.now().toString()
        if (!force && (!Prefs.morning || Prefs.morningDay == today || now.hour !in 5..10)) return null
        if (!rousing) Prefs.morningDay = today                          // over the alarm it only counts once it has been said
        val out = StringBuilder(
            if (Lines.bulgarian) "Добр${if (now.hour in 4..11) "о утро" else if (now.hour in 12..17) "ър ден" else "ър вечер"}, сър. Часът е ${clock(now)}."
            else "Good ${if (now.hour in 4..11) "morning" else if (now.hour in 12..17) "afternoon" else "evening"}, sir. It is ${clock(now)}."
        )
        if (rousing) out.append(' ').append(Wit.line("Time to rise.", "The horizontal part of your day is over.", "Your bed has been informed of your departure.", "Do try to look alive."))
        runCatching { World.brief() }.getOrNull()?.let { out.append(' ').append(it) }
        if (Kit.may(Manifest.permission.READ_CALENDAR)) runCatching {
            val from = LocalDateTime.now()
            val l = Agenda.upcoming(from, LocalDate.now().plusDays(1).atStartOfDay())
            out.append(
                if (Lines.bulgarian) when (l.size) {
                    0 -> " Календарът Ви днес е празен."
                    1 -> " Имате един ангажимент: ${title(l[0].second)}, в ${clock(l[0].first.toLocalTime())}."
                    else -> " Имате ${l.size} ангажимента, първият е ${title(l[0].second)}, в ${clock(l[0].first.toLocalTime())}."
                } else when (l.size) {
                    0 -> " Your calendar is clear today."
                    1 -> " You have one engagement: ${title(l[0].second)} at ${clock(l[0].first.toLocalTime())}."
                    else -> " You have ${l.size} engagements, the first being ${title(l[0].second)} at ${clock(l[0].first.toLocalTime())}."
                }
            )
        }
        PhoneTools.battery().let { (p, plugged, _) -> if (p in 1..30 && !plugged) out.append(Lines.either(" The battery is at $p percent; do charge it before you leave.", " Батерията е на $p процента, заредете я, преди да тръгнете.")) }
        JLog.i("herald", "good morning")
        return out.toString()
    }

    private fun title(t: String) = if (Words.hasCyrillic(t)) "„${t.take(60)}“" else t.take(60)

    private val часове = arrayOf("дванайсет", "един", "два", "три", "четири", "пет", "шест", "седем", "осем", "девет", "десет", "единайсет")

    /** "Седем и пет", "осем без десет", "седем и 23". */
    internal fun час(t: LocalTime): String {
        val a = if (t.hour == 0) "полунощ" else часове[t.hour % 12]
        val b = if (t.hour == 23) "полунощ" else часове[(t.hour + 1) % 12]
        return when (t.minute) {
            0 -> a; 5 -> "$a и пет"; 10 -> "$a и десет"; 15 -> "$a и петнайсет"; 20 -> "$a и двайсет"; 25 -> "$a и двайсет и пет"; 30 -> "$a и половина"
            40 -> "$b без двайсет"; 45 -> "$b без петнайсет"; 50 -> "$b без десет"; 55 -> "$b без пет"
            else -> "$a и ${t.minute}"
        }
    }

    fun clock(t: LocalTime): String = if (Lines.bulgarian) час(t) else hour(t)

    /** 7:05 is "five past seven"; other times are read as numbers. */
    internal fun hour(t: LocalTime): String {
        val h = arrayOf("twelve", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven")
        val a = h[t.hour % 12]
        val b = h[(t.hour + 1) % 12]
        return when (t.minute) {
            0 -> "$a o'clock"; 5 -> "five past $a"; 10 -> "ten past $a"; 15 -> "a quarter past $a"; 20 -> "twenty past $a"; 30 -> "half past $a"
            40 -> "twenty to $b"; 45 -> "a quarter to $b"; 50 -> "ten to $b"; 55 -> "five to $b"
            else -> t.format(DateTimeFormatter.ofPattern("h:mm a", Locale.UK))
        }
    }
}
