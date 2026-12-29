package bg.gerdjika.jarvis.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.database.ContentObserver
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.util.SizeF
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.RemoteViews
import androidx.core.os.BundleCompat
import bg.gerdjika.jarvis.R
import bg.gerdjika.jarvis.brain.LocalBrain
import bg.gerdjika.jarvis.core.Bus
import bg.gerdjika.jarvis.core.JLog
import bg.gerdjika.jarvis.core.Phase
import bg.gerdjika.jarvis.core.Prefs
import bg.gerdjika.jarvis.tools.Agenda
import bg.gerdjika.jarvis.tools.Clock
import bg.gerdjika.jarvis.tools.Kit
import bg.gerdjika.jarvis.tools.PhoneTools
import bg.gerdjika.jarvis.tools.Recorder
import bg.gerdjika.jarvis.tools.Reminders
import bg.gerdjika.jarvis.tools.Road
import bg.gerdjika.jarvis.tools.World
import bg.gerdjika.jarvis.ui.MainActivity
import bg.gerdjika.jarvis.ui.Page
import bg.gerdjika.jarvis.ui.caption
import bg.gerdjika.jarvis.voice.Voice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * The board on his home screen. The phone itself moves the figures and the hands around the orb, so the time is right even when nobody is at
 * home. Everything else is painted anew when it changes, and only then: who he is at the moment, the weather, what comes next.
 */
object Board {
    private fun use(tool: String, vararg a: Pair<String, Any>) = LocalBrain.Plan.Use(tool, a.toMap())

    /**
     * The buttons he can choose from. [say]: what it stands for in his own words. [plan]: what there is to do, where nobody has to be asked what
     * those words mean; the others are known to his local brain, and the two protocols are thought about.
     */
    enum class Key(val id: String, val icon: Int, val title: String, val say: String = "", internal val plan: LocalBrain.Plan.Use? = null) {
        MUSIC("music", R.drawable.w_note, "Музика", "Пусни музика", use("play_music", "query" to "", "kind" to "song", "app" to "auto")),
        TORCH("torch", R.drawable.w_torch, "Фенерче"),
        HOME("home", R.drawable.w_house, "Прибрах се", "Прибрах се"),
        WRITE("write", R.drawable.w_keys, "Писане"),
        CAR("car", R.drawable.w_wheel, "Шофирам", "Шофирам"),
        SKY("sky", R.drawable.w_sky, "Времето", "Какво е времето"),
        DAY("day", R.drawable.w_list, "Докладът", "Дай ми доклада за деня"),
        EYE("eye", R.drawable.w_eye, "Камерата", "Какво виждам?"),
        SLATE("slate", R.drawable.w_clap, "Клапа", "Отвори клапата", use("slate", "action" to "open", "more" to false)),
        TAPE("rec", R.drawable.w_rec, "Запис", "Запиши лекцията", use("recorder", "action" to "start", "kind" to "lecture")),
        TIMER("timer", R.drawable.w_timer, "10 минути", "Таймер за 10 минути"),
        NIGHT("night", R.drawable.w_moon, "Лека нощ", "Протокол Лека нощ");
    }

    val keys: List<Key> get() = Prefs.boardKeys.split(',').mapNotNull { k -> Key.entries.firstOrNull { it.id == k } }.distinct().take(4)

    /** One more button or one less. Four fit; for a fifth the first of them makes room. */
    fun toggle(k: Key) {
        val l = keys
        Prefs.boardKeys = (if (k in l) l - k else l.takeLast(3) + k).joinToString(",") { it.id }
        soon()
    }

    /** What it looks like depends on the room it is given. [rows]: for so many things of the day. */
    internal class Shape(val layout: Int, val rows: Int, val orb: Int)

    internal fun shape(w: Float, h: Float): Shape = when {
        w < 130 || h < 48 -> Shape(R.layout.board_bare, 0, (minOf(w, h) - 2).toInt().coerceIn(36, 190))
        w >= 225 && h >= 268 -> Shape(R.layout.board_tall, if (h >= 330) 3 else if (h >= 300) 2 else 1, minOf(w * .42f, h - 122).toInt().coerceIn(112, 164))
        w >= 225 && h >= 150 -> Shape(R.layout.board_wide, if (h >= 204) 2 else 1, minOf(w * .385f, h - 40).toInt().coerceIn(96, 156))
        h >= 138 -> Shape(R.layout.board_square, 0, minOf(w - 24, h - 64).toInt().coerceIn(70, 150))
        else -> Shape(R.layout.board_strip, 1, (h - 6).toInt().coerceIn(42, 96))
    }

