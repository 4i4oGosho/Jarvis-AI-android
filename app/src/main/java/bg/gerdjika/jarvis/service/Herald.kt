package bg.gerdjika.jarvis.service

import android.Manifest
import bg.gerdjika.jarvis.brain.Wit
import bg.gerdjika.jarvis.core.JLog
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
        if (Prefs.replyLanguage != "en") return null
        val out = StringBuilder("Good ${if (now.hour in 4..11) "morning" else if (now.hour in 12..17) "afternoon" else "evening"}, sir. It is ${clock(now)}.")
        if (rousing) out.append(' ').append(Wit.line("Time to rise.", "The horizontal part of your day is over.", "Your bed has been informed of your departure.", "Do try to look alive."))
        runCatching { World.brief() }.getOrNull()?.let { out.append(' ').append(it) }
        if (Kit.may(Manifest.permission.READ_CALENDAR)) runCatching {
            val from = LocalDateTime.now()
            val l = Agenda.upcoming(from, LocalDate.now().plusDays(1).atStartOfDay())
            out.append(
                when (l.size) {
                    0 -> " Your calendar is clear today."
                    1 -> " You have one engagement: ${title(l[0].second)} at ${clock(l[0].first.toLocalTime())}."
                    else -> " You have ${l.size} engagements, the first being ${title(l[0].second)} at ${clock(l[0].first.toLocalTime())}."
                }
            )
        }
        PhoneTools.battery().let { (p, plugged, _) -> if (p in 1..30 && !plugged) out.append(" The battery is at $p percent; do charge it before you leave.") }
        JLog.i("herald", "good morning")
        return out.toString()
    }

    private fun title(t: String) = if (Words.hasCyrillic(t)) "„${t.take(60)}“" else t.take(60)

    /** 7:05 is "five past seven"; other times are read as numbers. */
    fun clock(t: LocalTime): String {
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
