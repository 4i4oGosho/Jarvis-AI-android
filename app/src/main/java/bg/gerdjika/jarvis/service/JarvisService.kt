package bg.gerdjika.jarvis.service

import android.Manifest
import android.annotation.SuppressLint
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
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import bg.gerdjika.jarvis.App
import bg.gerdjika.jarvis.BuildConfig
import bg.gerdjika.jarvis.R
import bg.gerdjika.jarvis.audio.Mic
import bg.gerdjika.jarvis.brain.Agent
import bg.gerdjika.jarvis.brain.Gemini
import bg.gerdjika.jarvis.brain.GoogleEar
import bg.gerdjika.jarvis.brain.Live
import bg.gerdjika.jarvis.brain.LocalBrain
import bg.gerdjika.jarvis.core.Bus
import bg.gerdjika.jarvis.core.JLog
import bg.gerdjika.jarvis.core.Phase
import bg.gerdjika.jarvis.core.Prefs
import bg.gerdjika.jarvis.core.Vault
import bg.gerdjika.jarvis.core.Words
import bg.gerdjika.jarvis.tools.Apps
import bg.gerdjika.jarvis.tools.PhoneTools
import bg.gerdjika.jarvis.tools.Reminders
import bg.gerdjika.jarvis.ui.AssistActivity
import bg.gerdjika.jarvis.ui.MainActivity
import bg.gerdjika.jarvis.ui.Overlay
import bg.gerdjika.jarvis.voice.Voice
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Always there: listens for the name and runs every conversation from the first word to the last. */
class JarvisService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    lateinit var mic: Mic
        private set
    private lateinit var overlay: Overlay
    private val agent = Agent()
    private var talk: Job? = null
    private var session: Live? = null
    @Volatile private var round = 0
    private var wakeLock: PowerManager.WakeLock? = null
    private var beaconJob: Job? = null
    private var liveBroken = 0L
    private var lastAnnounce = HashMap<String, Long>()
    /** False when Android let the service run but not listen. */
    @Volatile var hearing = false
        private set

    private val power = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) = applyListening()
    }

    override fun onBind(i: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        foreground()
        mic = Mic(this) { onWake() }
        overlay = Overlay(this)
        Voice.prepare()
        live = this
        registerReceiver(power, IntentFilter().apply { addAction(Intent.ACTION_POWER_CONNECTED); addAction(Intent.ACTION_POWER_DISCONNECTED) })
        if (BuildConfig.QA) ContextCompat.registerReceiver(this, Qa(), IntentFilter("bg.gerdjika.jarvis.QA"), ContextCompat.RECEIVER_EXPORTED)
        scope.launch(Dispatchers.Main) {
            // the floating panel is only for when none of our own screens is in front
            combine(Bus.panel, Bus.screenOpen) { p, s -> p && !s }.distinctUntilChanged().collectLatest { float ->
                if (float) {
                    delay(140)
                    if (!Apps.locked()) overlay.show()
                } else overlay.hide()
            }
        }
        scope.launch(Dispatchers.Main) { Bus.mini.collectLatest { overlay.mini(it) } }
        scope.launch(Dispatchers.IO) { runCatching { Gemini.refreshModels() } }
    }

    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        foreground()
        Bus.serviceUp.value = true
        when (i?.action) {
            TALK -> talk(byVoice = false)
            TEXT -> i.getStringExtra("text")?.let { text(it) }
            PAUSE -> pause(60)
            RESUME -> { Prefs.pausedUntil = 0; Prefs.listening = true; applyListening() }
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
                ServiceCompat.startForeground(this, 1, notice(), t)
                hearing = t and micType != 0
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
        scope.launch(Dispatchers.IO) {
            if (want) mic.hold("wake") else mic.release("wake")
            mic.wakeOn = want
            if (talk?.isActive != true) Bus.phase.value = if (want) Phase.IDLE else Phase.OFF
            getSystemService(NotificationManager::class.java).notify(1, notice())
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
        if (mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION) return
        beaconJob?.cancel()
        session?.let {
            it.hush()
            Bus.burstAt = System.currentTimeMillis()
            return
        }
        talk(byVoice = true)
    }

    // ------------------------------------------------------------------ conversations

    /** From the wake word, the side button, the widget, the tile or the big button on the main screen. */
    fun talk(byVoice: Boolean) = begin { me -> converse(me, byVoice) }

    fun text(command: String) = begin { me -> typed(me, command) }

    private fun begin(run: suspend (Int) -> Unit) {
        val old = talk
        val me = ++round
        Voice.stop()
        mic.stopRecording(send = false)
        session?.close(null)
        talk = scope.launch {
            old?.cancelAndJoin()
            open(me)
            try {
                run(me)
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

    /** The button while he talks or listens: be quiet, or send what has been said so far. */
    fun poke() {
        when (Bus.phase.value) {
            Phase.LISTENING -> if (session != null) stopTalking() else mic.stopRecording(send = true)
            Phase.SPEAKING, Phase.THINKING -> stopTalking()
            else -> talk(byVoice = false)
        }
    }

    fun stopTalking() {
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
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()).build()
    }

    /** Silent, vibrating or "do not disturb": he answers when he is asked, but does not speak up by himself. */
    private fun quiet() = am.ringerMode != AudioManager.RINGER_MODE_NORMAL ||
        getSystemService(NotificationManager::class.java).currentInterruptionFilter.let { it != NotificationManager.INTERRUPTION_FILTER_ALL && it != NotificationManager.INTERRUPTION_FILTER_UNKNOWN }

    private fun open(me: Int) {
        if (round != me) return
        if (!Bus.panel.value) {
            Bus.musicWasOn = am.isMusicActive
            am.requestAudioFocus(hush)                       // music and videos wait until the conversation is over
        }
        Bus.burstAt = System.currentTimeMillis()
        Bus.note.value = ""
        Bus.mini.value = false
        Bus.panel.value = true
        lightUp()
        if (Prefs.vibrateOnWake) buzz()
    }

    private fun close() {
        mic.stopRecording(send = false)
        mic.speaking = false
        Bus.settle()
        Bus.note.value = ""
        Bus.mini.value = false
        Bus.level = 0f
        Bus.panel.value = false
        Bus.phase.value = if (mic.wakeOn && Prefs.listening) Phase.IDLE else Phase.OFF
        am.abandonAudioFocusRequest(hush)
        Bus.musicWasOn = false
        wakeLock?.runCatching { if (isHeld) release() }
        wakeLock = null
    }

    private suspend fun converse(me: Int, byVoice: Boolean) {
        mic.hold("talk$me")
        val hasKey = Vault.geminiKeys.isNotEmpty()
        if (hasKey && Prefs.liveMode && System.currentTimeMillis() > liveBroken) {
            if (liveTalk()) return
            liveBroken = System.currentTimeMillis() + 10 * 60_000
        }
        val viaGoogle = !hasKey || Prefs.recognizer == "google"

        var clip: ShortArray? = null
        if (byVoice && !viaGoogle) {
            // "Джарвис, пусни музика" in one breath: do not interrupt him with a greeting
            Bus.phase.value = Phase.LISTENING
            clip = mic.record(preMs = 1500, waitMs = 620, endMs = END_MS, needMs = 240).result.await()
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

        var followUp = false
        var wait = 7000
        while (round == me) {
            var heardText: String? = null
            if (clip == null) {
                Bus.phase.value = Phase.LISTENING
                JLog.i("talk", "listening")
                if (viaGoogle) {
                    heardText = dictation(me)
                } else clip = mic.record(preMs = 0, waitMs = wait, endMs = END_MS).result.await()
            }
            if (clip == null && heardText.isNullOrBlank()) return
            val r = answer(clip, heardText, followUp)
            clip = null
            if (r == null || r.end || r.ignored) return
            if (!Prefs.followUp && !r.asks) return
            followUp = !r.asks
            wait = if (r.asks) 9000 else 5000
        }
    }

    private fun greeting(): String {
        val pool = listOf("Yes, sir?", "Yes, sir?", "Yes, sir?", "At your service, sir.", "Sir?")
        return if (Prefs.replyLanguage == "bg") "Да, сър?" else pool[(System.currentTimeMillis() / 7 % pool.size).toInt()]
    }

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

    private suspend fun typed(me: Int, command: String) {
        Bus.say(true, command)
        mic.hold("talk$me")
        val r = answer(null, command, false, typed = true) ?: return
        if (r.asks && round == me) {
            Bus.phase.value = Phase.LISTENING
            JLog.i("talk", "listening for the answer")
            val viaGoogle = Vault.geminiKeys.isEmpty() || Prefs.recognizer == "google"
            val said = if (viaGoogle) dictation(me) else null
            val clip = if (viaGoogle) null else mic.record(0, 9000, END_MS).result.await()
            if (clip != null || !said.isNullOrBlank()) answer(clip, said, false)
        }
    }

    private suspend fun answer(clip: ShortArray?, text: String?, followUp: Boolean, typed: Boolean = false): Agent.Result? {
        Bus.phase.value = Phase.THINKING
        val v = Voice.open()
        mic.speaking = true
        val watch = scope.launch {
            var filler = false
            val t0 = System.currentTimeMillis()
            while (true) {
                delay(60)
                if (Voice.isSpeaking && Bus.phase.value == Phase.THINKING) Bus.phase.value = Phase.SPEAKING
                if (!Voice.isSpeaking && Bus.phase.value == Phase.SPEAKING) Bus.phase.value = Phase.THINKING
                if (!filler && !v.saidAnything && System.currentTimeMillis() - t0 > 5200 && Prefs.replyLanguage == "en") {
                    filler = true
                    v.feed("One moment, sir.\n")
                }
            }
        }
        return try {
            val r = if (Vault.geminiKeys.isEmpty()) local(text.orEmpty(), v) else try {
                agent.handle(clip, text, v, followUp)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (text != null) {                              // we have words: simple commands still work without the network
                    val a = LocalBrain.handle(text)
                    if (!a.say.startsWith("That is beyond")) return finish(a, v)
                }
                val (spoken, shown) = Agent.excuse(e)
                Bus.phase.value = Phase.ERROR
                Bus.say(false, shown)
                v.feed(if (Prefs.replyLanguage == "bg") shown else spoken)
                Agent.Result(asks = false, end = true, ignored = false)
            }
            v.end()
            v.await()
            r
        } finally {
            watch.cancel()
            mic.speaking = false
        }
    }

    private suspend fun local(text: String, v: Voice.Stream): Agent.Result = finish(LocalBrain.handle(text), v)

    private suspend fun finish(a: LocalBrain.Answer, v: Voice.Stream): Agent.Result {
        bg.gerdjika.jarvis.tools.Kit.turn++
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
        val pm = getSystemService(PowerManager::class.java)
        val dark = !pm.isInteractive
        if (dark || Apps.locked() || !Settings.canDrawOverlays(this) && !Bus.screenOpen.value) {
            @Suppress("DEPRECATION")
            runCatching {
                wakeLock?.let { if (it.isHeld) it.release() }
                wakeLock = pm.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP or PowerManager.ON_AFTER_RELEASE, "jarvis:wake")
                wakeLock?.acquire(3 * 60_000L)
            }.onFailure { JLog.w("service", "screen", it) }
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

    fun onIncomingCall(n: JarvisNotifications.Note, raw: Notification) {
        val ringing = raw.fullScreenIntent != null || getSystemService(AudioManager::class.java).mode == AudioManager.MODE_RINGTONE
        if (!ringing || Bus.ringing.value.isNotEmpty()) return
        Bus.ringing.value = n.title.ifBlank { "unknown number" }
        if (!Prefs.announceCalls || Bus.panel.value || quiet()) return
        scope.launch {
            delay(1500)
            if (Bus.ringing.value.isEmpty()) return@launch
            Voice.say(if (Prefs.replyLanguage == "bg") "Сър, звъни ${n.title}." else "Sir, ${Words.latin(n.title)} is calling.")
        }
    }

    fun onCallGone() {
        Bus.ringing.value = ""
    }

    fun onMessage(n: JarvisNotifications.Note) {
        if (!Prefs.announceMessages || Bus.panel.value || Bus.ringing.value.isNotEmpty()) return
        if (quiet()) return
        val now = System.currentTimeMillis()
        if (now - (lastAnnounce[n.title] ?: 0) < 60_000) return
        lastAnnounce[n.title] = now
        scope.launch { Voice.say(if (Prefs.replyLanguage == "bg") "Съобщение от ${n.title}, сър." else "A message from ${Words.latin(n.title)} on ${n.app}, sir.") }
    }

    private fun remind(text: String, command: Boolean) {
        if (command) return text(text)
        begin { me ->
            Bus.phase.value = Phase.SPEAKING
            Bus.say(false, "Напомняне: $text")
            if (quiet()) delay(8000)                         // the notification has already vibrated
            else repeat(2) {
                if (round == me) {
                    Voice.say(if (Prefs.replyLanguage == "bg") "Сър, напомням Ви: $text" else "Sir, a reminder. $text")
                    delay(1200)
                }
            }
        }
    }

    // ------------------------------------------------------------------ the notification

    private fun notice(): Notification {
        val paused = Prefs.pausedUntil > System.currentTimeMillis()
        val on = Prefs.listening && !paused && hearing
        val open = PendingIntent.getActivity(this, 1, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val b = NotificationCompat.Builder(this, App.CH_LISTEN)
            .setSmallIcon(R.drawable.ic_orb).setColor(0xFF1FB6FF.toInt()).setOngoing(true).setShowWhen(false).setContentIntent(open)
            .setContentTitle(if (on) "Джарвис е на линия" else if (paused) "Джарвис е на пауза" else "Джарвис не слуша")
            .setContentText(
                when {
                    paused -> "Включва се пак в ${SimpleDateFormat("HH:mm", Locale.US).format(Date(Prefs.pausedUntil))}"
                    !Prefs.listening -> "Викането по име е изключено. Бутонът работи."
                    !hearing -> "Докоснете, за да започне пак да слуша"
                    Prefs.onlyCharging && !PhoneTools.battery().second -> "Слуша по име само докато се зарежда"
                    else -> "Кажете „Джарвис“"
                }
            )
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        b.addAction(0, "Говори", act(TALK, 11))
        if (on) b.addAction(0, "Пауза 1 час", act(PAUSE, 12)) else b.addAction(0, "Включи", act(RESUME, 13))
        return b.build()
    }

    private fun act(a: String, code: Int) =
        PendingIntent.getService(this, code, Intent(this, JarvisService::class.java).setAction(a), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    override fun onDestroy() {
        live = null
        Bus.serviceUp.value = false
        Bus.phase.value = Phase.OFF
        Bus.panel.value = false
        runCatching { unregisterReceiver(power) }
        overlay.hide()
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
        const val RESUME = "resume"
        const val REMIND = "remind"
        private const val END_MS = 950

        @Volatile var live: JarvisService? = null
            private set

        fun start(ctx: Context, action: String? = null, fill: Intent.() -> Unit = {}): Boolean {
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
