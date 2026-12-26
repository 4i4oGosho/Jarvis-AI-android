package bg.gerdjika.jarvis.tools

import android.app.AlarmManager
import android.content.Intent
import android.provider.AlarmClock
import bg.gerdjika.jarvis.brain.Wit
import bg.gerdjika.jarvis.core.Bus
import bg.gerdjika.jarvis.core.Card
import bg.gerdjika.jarvis.core.JLog
import bg.gerdjika.jarvis.core.Prefs
import bg.gerdjika.jarvis.service.JarvisNotifications
import kotlinx.coroutines.delay
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.util.Calendar

/** The alarms of the phone's own clock. That app takes a request and never says what has become of it, so he looks for himself. */
object Clock {
    private val am get() = Kit.ctx.getSystemService(AlarmManager::class.java)
    private val DAYS = mapOf("mon" to Calendar.MONDAY, "tue" to Calendar.TUESDAY, "wed" to Calendar.WEDNESDAY, "thu" to Calendar.THURSDAY, "fri" to Calendar.FRIDAY, "sat" to Calendar.SATURDAY, "sun" to Calendar.SUNDAY)

    /** The next moment at which the phone will ring, unless it is one of Jarvis' own reminders. */
    fun nextAt(): Long? = runCatching { am.nextAlarmClock }.getOrNull()?.takeIf { it.showIntent?.creatorPackage != Kit.ctx.packageName }?.triggerTime
    fun next(): LocalDateTime? = nextAt()?.let { LocalDateTime.ofInstant(Instant.ofEpochMilli(it), ZoneId.systemDefault()) }

    /** The first time after [now] at which a clock shows [t]. */
    internal fun coming(t: LocalTime, now: LocalDateTime): LocalDateTime = now.toLocalDate().atTime(t).let { if (it.isAfter(now)) it else it.plusDays(1) }

    private fun minutes(at: LocalDateTime, now: LocalDateTime) = (Duration.between(now, at).seconds + 59) / 60

    /** "in eight hours and ten minutes": the way to notice that eleven in the evening has been understood as eleven in the morning. */
    internal fun until(at: LocalDateTime, now: LocalDateTime): String {
        val m = minutes(at, now)
        val h = m / 60
        val r = m % 60
        fun n(x: Long, s: String) = "$x $s${if (x == 1L) "" else "s"}"
        return when {
            h >= 48 -> "in ${n(h / 24, "day")}"
            h == 0L -> "in ${n(m, "minute")}"
            r !in 5..54 || h >= 10 -> "in ${n(if (r > 35) h + 1 else h, "hour")}"
            else -> "in ${n(h, "hour")} and ${n(r, "minute")}"
        }
    }

    /** With him listening a night costs some two and a half percent an hour, and an alarm needs a little to ring with. */
    internal fun lasts(percent: Int, hours: Float) = hours < 1.5f || hours > 14 || percent >= 5 + 2.5f * hours

    /** The percentage that is left, when that will not be enough to see the alarm at [at]. */
    fun tooLittle(at: Long): Int? {
        val (left, plugged, _) = PhoneTools.battery()
        return left.takeIf { !plugged && it >= 0 && !lasts(it, (at - System.currentTimeMillis()) / 3_600_000f) }
    }

    suspend fun set(h: Int, m: Int, label: String, days: String): Out {
        if (h !in 0..23 || m !in 0..59) return fail("There is no such time. Ask him again.")
        val on = days.lowercase().split(',', ' ').mapNotNull { DAYS[it.trim().take(3)] }.distinct()
        val now = LocalDateTime.now()
        val at = coming(LocalTime.of(h, m), now)
        val t = "%02d:%02d".format(h, m)
        fun same(x: LocalDateTime?) = x != null && kotlin.math.abs(Duration.between(x, at).seconds) < 60
        if (on.isEmpty() && same(next())) {
            Bus.card.value = Card.Figure("Алармата вече я има", t, left(at, now))
            return ok("There already is an alarm for $t; no second one was made.", "You already have one for $t, sir. One will do.")
        }
        val i = Intent(AlarmClock.ACTION_SET_ALARM).putExtra(AlarmClock.EXTRA_HOUR, h).putExtra(AlarmClock.EXTRA_MINUTES, m).putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        if (label.isNotEmpty()) i.putExtra(AlarmClock.EXTRA_MESSAGE, label)
        if (on.isNotEmpty()) i.putIntegerArrayListExtra(AlarmClock.EXTRA_DAYS, ArrayList(on))
        // the clock has nothing to show for this and takes it behind the lock screen as well; until that has been seen once, nobody relies on it
        if (Lock.up && !Prefs.clockBehind && (on.isNotEmpty() || next()?.isBefore(at) == true)) Lock.need()
        if (!Apps.behind(i)) return fail("The clock app did not accept the alarm.")
        // the phone knows only about the very next one; when an earlier one is in front, his has to be taken on trust
        var n: LocalDateTime? = null
        suspend fun look() {
            for (k in 0 until 14) {
                delay(250)
                n = next()
                if (same(n) || n?.isBefore(at) == true) break
            }
        }
        look()
        if (Lock.up && on.isEmpty()) {
            if (same(n)) Prefs.clockBehind = true
            else if (n?.isBefore(at) != true) {
                JLog.i("clock", "this clock does nothing behind the lock screen")
                Prefs.clockBehind = false
                Lock.need()
                if (!Apps.start(i)) return fail("The clock app did not accept the alarm.")
                look()
            }
        }
        if (on.isNotEmpty()) return ok("A repeating alarm was set for $t.", "Set for $t, sir.")
        val sure = same(n)
        JLog.i("clock", "alarm: ${if (sure) "it is set" else if (n?.isBefore(at) == true) "another one comes first" else "the phone does not know of it"}")
        if (!sure && n?.isBefore(at) != true) return ok("The clock app was asked for an alarm at $t, but the phone does not know of it yet. Something may be waiting for him there: show_alarms with more=true shows it. Do not claim that it is set.")
        Bus.card.value = Card.Figure("Аларма", t, left(at, now))
        val weak = tooLittle(at.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli())
        if (weak != null) JLog.i("clock", "$weak percent will not last until then")
        val but = if (weak == null) "" else " " + Wit.line("The battery is at $weak percent, though. Do plug the phone in.", "The battery is at $weak percent, though. It will not live to see that.", "At $weak percent the battery will be the first of you to fall asleep.")
        return ok("Alarm set for $t, ${until(at, now)}.${if (sure) "" else " An earlier one rings first, at ${n!!.toLocalTime().toString().take(5)}."}${if (weak == null) "" else " The battery is at $weak percent and will not last until then; he should charge the phone."}", "Alarm set for $t, sir, ${until(at, now)}.$but")
    }

