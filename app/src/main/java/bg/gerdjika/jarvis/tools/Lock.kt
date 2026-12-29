package bg.gerdjika.jarvis.tools

import android.app.KeyguardManager
import bg.gerdjika.jarvis.brain.Wit
import bg.gerdjika.jarvis.core.Bus
import bg.gerdjika.jarvis.core.JLog
import bg.gerdjika.jarvis.core.Lines
import bg.gerdjika.jarvis.core.Prefs
import bg.gerdjika.jarvis.service.JarvisService
import bg.gerdjika.jarvis.ui.AssistActivity
import bg.gerdjika.jarvis.voice.Voice
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * The lock screen. Most of what he does needs nothing from behind it. For the rest the phone itself asks for a finger, a face or the
 * PIN, once, and then the job goes on without his having to say it again. The PIN is the phone's business: Jarvis never sees it, never
 * keeps it and never types it.
 */
object Lock {
    private val km get() = Kit.ctx.getSystemService(KeyguardManager::class.java)
    private const val PATIENCE = 30_000L

    /** The lock screen is in front, whether or not it really keeps anybody out. */
    val up: Boolean get() = km.isKeyguardLocked

    /** It keeps people out. Not so on a phone without a PIN, nor while Extend Unlock vouches for whoever is holding it. */
    val firm: Boolean get() = km.isDeviceLocked

    /** A command that he has arranged for himself is being carried out, every morning at eight for instance. */
    @Volatile var ordered = false

    /** He has just come home and his phone lies somewhere: what would take a finger is left out, so that the welcome does not wait for it. */
    @Volatile var passing = false

    /** His private things stay behind it. */
    val shut: Boolean get() = firm && !Prefs.openWhenLocked && !ordered

    private val personal = setOf(
        "read_notifications", "reply_to_message", "clear_notifications", "send_message", "calendar_events", "create_event", "lists", "reminders", "daily_briefing",
        "read_screen", "look_at_screen", "tap", "tap_picture", "type_text", "scroll", "remember", "forget", "schedule_command", "when_happens", "copy_text", "adjust_jarvis",
        "photos", "send_email", "contact"
    )

    /** Anyone within earshot can say the name; on a locked phone this would hand them the owner's private life. */
    internal fun secret(name: String, a: JSONObject): Boolean = when (name) {
        "protocol" -> a.s("action") != "run"                               // its steps are looked at one by one
        "recorder" -> a.s("action") in setOf("list", "read")
        else -> name in personal
    }

    /** What makes no sense where nobody can see it: another app in front, or its buttons. Music and messages find out for themselves. */
    internal fun visible(name: String, a: JSONObject): Boolean = when (name) {
        "read_screen", "look_at_screen", "tap", "tap_picture", "type_text", "scroll", "open_url", "search_in_app", "open_settings", "navigate_to", "identify_song" -> true
        "open_app" -> a.b("more") || !Apps.isCamera(a.s("name"))
        "open_camera" -> a.s("mode") == "video"
        "phone_button" -> a.s("action") !in setOf("lock_screen", "screenshot", "power_menu")
        "show_alarms" -> a.b("more")
        "mode" -> a.s("which") == "driving" && a.b("on", true)
        "photos" -> a.s("action") != "look"
        "contact" -> a.s("action") == "add"
        "places" -> a.s("action") == "find_car"
        "tv" -> a.s("action") == "connect"
        "slate" -> a.s("action") in setOf("open", "clap")
        "prompter" -> a.s("action") == "open"
        else -> false
    }

    /** For the diary: "it did nothing" means something else on a phone that lies locked in a pocket. */
    fun state() = if (!up) "unlocked" else if (firm) "locked" else "locked, but open to him"

    private val forWork = listOf("Unlock the phone, sir, and I shall carry on.", "Your finger, sir, and I shall do the rest.", "I would unlock it myself, sir, but nobody has given me fingers.")
    private val forSecrets = listOf("That is for you alone, sir. Unlock the phone, please.", "I do not read your letters to strangers, sir. Your finger, please.")
    val pleas = forWork + forSecrets
    private fun plea(private: Boolean) = (if (private) forSecrets else forWork).let { Wit.line(it[0], *it.drop(1).toTypedArray()) }

    /**
     * Gets the lock screen out of the way and says whether that has worked. Without a PIN, or while the phone trusts him, it simply goes;
     * otherwise he hears what it is for and the phone waits for his finger. [byHand]: he has just touched something and knows.
     */
    suspend fun open(private: Boolean = false, byHand: Boolean = false, ms: Long = PATIENCE): Boolean {
        if (!up) return true
        val t0 = System.currentTimeMillis()
        val firm = firm
        // the brain sometimes tries another way of doing the same thing; whoever has not come within half a minute is not there for that one either
        if (firm && !byHand && t0 - alone < 6000) {
            JLog.i("lock", "still nobody there")
            return false
        }
        JLog.i("lock", if (firm) "waiting for his finger" else "it is not really locked, moving it aside")
        if (firm && !byHand) {
            val line = plea(private)
            if (!Kit.tell(line) && Kit.teller == null) Kit.scope.launch { Voice.say(line) }
            Bus.note.value = "Чакам да отключите"
        }
        var answer: Boolean? = null
        var answered = false
        var tries = 0
        var refusedAt = 0L
        while (up && System.currentTimeMillis() - t0 < ms) {
            if (tries == 0 || answered && answer == null && tries < 6) {       // the phone only listens to a screen that can be seen
                if (tries > 0) delay(450)
                tries++
                answered = false
                screen(tries > 1)?.unlock { answer = it; answered = true }
            }
            if (answered && answer == false) {                                 // he has waved it away; or it only made room for the sensor
                if (refusedAt == 0L) refusedAt = System.currentTimeMillis() else if (System.currentTimeMillis() - refusedAt > 2000) break
            }
            delay(120)
        }
        Bus.note.value = ""
        val ok = !up
        JLog.i("lock", if (ok) "open after ${System.currentTimeMillis() - t0} ms" else if (answer == false) "he has waved it away" else "nobody has unlocked it")
        if (ok) delay(350)                                                     // it still has to slide out of the way
        else alone = System.currentTimeMillis()
        return ok
    }

    @Volatile private var alone = 0L

    /** For work that has begun already and cannot go on behind the lock screen. */
    suspend fun need() {
        if (!open()) throw still()
    }

    fun still(private: Boolean = false) = Snag(
        "It is still locked, sir. Say the word when it is not.",
        "The phone is locked and he has not unlocked it, so this has not been done. Tell him so in a few words; he can ask again." +
            if (private) " If he would rather not unlock it for such things, there is a switch in the settings of Jarvis: Слушане, \"Личните неща и при заключен екран\"." else ""
    )

    /** Only a screen of his own that is really in front may ask the phone to unlock. */
    private suspend fun screen(again: Boolean): AssistActivity? {
        if (!again) AssistActivity.current?.let { if (it.seen) return it }
        JarvisService.live?.appear() ?: return AssistActivity.current
        for (i in 0 until 25) {
            delay(100)
            AssistActivity.current?.let { if (it.seen) return it }
        }
        return AssistActivity.current
    }
}
