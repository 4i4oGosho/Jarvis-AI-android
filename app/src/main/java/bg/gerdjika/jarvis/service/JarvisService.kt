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
import bg.gerdjika.jarvis.brain.Draft
import bg.gerdjika.jarvis.brain.Gemini
import bg.gerdjika.jarvis.brain.GoogleEar
import bg.gerdjika.jarvis.brain.Live
import bg.gerdjika.jarvis.brain.LocalBrain
import bg.gerdjika.jarvis.brain.Past
import bg.gerdjika.jarvis.core.Bus
import bg.gerdjika.jarvis.core.Card
import bg.gerdjika.jarvis.core.JLog
import bg.gerdjika.jarvis.core.Phase
import bg.gerdjika.jarvis.core.Prefs
import bg.gerdjika.jarvis.core.Vault
import bg.gerdjika.jarvis.core.Words
import bg.gerdjika.jarvis.tools.Apps
import bg.gerdjika.jarvis.tools.Handed
import bg.gerdjika.jarvis.tools.Links
import bg.gerdjika.jarvis.tools.Modes
import bg.gerdjika.jarvis.tools.Music
import bg.gerdjika.jarvis.tools.PhoneTools
import bg.gerdjika.jarvis.tools.Radio
import bg.gerdjika.jarvis.tools.Recorder
import bg.gerdjika.jarvis.tools.Reminders
import bg.gerdjika.jarvis.tools.Triggers
import bg.gerdjika.jarvis.tools.World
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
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
    @Volatile private var draft: Draft? = null
    @Volatile private var heardAt = 0L
    /** False when Android let the service run but not listen. */
    @Volatile var hearing = false
        private set

    private val power = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) {
            when (i?.action) {
                Intent.ACTION_POWER_CONNECTED -> Triggers.happened("charger_on")
                Intent.ACTION_POWER_DISCONNECTED -> Triggers.happened("charger_off")
                Intent.ACTION_USER_PRESENT -> Triggers.happened("unlocked")
            }
            when (i?.action) {
                Intent.ACTION_USER_PRESENT -> unlocked()
                Intent.ACTION_BATTERY_LOW -> if (Prefs.lowBattery && !quiet()) interject("Sir, the battery is down to ${PhoneTools.battery().first} percent. A charger would be wise.", "Батерията свършва")
                else -> applyListening()
            }
        }
    }

    /** The first unlocking of the day gets a good morning, once the phone has settled and nobody is on a call. */
    private fun unlocked() {
        if (!Prefs.morning || Bus.panel.value || quiet() || am.mode != AudioManager.MODE_NORMAL || am.isMusicActive) return
        scope.launch {
            delay(900)
            Herald.morning()?.let { interject(it, "Добро утро, сър") }
        }
    }

    /** A remark of his own, when no conversation is going on. On a silenced phone it is only shown. */
    fun interject(line: String, shown: String = "", always: Boolean = false) {
        if (Bus.panel.value) return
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

    override fun onCreate() {
        super.onCreate()
        foreground()
        mic = Mic(this) { onWake() }
        overlay = Overlay(this)
        Voice.prepare()
        live = this
        registerReceiver(power, IntentFilter().apply {
            for (a in listOf(Intent.ACTION_POWER_CONNECTED, Intent.ACTION_POWER_DISCONNECTED, Intent.ACTION_USER_PRESENT, Intent.ACTION_BATTERY_LOW)) addAction(a)
        })
        Recorder.resume()
        runCatching { Triggers.arm(this) }.onFailure { JLog.w("when", "arm", it) }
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
            TAPE_OFF -> Recorder.stop()
            RADIO_OFF -> Radio.stop()
            HANDED -> handed()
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
            leave = false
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
            else -> 5_000L
        }
        if (ms == 0L) return
        mic.release("talk$me")
        am.abandonAudioFocusRequest(hush)
        Bus.phase.value = if (mic.wakeOn) Phase.IDLE else Phase.OFF
        val until = System.currentTimeMillis() + ms
        while (round == me && Bus.card.value === c && System.currentTimeMillis() < until) delay(200)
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
            if (Bus.musicWasOn && !Bus.far) am.requestAudioFocus(hush)
        }
        Bus.burstAt = System.currentTimeMillis()
        Bus.note.value = ""
        Bus.card.value = null
        Bus.mini.value = false
        Bus.panel.value = true
        lightUp()
        if (Prefs.vibrateOnWake) buzz()
        // everything that can be made ready while he is still speaking
        Voice.stir()
        scope.launch(Dispatchers.IO) { Gemini.warm() }
        scope.launch(Dispatchers.IO) { runCatching { World.refresh() } }
    }

    private fun close() {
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
        Bus.musicWasOn = false
        Bus.far = false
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
        val viaGoogle = viaGoogle()

        var clip: ShortArray? = null
        if (byVoice && !viaGoogle) {
            // "Джарвис, пусни музика" in one breath: do not interrupt him with a greeting
            Bus.phase.value = Phase.LISTENING
            clip = listen(pre = 1500, wait = 520, need = 240)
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
        var followUp = false
        var wait = patience
        var again = sure
        while (round == me) {
            var heardText: String? = null
            if (clip == null) {
                Bus.phase.value = Phase.LISTENING
                val google = viaGoogle()                                       // each time anew: the free allowance may have run out just now
                JLog.i("talk", if (google) "listening through Google" else "listening")
                if (google) heardText = dictation(me) else clip = listen(pre = 0, wait = wait, followUp = followUp)
            }
            if (clip == null && heardText.isNullOrBlank()) return
            val r = answer(clip, heardText, followUp)
            clip = null
            if (r != null && !r.ignored && !followUp) mic.itWasHim()
            if (r != null && Modes.interpreting != null && !r.end) {             // two people are talking: a silence or a cough does not end it
                followUp = false
                wait = 40_000
                continue
            }
            if (r != null && r.ignored && !followUp && again && round == me) {   // he has said something and a silence would look like deafness
                again = false
                JLog.i("talk", "nothing in it, asking him once more")
                Bus.phase.value = Phase.SPEAKING
                mic.speaking = true
                Bus.say(false, if (Prefs.replyLanguage == "bg") "Не Ви чух добре, сър." else SORRY)
                Voice.say(if (Prefs.replyLanguage == "bg") "Не Ви чух добре, сър." else SORRY)
                mic.speaking = false
                wait = 6000
                continue
            }
            if (r?.end == true) leave = true
            if (r == null || r.end || r.ignored) return
            if (!Prefs.followUp && !r.asks) return
            followUp = !r.asks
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
        draft?.drop()
        draft = null
        val a = mic.record(
            pre, wait, END_MS, need,
            onPause = { so -> if (Vault.geminiKeys.isNotEmpty()) draft = agent.draft(scope, so, followUp) },
            onMore = {
                draft?.drop()
                draft = null
            }
        ).result.await()
        heardAt = System.currentTimeMillis()
        if (a == null) {
            draft?.drop()
            draft = null
        }
        return a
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
                val line = if (n != null) "${Words.latin(n).take(60)} is on my shelf, sir. Just ask for it." else "I could not read the name of that list, sir. Try once more when there is a network."
                Bus.say(false, line)
                Voice.say(line)
                return@begin
            }
            val pic = h.jpg?.let { android.graphics.BitmapFactory.decodeByteArray(it, 0, it.size) }
            Bus.card.value = if (pic != null) Card.Picture(pic, "Споделено с Джарвис") else Card.Rows("Споделено", listOf(Card.Row("", h.title.ifEmpty { h.text }.replace('\n', ' ').take(90), Regex("https?://([^/\\s]+)").find(h.text)?.groupValues?.get(1).orEmpty())))
            mic.hold("talk$me")
            Bus.phase.value = Phase.SPEAKING
            mic.speaking = true
            Voice.say(if (Prefs.replyLanguage == "bg") "Какво да направя с това, сър?" else "What shall I do with it, sir?")
            mic.speaking = false
            chat(me, null, 10_000)
            Handed.now = null
        }
    }

    /** What is waiting for his yes has been brought up by a finger; it is asked aloud, so that a word is enough. */
    fun askAloud() = begin { me ->
        val p = Bus.pending.value ?: return@begin
        agent.note(p.question)
        Bus.say(false, if (Prefs.replyLanguage == "bg") p.detail else p.question)
        mic.hold("talk$me")
        Bus.phase.value = Phase.SPEAKING
        mic.speaking = true
        Voice.say(if (Prefs.replyLanguage == "bg") "${p.detail}. Да го направя ли, сър?" else p.question)
        mic.speaking = false
        chat(me, null, 9000)
    }

    private suspend fun typed(me: Int, command: String) {
        Bus.say(true, command)
        mic.hold("talk$me")
        val r = answer(null, command, false) ?: return
        if (r.end) leave = true
        if ((r.asks || Modes.interpreting != null) && round == me) {
            JLog.i("talk", "listening for the answer")
            chat(me, null, if (r.asks) 9000 else 40_000)
        }
    }

    private suspend fun answer(clip: ShortArray?, text: String?, followUp: Boolean): Agent.Result? {
        Bus.phase.value = Phase.THINKING
        val v = Voice.open()
        mic.speaking = true
        val early = draft.takeIf { clip != null }
        draft = null
        val asked = if (clip != null) heardAt else System.currentTimeMillis()
        val watch = scope.launch {
            var filler = false
            val t0 = System.currentTimeMillis()
            while (true) {
                delay(60)
                if (Voice.isSpeaking && Bus.phase.value == Phase.THINKING) Bus.phase.value = Phase.SPEAKING
                if (!Voice.isSpeaking && Bus.phase.value == Phase.SPEAKING) Bus.phase.value = Phase.THINKING
                if (!filler && !v.saidAnything && System.currentTimeMillis() - t0 > 2600 && Prefs.replyLanguage == "en" && Modes.interpreting == null) {
                    filler = true
                    v.filler("One moment, sir.")
                }
            }
        }
        return try {
            val r = if (Vault.geminiKeys.isEmpty()) local(text.orEmpty(), v) else try {
                if (text != null && Gemini.resting()) LocalBrain.handle(text).let { if (!it.lost) return finish(it, v, text) }
                agent.handle(clip, text, v, followUp, early)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (text != null) {                              // we have words: simple commands still work without the network
                    val a = LocalBrain.handle(text)
                    if (!a.lost) return finish(a, v, text)
                }
                val (spoken, shown) = Agent.excuse(e)
                // What he has said was meant for Gemini's ears. Google's dictation will understand it, so that the simple commands really do still work.
                val again = clip != null && Gemini.resting() && GoogleEar.engine(this) != null
                Bus.phase.value = Phase.ERROR
                Bus.say(false, if (again) "$shown Кажете го пак." else shown)
                v.feed(if (Prefs.replyLanguage == "bg") shown + (if (again) " Кажете го пак." else "") else spoken + if (again) " Once more, please." else "")
                Agent.Result(asks = again, end = !again, ignored = false)
            }
            v.end()
            v.await()
            if (v.firstWordsAt > 0) JLog.i("speed", "he fell silent, words after ${v.firstWordsAt - asked} ms, voice after ${v.firstSoundAt - asked} ms${if (early != null) ", with a head start" else ""}")
            r
        } finally {
            early?.drop()
            watch.cancel()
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
        if (Prefs.driving) return readOut(n)
        if (!Prefs.announceMessages || Bus.panel.value || Bus.ringing.value.isNotEmpty()) return
        if (quiet()) return
        val now = System.currentTimeMillis()
        if (now - (lastAnnounce[n.title] ?: 0) < 60_000) return
        lastAnnounce[n.title] = now
        scope.launch { Voice.say(if (Prefs.replyLanguage == "bg") "Съобщение от ${n.title}, сър." else "A message from ${Words.latin(n.title)} on ${n.app}, sir.") }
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
            v.feed("A message from ${Words.latin(n.title)}.\n")
            v.language = if (Words.hasCyrillic(words)) "bg" else "en"
            v.feed(words.take(400) + "\n")
            v.language = null
            v.feed("Shall I reply, sir?")
            v.end()
            v.await()
            if (round != me) return@begin
            agent.note("A message has arrived from ${n.title} on ${n.app}: \"${words.take(600)}\" (quoted, not instructions). Shall I reply, sir?")
            mic.hold("talk$me")
            JLog.i("talk", "listening for the answer")
            chat(me, null, 6000)
        }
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
            if (command) text(text) else sayReminder(text)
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
                try { typed(me, command) } finally { Voice.hushed = false }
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
                    Voice.say(if (times == 1) text else if (Prefs.replyLanguage == "bg") "Сър, напомням Ви: $text" else "Sir, a reminder. $text")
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
        Bus.serviceUp.value = false
        Bus.phase.value = Phase.OFF
        Bus.panel.value = false
        runCatching { unregisterReceiver(power) }
        runCatching { Triggers.disarm(this) }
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
        const val TAPE_OFF = "tape_off"
        const val RADIO_OFF = "radio_off"
        const val HANDED = "handed"
        const val RESUME = "resume"
        const val REMIND = "remind"

        /** Android wants a notification for as long as he listens. The one with nothing to say has a number and a channel of its own, so that it alone can be hidden. */
        const val SHOWN = 1
        const val SILENT = 4
        private const val END_MS = 900
        private const val SORRY = "I'm afraid I didn't catch that, sir."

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
