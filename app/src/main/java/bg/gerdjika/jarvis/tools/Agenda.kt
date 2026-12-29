package bg.gerdjika.jarvis.tools

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.provider.CalendarContract
import bg.gerdjika.jarvis.core.Bus
import bg.gerdjika.jarvis.core.Card
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

object Agenda {
    private val zone get() = ZoneId.systemDefault()
    private val nice = DateTimeFormatter.ofPattern("EEE d MMM HH:mm", Locale.ENGLISH)

    /** Accepts what a language model is likely to write for a moment in time. */
    fun time(s: String): LocalDateTime? {
        val t = s.trim().replace(' ', 'T').removeSuffix("Z")
        return runCatching { LocalDateTime.parse(t.take(16)) }.getOrNull()
            ?: runCatching { LocalDate.parse(t.take(10)).atStartOfDay() }.getOrNull()
            ?: runCatching {
                val lt = LocalTime.parse(t.padStart(5, '0').take(5))
                val d = LocalDate.now().atTime(lt)
                if (d.isAfter(LocalDateTime.now())) d else d.plusDays(1)
            }.getOrNull()
    }

    fun events(from: LocalDateTime, to: LocalDateTime): List<String> {
        val u = CalendarContract.Instances.CONTENT_URI.buildUpon()
        ContentUris.appendId(u, from.atZone(zone).toInstant().toEpochMilli())
        ContentUris.appendId(u, to.atZone(zone).toInstant().toEpochMilli())
        val out = ArrayList<String>()
        Kit.ctx.contentResolver.query(
            u.build(),
            arrayOf(CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN, CalendarContract.Instances.END, CalendarContract.Instances.EVENT_LOCATION, CalendarContract.Instances.ALL_DAY),
            null, null, CalendarContract.Instances.BEGIN + " ASC"
        )?.use { c ->
            while (c.moveToNext() && out.size < 25) {
                val b = LocalDateTime.ofInstant(Instant.ofEpochMilli(c.getLong(1)), zone)
                val e = LocalDateTime.ofInstant(Instant.ofEpochMilli(c.getLong(2)), zone)
                val whole = c.getInt(4) == 1
                out += (if (whole) b.format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)) + " all day" else b.format(nice) + "-" + e.toLocalTime().toString().take(5)) +
                    ": " + (c.getString(0) ?: "(no title)") + (c.getString(3)?.takeIf { it.isNotBlank() }?.let { " at $it" } ?: "")
            }
        }
        return out.distinct()
    }

    /** What is still ahead, with exact times; whole-day entries are left out. */
    fun upcoming(from: LocalDateTime, to: LocalDateTime): List<Pair<LocalDateTime, String>> {
        val u = CalendarContract.Instances.CONTENT_URI.buildUpon()
        ContentUris.appendId(u, from.atZone(zone).toInstant().toEpochMilli())
        ContentUris.appendId(u, to.atZone(zone).toInstant().toEpochMilli())
        val out = ArrayList<Pair<LocalDateTime, String>>()
        Kit.ctx.contentResolver.query(
            u.build(), arrayOf(CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN, CalendarContract.Instances.ALL_DAY), null, null, CalendarContract.Instances.BEGIN + " ASC"
        )?.use { c ->
            while (c.moveToNext() && out.size < 25) {
                val b = LocalDateTime.ofInstant(Instant.ofEpochMilli(c.getLong(1)), zone)
                if (c.getInt(2) == 0 && !b.isBefore(from)) out += b to (c.getString(0) ?: "something without a title")
            }
        }
        return out.distinct()
    }

    /** What lasts for the whole of that day: birthdays, holidays, a trip. */
    fun whole(day: LocalDate): List<String> {
        val u = CalendarContract.Instances.CONTENT_URI.buildUpon()
        // such entries begin and end at midnight in Greenwich, wherever he is
        ContentUris.appendId(u, day.atTime(1, 0).atZone(java.time.ZoneOffset.UTC).toInstant().toEpochMilli())
        ContentUris.appendId(u, day.atTime(23, 0).atZone(java.time.ZoneOffset.UTC).toInstant().toEpochMilli())
        val out = ArrayList<String>()
        Kit.ctx.contentResolver.query(u.build(), arrayOf(CalendarContract.Instances.TITLE, CalendarContract.Instances.ALL_DAY), null, null, null)?.use { c -> while (c.moveToNext()) if (c.getInt(1) == 1) c.getString(0)?.takeIf { it.isNotBlank() }?.let { out += it } }
        return out.distinct()
    }

    private fun calendar(): Long? {
        Kit.ctx.contentResolver.query(
            CalendarContract.Calendars.CONTENT_URI,
            arrayOf(CalendarContract.Calendars._ID, CalendarContract.Calendars.IS_PRIMARY, CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL, CalendarContract.Calendars.ACCOUNT_TYPE, CalendarContract.Calendars.VISIBLE),
            null, null, null
        )?.use { c ->
            var best: Pair<Long, Int>? = null
            while (c.moveToNext()) {
                if (c.getInt(2) < CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR) continue
                val score = (if (c.getInt(1) == 1) 4 else 0) + (if (c.getString(3) == "com.google") 2 else 0) + c.getInt(4)
                if (best == null || score > best!!.second) best = c.getLong(0) to score
            }
            return best?.first
        }
        return null
    }

    fun create(title: String, start: LocalDateTime, end: LocalDateTime, where: String): Boolean {
        val id = calendar() ?: return false
        val v = ContentValues().apply {
            put(CalendarContract.Events.CALENDAR_ID, id)
            put(CalendarContract.Events.TITLE, title)
            put(CalendarContract.Events.DTSTART, start.atZone(zone).toInstant().toEpochMilli())
            put(CalendarContract.Events.DTEND, end.atZone(zone).toInstant().toEpochMilli())
            put(CalendarContract.Events.EVENT_TIMEZONE, zone.id)
            if (where.isNotEmpty()) put(CalendarContract.Events.EVENT_LOCATION, where)
        }
        val u = Kit.ctx.contentResolver.insert(CalendarContract.Events.CONTENT_URI, v) ?: return false
        Kit.ctx.contentResolver.insert(CalendarContract.Reminders.CONTENT_URI, ContentValues().apply {
            put(CalendarContract.Reminders.EVENT_ID, ContentUris.parseId(u))
            put(CalendarContract.Reminders.MINUTES, 30)
            put(CalendarContract.Reminders.METHOD, CalendarContract.Reminders.METHOD_ALERT)
        })
        return true
    }

    fun say(t: LocalDateTime): String = t.format(nice)
}

