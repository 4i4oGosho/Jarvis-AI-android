package bg.gerdjika.jarvis.tools

import android.Manifest
import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.telephony.SmsManager
import android.telephony.SubscriptionManager
import androidx.core.content.ContextCompat
import bg.gerdjika.jarvis.BuildConfig
import bg.gerdjika.jarvis.core.Bus
import bg.gerdjika.jarvis.core.JLog
import bg.gerdjika.jarvis.core.Words
import bg.gerdjika.jarvis.service.JarvisAccessibility
import bg.gerdjika.jarvis.service.JarvisNotifications
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicInteger

/**
 * Messages, to the very end. A chat with the words written in it is not a message: somebody has to press send, and then
 * look whether the words have really left the box.
 */
object Chats {
    private val ctx get() = Kit.ctx

    /** [link] leads straight into the conversation with a number, most of the time with the words already in the box. */
    private class Place(val nice: String, val pkgs: List<String>, val link: (String, String) -> List<String> = { _, _ -> emptyList() })

    private val places = mapOf(
        "whatsapp" to Place("WhatsApp", listOf("com.whatsapp", "com.whatsapp.w4b")) { n, t -> listOf("https://wa.me/$n?text=$t") },
        "viber" to Place("Viber", listOf("com.viber.voip")) { n, t -> listOf("viber://chat?number=%2B$n&draft=$t") },
        "telegram" to Place("Telegram", listOf("org.telegram.messenger", "org.telegram.messenger.web")) { n, t -> listOf("https://t.me/+$n?text=$t", "tg://resolve?phone=$n&text=$t") },
        "signal" to Place("Signal", listOf("org.thoughtcrime.securesms")) { n, _ -> listOf("https://signal.me/#p/+$n") },
        "messenger" to Place("Messenger", listOf("com.facebook.orca")),
        "instagram" to Place("Instagram", listOf("com.instagram.android")),
        "discord" to Place("Discord", listOf("com.discord")),
        "snapchat" to Place("Snapchat", listOf("com.snapchat.android"))
    )
    val apps = listOf("sms") + places.keys

    private fun there(p: Place) = p.pkgs.firstOrNull { Apps.has(it) }

    suspend fun message(to: String, text: String, app: String, pick: Int): Out {
        if (text.isEmpty()) return fail("What should the message say? Ask the owner.")
        val place = places[app]
        if (app != "sms" && (place == null || there(place) == null)) return fail("${place?.nice ?: app} is not installed. Offer an SMS or another app: ${places.filter { there(it.value) != null }.values.joinToString { it.nice }}.")
        // an answer to somebody who has just written needs no walk through the app
        JarvisNotifications.self?.findReplyable(to)?.takeIf { n -> Words.score(to, n.title) > .78 && place?.pkgs?.contains(n.sbn.packageName) == true }?.let { n ->
            return Kit.askFirst("${place!!.nice} to ${Words.latin(n.title)}: ${Words.latin(text)}. Shall I send it, sir?", "До ${n.title} (${n.app}): „$text“", said = "Sent, sir.") {
                if (JarvisNotifications.self?.reply(n, text) == true) "Sent." else throw Snag("${place.nice} would not take the answer, sir. Nothing has been sent.")
            }
        }
        if (place != null && place.link("1", "x").isEmpty()) return byName(place, to, text)
        if (!to.any { it.isDigit() } && !Kit.may(Manifest.permission.READ_CONTACTS)) return Kit.lacks(Manifest.permission.READ_CONTACTS)
        val nice = place?.nice ?: "SMS"
        return People.meant(to, pick, "На кого да го изпратя?") { p ->
            val t = p.firstOrNull { it.primary } ?: p.first()
            Kit.askFirst("$nice to ${Words.latin(t.name)}: ${Words.latin(text)}. Shall I send it, sir?", "$nice до ${t.name}: „$text“", no = { People.forget(to) }, said = "Sent, sir.") {
                if (place == null) sms(t.number, text) else chat(place, People.e164(t.number), text)
                "Sent to ${t.name} by $nice."
            }
        }
    }

    // ------------------------------------------------------------------ an ordinary text message

