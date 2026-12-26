package bg.gerdjika.jarvis.service

import android.Manifest
import android.app.Notification
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.telecom.TelecomManager
import bg.gerdjika.jarvis.core.JLog
import bg.gerdjika.jarvis.core.Prefs
import bg.gerdjika.jarvis.tools.Guard
import bg.gerdjika.jarvis.tools.Kit
import bg.gerdjika.jarvis.tools.Out
import bg.gerdjika.jarvis.tools.fail
import bg.gerdjika.jarvis.tools.ok
import bg.gerdjika.jarvis.tools.press
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The one who is calling right now: his ringtone steps back while his name is said, and a word is enough to answer or to send him away. */
object Caller {
    private val ctx get() = Kit.ctx
    private val am get() = ctx.getSystemService(AudioManager::class.java)

    /** The notification of the call: calls in Viber and the like can only be answered through its buttons. */
    @Volatile var note: JarvisNotifications.Note? = null

    /** Whom he has just sent away; a line to that person is allowed on a locked phone too. */
    @Volatile private var sent = "" to 0L
    fun justNow(who: String) = System.currentTimeMillis() - sent.second < 120_000 && bg.gerdjika.jarvis.core.Words.score(who, sent.first) > .7

    // ------------------------------------------------------------------ the ringtone

    /** What the volume was is written down before it is touched: whatever happens to him, the next call has to be heard. */
    @Synchronized
    fun lower() = runCatching {
        val now = am.getStreamVolume(AudioManager.STREAM_RING)
        if (now < 2 || Prefs.ringWas > 0) return@runCatching
        Prefs.sp.edit().putInt("ringWas", now).commit()
        am.setStreamVolume(AudioManager.STREAM_RING, maxOf(1, now / 5), 0)
        JLog.i("call", "the ringtone steps back from $now to ${am.getStreamVolume(AudioManager.STREAM_RING)}")
    }.onFailure { JLog.w("call", "ringtone", it) }

    @Synchronized
    fun restore() {
        val was = Prefs.ringWas
        if (was <= 0) return
        runCatching { am.setStreamVolume(AudioManager.STREAM_RING, was, 0) }.onFailure { JLog.w("call", "ringtone back", it) }
        Prefs.sp.edit().putInt("ringWas", 0).commit()
    }

    /** His voice comes on the channel of the alarms, which nobody turns down by accident; but no louder than the ringtone would be. */
    fun gain(): Float {
        fun part(s: Int) = am.getStreamVolume(s).toFloat() / maxOf(1, am.getStreamMaxVolume(s))
        val ring = if (Prefs.ringWas > 0) Prefs.ringWas.toFloat() / maxOf(1, am.getStreamMaxVolume(AudioManager.STREAM_RING)) else part(AudioManager.STREAM_RING)
        return ((ring + .1f) / maxOf(.05f, part(AudioManager.STREAM_ALARM))).coerceIn(.25f, 1f)
    }

    // ------------------------------------------------------------------ answering

    private val yes = Regex("answer|accept|pick ?up|вдигн|прием|отговор", RegexOption.IGNORE_CASE)
    private val no = Regex("decline|reject|ignore|hang ?up|dismiss|\\bend\\b|откаж|отказ|отхвър|игнор|затвор|прекъс", RegexOption.IGNORE_CASE)

    /** "Reply with a message" stands on the same screen and is neither. */
    private val letter = Regex("message|text|sms|съобщ|напомн|remind", RegexOption.IGNORE_CASE)

    private fun press(words: Regex): Boolean {
        val n = note?.sbn?.notification ?: return false
        val a = n.actions?.firstOrNull { words.containsMatchIn(it.title?.toString().orEmpty()) }
        JLog.i("call", "its buttons: ${n.actions?.joinToString { it.title?.toString().orEmpty() } ?: "none"}")
        return a != null && a.actionIntent.press()
    }

    /** When neither the phone nor the notification will do it, the green button on the screen is still there. */
    private suspend fun byHand(words: Regex): Boolean {
        val h = JarvisAccessibility.self?.takeIf { !Guard.isPrivate(it.app()) } ?: return false
        val b = h.scan(120).firstOrNull { it.kind != "text" && it.label.length < 40 && words.containsMatchIn(it.label) && !letter.containsMatchIn(it.label) }
        JLog.i("call", if (b == null) "no such button on the screen: ${h.app()}, ${h.names()}" else "pressing the button on the screen")
        return b != null && h.tap(b)
    }