    /** One thing that is still ahead today or tomorrow. */
    private class Ahead(val at: LocalDateTime?, val text: String, val kind: Char)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val ctx get() = Kit.ctx
    private val zone get() = ZoneId.systemDefault()
    private val bulgarian = Locale("bg", "BG")
    @Volatile private var ahead: List<Ahead> = emptyList()
    @Volatile private var readAt = 0L
    @Volatile private var plays = false
    /** Whether the torch is lit on what has been painted last. */
    @Volatile private var lamp = false
    private var pending: Job? = null

    private fun ids(who: Class<*>) = runCatching { AppWidgetManager.getInstance(ctx).getAppWidgetIds(ComponentName(ctx, who)) }.getOrDefault(IntArray(0))
    private val places get() = ids(BoardWidget::class.java) + ids(OrbWidget::class.java)

    /** It is on some home screen. */
    val hangs get() = places.isNotEmpty()

    // ------------------------------------------------------------------ what there is to tell

    /** Reads the day again, and the weather when what is known of it is older than half an hour. */
    suspend fun look() {
        val now = LocalDateTime.now()
        val till = now.toLocalDate().plusDays(2).atStartOfDay()
        fun local(ms: Long) = LocalDateTime.ofInstant(Instant.ofEpochMilli(ms), zone)
        val l = ArrayList<Ahead>()
        if (Prefs.boardDay) {
            if (Kit.may(Manifest.permission.READ_CALENDAR)) runCatching {
                l += Agenda.upcoming(now, till).map { Ahead(it.first, it.second, 'c') }
                l += Agenda.whole(now.toLocalDate()).map { Ahead(null, it, 'c') }
            }.onFailure { JLog.w("board", "the calendar", it) }
            Clock.next()?.takeIf { it.isAfter(now) && it.isBefore(till) }?.let { l += Ahead(it, "Аларма", 'a') }
            l += Reminders.mine().filter { !it.command }.map { Ahead(local(it.at), it.text, 'r') }.filter { it.at!!.isAfter(now) && it.at.isBefore(till) }
        }
        ahead = l.sortedWith(compareBy(nullsLast()) { it.at }).take(3)
        readAt = System.currentTimeMillis()
        val known = Prefs.boardSky.split('|').lastOrNull()?.toLongOrNull() ?: 0L
        if (System.currentTimeMillis() - known > 30 * 60_000) withTimeoutOrNull(15_000) {
            World.glance()?.let { Prefs.boardSky = "${it.temp}|${it.feels}|${it.code}|${if (it.night) 1 else 0}|${System.currentTimeMillis()}" }
        }
        JLog.i("board", "looked: ${ahead.size} things ahead, the sky is ${if (air() == null) "not " else ""}known")
    }

    private class Air(val temp: Int, val feels: Int, val code: Int, val night: Boolean)

    /** The weather as it was found the last time; after four hours it is no longer the weather. */
    private fun air(): Air? = Prefs.boardSky.split('|').mapNotNull { it.toLongOrNull() }.takeIf { it.size == 5 && System.currentTimeMillis() - it[4] < 4 * 3_600_000L }?.let { Air(it[0].toInt(), it[1].toInt(), it[2].toInt(), it[3] == 1L) }

    internal fun skyIcon(code: Int, night: Boolean) = when {
        code >= 95 -> R.drawable.w_sky_storm
        code in 71..77 || code in 85..86 -> R.drawable.w_sky_snow
        code in 51..69 || code in 80..82 -> R.drawable.w_sky_rain
        code in 45..48 -> R.drawable.w_sky_fog
        code == 3 -> R.drawable.w_sky_cloud
        code == 2 -> if (night) R.drawable.w_sky_moon_cloud else R.drawable.w_sky_sun_cloud
        else -> if (night) R.drawable.w_sky_moon else R.drawable.w_sky_sun
    }

    private val idle = listOf("Тихо е, сър. Твърде тихо.", "Свободен сте, сър. Засега.", "Нищо не гори, сър. Засега.", "Празен ден, сър. Рядкост.", "Календарът мълчи, сър.")