    /** A timer is nowhere to be asked about; but the clock puts up a notification when it has begun to count. */
    suspend fun count(i: Intent): Boolean {
        val t0 = System.currentTimeMillis()
        val doubt = Lock.up && !Prefs.clockBehind
        if (!Apps.behind(i)) return false
        if (!doubt) return true
        val clock = i.resolveActivity(Kit.ctx.packageManager)?.packageName
        for (k in 0 until 12) {
            delay(250)
            if (JarvisNotifications.self?.hasFrom(clock.orEmpty(), t0) == true) { Prefs.clockBehind = true; return true }
        }
        JLog.i("clock", "nothing is counting behind the lock screen")
        Lock.need()
        return Apps.start(i)
    }

    private fun left(at: LocalDateTime, now: LocalDateTime): String {
        val m = minutes(at, now)
        return "след " + (if (m >= 60) "${m / 60} ч " else "") + "${m % 60} мин"
    }

    /** With [more] the page comes back to the model, so that it can count them, switch them and clear up. */
    suspend fun show(more: Boolean): Out {
        val n = next()
        if (!more && Lock.up) return n.let { x -> (if (x == null) "None of them is switched on, sir." else "The next one rings at ${x.toLocalTime().toString().take(5)}, sir, ${until(x, LocalDateTime.now())}.").let { ok(it, it) } }
        val line = n?.let { "The next one rings at ${it.toLocalTime().toString().take(5)}, ${until(it, LocalDateTime.now())}." } ?: "The phone knows of no alarm that is switched on."
        if (!Apps.start(Intent(AlarmClock.ACTION_SHOW_ALARMS))) return if (n != null) ok(line, line) else fail("The clock did not open.")
        if (!more) return ok("Opened the alarms. $line", if (n != null) "Here they are, sir. $line" else "Here they are, sir. None of them is switched on.")
        return arrive("Opened the alarms. $line To delete some of them: hold one (tap with hold=true), tick the others, then tap Delete. The list may go on further down.")
    }
}

val clockTools = listOf(
    Tool(
        "set_alarm", "Set an alarm in the clock app. For a time that has already been set no second alarm is made.",
        schema(int("hour", "0-23", true), int("minute", "0-59", true), str("label", "Name"), str("days", "Comma separated: mon,tue,wed,thu,fri,sat,sun for a repeating alarm"))
    ) { a -> Clock.set(a.i("hour", 7), a.i("minute", 0), a.s("label"), a.s("days")) },
    Tool(
        "show_alarms", "The alarms: when the next one rings and the whole list. For how many there are, which ones, changing, switching off or deleting: more=true, then go on in the list.",
        schema(flag("more", "true when he wants to know or change something in the list; false when he only wants to see it", true))
    ) { a -> Clock.show(a.b("more")) },
    Tool("set_timer", "Start a countdown timer.", schema(int("seconds", "Length in seconds", true), str("label", "Name"))) { a ->
        val s = a.i("seconds", 60).coerceIn(1, 86_400)
        val i = Intent(AlarmClock.ACTION_SET_TIMER).putExtra(AlarmClock.EXTRA_LENGTH, s).putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        a.s("label").takeIf { it.isNotEmpty() }?.let { i.putExtra(AlarmClock.EXTRA_MESSAGE, it) }
        if (Clock.count(i)) ok("Timer started: $s seconds.", "Counting down, sir.") else fail("The clock app did not accept the timer.")
    },
)