    private suspend fun sms(number: String, text: String) {
        if (!BuildConfig.FULL || !Kit.may(Manifest.permission.SEND_SMS)) {
            if (!Apps.start(Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + Uri.encode(number))).putExtra("sms_body", text))) throw Snag("There is no app for text messages on this phone, sir.")
            return press("the messages app", emptyList(), text)
        }
        val m = manager()
        val parts = m.divideMessage(text)
        val left = AtomicInteger(parts.size)
        val done = CompletableDeferred<Int>()
        val act = "bg.gerdjika.jarvis.SENT.${System.nanoTime()}"
        val ear = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, i: Intent?) {
                if (resultCode != Activity.RESULT_OK) done.complete(resultCode) else if (left.decrementAndGet() == 0) done.complete(Activity.RESULT_OK)
            }
        }
        ContextCompat.registerReceiver(ctx, ear, IntentFilter(act), ContextCompat.RECEIVER_NOT_EXPORTED)
        try {
            val back = ArrayList(parts.indices.map { PendingIntent.getBroadcast(ctx, it, Intent(act).setPackage(ctx.packageName), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT) })
            m.sendMultipartTextMessage(number, null, parts, back, null)
            val r = withTimeoutOrNull(20_000) { done.await() }
            JLog.i("chat", "sms of ${parts.size}: ${if (r == null) "no word from the network" else if (r == Activity.RESULT_OK) "gone" else "refused with $r"}")
            if (r == null) throw Snag("The network has not confirmed that message, sir. It may still go out.", "The network has not confirmed it within 20 seconds; it may still go out. Do not send it a second time by yourself.")
            if (r != Activity.RESULT_OK) throw Snag(if (r == SmsManager.RESULT_ERROR_NO_SERVICE || r == SmsManager.RESULT_ERROR_RADIO_OFF) "There is no signal, sir. The message has not been sent." else "The network has refused that message, sir. It has not been sent.")
        } finally {
            runCatching { ctx.unregisterReceiver(ear) }
        }
    }

    /** With two cards in the phone and "ask every time", the card for calls is the one he would choose. */
    @Suppress("DEPRECATION")
    private fun manager(): SmsManager {
        val none = SubscriptionManager.INVALID_SUBSCRIPTION_ID
        val id = SmsManager.getDefaultSmsSubscriptionId().takeIf { it != none } ?: SubscriptionManager.getDefaultVoiceSubscriptionId().takeIf { it != none } ?: SubscriptionManager.getDefaultSubscriptionId()
        val any = if (android.os.Build.VERSION.SDK_INT >= 31) ctx.getSystemService(SmsManager::class.java) else SmsManager.getDefault()
        if (id == none) return any
        return if (android.os.Build.VERSION.SDK_INT >= 31) any.createForSubscriptionId(id) else SmsManager.getSmsManagerForSubscriptionId(id)
    }

    // ------------------------------------------------------------------ chats that open by number

    private suspend fun chat(p: Place, number: String, text: String) {
        val links = p.link(number, Uri.encode(text))
        if (p.pkgs.filter { Apps.has(it) }.none { pkg -> links.any { Apps.view(it, pkg) } } && links.none { Apps.view(it) }) throw Snag("${p.nice} did not open, sir. Nothing has been sent.")
        press(p.nice, p.pkgs, text)
    }

    /**
     * Waits for the words to stand in the box, writes them there himself when the app has left it empty, presses send, and stays
     * until the box has let go of them. Without [text] something else is being sent, and it is gone when the button is.
     */
    suspend fun press(where: String, pkgs: List<String>, text: String?) {
        val h = JarvisAccessibility.self ?: throw Snag("It is written in $where, sir, but I may not touch the screen. The last tap has to be yours.", "It is written in $where, but screen control is off. The owner has to tap send himself.")
        Bus.mini.value = true
        val called = System.currentTimeMillis()
        var t0 = called
        fun past() = System.currentTimeMillis() - t0
        var front = 0L
        var wrote = false
        while (true) {
            delay(250)
            if (Apps.locked() && System.currentTimeMillis() - called < 45_000) { t0 = System.currentTimeMillis(); continue }           // he is putting his finger on the sensor
            if (past() > 16_000) {
                JLog.i("chat", "$where: ${if (front == 0L) "it never came to the front, ${h.app()} is there" else "no box with the words; there are: ${h.names()}"}")
                throw Snag("$where has not opened that conversation, sir. Nothing has been sent.", "$where did not show the conversation within 16 seconds, so nothing was sent. Perhaps that person does not use $where, or something else is in the way: read_screen shows it.")
            }
            if (pkgs.isNotEmpty() && h.app() !in pkgs) continue
            if (front == 0L) front = past() + 1
            if (text == null) { if (h.sendButton(null) != null) break else continue }
            if (h.holding(text) != null) break
            if (!wrote && past() - front > 3000) h.boxes().lastOrNull { it.isEnabled && !it.isPassword }?.let {
                wrote = true
                JLog.i("chat", "$where has left the box empty, writing it himself")
                h.write(it, text)
            }
        }
        delay(200)                                                         // the button changes from a microphone to an arrow
        fun gone() = if (text != null) h.holding(text) == null && (pkgs.isEmpty() || h.app() in pkgs || h.app() == ctx.packageName) else h.sendButton(null) == null
        suspend fun left(ms: Long): Boolean {
            val end = System.currentTimeMillis() + ms
            while (System.currentTimeMillis() < end) {
                delay(200)
                if (gone()) { delay(250); if (gone()) return true }
            }
            return false
        }
        for (round in 0 until 3) {
            val b = h.sendButton(text)
            if (b == null) { delay(700); continue }
            h.tap(b)
            if (left(2600)) return JLog.i("chat", "$where: gone after ${past()} ms, ${b.label}")
            // some buttons only believe a real finger
            b.node.refresh()
            b.node.getBoundsInScreen(b.box)
            h.touch(b.box.exactCenterX(), b.box.exactCenterY(), 60)
            if (left(2600)) return JLog.i("chat", "$where: gone after ${past()} ms, touched ${b.label}")
        }
        JLog.i("chat", "$where: the words will not leave; there are: ${h.names()}")
        throw Snag("It is written in $where, sir, but its send button does not answer me. One tap from you will do.", "It is written in $where, but the send button did not react, so it is NOT sent. The owner has to tap it.")
    }

    // ------------------------------------------------------------------ chats that know people only by name

    private val otherDoors = Regex("story|stories|feed|reel|post|note|composer|status|spotlight", RegexOption.IGNORE_CASE)

    /** Hands the words to the app the way "Share" does, finds the person in its list, and only then asks him, with the name that stands there. */
    private suspend fun byName(p: Place, who: String, text: String): Out {
        val h = JarvisAccessibility.self ?: return PhoneTools.noHands()
        val pkg = there(p)!!
        val i = Intent(Intent.ACTION_SEND).setType("text/plain").setPackage(pkg).putExtra(Intent.EXTRA_TEXT, text)
        val doors = runCatching { ctx.packageManager.queryIntentActivities(i, 0).map { it.activityInfo } }.getOrDefault(emptyList())
        val door = doors.firstOrNull { Regex("direct|chat|thread|messag", RegexOption.IGNORE_CASE).containsMatchIn(it.name.substringAfterLast('.')) } ?: doors.firstOrNull { !otherDoors.containsMatchIn(it.name.substringAfterLast('.')) } ?: doors.firstOrNull()
        val byHand = "Do it on the screen instead: open_app ${p.nice} with more=true, find \"$who\" with its search, open the conversation, type_text the message, tap send."
        door ?: return fail("${p.nice} takes no text from other apps. $byHand")
        Kit.tell("One moment, sir. ${p.nice} knows people only by name.")
        Bus.mini.value = true
        if (!Apps.start(i.setClassName(door.packageName, door.name))) return fail("${p.nice} did not open. $byHand")
        val t0 = System.currentTimeMillis()
        while (h.app() != pkg && System.currentTimeMillis() - t0 < 8000) delay(250)
        delay(1200)
        val him = person(h, who) ?: return fail("${p.nice} is open on its list of people with the message ready to go, but nobody there is called \"$who\". Nothing has been sent. Look for that person with scroll and type_text, or ask how the profile is called; then tap that person and send.")
        val name = him.label.split(',', '\n', '•', '·').first().trim().take(40)
        // some lists have a send button in every row, others one for all of them at the bottom that comes alive with the first tick
        val own = h.sendButton(null, him.box)?.takeIf { it.box.centerY() in him.box.top..him.box.bottom }
        if (own == null) {
            h.tap(him)
            delay(900)
        }
        return Kit.askFirst("${p.nice} to ${Words.latin(name)}: ${Words.latin(text)}. Shall I send it, sir?", "${p.nice} до $name: „$text“", no = { repeat(2) { h.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK) } }, said = "Sent, sir.") {
            // the button of the list itself; it says so when it has done it, or the list closes
            val t1 = System.currentTimeMillis()
            var sent = false
            while (!sent && System.currentTimeMillis() - t1 < 9000) {
                fun button() = if (own != null) h.sendButton(null, him.box)?.takeIf { it.box.centerY() in him.box.top..him.box.bottom } else h.sendButton(null) ?: h.sendButton(text)
                val b = button()
                if (b == null) { delay(400); continue }
                h.tap(b)
                for (k in 0 until 8) { delay(300); if (h.app() != pkg || button() == null) { sent = true; break } }
            }
            if (!sent) {
                JLog.i("chat", "${p.nice}: not sent; there are: ${h.names()}")
                throw Snag("The message to ${Words.latin(name)} is ready in ${p.nice}, sir, but its send button does not answer me. One tap from you will do.", "It is ready in ${p.nice}, but the send button did not react, so it is NOT sent. The owner has to tap it.")
            }
            JLog.i("chat", "${p.nice}: sent from the list")
            "Sent to $name in ${p.nice}."
        }
    }

    /** One of those who are in the list already, or somebody its search brings up, in either alphabet. */
    private suspend fun person(h: JarvisAccessibility, who: String): JarvisAccessibility.Item? {
        val high = ctx.resources.displayMetrics.heightPixels
        fun rows() = h.scan(150).filter { it.kind != "field" && it.label.length in 2..120 && it.box.centerY() > high * .1f && it.box.height() < high * .25f }
        fun best(least: Double) = Words.best(who, rows(), least) { i -> listOf(i.label.split(',', '\n', '•', '·').first().trim(), i.label) }.let { l -> l.firstOrNull { it.first.kind == "button" && it.second > l[0].second - .05 } ?: l.firstOrNull() }?.first
        best(.88)?.let { return it }
        for (name in listOf(who, Words.latin(who)).distinct()) {
            if (h.type(name, null) != "typed") {
                val glass = h.scan(150).firstOrNull { i -> i.kind != "text" && listOf("search", "търс").any { it in i.label.lowercase() } } ?: return null
                h.tap(glass)
                delay(700)
                if (h.type(name, null) != "typed") return null
            }
            for (k in 0 until 8) { delay(400); best(.8)?.let { return it } }
        }
        return null
    }
}