val agendaTools = listOf(
    Tool("calendar_events", "What is in the calendar.", schema(str("from", "Start date YYYY-MM-DD, default today"), int("days", "How many days, default 1"))) { a ->
        if (!Kit.may(Manifest.permission.READ_CALENDAR)) return@Tool Kit.lacks(Manifest.permission.READ_CALENDAR)
        val f = Agenda.time(a.s("from"))?.toLocalDate() ?: LocalDate.now()
        val n = a.i("days", 1).coerceIn(1, 60)
        val l = Agenda.events(f.atStartOfDay(), f.plusDays(n.toLong()).atStartOfDay())
        Bus.card.value = Card.Rows(if (n == 1) f.format(DateTimeFormatter.ofPattern("EEEE, d MMMM", Locale("bg"))) else "Календар", l.take(6).map { e ->
            val at = e.substringBefore(": ")
            Card.Row(if (n == 1) at.substringAfterLast(' ').substringBefore('-').let { if (it == "day") "цял ден" else it } else at.substringBeforeLast(' '), e.substringAfter(": "))
        }.ifEmpty { listOf(Card.Row("", "Няма нищо записано")) })
        ok(if (l.isEmpty()) "The calendar is empty for that time." else l.joinToString("\n"))
    },
    Tool(
        "create_event", "Add an event to the calendar.",
        schema(str("title", "Title", true), str("start", "YYYY-MM-DDTHH:MM local time", true), str("end", "YYYY-MM-DDTHH:MM, default one hour later"), str("location", "Where"))
    ) { a ->
        if (!Kit.may(Manifest.permission.WRITE_CALENDAR)) return@Tool Kit.lacks(Manifest.permission.WRITE_CALENDAR)
        val s = Agenda.time(a.s("start")) ?: return@Tool fail("The start time is not clear. Ask when.")
        val e = Agenda.time(a.s("end"))?.takeIf { it.isAfter(s) } ?: s.plusHours(1)
        if (Agenda.create(a.s("title"), s, e, a.s("location"))) ok("Added \"${a.s("title")}\" on ${Agenda.say(s)}.", "It is in your calendar, sir.") else fail("There is no calendar that can be written to on this phone.")
    },
    Tool(
        "set_reminder", "Remind the owner of something at a time. Jarvis will say it aloud.",
        schema(str("text", "What to remind him of, worded as Jarvis will say it", true), str("at", "YYYY-MM-DDTHH:MM local time", true), str("repeat", "Repetition", false, listOf("none", "hourly", "daily", "weekdays", "weekly")))
    ) { a -> remind(a.s("text"), a.s("at"), a.s("repeat"), false) },
    Tool(
        "schedule_command", "Have Jarvis carry out a command by himself at a later time, once or repeatedly, e.g. the morning briefing every day.",
        schema(str("command", "The command in plain words", true), str("at", "YYYY-MM-DDTHH:MM local time", true), str("repeat", "Repetition", false, listOf("none", "hourly", "daily", "weekdays", "weekly")))
    ) { a -> remind(a.s("command"), a.s("at"), a.s("repeat"), true) },
    Tool("reminders", "List or delete reminders and scheduled commands.", schema(str("action", "What", true, listOf("list", "delete")), str("which", "For delete: words from the reminder, or \"all\""))) { a ->
        val l = Reminders.mine()
        if (a.s("action") == "delete") {
            val hit = if (a.s("which") == "all") l else bg.gerdjika.jarvis.core.Words.best(a.s("which"), l, 0.6) { listOf(it.text) }.map { it.first }.take(1)
            hit.forEach { Reminders.remove(it.id) }
            if (hit.isEmpty()) fail("No such reminder.") else ok("Deleted: ${hit.joinToString { it.text }}", "Done, sir.")
        } else ok((if (l.isEmpty()) "There are no reminders." else l.joinToString("\n") {
            Agenda.say(LocalDateTime.ofInstant(Instant.ofEpochMilli(it.at), ZoneId.systemDefault())) + ": " + it.text + (if (it.repeat.isNotEmpty() && it.repeat != "none") " (${it.repeat})" else "") + if (it.command) " [command]" else ""
        }) + Triggers.lines().let { t -> if (t.isEmpty()) "" else "\nRules that wait for an event (when_happens): " + t.joinToString("; ") })
    },
)

private fun remind(text: String, at: String, repeat: String, command: Boolean): Out {
    val t = Agenda.time(at) ?: return fail("The time is not clear. Ask when.")
    if (t.isBefore(LocalDateTime.now().minusMinutes(1))) return fail("That moment has already passed. Now is ${LocalDateTime.now().toString().take(16)}.")
    Reminders.add(text, t, repeat, command)
    return ok("${if (command) "Scheduled" else "Reminder set"} for ${Agenda.say(t)}: $text", "Noted, sir. ${Agenda.say(t).substringAfterLast(' ')}.")
}
