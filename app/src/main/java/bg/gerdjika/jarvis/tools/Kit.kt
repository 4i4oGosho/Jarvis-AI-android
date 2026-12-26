package bg.gerdjika.jarvis.tools

import android.Manifest
import android.app.ActivityOptions
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import bg.gerdjika.jarvis.App
import bg.gerdjika.jarvis.core.Bus
import bg.gerdjika.jarvis.core.JLog
import bg.gerdjika.jarvis.core.Lines
import bg.gerdjika.jarvis.core.Pending
import bg.gerdjika.jarvis.core.Prefs
import bg.gerdjika.jarvis.service.JarvisService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * What one tool call produced. [speak] is a ready line for simple actions, so that "turn on the light" does not need
 * a second trip to the model just to say "done". [end] closes the conversation at once: music is playing, for example,
 * and an open ear would only hear the singer.
 */
class Out(val ok: Boolean, val data: String, val speak: String? = null, val end: Boolean = false)

class Tool(val name: String, val about: String, val params: JSONObject, val run: suspend (JSONObject) -> Out)

class Param(val name: String, val type: String, val about: String, val need: Boolean, val options: List<String>?)

fun str(name: String, about: String, need: Boolean = false, options: List<String>? = null) = Param(name, "STRING", about, need, options)
fun int(name: String, about: String, need: Boolean = false) = Param(name, "INTEGER", about, need, null)
fun num(name: String, about: String, need: Boolean = false) = Param(name, "NUMBER", about, need, null)
fun flag(name: String, about: String, need: Boolean = false) = Param(name, "BOOLEAN", about, need, null)

/** Without this the short way out would end a job at its first step. */
val MORE = flag("more", "true when he asked for something beyond opening it and you will go on inside; false when opening it is all", true)
/** For everything that is done to a person. */
val PICK = int("pick", "Only after the question which of several contacts: the number of the one he means")
/** The same for everything else that is usually the whole job. */
val ALSO = flag("more", "true when he asked for something else as well that is still to be done; false when this is all", true)

fun schema(vararg p: Param): JSONObject {
    val props = JSONObject()
    val req = JSONArray()
    for (x in p) {
        val o = JSONObject().put("type", x.type).put("description", x.about)
        x.options?.let { o.put("enum", JSONArray(it)) }
        props.put(x.name, o)
        if (x.need) req.put(x.name)
    }
    val o = JSONObject().put("type", "OBJECT").put("properties", props)
    if (req.length() > 0) o.put("required", req)
    return o
}

fun ok(data: String, speak: String? = null) = Out(true, data, speak)
fun fail(why: String) = Out(false, why)

/** Work that has stopped half-way: [line] tells him how far it got, [why] tells the model. Neither ever holds what somebody has written. */
class Snag(val line: String, why: String = line) : Exception(why)

fun JSONObject.s(k: String): String = if (isNull(k)) "" else optString(k, "").trim()
fun JSONObject.i(k: String, d: Int): Int = if (isNull(k)) d else optDouble(k, d.toDouble()).let { if (it.isNaN()) d else it.toInt() }
fun JSONObject.b(k: String, d: Boolean = false): Boolean = if (isNull(k)) d else when (val v = opt(k)) {
    is Boolean -> v
    is String -> v.equals("true", true) || v == "1" || v.equals("on", true)
    is Number -> v.toInt() != 0
    else -> d
}

/**
 * Presses a button of somebody else's notification. "Answer" in Viber opens a screen, and since Android 14 whoever presses has to lend
 * the other app his own right to do that; otherwise nothing at all happens, without a word.
 */
fun PendingIntent.press(fill: Intent? = null): Boolean = runCatching {
    val lend = if (Build.VERSION.SDK_INT >= 34) ActivityOptions.makeBasic().setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED).toBundle() else null
    send(Kit.ctx, 0, fill, null, null, null, lend)
}.onFailure { JLog.w("kit", "pressing a button of a notification", it) }.isSuccess

object Kit {
    val ctx: Context get() = App.self

