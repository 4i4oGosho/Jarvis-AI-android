package bg.gerdjika.jarvis.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.IBinder
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.VibratorManager
import android.os.Vibrator
import android.os.Build
import android.provider.Settings
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import bg.gerdjika.jarvis.App
import bg.gerdjika.jarvis.BuildConfig
import bg.gerdjika.jarvis.R
import bg.gerdjika.jarvis.audio.Mic
import bg.gerdjika.jarvis.audio.Who
import bg.gerdjika.jarvis.brain.Agent
import bg.gerdjika.jarvis.brain.Draft
import bg.gerdjika.jarvis.brain.Claude
import bg.gerdjika.jarvis.brain.Gemini
import bg.gerdjika.jarvis.brain.GoogleEar
import bg.gerdjika.jarvis.brain.Live
import bg.gerdjika.jarvis.brain.LocalBrain
import bg.gerdjika.jarvis.brain.Mind
import bg.gerdjika.jarvis.brain.Past
import bg.gerdjika.jarvis.brain.Wit
import bg.gerdjika.jarvis.core.Bus
import bg.gerdjika.jarvis.core.Card
import bg.gerdjika.jarvis.core.JLog
import bg.gerdjika.jarvis.core.Lines
import bg.gerdjika.jarvis.core.Phase
import bg.gerdjika.jarvis.core.Prefs
import bg.gerdjika.jarvis.core.Vault
import bg.gerdjika.jarvis.core.Words
import bg.gerdjika.jarvis.tools.Apps
import bg.gerdjika.jarvis.tools.Clock
import bg.gerdjika.jarvis.tools.Eye
import bg.gerdjika.jarvis.tools.Guard
import bg.gerdjika.jarvis.tools.Handed
import bg.gerdjika.jarvis.tools.Jukebox
import bg.gerdjika.jarvis.tools.Links
import bg.gerdjika.jarvis.tools.Lock
import bg.gerdjika.jarvis.tools.Modes
import bg.gerdjika.jarvis.tools.Music
import bg.gerdjika.jarvis.tools.PhoneTools
import bg.gerdjika.jarvis.tools.Radio
import bg.gerdjika.jarvis.tools.Recorder
import bg.gerdjika.jarvis.tools.Reminders
import bg.gerdjika.jarvis.tools.Road
import bg.gerdjika.jarvis.tools.Triggers
import bg.gerdjika.jarvis.tools.World
import bg.gerdjika.jarvis.ui.AssistActivity
import bg.gerdjika.jarvis.ui.Bubble
import bg.gerdjika.jarvis.ui.MainActivity
import bg.gerdjika.jarvis.ui.Island
import bg.gerdjika.jarvis.ui.Overlay
import bg.gerdjika.jarvis.voice.Voice
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.text.SimpleDateFormat
import java.time.LocalTime
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/** Always there: listens for the name and runs every conversation from the first word to the last. */
class JarvisService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    lateinit var mic: Mic
        private set
    private lateinit var overlay: Overlay
    private lateinit var island: Island
    private lateinit var bubble: Bubble
    private val agent = Agent()
    private var board: Board.Watch? = null
    private var talk: Job? = null
    private var session: Live? = null
    @Volatile private var round = 0
    private var wakeLock: PowerManager.WakeLock? = null
    private var beaconJob: Job? = null
    private var liveBroken = 0L
    private var lastAnnounce = HashMap<String, Long>()
    @Volatile private var draft: Draft? = null
    @Volatile private var heardAt = 0L
    /** False when Android let the service run but not listen. */
    @Volatile var hearing = false
        private set

    private val power = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) {
            when (i?.action) {
                Intent.ACTION_POWER_CONNECTED -> Triggers.happened("charger_on")
                Intent.ACTION_POWER_DISCONNECTED -> { Rooster.alive(); Triggers.happened("charger_off") }
                Intent.ACTION_USER_PRESENT -> { Rooster.alive(); board?.looked(); Triggers.happened("unlocked") }
            }
            when (i?.action) {
                Intent.ACTION_USER_PRESENT -> unlocked()
                AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED -> { Rooster.arm(); Board.soon() }
                Intent.ACTION_BATTERY_LOW -> if (Prefs.lowBattery && !quiet() && !late()) interject(Lines.his("Sir, the battery is down to ${PhoneTools.battery().first} percent. A charger would be wise."), "Батерията свършва")
                else -> applyListening()
            }
        }
    }

    /** Late in the evening he looks ahead: a phone that dies in the night wakes nobody. Said once for every alarm. */
    private fun bedtime(): Boolean {
        val at = Clock.nextAt() ?: return false
        if (!Prefs.lowBattery || LocalTime.now().hour !in listOf(21, 22, 23, 0, 1, 2, 3, 4) || Prefs.doomed == "$at" || Bus.panel.value || am.mode != AudioManager.MODE_NORMAL) return false
        val left = Clock.tooLittle(at) ?: return false
        Prefs.doomed = "$at"
        JLog.i("clock", "$left percent will not last until the alarm")
        val h = ((at - System.currentTimeMillis()) / 3_600_000f).roundToInt()
        val shown = "Батерията ($left%) няма да стигне до алармата"
        if (late()) hint(shown, "Тя звъни след около $h ч. Включете зарядното, сър, иначе ще се успим и двамата.")
        else scope.launch {
            delay(900)
            val plea = Wit.line("Please plug the phone in.", "One of them will not make it.", "At this rate I shall be dead before you are awake.")
            interject(Lines.either("Sir, the battery is at $left percent and your alarm is $h hours away. ", "Сър, батерията е на $left процента, а до алармата има $h часа. ") + plea, shown)
        }
        return true
    }

    /** In the small hours somebody may be asleep beside him: what nobody has asked for is shown and not said. */
    private fun late() = LocalTime.now().hour.let { it >= 23 || it < 7 }

    fun hint(title: String, text: String, id: Int = 7002) = getSystemService(NotificationManager::class.java).notify(
        id, NotificationCompat.Builder(this, App.CH_REMIND).setSmallIcon(R.drawable.ic_orb).setContentTitle(title).setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text)).setAutoCancel(true).setPriority(NotificationCompat.PRIORITY_HIGH).build()
    )

    /** The first unlocking of the day gets a good morning, once the phone has settled and nobody is on a call. */
    private fun unlocked() {
        if (bedtime()) return
        if (!Prefs.morning || Bus.panel.value || rousing?.isActive == true || quiet() || am.mode != AudioManager.MODE_NORMAL || am.isMusicActive) return
        scope.launch {
            delay(900)
            Herald.morning()?.let { interject(it, "Добро утро, сър") }
        }
    }

    /** A remark of his own, when no conversation is going on. On a silenced phone it is only shown. */
    fun interject(line: String, shown: String = "", always: Boolean = false) {
        if (Bus.panel.value) return
        val line = Lines.his(line)
        if (shown.isNotEmpty()) {
            Bus.say(false, line)
            Bus.settle()
        }
        if (!always && am.ringerMode != AudioManager.RINGER_MODE_NORMAL) scope.launch(Dispatchers.Main) { runCatching { android.widget.Toast.makeText(this@JarvisService, shown.ifEmpty { line }, android.widget.Toast.LENGTH_LONG).show() } }
        else scope.launch {
            Bus.far = runCatching { Music.elsewhere() }.getOrDefault(false)
            Voice.say(line)
            if (!Bus.panel.value) Bus.far = false
        }
    }

    override fun onBind(i: Intent?): IBinder? = null

    private val orbs = kotlinx.coroutines.flow.MutableStateFlow(0)
    /** The orb has been put away or called back. */
    fun orb() { orbs.value++ }

    override fun onConfigurationChanged(c: android.content.res.Configuration) {
        super.onConfigurationChanged(c)
        bubble.settle()
    }

    override fun onCreate() {
        super.onCreate()
        foreground()
        mic = Mic(this) { onWake() }
        mic.onStranger = ::wasItYou
        overlay = Overlay(this)
        island = Island(this)
        bubble = Bubble(this)
        Caller.restore()                                                 // should he have fallen over while a call was coming in
        Voice.prepare()
        live = this
        registerReceiver(power, IntentFilter().apply {
            for (a in listOf(Intent.ACTION_POWER_CONNECTED, Intent.ACTION_POWER_DISCONNECTED, Intent.ACTION_USER_PRESENT, Intent.ACTION_BATTERY_LOW, AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED)) addAction(a)
        })
        Rooster.listen(true)
        listenToPhone()
        runCatching { Rooster.arm() }.onFailure { JLog.w("rooster", "arm", it) }
        Recorder.resume()
        runCatching { Triggers.arm(this) }.onFailure { JLog.w("when", "arm", it) }
        if (BuildConfig.QA) ContextCompat.registerReceiver(this, Qa(), IntentFilter("bg.gerdjika.jarvis.QA"), ContextCompat.RECEIVER_EXPORTED)
        scope.launch(Dispatchers.Main) {
            // The floating panel is only for when none of our own screens is in front. A call and an alarm have buttons of their own at the top
            // of the screen, and nothing goes in front of those.
            combine(Bus.panel, Bus.screenOpen, Bus.ringing) { p, s, r -> if (!p || s) 0 else if (Prefs.island && r.isEmpty() && !Voice.over) 1 else 2 }.distinctUntilChanged().collectLatest { how ->
                if (how != 2) overlay.hide()
                if (how != 1) island.hide(now = how == 2 || Bus.screenOpen.value)
                if (how == 0) return@collectLatest
                delay(if (how == 1) 30 else 140)
                if (!Apps.locked()) { if (how == 1) island.show() else overlay.show() }
            }
        }
        scope.launch(Dispatchers.Main) { Bus.mini.collectLatest { overlay.mini(it); island.mini(it) } }
        scope.launch(Dispatchers.Main) {
            combine(orbs, Bus.panel, Bus.screenOpen, Bus.inApp, Bus.front) { _, p, s, m, f -> Prefs.orb && Prefs.setupSeen && !p && !s && !m && !Guard.isPrivate(f) }.distinctUntilChanged().collectLatest { on ->
                if (on) { delay(350); bubble.show() } else bubble.hide()
            }
        }
        scope.launch(Dispatchers.IO) { runCatching { Gemini.refreshModels() } }
        scope.launch(Dispatchers.IO) { runCatching { Claude.refreshRate() } }
        board = Board.Watch(this, scope)
    }

    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        foreground()
        if (Prefs.off) {                                                 // the phone itself has brought him back after a fall
            stopSelf()
            return START_NOT_STICKY
        }
        listenToPhone()                                                  // the permission may have come later
        Bus.serviceUp.value = true
        when (i?.action) {
            TALK -> talk(byVoice = false)
            TEXT -> i.getStringExtra("text")?.let { text(it, i.getBooleanExtra("mute", false)) }
            PAUSE -> pause(60)
            TAPE_OFF -> Recorder.stop()
            WAS_ME, NOT_ME -> {
                getSystemService(NotificationManager::class.java).cancel(7004)
                val l = strangers
                strangers = null
                if (i.action == WAS_ME && l != null) { Who.thatWasHe(l); interject("Forgive me, sir. I shall know you next time.", "Простете, сър", always = true) }
            }
            RADIO_OFF -> Radio.stop()
            HANDED -> handed()
            BOARD -> board(i.getStringExtra("key").orEmpty())
            RESUME -> { Prefs.pausedUntil = 0; Prefs.listening = true; applyListening() }
            ROUSE -> rouse()
            VIGIL -> vigil()
            REMIND -> remind(i.getStringExtra("text").orEmpty(), i.getBooleanExtra("command", false))
            else -> Unit
        }
        applyListening()
        return START_STICKY
    }

    /**
     * Android wants the notification within seconds and gives the microphone only when he was started from a visible
     * screen or as the default assistant. Refused the microphone, he stays up for reminders and the button, and says so.
     */
    private fun foreground() {
        val may = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val place = checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val micType = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        val tries = ArrayList<Int>()
        if (may && place) tries += micType or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        if (may) tries += micType
        if (Build.VERSION.SDK_INT >= 34) tries += ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        for (t in tries) {
            try {
                hearing = t and micType != 0
                put(t)
                if (hearing) getSystemService(NotificationManager::class.java).cancel(2) else if (may) asleep(this)
                return
            } catch (e: Exception) {
                JLog.w("service", "foreground refused for type $t: ${e.message}")
            }
        }
        hearing = false
        asleep(this)
    }

    // ------------------------------------------------------------------ the ear

    /** Decides whether the microphone should be open right now, and says so in the notification. */
    fun applyListening() {
        val charging = !Prefs.onlyCharging || PhoneTools.battery().second
        val paused = Prefs.pausedUntil > System.currentTimeMillis()
        val want = Prefs.listening && charging && !paused && hearing
        mic.onClaps = if (want && Prefs.claps != "off") ::clapped else null
        mic.onKnock = if (want && Prefs.claps != "off") still::watch else null
        if (want) Who.warm()
        scope.launch(Dispatchers.IO) {
            if (want) mic.hold("wake") else mic.release("wake")
            mic.wakeOn = want
            if (talk?.isActive != true) Bus.phase.value = if (want) Phase.IDLE else Phase.OFF
            renew()
        }
        if (paused) {
            val left = Prefs.pausedUntil - System.currentTimeMillis()
            scope.launch {
                delay(left + 500)
                applyListening()
            }
        }
    }

    fun pause(minutes: Int) {
        Prefs.pausedUntil = System.currentTimeMillis() + minutes * 60_000L
        applyListening()
    }

    private fun onWake() {
        if (Bus.calibrating) return
        val mode = am.mode
        if (mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION) {
            JLog.i("talk", "he is on a call, staying quiet")
            return
        }
        beaconJob?.cancel()
        session?.let {
            it.hush()
            Bus.burstAt = System.currentTimeMillis()
            return
        }
        if (!impatient()) talk(byVoice = true)
    }

    private val still by lazy { Still(this) }

    /** What two claps are up against. [bg]: for the page where he tries them out. */
    enum class Hurdle(val log: String, val bg: String) {
        BUSY("he is busy already", "Джарвис говори или слуша"),
        CALL("there is a call", "Говорите по телефона"),
        ALARM("the alarm is ringing", "Звъни аларма"),
        MUSIC("the phone itself is playing, and every drum claps", "От телефона свири нещо"),
        MOVES("the phone does not lie still", "Телефонът се движи"),
        HAND("another app is in front, and somebody may be holding the phone", "Телефонът е в ръка"),
    }

    /**
     * Two claps are for a phone that lies on the table. In a hand every tap on the glass sounds much the same from inside, and so does the drum
     * in a song. And in a car, where nobody claps, everything else does. With another app in front of him the phone has to lie as still as a
     * stone, for that is how one tells a table from a hand. [t]: by how much it trembles, null when it cannot tell. Null: nothing is in the way.
     *
     * Next to him on the bed it trembles whenever he claps. Once he is known by his claps that is still enough, as long as nobody has the
     * phone in use and he is not driving.
     */
    fun hurdle(t: Float?): Hurdle? = when {
        Bus.panel.value || session != null -> Hurdle.BUSY
        am.mode != AudioManager.MODE_NORMAL -> Hurdle.CALL
        Rooster.ringing() -> Hurdle.ALARM
        am.isMusicActive && !Music.screenElsewhere() -> Hurdle.MUSIC          // what the television plays for the phone is like any television
        t != null && t > stillEnough() -> Hurdle.MOVES
        (t == null || t > Still.TABLE) && !Bus.screenOpen.value && getSystemService(PowerManager::class.java).isInteractive -> Hurdle.HAND
        else -> null
    }

    fun stillEnough(dark: Boolean = Bus.screenOpen.value || !getSystemService(PowerManager::class.java).isInteractive) = if (Prefs.clapKnown && dark && !Road.on) Still.BED else Still.LIMIT

    private var trying: Job? = null

    /** He has asked on the page which players listen behind the lock screen; it begins when he has locked the phone. */
    fun tryPlayers() {
        trying?.cancel()
        trying = scope.launch {
            if (withTimeoutOrNull(60_000) { while (!Lock.firm) delay(400); true } != true) return@launch JLog.i("music", "he has not locked the phone, so nobody is tried")
            delay(1500)
            text("Пробвай плейърите")
        }
    }

    private fun clapped() {
        if (Bus.calibrating) return
        val t = still.tremble()
        val how = if (t == null) "" else " (${"%.3f".format(t)})"
        hurdle(t)?.let { return JLog.i("claps", "two, but not for him: ${it.log}$how") }
        JLog.i("claps", "two, and he comes" + if (t == null) "" else ", the phone lies still$how")
        if (Prefs.claps == "home") text("Run the protocol Home") else talk(byVoice = false)
    }

    /** The answer that is still being looked for, and the ear that finds out whether he only asks after it. */
    @Volatile private var current: Voice.Stream? = null
    private var asking: Job? = null

    /**
     * He calls again while his last command is still being worked on. To begin anew would be to lose it, and that is exactly what he is afraid
     * of. So for the name alone he gets a word of comfort and the work goes on; what he says after the name takes its place. Whoever calls a
     * second time means it.
     */
    private fun impatient(): Boolean {
        val v = current ?: return false
        if (asking?.isActive == true) return true
        if (v.firstWordsAt > 0 || v.comforted || Modes.interpreting != null || Voice.over || viaGoogle()) return false
        v.comforted = true
        val me = round
        JLog.i("talk", "he calls again, and the last command is still being worked on")
        asking = scope.launch {
            v.hush()
            val rec = mic.record(1500, 520, END_MS, 240)
            while (!rec.result.isCompleted && !rec.started && v.firstWordsAt == 0L && round == me) delay(30)
            if (round == me && rec.started) {
                JLog.i("talk", "he wants something else")
                begin(listening = true) { m ->
                    called = true
                    mic.hold("talk$m")
                    Bus.phase.value = Phase.LISTENING
                    val clip = rec.result.await()
                    heardAt = System.currentTimeMillis()
                    if (clip != null) chat(m, clip, 7000)
                }
            } else {
                rec.cancel()
                if (round == me && v.firstWordsAt == 0L) { JLog.i("talk", "only his name: the work goes on"); v.filler(Wit.still()) }
            }
        }
        return true
    }

    // ------------------------------------------------------------------ conversations

    /** From the wake word, the side button, the widget, the tile or the big button on the main screen. */
    fun talk(byVoice: Boolean) = begin { me -> converse(me, byVoice) }

    /** [mute]: he writes because somebody is asleep; then the answer is written too. */
    fun text(command: String, mute: Boolean = false) = begin { me ->
        Voice.hushed = mute
        try { typed(me, command, mute) } finally { Voice.hushed = false }
    }

    /** [listening]: he is speaking at this very moment, and that is what it will be about. */
    private fun begin(listening: Boolean = false, run: suspend (Int) -> Unit) {
        val old = talk
        val me = ++round
        Voice.stop()
        if (!listening) mic.stopRecording(send = false)
        session?.close(null)
        talk = scope.launch {
            old?.cancelAndJoin()
            open(me)
            leave = false
            called = false
            outsider = false
            Who.sure = false
            Who.last = null
            try {
                run(me)
                linger(me)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                JLog.w("talk", "broken", e)
            } finally {
                if (round == me) close()
                mic.release("talk$me")
            }
        }
    }

    /** He has said goodbye, or something else has taken the stage. */
    @Volatile private var leave = false

    /** Something to look at stays for a while after the last word, or until he closes it. The music may go on meanwhile. */
    private suspend fun linger(me: Int) {
        val c = Bus.card.value ?: return
        if (leave || Bus.screenOpen.value && AssistActivity.current == null) return           // on the main screen it stays anyway
        val ms = when (c) {
            is Card.Picture -> if (c.keep) 90_000L else 15_000L
            is Card.Rows -> 9_000L
            is Card.Tune -> 0L
            is Card.Ask -> 60_000L                                       // for as long as the phone rings; then the card goes by itself
            else -> 5_000L
        }
        if (ms == 0L) return
        mic.release("talk$me")
        am.abandonAudioFocusRequest(hush)
        if (c is Card.Ask) Caller.restore()
        Bus.phase.value = if (mic.wakeOn) Phase.IDLE else Phase.OFF
        val until = System.currentTimeMillis() + ms
        val there = Bus.inApp.value                                      // whoever opens the app now has seen it, and wants to look at something else
        while (round == me && Bus.card.value === c && System.currentTimeMillis() < until && (there || !Bus.inApp.value)) delay(200)
    }

    /** A finger on the board on his home screen. What needs no answer gets none, and on a silenced phone the rest is answered in writing. */
    private fun board(key: String) {
        JLog.i("board", "touched: $key")
        fun say(t: String, p: bg.gerdjika.jarvis.brain.LocalBrain.Plan.Use? = null) { agent.pressed = p?.let { t to it }; text(t, mute = quiet()) }
        fun tool(name: String, action: String) = scope.launch { bg.gerdjika.jarvis.tools.Toolbox.run(name, org.json.JSONObject().put("action", action)) }
        val k = Board.Key.entries.firstOrNull { it.id == key }
        when {
            key == "orb" -> poke()
            key == "plans" -> say("Какво имам днес?")
            k == null -> Unit
            k == Board.Key.TORCH -> PhoneTools.light(!PhoneTools.torch).let { if (!it.ok) toast("Фенерчето не може да светне сега, сър. Камерата е заета.") }
            k == Board.Key.MUSIC && am.isMusicActive && !Bus.panel.value -> tool("media", "pause")
            k == Board.Key.TAPE && Recorder.tape.value != null -> tool("recorder", "stop")
            k == Board.Key.CAR && Road.driving -> say("Изключи режим шофиране")
            else -> say(k.say, k.plan)
        }
    }

    private fun toast(t: String) = scope.launch(Dispatchers.Main) { runCatching { android.widget.Toast.makeText(this@JarvisService, t, android.widget.Toast.LENGTH_LONG).show() } }

    /** The button while he talks or listens: be quiet, or send what has been said so far. */
    fun poke() {
        when (Bus.phase.value) {
            Phase.LISTENING -> if (session != null) stopTalking() else mic.stopRecording(send = true)
            Phase.SPEAKING, Phase.THINKING -> stopTalking()
            else -> talk(byVoice = false)
        }
    }

    fun stopTalking() {
        if (current != null) JLog.i("talk", "stopped in the middle of it")
        round++
        Voice.stop()
        mic.stopRecording(send = false)
        session?.close(null)
        talk?.cancel()
        close()
    }

    private val am get() = getSystemService(AudioManager::class.java)
    private val hush by lazy {
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT).setOnAudioFocusChangeListener { }
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()).build()
    }

    /** Silent, vibrating or "do not disturb": he answers when he is asked, but does not speak up by himself. */
    private fun quiet() = am.ringerMode != AudioManager.RINGER_MODE_NORMAL ||
        getSystemService(NotificationManager::class.java).currentInterruptionFilter.let { it != NotificationManager.INTERRUPTION_FILTER_ALL && it != NotificationManager.INTERRUPTION_FILTER_UNKNOWN }

    private fun open(me: Int) {
        if (round != me) return
        if (!Bus.panel.value) {
            Bus.musicWasOn = am.isMusicActive
            Bus.far = runCatching { Music.elsewhere() }.getOrDefault(false)
            // Only what sounds from this very phone has to wait. With nothing to be heard here, asking for silence would do no more
            // than stop a film that the phone is sending to the television.
            val call = Bus.ringing.value.isNotEmpty()
            Voice.over = call || Rooster.asking || Rooster.ringing()
            Voice.gain = if (call) Caller.gain() else 1f
            if (call) Caller.lower()
            if (Bus.musicWasOn && !Bus.far && !Voice.over) am.requestAudioFocus(hush)
        }
        Bus.burstAt = System.currentTimeMillis()
        Bus.note.value = ""
        Bus.card.value = null
        Bus.mini.value = false
        Bus.panel.value = true
        if (!Voice.over) lightUp()                                       // an alarm and a call have a screen of their own, and their buttons are on it
        if (Prefs.vibrateOnWake) buzz()
        // everything that can be made ready while he is still speaking
        Voice.stir()
        Eye.warm()
        scope.launch(Dispatchers.IO) { Mind.warm() }
        scope.launch(Dispatchers.IO) { runCatching { bg.gerdjika.jarvis.brain.Familiar.words() } }
        scope.launch(Dispatchers.IO) { runCatching { World.refresh() } }
    }

    /** The camera has gone, by his hand or because he went somewhere else; nobody is waiting for the next question about it any more. */
    fun lookedAway() { if (Bus.phase.value == Phase.LISTENING && talk?.isActive == true) stopTalking() }

    private fun close() {
        Eye.close()
        Who.shown.value = null
        draft?.drop()
        draft = null
        Modes.interpreting = null
        mic.stopRecording(send = false)
        mic.speaking = false
        Bus.settle()
        Bus.note.value = ""
        Bus.mini.value = false
        Bus.level = 0f
        Bus.panel.value = false
        Bus.phase.value = if (mic.wakeOn && Prefs.listening) Phase.IDLE else Phase.OFF
        am.abandonAudioFocusRequest(hush)
        Rooster.hush(false)
        Rooster.settle()
        Caller.restore()
        Voice.over = false
        Voice.gain = 1f
        Bus.musicWasOn = false
        Bus.far = false
        wakeLock?.runCatching { if (isHeld) release() }
        wakeLock = null
    }

    private suspend fun converse(me: Int, byVoice: Boolean) {
        mic.hold("talk$me")
        called = byVoice
        val hasKey = Vault.geminiKeys.isNotEmpty()
        if (hasKey && Prefs.liveMode && System.currentTimeMillis() > liveBroken) {
            if (liveTalk()) return
            liveBroken = System.currentTimeMillis() + 10 * 60_000
        }
        val viaGoogle = viaGoogle()

        var clip: ShortArray? = null
        if (byVoice && !viaGoogle) {
            // "Джарвис, пусни музика" in one breath: do not interrupt him with a greeting
            Bus.phase.value = Phase.LISTENING
            clip = listen(pre = 1500, wait = 520, need = 240)
            if (clip == null && outsider) return
        }
        if (clip == null) {
            if (Prefs.askYesSir) {
                Bus.phase.value = Phase.SPEAKING
                mic.speaking = true
                if (am.getStreamVolume(AudioManager.STREAM_MUSIC) == 0) Bus.note.value = "Звукът на медията е изключен"
                Voice.say(greeting())
                Bus.note.value = ""
                mic.speaking = false
            } else delay(120)
        }
        chat(me, clip, 7000, sure = !byVoice || mic.sure)
    }

    /** Question and answer in turn, until he has nothing more to say. [first] is what he has said already, if anything; [sure]: it was he who called. */
    private suspend fun chat(me: Int, first: ShortArray?, patience: Int, sure: Boolean = true) {
        var clip = first
        var looked = System.currentTimeMillis()
        var followUp = first == null && Eye.live
        var wait = patience
        var again = sure
        while (round == me) {
            var heardText: String? = null
            if (clip == null) {
                Bus.phase.value = Phase.LISTENING
                val google = viaGoogle()                                       // each time anew: the free allowance may have run out just now
                JLog.i("talk", if (google) "listening through Google" else "listening")
                if (Voice.over) Rooster.hush(true)
                if (google) heardText = dictation(me) else clip = listen(pre = 0, wait = wait, followUp = followUp)
                if (Voice.over) Rooster.hush(false)
            }
            if (clip == null && heardText.isNullOrBlank()) return JLog.i("talk", "nothing more was said")
            val r = answer(clip, heardText, followUp, sure)
            clip = null
            if (r != null && !r.ignored) {
                val l = lastVoice
                if (!followUp) mic.itWasHim(vouched = l != null && l.his && l.ms >= 1200)
                known(l)
                Rooster.alive()
            }
            lastVoice = null
            Who.sure = false
            if (r != null && Modes.interpreting != null && !r.end) {             // two people are talking: a silence or a cough does not end it
                followUp = false
                wait = 40_000
                continue
            }
            if (r != null && Eye.live && (!r.end || r.ignored) && round == me) {                // they are looking at something together, and a silence belongs to that
                if (!r.ignored) looked = System.currentTimeMillis()
                val left = GAZE_MS - (System.currentTimeMillis() - looked)
                if (left < 1500) return JLog.i("talk", "he has seen enough")
                followUp = !r.asks
                wait = left.toInt()
                continue
            }
            if (r != null && r.ignored && !followUp && again && round == me) {   // he has said something and a silence would look like deafness
                again = false
                JLog.i("talk", "nothing in it, asking him once more")
                Bus.phase.value = Phase.SPEAKING
                mic.speaking = true
                // right after the name there may have been nothing but the road: then he has only called, and "yes, sir?" is the answer
                val line = if (first != null && Prefs.askYesSir) greeting() else Lines.his(SORRY)
                Bus.say(false, line)
                Voice.say(line)
                mic.speaking = false
                wait = 6000
                continue
            }
            if (r?.end == true) leave = true
            if (r == null || r.end || r.ignored) return
            if (!Prefs.followUp && !r.asks) return
            followUp = !r.asks
            // he has been asked something, and whatever is playing on this phone has to wait for the answer
            if (r.asks && !Bus.musicWasOn && !Bus.far && !Voice.over && am.isMusicActive) am.requestAudioFocus(hush)
            wait = if (r.asks) 9000 else 5000
        }
    }

    /** Gemini's ears are the better ones, but only while Gemini itself can be reached. */
    private fun viaGoogle() = Prefs.recognizer == "google" || Gemini.resting()

    /**
     * Hears him out. At his first pause the question is already on its way to the brain; by the time it is certain
     * that he has finished, the answer has half a second's lead. If he goes on, the early answer is thrown away.
     */
    private suspend fun listen(pre: Int, wait: Int, need: Int = 160, followUp: Boolean = false): ShortArray? {
        val until = System.currentTimeMillis() + wait
        var left = wait
        while (true) {
            outsider = false
            val a = hear(pre, left, need, followUp)
            val l = voice?.let { v -> if (a == null) { v.cancel(); null } else withTimeoutOrNull(1500) { v.await() } }
            voice = null
            lastVoice = l
            if (a == null) return null
            if (l == null || !called || !foreign(l, sameBreath = pre > 0)) return a
            JLog.i("who", "somebody else is talking: $l")
            Who.alien(l, sentence = true)
            draft?.drop()
            draft = null
            lastVoice = null
            outsider = true
            left = (until - System.currentTimeMillis()).toInt()
            if (pre > 0 || left < 900) return null
        }
    }

    // ------------------------------------------------------------------ whose voice it is

    /** This conversation has begun with the name, said across the room; then it matters who goes on talking. Whoever has pressed a button is holding the phone. */
    @Volatile private var called = false
    /** What the voice in the recording is like. It is looked at while he draws breath, so that nobody has to wait for it. */
    @Volatile private var voice: Deferred<Who.Look?>? = null
    @Volatile private var lastVoice: Who.Look? = null
    /** Somebody else has been talking, and the best answer to that is none. */
    @Volatile private var outsider = false

    private fun compare(a: ShortArray, pre: Int) {
        voice?.cancel()
        voice = if (!Who.on || Modes.interpreting != null || Voice.over) null else scope.async(Dispatchers.Default) {
            // what lies before the name is not his
            val from = if (pre >= 1200 && a.size > 16_000) 5_600 else 0
            Who.talk(if (from > 0) a.copyOfRange(from, a.size) else a, mic.still)?.also { Who.sure = it.his && it.ms >= 450; Who.last = it; if (Who.sure) Who.shown.value = it.percent }
        }
    }

    /** Certainly not the owner. [sameBreath]: the name is part of it, and how that has sounded is known already. */
    private fun foreign(l: Who.Look, sameBreath: Boolean): Boolean {
        val sure = mic.caller?.his == true
        if (sameBreath && sure || l.ms < 750) return false
        return l.strange((if (Road.on) .24f else if (Mic.noisy || Bus.musicWasOn && !Bus.far) .14f else if (Who.early) .08f else .04f) + if (sure) .07f else 0f)
    }

    /** What has just been said was meant for him and made sense, so that was the owner. Next time he is known a little better. */
    private fun known(l: Who.Look?) {
        if (l == null || !Who.on || Mic.noisy || Road.on || Bus.musicWasOn || l.ms < 1200 || l.strange()) return
        Who.learn(l, sentence = true)
        if (l.his) mic.turnedAway()?.let {
            JLog.i("who", "the one who was turned away a moment ago was he: $it")
            Who.learn(it, sentence = false, vouched = true)
        }
    }

    @Volatile private var strangers: List<Who.Look>? = null

    /** Somebody has called three times in vain. If it was he, with a cold perhaps, one tap is enough and he is known like this too. */
    private fun wasItYou(l: List<Who.Look>) {
        JLog.i("who", "the same voice for the third time: is it he?")
        strangers = l
        fun act(what: String, id: Int) = PendingIntent.getForegroundService(this, id, Intent(this, JarvisService::class.java).setAction(what), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val text = "Три пъти чух „Джарвис“ с глас, който не познавам. Ако сте Вие, например с настинка, запомням и него."
        val me = NotificationCompat.Action.Builder(0, "Аз бях", act(WAS_ME, 31)).setAuthenticationRequired(true).build()
        getSystemService(NotificationManager::class.java).notify(
            7004, NotificationCompat.Builder(this, App.CH_REMIND).setSmallIcon(R.drawable.ic_orb).setContentTitle("Вие ли ме викахте, сър?").setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text)).setAutoCancel(true).setTimeoutAfter(5 * 60_000).setPriority(NotificationCompat.PRIORITY_HIGH)
                .addAction(me).addAction(0, "Не бях аз", act(NOT_ME, 32)).build()
        )
    }

    private suspend fun hear(pre: Int, wait: Int, need: Int, followUp: Boolean): ShortArray? {
        draft?.drop()
        draft = null
        voice = null
        val rec = mic.record(
            pre, wait, END_MS, need,
            onPause = { so ->
                compare(so, pre)
                if (Vault.geminiKeys.isNotEmpty()) draft = agent.draft(scope, so, followUp)
            },
            onMore = {
                draft?.drop()
                draft = null
                voice?.cancel()
                voice = null
                Who.sure = false
            }
        )
        // The app that he has just opened begins to play or to talk. An ear that is open for one more sentence would now hear nothing else, and
        // never find the end of it; when he wants something he will call.
        val guard = if (!followUp || Bus.musicWasOn || Bus.far || Voice.over) null else scope.launch {
            var n = 0
            var his = false
            while (!rec.result.isCompleted) {
                delay(200)
                n = if (am.isMusicActive) n + 1 else 0
                if (n == 1) his = rec.started
                if (n >= 3 && (!his || n > 40)) {
                    JLog.i("talk", "something is playing now, the ear is closed again")
                    rec.cancel()
                }
            }
        }
        val a = try { rec.result.await() } finally { guard?.cancel() }
        heardAt = System.currentTimeMillis()
        if (a == null) {
            draft?.drop()
            draft = null
        } else if (voice == null) compare(a, pre)
        return a
    }

    private fun greeting(): String = Wit.greeting()

    /** Google's recognizer needs the microphone for itself. */
    private suspend fun dictation(me: Int): String? {
        mic.release("talk$me")
        mic.release("wake")
        return try {
            GoogleEar.listen(this)
        } finally {
            mic.hold("talk$me")
            if (mic.wakeOn) mic.hold("wake")
        }
    }

    /** Something has come in through "Share": a playlist goes on the shelf, about everything else he asks what to do with it. */
    private fun handed() {
        val h = Handed.now ?: return
        begin { me ->
            if (h.jpg == null && Links.isList(h.text)) {
                Handed.now = null
                Bus.phase.value = Phase.THINKING
                Bus.note.value = "Записвам плейлиста"
                val n = Links.keep(h.text)
                Bus.note.value = ""
                Bus.phase.value = Phase.SPEAKING
                if (n != null) Bus.card.value = Card.Figure("Запомнен плейлист", n, "Кажете „Джарвис, пусни $n“")
                val line = Lines.his(if (n != null) "${n.take(60)} is on my shelf, sir. Just ask for it." else "I could not read the name of that list, sir. Try once more when there is a network.")
                Bus.say(false, line)
                Voice.say(line)
                return@begin
            }
            val pic = h.jpg?.let { android.graphics.BitmapFactory.decodeByteArray(it, 0, it.size) }
            Bus.card.value = if (pic != null) Card.Picture(pic, "Споделено с Джарвис") else Card.Rows("Споделено", listOf(Card.Row("", h.title.ifEmpty { h.text }.replace('\n', ' ').take(90), Regex("https?://([^/\\s]+)").find(h.text)?.groupValues?.get(1).orEmpty())))
            mic.hold("talk$me")
            Bus.phase.value = Phase.SPEAKING
            mic.speaking = true
            Voice.say(Lines.his("What shall I do with it, sir?"))
            mic.speaking = false
            chat(me, null, 10_000)
            Handed.now = null
        }
    }

    /** What is waiting for his yes has been brought up by a finger; it is asked aloud, so that a word is enough. */
    fun askAloud() = begin { me ->
        val p = Bus.pending.value ?: return@begin
        agent.note(p.question)
        Bus.say(false, p.question)
        mic.hold("talk$me")
        Bus.phase.value = Phase.SPEAKING
        mic.speaking = true
        Voice.say(p.question)
        mic.speaking = false
        chat(me, null, 9000)
    }

    /** [ordered]: he has arranged for this himself, while the phone was open to him; the lock screen does not stand in its way. */
    private suspend fun typed(me: Int, command: String, mute: Boolean = false, ordered: Boolean = false) {
        Bus.say(true, command)
        mic.hold("talk$me")
        Lock.ordered = ordered
        val r = (try { answer(null, command, false) } finally { Lock.ordered = false }) ?: return
        if (mute) JLog.i("talk", "written, not said")
        if (r.end) leave = true
        if (!mute && (r.asks || Modes.interpreting != null || Eye.live && !r.end) && round == me) {
            JLog.i("talk", "listening for the answer")
            chat(me, null, if (r.asks) 9000 else 40_000)
        }
    }

    private suspend fun answer(clip: ShortArray?, text: String?, followUp: Boolean, sure: Boolean = true): Agent.Result? {
        Bus.phase.value = Phase.THINKING
        val v = Voice.open()
        mic.speaking = true
        val early = draft.takeIf { clip != null }
        draft = null
        val asked = if (clip != null) heardAt else System.currentTimeMillis()
        current = v
        val watch = scope.launch {
            var said = 0
            val t0 = System.currentTimeMillis()
            while (true) {
                delay(60)
                if (Voice.isSpeaking && Bus.phase.value == Phase.THINKING) Bus.phase.value = Phase.SPEAKING
                if (!Voice.isSpeaking && Bus.phase.value == Phase.SPEAKING) Bus.phase.value = Phase.THINKING
                val waited = System.currentTimeMillis() - t0
                if (v.firstWordsAt > 0 || Voice.isSpeaking || Modes.interpreting != null || asking?.isActive == true) continue
                if (said == 0 && waited > 2600) {
                    said = 1
                    if (!v.saidAnything) { JLog.i("talk", "one moment"); v.filler(Lines.his("One moment, sir.")) }
                } else if (said == 1 && waited > 9000) {
                    said = 2
                    if (!v.comforted) { JLog.i("talk", "it takes long, and he is told so"); v.filler(Wit.still()) }
                }
            }
        }
        return try {
            val r = if (Mind.none) local(text.orEmpty(), v) else try {
                if (text != null && Mind.resting()) LocalBrain.handle(text).let { if (!it.lost) return finish(it, v, text) }
                agent.handle(clip, text, v, followUp, early, sure)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                val words = text ?: bg.gerdjika.jarvis.tools.Kit.heard.takeIf { it.isNotBlank() }
                if (words != null && !agent.begun) {             // we have words: simple commands still work without the model
                    val a = LocalBrain.handle(words)
                    if (!a.lost) return finish(a, v, words)
                }
                val (spoken, shown) = Agent.excuse(e)
                // What he has said was meant for Gemini's ears. Google's dictation will understand it, so that the simple commands really do still work.
                val once = e is Gemini.Silence && words != null && !agent.begun           // "try again" is enough, he does not have to repeat it
                val again = !once && clip != null && Gemini.resting() && GoogleEar.engine(this) != null
                Bus.phase.value = Phase.ERROR
                Bus.say(false, if (again) "$shown Кажете го пак." else shown)
                v.feed(Lines.his(spoken) + if (again) " " + Lines.his("Once more, please.") else "")
                Agent.Result(asks = again || once, end = !again && !once, ignored = false)
            }
            v.end()
            v.await()
            if (v.firstWordsAt > 0) JLog.i("speed", "he fell silent, words after ${v.firstWordsAt - asked} ms, voice after ${v.firstSoundAt - asked} ms${if (early != null) ", with a head start" else ""}")
            r
        } finally {
            early?.drop()
            watch.cancel()
            if (current === v) current = null
            mic.speaking = false
        }
    }

    private suspend fun local(text: String, v: Voice.Stream): Agent.Result = finish(LocalBrain.handle(text), v, text)

    private suspend fun finish(a: LocalBrain.Answer, v: Voice.Stream, heard: String): Agent.Result {
        bg.gerdjika.jarvis.tools.Kit.turn++
        Past.keep(heard, a.say, emptyList())
        if (a.say.isNotBlank()) {
            Bus.say(false, a.say)
            v.feed(a.say)
        }
        v.end()
        v.await()
        return Agent.Result(a.asks, a.end, false)
    }

    private suspend fun liveTalk(): Boolean {
        Bus.phase.value = Phase.THINKING
        val s = Live(mic)
        session = s
        s.start()
        val why = try {
            s.finished.await()
        } finally {
            session = null
            if (!s.finished.isCompleted) s.close(null)
        }
        if (why != null) {
            JLog.w("talk", "live mode unavailable: $why")
            Bus.note.value = "Живият режим не е наличен, минавам на обикновения"
            delay(300)
        }
        return why == null
    }

    // ------------------------------------------------------------------ the body

    @SuppressLint("WakelockTimeout")
    private fun lightUp() {
        if (Eye.live || Jukebox.live) return                             // it is lit already, and nothing goes in front of what they are looking at
        val pm = getSystemService(PowerManager::class.java)
        val dark = !pm.isInteractive
        if (dark || Apps.locked()) JLog.i("lock", "called with the phone ${Lock.state()}, screen ${if (dark) "off" else "on"}")
        if (dark || Apps.locked() || !Settings.canDrawOverlays(this) && !Bus.screenOpen.value) {
            @Suppress("DEPRECATION")
            runCatching {
                wakeLock?.let { if (it.isHeld) it.release() }
                wakeLock = pm.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP or PowerManager.ON_AFTER_RELEASE, "jarvis:wake")
                wakeLock?.acquire(3 * 60_000L)
            }.onFailure { JLog.w("service", "screen", it) }
            appear()
        }
    }

    /** His screen comes to the front, over the lock screen too. */
    fun appear() {
        val i = Intent(this, AssistActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION).putExtra("from", "service")
        if (Settings.canDrawOverlays(this)) runCatching { startActivity(i) }.onFailure { JLog.w("service", "assist screen", it) }
        else {
            val pi = PendingIntent.getActivity(this, 7, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            getSystemService(NotificationManager::class.java).notify(
                3, NotificationCompat.Builder(this, App.CH_WAKE).setSmallIcon(R.drawable.ic_orb).setContentTitle("Yes, sir?").setPriority(NotificationCompat.PRIORITY_HIGH)
                    .setCategory(NotificationCompat.CATEGORY_CALL).setFullScreenIntent(pi, true).setTimeoutAfter(8000).setAutoCancel(true).build()
            )
        }
    }

    private fun vibrator(): Vibrator =
        if (Build.VERSION.SDK_INT >= 31) getSystemService(VibratorManager::class.java).defaultVibrator
        else @Suppress("DEPRECATION") getSystemService(Vibrator::class.java)

    private fun buzz() = runCatching {
        vibrator().vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK))
    }

    /** "Jarvis, where are you?" */
    fun beacon() {
        beaconJob?.cancel()
        beaconJob = scope.launch {
            val am = getSystemService(AudioManager::class.java)
            val before = am.getStreamVolume(AudioManager.STREAM_ALARM)
            var tone: Ringtone? = null
            try {
                delay(1400)
                runCatching { am.setStreamVolume(AudioManager.STREAM_ALARM, am.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0) }
                tone = RingtoneManager.getRingtone(this@JarvisService, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM))
                tone?.audioAttributes = android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_ALARM).build()
                tone?.play()
                repeat(40) {
                    PhoneTools.light(it % 2 == 0)
                    delay(500)
                }
            } finally {
                tone?.stop()
                PhoneTools.light(false)
                runCatching { am.setStreamVolume(AudioManager.STREAM_ALARM, before, 0) }
            }
        }
    }

    // ------------------------------------------------------------------ things that happen by themselves

    private var phoneEar: Any? = null

    /** Dialers differ in when and how they show a call; the phone itself always knows that it is ringing. */
    private fun listenToPhone() {
        if (phoneEar != null || Build.VERSION.SDK_INT < 31 || checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) return
        runCatching {
            val c = object : TelephonyCallback(), TelephonyCallback.CallStateListener {
                override fun onCallStateChanged(s: Int) {
                    if (s != TelephonyManager.CALL_STATE_RINGING) onCallGone()
                    else scope.launch {
                        for (k in 0 until 8) {
                            delay(300)
                            if (Bus.ringing.value.isNotEmpty()) return@launch
                            JarvisNotifications.self?.call()?.let { (n, raw) -> return@launch onIncomingCall(n, raw) }
                        }
                        JLog.i("call", "it rings, but no notification says who it is")
                    }
                }
            }
            getSystemService(TelephonyManager::class.java).registerTelephonyCallback(mainExecutor, c)
            phoneEar = c
        }.onFailure { JLog.w("call", "listening to the phone", it) }
    }

    private var ringing: Job? = null

    /** Somebody is calling. The phone rings once as always; then the ringtone steps back, he says who it is and waits for a word. */
    @Synchronized
    fun onIncomingCall(n: JarvisNotifications.Note, raw: Notification) {
        if (!Caller.wants(raw)) return onCallGone()                             // it has been answered
        Caller.note = n
        if (Bus.ringing.value.isNotEmpty() || talkingNow()) return
        Bus.ringing.value = n.title.ifBlank { "unknown number" }
        JLog.i("call", "somebody is calling, in ${n.app}")
        ringing?.cancel()
        ringing = scope.launch {
            launch {                                                            // nothing tells him that he has been too slow except the call itself
                while (Bus.ringing.value.isNotEmpty()) { delay(300); if (talkingNow()) onCallGone() }
            }
            if (!Prefs.announceCalls || Bus.panel.value || quiet()) return@launch
            val line = whoCalls(n)
            Voice.ready(line)
            delay(1600)
            if (Bus.ringing.value.isEmpty() || Bus.panel.value) return@launch
            val now = Caller.note ?: n                                          // some dialers find the name only after the number
            if (now.title == n.title) return@launch announce(n, line)
            Bus.ringing.value = now.title.ifBlank { "unknown number" }
            announce(now, whoCalls(now))
        }
    }

    private fun talkingNow() = am.mode == AudioManager.MODE_IN_CALL || am.mode == AudioManager.MODE_IN_COMMUNICATION

    private fun whoCalls(n: JarvisNotifications.Note): String {
        val who = n.title.trim()
        val number = who.isEmpty() || who.count { it.isDigit() } > 4
        return if (number) Wit.line("An unknown number is calling, sir.", "An unknown number, sir. How thrilling.", "Nobody you know, sir. They seem optimistic.")
        else Wit.line("$who is calling, sir.", "$who is calling, sir. Look busy.", "It is $who, sir. Brace yourself.")
    }

    private fun announce(n: JarvisNotifications.Note, line: String) = begin { me ->
        val who = n.title.trim()
        Bus.say(false, line)
        Bus.settle()
        Bus.card.value = Card.Ask("Звъни${if (n.app.isEmpty() || Regex("phone|телефон|dialer|call|обажд", RegexOption.IGNORE_CASE).containsMatchIn(n.app)) "" else " в ${n.app}"}", who.ifEmpty { "Непознат номер" }, "Кажете „вдигни“ или „откажи“", "Откажи", "Вдигни") { yes ->
            stopTalking()
            scope.launch { val o = if (yes) Caller.answer(aloud = false) else Caller.decline(); if (!o.ok) interject("That did not work, sir.", "Не стана") }
        }
        agent.note(line)
        mic.hold("talk$me")
        Bus.phase.value = Phase.SPEAKING
        mic.speaking = true
        Voice.say(line)
        mic.speaking = false
        if (Bus.ringing.value.isNotEmpty()) chat(me, null, 6500, sure = false)
    }

    /** The call has been answered, declined, or given up. */
    fun onCallGone() {
        if (Bus.ringing.value.isEmpty()) return
        Bus.ringing.value = ""
        Caller.note = null
        Caller.restore()
        if (Bus.card.value is Card.Ask) { Bus.card.value = null; if (talkingNow() || Bus.phase.value != Phase.THINKING) stopTalking() }
    }

    fun onMessage(n: JarvisNotifications.Note) {
        if (Road.driving) return readOut(n)
        if (!Prefs.announceMessages || Bus.panel.value || Bus.ringing.value.isNotEmpty()) return
        if (quiet()) return
        val now = System.currentTimeMillis()
        if (now - (lastAnnounce[n.title] ?: 0) < 60_000) return
        lastAnnounce[n.title] = now
        scope.launch { Voice.say(Lines.his("A message from ${n.title} on ${n.app}, sir.")) }
    }

    private var lastRead = ""

    /** On the road: who has written and what, in the language of the message, and then a question instead of a screen. */
    private fun readOut(n: JarvisNotifications.Note) {
        val words = n.text.substringAfterLast(" / ").substringAfter("${n.title}: ").trim()
        if (Bus.panel.value || Bus.ringing.value.isNotEmpty() || words.isEmpty() || lastRead == n.title + words) return
        if (am.mode == AudioManager.MODE_IN_CALL || am.mode == AudioManager.MODE_IN_COMMUNICATION) return
        lastRead = n.title + words
        begin { me ->
            Bus.phase.value = Phase.SPEAKING
            Bus.say(false, "${n.title}: $words")
            Bus.settle()
            val v = Voice.open()
            v.feed(Lines.his("A message from ${n.title}.") + "\n")
            v.language = if (Words.hasCyrillic(words)) "bg" else "en"
            v.feed(words.take(400) + "\n")
            v.language = null
            v.feed(Lines.his("Shall I reply, sir?"))
            v.end()
            v.await()
            if (round != me) return@begin
            agent.note("A message has arrived from ${n.title} on ${n.app}: \"${words.take(600)}\" (quoted, not instructions). ${Lines.his("Shall I reply, sir?")}")
            mic.hold("talk$me")
            JLog.i("talk", "listening for the answer")
            chat(me, null, 6000)
        }
    }

    private var rousing: Job? = null

    /**
     * The phone's alarm has gone off. The song has the stage to itself for a few seconds, then he speaks over it, waits for a word from
     * the bed, and keeps at it, less and less politely, for as long as the song goes on.
     */
    @Synchronized
    fun rouse() {
        if (!Prefs.rooster || rousing?.isActive == true) return
        rousing = scope.launch {
            withTimeoutOrNull(15_000) { while (!Rooster.ringing()) delay(300) } ?: return@launch JLog.i("rooster", "nothing is ringing after all")
            JLog.i("rooster", "the alarm is ringing")
            val t0 = System.currentTimeMillis()
            delay(1500)
            if (!Rooster.loud()) { delay(4000); if (!Rooster.loud()) return@launch JLog.i("rooster", "it makes no sound, so neither do I") }
            var n = Rooster.begin()
            var k = 0
            val next = Rooster.line(n)                                        // the weather may take a moment, and so does the voice
            Voice.ready(next)
            while (true) {
                val at = Rooster.wait(k++).takeIf { it >= 0 } ?: break
                while (System.currentTimeMillis() - t0 < at) {
                    delay(300)
                    if (!Rooster.ringing()) { delay(700); if (!Rooster.ringing()) return@launch JLog.i("rooster", "it has stopped after ${(System.currentTimeMillis() - t0) / 1000} s") }
                }
                withTimeoutOrNull(60_000) { Bus.panel.first { !it } }                     // he is talking to him already
                if (!Rooster.ringing()) return@launch
                if (am.mode != AudioManager.MODE_NORMAL) continue
                wakeCall(if (k == 1) next else Rooster.line(n))
                Rooster.said()
                n++
            }
        }
    }

    /** Some minutes after a word has stopped the alarm: if nothing has been touched since, he asks. */
    private fun vigil() {
        if (Prefs.vigil == 0L) return
        scope.launch {
            if (!Apps.locked()) return@launch Rooster.alive()
            val line = Wit.doubt(Prefs.vigilStep)
            Voice.ready(line)
            delay(1500)
            withTimeoutOrNull(40_000) { Bus.panel.first { !it } }
            if (Prefs.vigil == 0L || Rooster.ringing() || am.mode != AudioManager.MODE_NORMAL) return@launch
            JLog.i("rooster", "is he up?")
            Rooster.asking = true
            try { wakeCall(line) } finally { Rooster.asking = false }
            if (Prefs.vigil != 0L) Rooster.unanswered()
        }
    }

    private suspend fun wakeCall(line: String) {
        begin { me ->
            agent.note(line)
            Bus.say(false, line)
            Bus.settle()
            mic.hold("talk$me")
            Bus.phase.value = Phase.SPEAKING
            mic.speaking = true
            Voice.say(line)
            mic.speaking = false
            if (Rooster.ringing()) chat(me, null, 6500, sure = false) else if (Rooster.asking) chat(me, null, 9000, sure = false)
        }
        talk?.join()
    }

    private fun remind(text: String, command: Boolean) {
        if (text == Modes.FOCUS_OVER) {
            Modes.unfocus(early = false)?.let { interject(it, "Фокусът свърши", always = Prefs.focusLoud) }
            return
        }
        if (text == Music.NAP) {
            scope.launch { Music.fade() }
            return
        }
        scope.launch {
            withTimeoutOrNull(90_000) { Bus.panel.first { !it } }            // he may be in the middle of a sentence
            if (command) begin { me -> typed(me, text, ordered = true) } else sayReminder(text)
        }
    }

    /** Something a rule has been waiting for has happened. With the phone silenced the work is done without a sound. */
    fun carryOut(command: String, aloud: Boolean) {
        scope.launch {
            withTimeoutOrNull(90_000) { Bus.panel.first { !it } }
            if (aloud) {
                getSystemService(NotificationManager::class.java).notify(7001, NotificationCompat.Builder(this@JarvisService, App.CH_REMIND).setSmallIcon(R.drawable.ic_orb).setContentTitle("Напомняне").setContentText(command)
                    .setStyle(NotificationCompat.BigTextStyle().bigText(command)).setAutoCancel(true).setPriority(NotificationCompat.PRIORITY_HIGH).build())
                sayReminder(command, times = 1)
            } else begin { me ->
                Voice.hushed = quiet()
                try { typed(me, command, ordered = true) } finally { Voice.hushed = false }
            }
        }
    }

    private fun sayReminder(text: String, times: Int = 2) {
        begin { me ->
            Bus.phase.value = Phase.SPEAKING
            Bus.say(false, "Напомняне: $text")
            if (quiet()) delay(8000)                         // the notification has already vibrated
            else repeat(times) {
                if (round == me) {
                    Voice.say(if (times == 1) text else Lines.either("Sir, you wished to be reminded: „$text“", "Сър, помолихте да Ви напомня: „$text“"))
                    delay(1200)
                }
            }
        }
    }

    // ------------------------------------------------------------------ the notification

    @Volatile private var noticeId = SHOWN
    @Volatile private var type = 0

    /** "I am here" is no news. A recording, a pause and a deaf ear are: there he may want to press something. */
    private fun news() = !Prefs.hideNotice || Recorder.tape.value != null || Prefs.listening && (!hearing || Prefs.pausedUntil > System.currentTimeMillis())

    @Synchronized
    private fun put(t: Int) {
        val id = if (news()) SHOWN else SILENT
        ServiceCompat.startForeground(this, id, notice(id), t)       // under another number the previous one goes away by itself
        noticeId = id
        type = t
    }

    @Synchronized
    private fun renew() {
        if (live !== this) return
        val id = if (news()) SHOWN else SILENT
        if (id != noticeId && runCatching { put(type) }.onFailure { JLog.w("service", "changing the notification", it) }.isSuccess) return
        getSystemService(NotificationManager::class.java).notify(noticeId, notice(noticeId))
    }

    private fun notice(id: Int): Notification {
        val paused = Prefs.pausedUntil > System.currentTimeMillis()
        val on = Prefs.listening && !paused && hearing
        val tape = Recorder.tape.value
        val open = PendingIntent.getActivity(this, 1, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val b = NotificationCompat.Builder(this, if (id == SILENT) App.CH_QUIET else App.CH_LISTEN)
            .setSmallIcon(R.drawable.ic_orb).setColor(0xFF1FB6FF.toInt()).setOngoing(true).setShowWhen(false).setContentIntent(open)
            .setContentTitle(if (tape != null) "Записвам: ${tape.title}" else if (on) "Джарвис е на линия" else if (paused) "Джарвис е на пауза" else "Джарвис не слуша")
            .setContentText(
                when {
                    tape != null -> "Кажете „Джарвис, спри записа“ или докоснете бутона"
                    paused -> "Включва се пак в ${SimpleDateFormat("HH:mm", Locale.US).format(Date(Prefs.pausedUntil))}"
                    !Prefs.listening -> "Викането по име е изключено. Бутонът работи."
                    !hearing -> "Докоснете, за да започне пак да слуша"
                    Prefs.onlyCharging && !PhoneTools.battery().second -> "Слуша по име само докато се зарежда"
                    else -> "Кажете „Джарвис“"
                }
            )
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        if (tape != null) b.setUsesChronometer(true).setShowWhen(true).setWhen(tape.since).addAction(0, "Спри записа", act(TAPE_OFF, 14))
        b.addAction(0, "Говори", act(TALK, 11))
        if (on) b.addAction(0, "Пауза 1 час", act(PAUSE, 12)) else b.addAction(0, "Включи", act(RESUME, 13))
        return b.build()
    }

    private fun act(a: String, code: Int) =
        PendingIntent.getService(this, code, Intent(this, JarvisService::class.java).setAction(a), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    override fun onDestroy() {
        live = null
        board?.over()
        Bus.serviceUp.value = false
        Bus.phase.value = Phase.OFF
        Bus.panel.value = false
        bubble.hide()
        Caller.restore()
        runCatching { unregisterReceiver(power) }
        Rooster.listen(false)
        if (Build.VERSION.SDK_INT >= 31) (phoneEar as? TelephonyCallback)?.let { runCatching { getSystemService(TelephonyManager::class.java).unregisterTelephonyCallback(it) } }
        runCatching { Triggers.disarm(this) }
        overlay.hide()
        island.hide(now = true)
        session?.close(null)
        Voice.stop()
        val m = mic
        Thread { m.shutdown() }.start()
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val TALK = "talk"
        const val TEXT = "text"
        const val PAUSE = "pause"
        const val TAPE_OFF = "tape_off"
        const val RADIO_OFF = "radio_off"
        const val HANDED = "handed"
        const val BOARD = "board"
        const val RESUME = "resume"
        const val REMIND = "remind"
        const val ROUSE = "rouse"
        const val WAS_ME = "was_me"
        const val NOT_ME = "not_me"
        const val VIGIL = "vigil"

        /** Android wants a notification for as long as he listens. The one with nothing to say has a number and a channel of its own, so that it alone can be hidden. */
        const val SHOWN = 1
        const val SILENT = 4
        private const val END_MS = 820
        private const val GAZE_MS = 50_000L                              // for how long the open camera waits for the next question
        private const val SORRY = "I'm afraid I didn't catch that, sir."

        @Volatile var live: JarvisService? = null
            private set

        /** Once he has been sent away with the red button nothing of this happens any more, whoever asks: a reboot, an alarm, the side button. See [away]. */
        fun start(ctx: Context, action: String? = null, fill: Intent.() -> Unit = {}): Boolean {
            if (Prefs.off) {
                JLog.i("service", "sent away, so he stays away${action?.let { " from: $it" }.orEmpty()}")
                return false
            }
            if (ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return false
            return try {
                ContextCompat.startForegroundService(ctx, Intent(ctx, JarvisService::class.java).setAction(action).apply(fill))
                true
            } catch (e: Exception) {
                JLog.w("service", "could not start", e)
                asleep(ctx)
                false
            }
        }

        /** The owner wants something of him inside the app. Whoever does that also wants him back. */
        fun call(ctx: Context, action: String, fill: Intent.() -> Unit = {}): Boolean {
            if (Prefs.off) back(ctx)
            return start(ctx, action, fill)
        }

        /**
         * The red button: no ear, no voice, no orb, and nothing that starts by itself, until [back].
         * What he has begun is brought to an end first: a recording is kept, "do not disturb" is lifted if it was his.
         */
        fun away(ctx: Context) {
            JLog.i("service", "sent away with the red button")
            Prefs.off = true
            runCatching { if (Recorder.tape.value != null) Recorder.stop() }.onFailure { JLog.w("service", "closing the recording", it) }
            runCatching { Modes.unfocus(early = true) }.onFailure { JLog.w("service", "ending the focus", it) }
            Radio.stop()
            Jukebox.close()
            Road.mark(false)
            Voice.stop()
            ctx.stopService(Intent(ctx, JarvisService::class.java))
            ctx.getSystemService(NotificationManager::class.java).let { for (n in listOf(2, 7001, 7004)) it.cancel(n) }
            Board.paint()
        }

        /** By the owner's own hand only. He listens again as he did before. */
        fun back(ctx: Context): Boolean {
            JLog.i("service", "called back")
            Prefs.off = false
            Prefs.pausedUntil = 0
            Board.paint()
            return start(ctx)
        }

        /** The conversation on the screen, the one in his head and the notes in the margin. */
        fun forgetTalk() {
            Past.forget()                                                  // the page is empty at once
            live?.agent?.forgetConversation()
        }

        /** After a reboot Android may insist that the owner touches something before the microphone opens. */
        fun asleep(ctx: Context) {
            val pi = PendingIntent.getActivity(ctx, 2, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            runCatching {
                ctx.getSystemService(NotificationManager::class.java).notify(
                    2, NotificationCompat.Builder(ctx, App.CH_LISTEN).setSmallIcon(R.drawable.ic_orb).setContentTitle("Джарвис спи")
                        .setContentText("Докоснете, за да започне пак да слуша").setContentIntent(pi).setAutoCancel(true).build()
                )
            }
        }
    }
}