    /** An empty day gets a word from him as well, the same one until midnight. */
    private fun nothing(d: LocalDate) = if (Prefs.wit < 2) "Нищо предстоящо" else idle[(d.toEpochDay() % idle.size).toInt()]

    internal fun moment(at: LocalDateTime?, today: LocalDate): String = when {
        at == null -> "днес"
        at.toLocalDate() == today -> "%02d:%02d".format(at.hour, at.minute)
        else -> "утре %02d:%02d".format(at.hour, at.minute)
    }

    /** Which of his three faces, what stands under it, in which colour, and whether he is at work. */
    private class Mood(val face: Int, val word: String, val color: Int, val busy: Boolean)

    private fun mood(): Mood {
        val p = Bus.phase.value
        return when {
            Prefs.off -> Mood(2, "Спрян", FAINT, false)
            JarvisService.live == null -> Mood(2, "Заспал", FAINT, false)
            Bus.panel.value && p == Phase.ERROR -> Mood(0, caption(p), RED, false)
            Bus.panel.value && p == Phase.THINKING -> Mood(1, caption(p), AMBER, true)
            Bus.panel.value && (p == Phase.LISTENING || p == Phase.SPEAKING) -> Mood(0, caption(p), CYAN, true)
            Prefs.pausedUntil > System.currentTimeMillis() -> Mood(2, "На пауза", FAINT, false)
            p == Phase.OFF -> Mood(0, "С докосване", DIM, false)
            else -> Mood(0, "На линия", CYAN, false)
        }
    }

    // ------------------------------------------------------------------ what a finger does

    private const val NOW = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE

