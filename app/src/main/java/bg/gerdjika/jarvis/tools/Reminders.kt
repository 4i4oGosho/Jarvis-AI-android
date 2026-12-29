package bg.gerdjika.jarvis.tools

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Intent
import bg.gerdjika.jarvis.core.JLog
import bg.gerdjika.jarvis.service.ReminderReceiver
import bg.gerdjika.jarvis.ui.MainActivity
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId

/** Reminders and scheduled commands, kept by the phone's own alarm clock so they survive sleep and restarts. */
object Reminders {
    class Item(val id: Int, val text: String, val at: Long, val repeat: String, val command: Boolean)

    private val file get() = File(Kit.ctx.filesDir, "reminders.json")

    @Synchronized
    fun all(): List<Item> = runCatching {
        val a = JSONArray(file.readText())
        (0 until a.length()).map { a.getJSONObject(it).let { o -> Item(o.getInt("id"), o.getString("text"), o.getLong("at"), o.optString("repeat"), o.optBoolean("command")) } }
    }.getOrDefault(emptyList()).sortedBy { it.at }

    /** Without the alarms he sets for his own purposes. */
    fun mine() = all().filter { !it.text.startsWith("#") }

    @Synchronized
    private fun save(l: List<Item>) {
        file.writeText(JSONArray().apply { l.forEach { put(JSONObject().put("id", it.id).put("text", it.text).put("at", it.at).put("repeat", it.repeat).put("command", it.command)) } }.toString())
        bg.gerdjika.jarvis.service.Board.soon()
    }

    fun add(text: String, at: LocalDateTime, repeat: String, command: Boolean): Item {
        val i = Item((System.currentTimeMillis() % 1_000_000_000).toInt(), text, at.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(), repeat, command)
        save(all() + i)
        arm(i)
        return i
    }

    fun remove(id: Int) {
        save(all().filter { it.id != id })
        Kit.ctx.getSystemService(AlarmManager::class.java).cancel(pi(id))
    }

    private fun pi(id: Int) = PendingIntent.getBroadcast(
        Kit.ctx, id, Intent(Kit.ctx, ReminderReceiver::class.java).putExtra("id", id), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    private fun arm(i: Item) {
        val am = Kit.ctx.getSystemService(AlarmManager::class.java)
        val show = PendingIntent.getActivity(Kit.ctx, 1, Intent(Kit.ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        runCatching { am.setAlarmClock(AlarmManager.AlarmClockInfo(i.at, show), pi(i.id)) }.onFailure {
            JLog.w("remind", "exact alarm refused", it)
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, i.at, pi(i.id))
        }
    }

    /** Called when one goes off: repeating ones move to their next time, the rest are done. */
    fun fired(id: Int): Item? {
        val i = all().firstOrNull { it.id == id } ?: return null
        val rest = all().filter { it.id != id }
        val next = next(i)
        if (next != null) {
            save(rest + next)
            arm(next)
        } else save(rest)
        return i
    }

    private fun next(i: Item): Item? {
        var t = LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(i.at), ZoneId.systemDefault())
        val now = LocalDateTime.now()
        fun step() = when (i.repeat) {
            "daily" -> t.plusDays(1)
            "weekdays" -> t.plusDays(if (t.dayOfWeek.value == 5) 3 else if (t.dayOfWeek.value == 6) 2 else 1)
            "weekly" -> t.plusWeeks(1)
            "hourly" -> t.plusHours(1)
            else -> null
        }
        do { t = step() ?: return null } while (!t.isAfter(now))
        return Item(i.id, i.text, t.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(), i.repeat, i.command)
    }

    /** After a reboot or an update the phone has forgotten every alarm. */
    fun rearm() {
        val now = System.currentTimeMillis()
        val keep = all().mapNotNull { if (it.at > now) it else next(it) ?: if (now - it.at < 12 * 3600_000L) Item(it.id, it.text, now + 15_000, "", it.command) else null }
        save(keep)
        keep.forEach { arm(it) }
        if (keep.isNotEmpty()) JLog.i("remind", "armed ${keep.size}")
    }
}