    fun may(p: String) = ctx.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    fun lacks(p: String): Out = fail(
        when (p) {
            Manifest.permission.READ_CONTACTS -> "No access to contacts. Tell the owner to allow Contacts in the Jarvis setup screen."
            Manifest.permission.CALL_PHONE, Manifest.permission.ANSWER_PHONE_CALLS -> "No permission for phone calls. Tell the owner to allow Phone in the Jarvis setup screen."
            Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR -> "No access to the calendar. Tell the owner to allow it in the Jarvis setup screen."
            Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION -> "No access to location. Tell the owner to allow it in the Jarvis setup screen, or ask for a city."
            Manifest.permission.CAMERA -> "No access to the camera. Tell the owner to allow it in the Jarvis setup screen."
            else -> "Missing permission $p. It can be given in the Jarvis setup screen."
        }
    )

    /** Lets a tool say something while it is still at work. Null when there is no conversation. */
    @Volatile var teller: ((String) -> Unit)? = null
    /** False when it has not been said, because nobody is listening or he speaks another language with his owner and there are no words for it ([bg]). */
    fun tell(s: String, bg: String? = null): Boolean {
        val t = teller ?: return false
        t(if (!Lines.bulgarian) s else bg ?: Lines.bg(s) ?: return false)
        return true
    }

    /** His last words, for tools that have to know exactly how he put it. */
    @Volatile var heard = ""

    /** Counts what the owner has said, so that a question asked now can only be answered by him later. */
    @Volatile var turn = 0

    /**
     * Holds an action back until the owner agrees. The model cannot confirm on his behalf: an approval only counts
     * when it comes after the owner has spoken again.
     */
    fun askFirst(question: String, detail: String, no: () -> Unit = {}, said: String? = null, last: Boolean = false, run: suspend () -> String): Out {
        val id = "a" + (System.currentTimeMillis() % 100000)
        val question = Lines.his(question)
        Bus.pending.value = Pending(id, question, detail, turn, no, said, last, run)
        Bus.mini.value = false                                            // the question and its two buttons have to be seen
        JLog.i("guard", "waiting for his yes")
        return Out(
            true,
            "NOT DONE YET. The owner has to agree first. Ask him exactly this and stop: \"$question\" " +
                "When he answers, call confirm with id \"$id\" and approve true or false.",
            question
        )
    }

    suspend fun settle(id: String, approve: Boolean, byHand: Boolean = false): Out {
        val p = Bus.pending.value ?: return fail("There is nothing waiting for approval.")
        if (id.isNotEmpty() && p.id != id) return fail("That request is no longer waiting. The current one is ${p.id}: ${p.detail}")
        if (!byHand && turn <= p.bornTurn) return fail("The owner has not answered yet. Ask him and wait for his reply.")
        Bus.pending.value = null
        JLog.i("guard", "he says ${if (approve) "yes" else "no"}${if (byHand) " with a finger" else ""}")
        if (!approve) return ok("Cancelled, nothing was done.", "Cancelled, sir.").also { p.no() }
        return try {
            Out(true, p.run(), p.said, end = p.last)
        } catch (e: CancellationException) {
            JLog.i("guard", "called off half-way")
            throw e
        } catch (e: Throwable) {
            JLog.i("guard", "it did not work: ${if (e is Snag) e.message else e.javaClass.simpleName + " " + e.message?.take(120)}")
            Out(false, "It did not work: ${e.message}", (e as? Snag)?.line)
        }
    }

    /** What he has set going is carried out to its end, whatever becomes of the screen on which he has pressed the button. */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** A finger on the button is as good as a spoken yes. */
    fun byHand(id: String, yes: Boolean) = scope.launch {
        val him = JarvisService.live
        him?.stopTalking()
        val o = settle(id, yes, byHand = true)
        val line = Lines.his(o.speak ?: if (o.ok) o.data else "That did not work, I'm afraid, sir.")
        when {
            line.isBlank() -> Bus.say(false, o.data)
            !yes || him == null -> Bus.say(false, line)                  // he has pressed "no" himself; there is nothing to tell him
            else -> him.interject(line, line)
        }
    }
}