    /** A call that the phone itself knows of, and not one inside a chat app. */
    @Suppress("MissingPermission")
    private fun ordinary() = Kit.may(Manifest.permission.READ_PHONE_STATE) && runCatching { ctx.getSystemService(TelecomManager::class.java).isInCall }.getOrDefault(false)

    private fun talking() = am.mode == AudioManager.MODE_IN_CALL || am.mode == AudioManager.MODE_IN_COMMUNICATION
    private suspend fun until(ms: Long, ok: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) { if (ok()) return true; delay(150) }
        return ok()
    }

    /** [aloud]: his hands are busy, otherwise he would have taken the phone himself. */
    @Suppress("DEPRECATION", "MissingPermission")
    suspend fun answer(aloud: Boolean): Out {
        if (!Kit.may(Manifest.permission.ANSWER_PHONE_CALLS)) return Kit.lacks(Manifest.permission.ANSWER_PHONE_CALLS)
        restore()
        val phone = ordinary()
        if (phone) runCatching { ctx.getSystemService(TelecomManager::class.java).acceptRingingCall() } else press(yes)
        if (!until(3500) { talking() } && !(press(yes) && until(3000) { talking() }) && !(byHand(yes) && until(3500) { talking() })) return fail("The call could not be answered. There may be none ringing any more.")
        JLog.i("call", "answered")
        if (aloud && !headset()) Kit.scope.launch { loud(true) }            // the conversation that has asked for it ends with the ringing
        return Out(true, "Answered${if (aloud) " on the loudspeaker" else ""}.", "", end = true)
    }

    @Suppress("DEPRECATION", "MissingPermission")
    suspend fun decline(): Out {
        if (!Kit.may(Manifest.permission.ANSWER_PHONE_CALLS)) return Kit.lacks(Manifest.permission.ANSWER_PHONE_CALLS)
        restore()
        val who = note?.title.orEmpty()
        val was = talking()
        val gone = ordinary() && runCatching { ctx.getSystemService(TelecomManager::class.java).endCall() }.getOrDefault(false) || press(no)
        if (!gone && !byHand(no)) return fail("There is no call to end.")
        until(1500) { !talking() && am.mode != AudioManager.MODE_RINGTONE }
        JLog.i("call", if (was) "hung up" else "declined")
        if (!was) sent = who to System.currentTimeMillis()
        return if (was) ok("Call ended.", "Done, sir.") else ok("Declined${if (who.isEmpty()) "" else "; it was $who"}.", bg.gerdjika.jarvis.brain.Wit.line("Declined, sir.", "Declined, sir. I was charming about it.", "Gone, sir. They took it rather well.", "Declined. You owe someone an excuse, sir."))
    }

    private fun headset() = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any {
        it.type in setOf(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_HEARING_AID)
    }

    /** Newer phones listen only to their own dialer about this, so when asking does not help he presses its button. */
    @Suppress("DEPRECATION")
    suspend fun loud(on: Boolean): Boolean {
        runCatching { am.isSpeakerphoneOn = on }
        delay(500)
        fun now() = runCatching { am.isSpeakerphoneOn }.getOrDefault(false) || android.os.Build.VERSION.SDK_INT >= 31 && am.communicationDevice?.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        if (now() == on) return true.also { JLog.i("call", "loudspeaker ${if (on) "on" else "off"}") }
        val h = JarvisAccessibility.self ?: return false
        if (Kit.may(Manifest.permission.READ_PHONE_STATE)) runCatching { @Suppress("MissingPermission") ctx.getSystemService(TelecomManager::class.java).showInCallScreen(false) }
        for (i in 0 until 6) {
            delay(500)
            val b = h.scan(120).firstOrNull { it.kind != "text" && Regex("speaker|високоговорител", RegexOption.IGNORE_CASE).containsMatchIn(it.label) } ?: continue
            if ((b.kind == "switch on" || b.node.isSelected) != on) h.tap(b)
            JLog.i("call", "pressed the loudspeaker of the dialer")
            return true
        }
        JLog.i("call", "no loudspeaker button: ${h.app()}, ${h.names()}")
        return false
    }

    /** The clock and the dialer say it with different means; this is what counts as a call that wants to be answered. */
    fun wants(n: Notification) = n.fullScreenIntent != null || am.mode == AudioManager.MODE_RINGTONE
}
