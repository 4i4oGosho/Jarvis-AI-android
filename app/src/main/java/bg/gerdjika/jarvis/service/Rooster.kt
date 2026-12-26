package bg.gerdjika.jarvis.service

import android.app.AlarmManager
import android.app.Notification
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Handler
import android.os.Looper
import android.provider.AlarmClock
import android.service.notification.StatusBarNotification
import androidx.core.content.ContextCompat
import bg.gerdjika.jarvis.BuildConfig
import bg.gerdjika.jarvis.brain.Wit
import bg.gerdjika.jarvis.core.JLog
import bg.gerdjika.jarvis.core.Prefs
import bg.gerdjika.jarvis.tools.Apps
import bg.gerdjika.jarvis.tools.Clock
import bg.gerdjika.jarvis.tools.Kit
import bg.gerdjika.jarvis.tools.press
import kotlinx.coroutines.delay
import java.time.LocalTime

/**
 * Wakes him together with the phone's own alarm. The song, the picture and the buttons stay the alarm's; only the words are his. Nothing
 * here can keep the alarm from ringing: should he fail, the song simply goes on without him.
 */
object Rooster {
    private val ctx get() = Kit.ctx
    private val am get() = ctx.getSystemService(AudioManager::class.java)
    private const val HALF_HOUR = 30 * 60_000L

    /** How often he has spoken this morning, and when the last time was: a second alarm goes on where the first one ended. */
    private var count = 0
    private var lastAt = 0L
    private var upAt = 0L                                                 // when he has told him that he is up
    @Volatile private var snoozedUntil = 0L

    // ------------------------------------------------------------------ is it ringing

    /** An alarm can be heard at this moment. His own voice, on the same channel, does not count. */
    private fun sounding(l: List<AudioPlaybackConfiguration> = runCatching { am.activePlaybackConfigurations }.getOrDefault(emptyList())) =
        l.any { it.audioAttributes.usage == AudioAttributes.USAGE_ALARM && it.audioAttributes.contentType != AudioAttributes.CONTENT_TYPE_SPEECH }

    private fun isClock(p: String) = p.contains("clock", true) || p.contains("alarm", true)

    /** What the clock shows while it rings; the "soon it will ring" of some clocks does not take the whole screen. */
    private fun notice(): StatusBarNotification? = runCatching { JarvisNotifications.self?.activeNotifications }.getOrNull()?.firstOrNull {
        it.packageName != ctx.packageName && it.notification.fullScreenIntent != null && (it.notification.category == Notification.CATEGORY_ALARM || isClock(it.packageName))
    }

    fun ringing() = sounding() || notice() != null

    /** Somebody may be asleep beside him: an alarm that only shakes is not to be spoken over. */
    fun loud(): Boolean {
        val l = runCatching { am.activePlaybackConfigurations }.getOrDefault(emptyList()).filter { it.audioAttributes.contentType != AudioAttributes.CONTENT_TYPE_SPEECH }
        JLog.i("rooster", "sounding: ${l.joinToString { "usage ${it.audioAttributes.usage}" }.ifEmpty { "nothing" }}, alarm volume ${am.getStreamVolume(AudioManager.STREAM_ALARM)} of ${am.getStreamMaxVolume(AudioManager.STREAM_ALARM)}")
        return sounding(l) || l.isNotEmpty() && notice() != null
    }

    // ------------------------------------------------------------------ being there in time

