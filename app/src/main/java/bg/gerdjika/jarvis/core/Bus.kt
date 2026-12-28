package bg.gerdjika.jarvis.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

enum class Phase { OFF, IDLE, LISTENING, THINKING, SPEAKING, ERROR }

/** One line of the conversation on screen. */
data class Line(val mine: Boolean, val text: String, val at: Long = System.currentTimeMillis(), val live: Boolean = false)

/** Something Jarvis will not do until he hears "yes". [said]: the words for when it is done, empty for nothing at all; [last]: after it there is nothing left to talk about. */
data class Pending(
    val id: String, val question: String, val detail: String, val bornTurn: Int, val no: () -> Unit = {}, val said: String? = null, val last: Boolean = false, val run: suspend () -> String
)

/** What the screens, the overlay and the service all look at. */
object Bus {
    val phase = MutableStateFlow(Phase.OFF)
    val lines = MutableStateFlow<List<Line>>(emptyList())
    val note = MutableStateFlow("")                 // short status under the orb
    val pending = MutableStateFlow<Pending?>(null)
    val panel = MutableStateFlow(false)             // a conversation is open
    val serviceUp = MutableStateFlow(false)
    val wakeScore = MutableStateFlow(0f)            // live meter for calibration
    val wakeHits = MutableStateFlow(0)
    @Volatile var calibrating = false                // the owner is teaching the name: hear it, do not answer
    val voiceReady = MutableStateFlow(false)
    val voiceError = MutableStateFlow("")
    val mini = MutableStateFlow(false)              // Jarvis is touching the screen: keep out of the way
    val shy = MutableStateFlow(false)               // the screen is having its picture taken, and he does not belong in it
    val ringing = MutableStateFlow("")              // who is calling right now
    val screenOpen = MutableStateFlow(false)        // our own activity is in front, no overlay needed
    val front = MutableStateFlow("")                // the app he is looking at
    val inApp = MutableStateFlow(false)             // ... and that is ourselves, whichever page
    val card = MutableStateFlow<Card?>(null)        // something to look at next to the words

    /** Something was playing when he was called; it is only waiting for the conversation to end. */
    @Volatile var musicWasOn = false
    /** What is playing sounds in another room or on the television; he speaks without asking it to be quiet. */
    @Volatile var far = false
    /** Loudness 0..1 of whoever is speaking; read by the orb every frame. */
    @Volatile var level = 0f
    /** Set to the time of the last wake up so the orb can send a ripple through itself. */
    @Volatile var burstAt = 0L

    fun say(mine: Boolean, text: String, live: Boolean = false) {
        if (text.isBlank()) return
        lines.update { old ->
            val last = old.lastOrNull()
            if (last != null && last.live && last.mine == mine) old.dropLast(1) + last.copy(text = text, live = live)
            else if (mine && last != null && last.live) old.dropLast(1) + Line(true, text) + last          // his words have been written down while the answer had already begun
            else (old + Line(mine, text, live = live)).takeLast(60)
        }
    }

    /** Another pair of ears has heard him better. */
    fun correct(text: String) = lines.update { old ->
        val i = old.indexOfLast { it.mine }
        if (i < 0) old + Line(true, text) else old.toMutableList().also { it[i] = it[i].copy(text = text) }
    }

    fun settle() = lines.update { l -> l.map { if (it.live) it.copy(live = false) else it } }
}