    private fun page(n: Int, fill: Intent.() -> Unit) = PendingIntent.getActivity(ctx, n, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).apply(fill), NOW)

    /** Whoever has been sent away, or may not hear, says so on his own page. */
    private val away get() = Prefs.off || ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED

    private fun told(n: Int, key: String): PendingIntent =
        if (away) page(n) { putExtra("page", Page.HOME.name) } else PendingIntent.getForegroundService(ctx, n, Intent(ctx, JarvisService::class.java).setAction(JarvisService.BOARD).putExtra("key", key), NOW)

    private fun press(k: Key): PendingIntent {
        val n = 620 + k.ordinal
        return if (k == Key.WRITE) page(n) { putExtra("page", Page.HOME.name).putExtra("write", true) } else told(n, k.id)
    }

    /** An alarm opens the clock and an entry the calendar at that day; whatever he has been asked to remember is asked of himself. */
    private fun open(a: Ahead?, n: Int): PendingIntent {
        val i = when (a?.kind) {
            'a' -> Intent(AlarmClock.ACTION_SHOW_ALARMS)
            'r' -> return told(640 + n, "plans")
            else -> Intent(Intent.ACTION_VIEW, Uri.parse("content://com.android.calendar/time/${(a?.at ?: LocalDateTime.now()).atZone(zone).toInstant().toEpochMilli()}"))
        }
        if (i.resolveActivity(ctx.packageManager) == null) return told(640 + n, "plans")
        return PendingIntent.getActivity(ctx, 640 + n, i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), NOW)
    }

    // ------------------------------------------------------------------ painting

    private const val CYAN = 0xFF4FD8FF.toInt()
    private const val AMBER = 0xFFFFB347.toInt()
    private const val RED = 0xFFFF8A8A.toInt()
    private const val DIM = 0xFF9DB6C8.toInt()
    private const val FAINT = 0xFF7F95A8.toInt()
    private const val INK = 0xFFEAF6FF.toInt()
    private const val NIGHT = 0xFF04101A.toInt()

    private val slots = listOf(listOf(R.id.key1, R.id.icon1, R.id.name1), listOf(R.id.key2, R.id.icon2, R.id.name2), listOf(R.id.key3, R.id.icon3, R.id.name3), listOf(R.id.key4, R.id.icon4, R.id.name4))
    private val lines = listOf(listOf(R.id.plan1, R.id.when1, R.id.what1), listOf(R.id.plan2, R.id.when2, R.id.what2), listOf(R.id.plan3, R.id.when3, R.id.what3))

    /** The whole board for a place of [w] by [h]; what a layout does not have is passed over. */
    private fun face(w: Float, h: Float, bare: Boolean): RemoteViews {
        val s = if (bare) Shape(R.layout.board_bare, 0, (minOf(w, h) - 2).toInt().coerceIn(36, 190)) else shape(w, h)
        val v = RemoteViews(ctx.packageName, s.layout)
        fun show(id: Int, on: Boolean) = v.setViewVisibility(id, if (on) View.VISIBLE else View.GONE)
        val m = mood()
        if (Build.VERSION.SDK_INT >= 31) {
            val o = s.orb.toFloat()
            v.setViewLayoutWidth(R.id.orb_box, o, TypedValue.COMPLEX_UNIT_DIP)
            v.setViewLayoutHeight(R.id.orb_box, o, TypedValue.COMPLEX_UNIT_DIP)
            v.setViewLayoutWidth(R.id.left, o + 8, TypedValue.COMPLEX_UNIT_DIP)
        }
        v.setImageViewResource(R.id.calm, if (m.face == 2) R.drawable.board_orb_off else R.drawable.board_orb)
        v.setInt(R.id.calm, "setImageAlpha", if (m.face == 1) 46 else 255)
        show(R.id.busy, m.face == 1)                                     // it fades in over the other one and out again
        show(R.id.spin, m.busy)
        v.setTextViewText(R.id.state, m.word.uppercase(bulgarian))
        v.setTextColor(R.id.state, m.color)
        v.setOnClickPendingIntent(R.id.orb, told(600, "orb"))
        v.setContentDescription(R.id.orb, if (Prefs.off) "Джарвис е спрян. Отвори го" else "Говори с Джарвис. ${m.word}")

        val back = when (Prefs.boardBack) { "glass" -> 150; "none" -> 0; else -> 246 }
        v.setInt(R.id.bg, "setImageAlpha", back)
        show(R.id.bg, back > 0)
        show(R.id.edge, back > 0)
        show(R.id.line, back > 0)
        v.setInt(R.id.glow, "setImageAlpha", if (m.face == 2) 60 else 255)

        // the phone writes the date in its own language; where that is another one it is written for it, and at midnight once more
        val now = LocalDateTime.now()
        val long = if (s.layout == R.layout.board_square) "EEE, d MMM" else "EEEE, d MMMM"
        val date = if (speaksBulgarian()) long else "'" + now.format(DateTimeFormatter.ofPattern(long, bulgarian)).replace("'", "''") + "'"
        v.setCharSequence(R.id.date, "setFormat24Hour", date)
        v.setCharSequence(R.id.date, "setFormat12Hour", date)
        v.setOnClickPendingIntent(R.id.time, PendingIntent.getActivity(ctx, 601, Intent(AlarmClock.ACTION_SHOW_ALARMS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), NOW))

        val a = air()
        show(R.id.sky, a != null)
        show(R.id.temp, a != null)
        if (a != null) {
            v.setImageViewResource(R.id.sky_icon, skyIcon(a.code, a.night))
            v.setTextViewText(R.id.temp, "${a.temp}°")
            v.setTextViewText(R.id.feels, if (a.feels == a.temp) "" else "усеща се ${a.feels}°")
            v.setTextViewText(R.id.word, World.word(a.code))
            v.setOnClickPendingIntent(R.id.sky, told(602, "sky"))
            v.setContentDescription(R.id.sky, "${a.temp} градуса, ${World.word(a.code)}")
        }

        val l = ahead.filter { it.at == null && readAt.let { r -> Instant.ofEpochMilli(r).atZone(zone).toLocalDate() == now.toLocalDate() } || it.at?.isAfter(now) == true }
        val strip = s.layout == R.layout.board_strip
        if (strip) show(R.id.date, l.isEmpty())
        for ((i, x) in lines.withIndex()) {
            val e = l.getOrNull(i)
            val on = i < s.rows && (e != null || i == 0 && Prefs.boardDay && !strip)
            show(x[0], on)
            if (!on) continue
            v.setTextViewText(x[1], e?.let { moment(it.at, now.toLocalDate()) }.orEmpty())
            show(x[1], e != null)
            v.setTextViewText(x[2], e?.text ?: nothing(now.toLocalDate()))
            v.setTextColor(x[2], if (e != null) INK else DIM)
            v.setOnClickPendingIntent(x[0], open(e, i))
        }

        val k = keys
        show(R.id.keys, k.isNotEmpty())
        for ((i, x) in slots.withIndex()) {
            val e = k.getOrNull(i)?.takeIf { !strip || w >= 268 + 52 * i }                // in one row the words come first
            show(x[0], e != null)
            if (e == null) continue
            val lit = JarvisService.live != null && when (e) { Key.TORCH -> lamp; Key.MUSIC -> plays; Key.TAPE -> Recorder.tape.value != null; Key.CAR -> Road.driving; else -> false }
            val name = if (!lit) e.title else when (e) { Key.TORCH -> "Угаси"; Key.MUSIC -> "Пауза"; Key.TAPE -> "Спри записа"; Key.CAR -> "Пристигнах"; else -> e.title }
            v.setImageViewResource(x[1], if (e == Key.MUSIC && lit) R.drawable.w_pause else e.icon)
            v.setInt(x[1], "setColorFilter", if (lit) NIGHT else INK)
            v.setInt(x[0], "setBackgroundResource", if (lit) R.drawable.board_key_on else R.drawable.board_key)
            v.setTextViewText(x[2], name)
            v.setTextColor(x[2], if (lit) NIGHT else DIM)
            v.setOnClickPendingIntent(x[0], press(e))
            v.setContentDescription(x[0], name)
        }
        return v
    }

    private fun speaksBulgarian() = ctx.resources.configuration.locales[0].language == "bg"

    /** The board as it would look on a place of [w] by [h], alive and in his hands, for the page where he sets it up. */
    fun sample(c: Context, into: ViewGroup, w: Float, h: Float): View = face(w, h, bare = false).apply(c, into)

    /** The sizes that the home screen has for it: the standing one, and the lying one where it turns. */
    private fun sizes(o: Bundle): List<SizeF> {
        val exact = if (Build.VERSION.SDK_INT >= 31) BundleCompat.getParcelableArrayList(o, AppWidgetManager.OPTION_APPWIDGET_SIZES, SizeF::class.java).orEmpty() else emptyList()
        if (exact.isNotEmpty()) return exact.distinct().take(6)
        val w = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH)
        val h = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT)
        return listOf(if (w <= 0 || h <= 0) SizeF(320f, 180f) else SizeF(w.toFloat(), h.toFloat()))
    }

    /** Paints it as things are known at this moment. */
    @Synchronized
    internal fun put() {
        val m = AppWidgetManager.getInstance(ctx)
        for ((who, bare) in listOf(BoardWidget::class.java to false, OrbWidget::class.java to true)) for (id in ids(who)) runCatching {
            val l = sizes(m.getAppWidgetOptions(id))
            m.updateAppWidget(id, if (Build.VERSION.SDK_INT >= 31) RemoteViews(l.associateWith { face(it.width, it.height, bare) }) else l[0].let { face(it.width, it.height, bare) })
        }.onFailure { JLog.w("board", "painting", it) }
    }

    /** The same, for whoever has no time to wait for it. */
    fun paint() { scope.launch { if (hangs) put() } }

    /** Something has changed that is written on it. Several things at once are painted once. */
    fun soon(wait: Long = 350) {
        pending?.cancel()
        pending = scope.launch { delay(wait); fresh() }
    }

    /** Looks at the day and the weather again and paints what has come of it. */
    suspend fun fresh() {
        if (!hangs) return
        put()                                                            // the weather may take its time
        look()
        put()
        arm()
    }

    /** The moment at which something on it is over: the next entry, or the day. The phone is not woken for it; whoever sleeps sees no board. */
    private fun arm() {
        val now = LocalDateTime.now()
        val next = listOfNotNull(ahead.firstNotNullOfOrNull { it.at }?.plusMinutes(1), now.toLocalDate().plusDays(1).atTime(0, 0, 20)).min()
        val at = next.atZone(zone).toInstant().toEpochMilli()
        runCatching { ctx.getSystemService(AlarmManager::class.java).setWindow(AlarmManager.RTC, at, 10 * 60_000L, PendingIntent.getBroadcast(ctx, 650, Intent(ctx, BoardWidget::class.java).setAction(TICK), NOW)) }.onFailure { JLog.w("board", "the next look", it) }
    }

    /** Asks the home screen to take it in; false when this one knows no such thing. */
    fun pin(): Boolean = runCatching {
        val m = AppWidgetManager.getInstance(ctx)
        m.isRequestPinAppWidgetSupported && m.requestPinAppWidget(ComponentName(ctx, BoardWidget::class.java), null, null)
    }.onFailure { JLog.w("board", "hanging it up", it) }.getOrDefault(false).also { JLog.i("board", if (it) "the home screen has been asked to take it in" else "this home screen takes nothing in by itself") }

    // ------------------------------------------------------------------ while he is at work

    /** Everything that is seen on it and comes from the phone: the torch, the music, the calendar, and he himself. */
    class Watch(private val s: JarvisService, scope: CoroutineScope) {
        private val main = Handler(Looper.getMainLooper())
        private val cm = s.getSystemService(CameraManager::class.java)
        private val am = s.getSystemService(AudioManager::class.java)
        private val light = object : CameraManager.TorchCallback() {
            private val lit = HashSet<String>()                          // some phones have more than one camera with a lamp
            override fun onTorchModeChanged(id: String, on: Boolean) { if (on) lit += id else lit -= id; shine() }
            override fun onTorchModeUnavailable(id: String) { lit -= id; shine() }
            private fun shine() {
                val on = lit.isNotEmpty()
                PhoneTools.torch = on                                     // whoever has pressed what: this is how it is
                if (lamp != on) { lamp = on; paint() }
            }
        }
        private val sound = object : AudioManager.AudioPlaybackCallback() {
            override fun onPlaybackConfigChanged(l: MutableList<AudioPlaybackConfiguration>?) = hark(700)
        }
        private val listen = Runnable { if (!Bus.panel.value && !Voice.isSpeaking) { val on = am.isMusicActive; if (on != plays) { plays = on; paint() } } }
        private fun hark(ms: Long) { main.removeCallbacks(listen); main.postDelayed(listen, ms) }
        private val days = object : ContentObserver(main) { override fun onChange(self: Boolean) = soon(2500) }

        init {
            runCatching { cm.registerTorchCallback(light, main) }.onFailure { JLog.w("board", "the torch", it) }
            am.registerAudioPlaybackCallback(sound, main)
            if (Kit.may(Manifest.permission.READ_CALENDAR)) runCatching { s.contentResolver.registerContentObserver(CalendarContract.CONTENT_URI, true, days) }.onFailure { JLog.w("board", "the calendar", it) }
            scope.launch {
                combine(Bus.phase, Bus.panel) { p, open -> if (open) p else if (p == Phase.OFF) Phase.OFF else Phase.IDLE }.distinctUntilChanged().collectLatest { delay(90); paint(); if (!Bus.panel.value) hark(1200) }
            }
            scope.launch { Recorder.tape.collectLatest { paint() } }
            soon(3000)
        }

        /** The phone has been taken up: what is older than a few minutes is looked at again. */
        fun looked() { if (System.currentTimeMillis() - readAt > 6 * 60_000) soon() }

        fun over() {
            main.removeCallbacks(listen)
            runCatching { cm.unregisterTorchCallback(light) }
            runCatching { am.unregisterAudioPlaybackCallback(sound) }
            runCatching { s.contentResolver.unregisterContentObserver(days) }
            paint()
        }
    }

    const val TICK = "bg.gerdjika.jarvis.BOARD_TICK"
}