    private val pi get() = PendingIntent.getBroadcast(ctx, 77, Intent(ctx, ReminderReceiver::class.java).setAction(RING), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    /** Asks the phone when it will ring next, and to be woken at the same moment. */
    fun arm() {
        val m = ctx.getSystemService(AlarmManager::class.java)
        val at = Clock.nextAt()
        if (!Prefs.rooster || at == null) return m.cancel(pi)
        val l = moments()
        if (at !in l) {
            Prefs.rings = (l + at).takeLast(6).joinToString(",")
            JLog.i("rooster", "the phone will ring ${Clock.until(java.time.LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(at), java.time.ZoneId.systemDefault()), java.time.LocalDateTime.now())}, and so shall I")
        }
        runCatching { m.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at + 1200, pi) }.onFailure { m.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at + 1200, pi) }
    }

    private fun moments() = Prefs.rings.split(',').mapNotNull { it.toLongOrNull() }

    /** An alarm, and not a timer for the eggs, which sounds the same to the phone. */
    internal fun due(now: Long, l: List<Long>, snoozed: Long) = l.any { now - it in -15_000..150_000 } || snoozed > 0 && now - snoozed in -60_000..150_000

    private val ear = object : AudioManager.AudioPlaybackCallback() {
        override fun onPlaybackConfigChanged(l: MutableList<AudioPlaybackConfiguration>) {
            if (Prefs.rooster && sounding(l) && due(System.currentTimeMillis(), moments(), snoozedUntil)) JarvisService.live?.rouse()
        }
    }

    /** Some clocks, Samsung's among them, tell the other apps themselves that an alarm has gone off. */
    private val shout = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) {
            JLog.i("rooster", "the clock says so itself")
            JarvisService.live?.rouse()
        }
    }
    private val shouts = listOf("com.samsung.sec.android.clockpackage.alarm.ALARM_ALERT", "com.sec.android.app.clockpackage.alarm.ALARM_ALERT", "com.android.deskclock.ALARM_ALERT", "com.google.android.deskclock.action.ALARM_ALERT")

    fun listen(on: Boolean) {
        runCatching { if (on) am.registerAudioPlaybackCallback(ear, Handler(Looper.getMainLooper())) else am.unregisterAudioPlaybackCallback(ear) }
        runCatching { if (on) ContextCompat.registerReceiver(ctx, shout, IntentFilter().apply { shouts.forEach { addAction(it) } }, ContextCompat.RECEIVER_EXPORTED) else ctx.unregisterReceiver(shout) }
    }

    // ------------------------------------------------------------------ quiet enough to hear him

    /** While he waits for an answer the song steps almost entirely back; for the words of an assistant Android turns others down much further. */
    private val hush by lazy {
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK).setOnAudioFocusChangeListener { }
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()).build()
    }
    fun hush(on: Boolean) { runCatching { if (on) am.requestAudioFocus(hush) else am.abandonAudioFocusRequest(hush) } }

    // ------------------------------------------------------------------ the buttons of the alarm

    private val stopWords = Regex("dismiss|stop|turn ?off|\\boff\\b|cancel|отхвър|спри|спиране|изключ|отказ|отмени|пропус|затвор", RegexOption.IGNORE_CASE)
    private val laterWords = Regex("snooze|later|отлож|отлаг|дрям|дремн|по-късно|повтор", RegexOption.IGNORE_CASE)

    private suspend fun quietWithin(ms: Long): Boolean {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) {
            delay(200)
            if (!sounding() && notice() == null) return true
        }
        return false
    }

    /** Presses the button that the clock itself offers: in its notification, on its screen, or by asking it politely. */
    private suspend fun press(words: Regex, ask: String): Boolean {
        val n = notice()
        val acts = n?.notification?.actions.orEmpty()
        val a = acts.firstOrNull { words.containsMatchIn(it.title?.toString().orEmpty()) }
        JLog.i("rooster", "the alarm offers: ${acts.joinToString { it.title?.toString().orEmpty() }.ifEmpty { if (n == null) "no notification" else "no buttons" }}")
        if (a != null && a.actionIntent.press() && quietWithin(2500)) return true
        JarvisAccessibility.self?.let { h ->
            val l = h.scan(120).filter { it.kind != "field" && it.label.length < 40 }
            val id = if (words === stopWords) h.named("dismiss", "alarm_dismiss", "tab_dismiss", "btn_dismiss", "stop", "stop_button", "dismiss_button", "alert_dismiss") else h.named("snooze", "alarm_snooze", "tab_snooze", "btn_snooze", "snooze_button", "alert_snooze")
            val b = l.firstOrNull { it.kind != "text" && words.containsMatchIn(it.label) } ?: id ?: l.firstOrNull { words.containsMatchIn(it.label) }
            if (b != null) {
                h.tap(b)
                if (quietWithin(1800)) return true
                // some makers want it dragged aside, so that nobody does it asleep
                val w = ctx.resources.displayMetrics.widthPixels
                h.drag(b.box.exactCenterX(), b.box.exactCenterY(), if (b.box.centerX() < w * .6f) w * .95f else w * .05f, b.box.exactCenterY())
                if (quietWithin(1800)) return true
            } else JLog.i("rooster", "on the screen: ${h.app()}, ${h.names()}")
        }
        if (Apps.start(Intent(ask).putExtra(AlarmClock.EXTRA_ALARM_SEARCH_MODE, AlarmClock.ALARM_SEARCH_MODE_NEXT)) && quietWithin(2500)) return true
        return !sounding() && notice() == null
    }

    suspend fun stop(): Boolean = (hushOwn() || press(stopWords, AlarmClock.ACTION_DISMISS_ALARM)).also {
        JLog.i("rooster", if (it) "the alarm is off" else "the alarm will not be stopped")
        if (it) { count = 0; snoozedUntil = 0; upAt = System.currentTimeMillis(); byWord = true }
    }

    /** A song in the recording can say "wake up" and "stop" as well. It sings; he speaks Bulgarian, or says a word or two. */
    internal fun means(heard: String): Boolean {
        val words = Regex("\\p{L}+").findAll(heard).count()
        if (words == 0) return false
        val his = heard.count { it in 'а'..'я' || it in 'А'..'Я' } * 2 > heard.count { it.isLetter() }
        if (his) return words <= 12 || Regex("стана|става|буд(ен|на)|спри|стига|изключ|утро", RegexOption.IGNORE_CASE).containsMatchIn(heard)
        return words <= 6 && Regex("\\b(stop|up|awake|enough|okay|ok|off|quiet|morning|jarvis)\\b", RegexOption.IGNORE_CASE).containsMatchIn(heard)
    }

    // ------------------------------------------------------------------ is he really up

    /** The alarm has been stopped by a word and by no finger: he may have said it in his sleep. */
    @Volatile private var byWord = false
    /** He is asking that question at this very moment. */
    @Volatile var asking = false
    private val looks = listOf(5 * 60_000L, 80_000L)
    private val vigil get() = PendingIntent.getBroadcast(ctx, 78, Intent(ctx, ReminderReceiver::class.java).setAction(VIGIL), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    private fun later(ms: Long) {
        val m = ctx.getSystemService(AlarmManager::class.java)
        val at = System.currentTimeMillis() + ms
        runCatching { m.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, vigil) }.onFailure { m.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, vigil) }
    }

    /** At the end of a conversation: if that is where the alarm was stopped, and the phone is still locked, he will look again in five minutes. */
    fun settle() {
        if (!byWord) return
        byWord = false
        if (!Prefs.wakeCheck || !Apps.locked() || !early()) return
        Prefs.vigilStep = 0
        Prefs.vigil = System.currentTimeMillis()
        later(looks[0])
        JLog.i("rooster", "in five minutes we shall see whether he is up")
    }

    /** He has unlocked the phone, pulled the charger or said something. */
    fun alive() {
        if (Prefs.vigil == 0L) return
        Prefs.vigil = 0
        ctx.getSystemService(AlarmManager::class.java).cancel(vigil)
        JLog.i("rooster", "he is up")
    }

    /** No answer. After the second question the alarm gets another turn: the phone's own one, or a sound of his when that cannot be had. */
    suspend fun unanswered() {
        val k = Prefs.vigilStep + 1
        Prefs.vigilStep = k
        if (k < looks.size) return later(looks[k])
        Prefs.vigil = 0
        val t = LocalTime.now().plusMinutes(2)
        val o = Clock.set(t.hour, t.minute, "", "")
        val sure = o.ok && Clock.nextAt()?.let { it - System.currentTimeMillis() < 4 * 60_000 } == true
        JLog.i("rooster", "no sign of life: ${if (sure) "the alarm rings again in two minutes" else "I shall ring myself"}")
        if (!sure) ownSong()
    }

    private var own: Ringtone? = null
    private fun hushOwn(): Boolean { val r = own ?: return false; own = null; runCatching { r.stop() }; return true }

    /** Only when the clock of the phone does not take his request. */
    private suspend fun ownSong() {
        val r = RingtoneManager.getRingtone(ctx, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)) ?: return
        r.audioAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
        r.isLooping = true
        own = r
        r.play()
        JarvisService.live?.rouse()
        for (i in 0 until 180) { delay(1000); if (own !== r || !Apps.locked()) break }
        hushOwn()
    }

    /** [minutes] is what he asks for; the clock has its own idea of it, so what is missing is added as an alarm of its own. */
    suspend fun snooze(minutes: Int): Boolean {
        val was = Clock.nextAt()
        val mine = hushOwn()
        if (!mine && press(laterWords, AlarmClock.ACTION_SNOOZE_ALARM)) {
            snoozedUntil = System.currentTimeMillis() + 5 * 60_000
            delay(600)
            Clock.nextAt()?.takeIf { it != was && it - System.currentTimeMillis() < HALF_HOUR }?.let { snoozedUntil = it }
            JLog.i("rooster", "the alarm is put off")
            return true
        }
        if (!mine && !press(stopWords, AlarmClock.ACTION_DISMISS_ALARM)) return false
        val t = LocalTime.now().plusMinutes(minutes.toLong())
        return Clock.set(t.hour, t.minute, "", "").ok
    }

    // ------------------------------------------------------------------ what he says

    /** Seconds after the beginning of the song at which he speaks. The first words wait until it has had its opening. */
    private val times = listOf(7, 80, 180, 300, 420, 560, 720, 900, 1200)

    /** The number of the first remark for this alarm. */
    fun begin(): Int {
        if (System.currentTimeMillis() - lastAt > 90 * 60_000) count = 0
        return count
    }

    fun wait(k: Int): Long = times.getOrNull(k)?.times(1000L) ?: -1
    fun said() { count++; lastAt = System.currentTimeMillis(); Prefs.morningDay = java.time.LocalDate.now().toString() }

    /** An alarm in the afternoon is about something else than getting up. */
    internal fun early(hour: Int) = hour in 3..13
    fun early() = BuildConfig.QA || early(LocalTime.now().hour)

    /** What the owner has written on the alarm, if the clock shows it. */
    private fun label(): String {
        val e = notice()?.notification?.extras ?: return ""
        return listOf(Notification.EXTRA_TITLE, Notification.EXTRA_TEXT).map { e.getCharSequence(it)?.toString().orEmpty().trim() }
            .firstOrNull { it.length in 2..40 && !Regex("alarm|аларма|clock|часовник|\\d{1,2}[:.]\\d\\d|snooze|отлаг", RegexOption.IGNORE_CASE).containsMatchIn(it) }.orEmpty()
    }

    suspend fun line(n: Int): String {
        val now = LocalTime.now()
        val clock = Herald.clock(now)
        if (n == 0 && !early()) return label().let { l ->
            if (Prefs.replyLanguage == "bg") "Сър, часът е ${now.toString().take(5)} и алармата Ви звъни.${if (l.isEmpty()) "" else " Пише: $l."}"
            else Wit.line("Sir, it is $clock. Your alarm is ringing.", "Sir, it is $clock. You asked to be disturbed.", "It is $clock, sir. You wanted noise at this hour. Here it is.") + if (l.isEmpty()) "" else " It says: „$l“."
        }
        if (Prefs.replyLanguage == "bg") return when (n) {
            0 -> "Добро утро, сър. Часът е ${now.toString().take(5)}. Време е за ставане."
            1 -> "Сър, песента каза каквото имаше. Ваш ред е."
            2 -> "Още съм тук, сър. Леглото също, за съжаление."
            else -> Wit.bg.getOrElse(n - 3) { "Часът е ${now.toString().take(5)}, сър. Моля Ви." }
        }
        if (n == 0 && System.currentTimeMillis() - upAt < 90 * 60_000) return Wit.again(clock)
        if (n == 0) return (Herald.morning(force = true, rousing = true) ?: "Good morning, sir. It is $clock. Time to rise.") + label().let { if (it.isEmpty()) "" else " Your note on the alarm says: „$it“." }
        return Wit.waking(n, clock)
    }

    const val RING = "bg.gerdjika.jarvis.RING"
    const val VIGIL = "bg.gerdjika.jarvis.VIGIL"
}