/** What hangs on a home screen is painted behind the scenes, and the phone has to know that the work is not over when the call returns. */
abstract class Hanging : AppWidgetProvider() {
    protected fun later(work: suspend () -> Unit) {
        val p = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try {
                withTimeoutOrNull(9_000) { work() }
            } catch (e: Exception) {
                JLog.w("board", "behind the scenes", e)
            } finally {
                p?.finish()
            }
        }
    }

    override fun onAppWidgetOptionsChanged(ctx: Context, m: AppWidgetManager, id: Int, o: Bundle) = later { Board.put() }
}

/** The large one: the time, the sky, the day and four buttons, in as much room as it is given. */
class BoardWidget : Hanging() {
    @SuppressLint("UnsafeProtectedBroadcastReceiver")
    override fun onReceive(ctx: Context, i: Intent) {
        if (i.action == Board.TICK) later { Board.fresh() } else super.onReceive(ctx, i)
    }

    override fun onUpdate(ctx: Context, m: AppWidgetManager, ids: IntArray) = later { Board.fresh() }
}

/** The small one: nothing but the orb. One touch and he listens. */
class OrbWidget : Hanging() {
    override fun onUpdate(ctx: Context, m: AppWidgetManager, ids: IntArray) = later { Board.put() }
}

/** What "settings" opens when he holds his finger on the board. */
class BoardSetup : Activity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        setResult(RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, 0)))
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("page", Page.BOARD.name))
        finish()
    }
}
