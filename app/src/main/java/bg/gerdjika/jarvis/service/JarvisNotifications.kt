package bg.gerdjika.jarvis.service

import android.app.Notification
import android.app.RemoteInput
import android.content.ComponentName
import android.content.Intent
import android.media.session.MediaSessionManager
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import bg.gerdjika.jarvis.core.JLog
import bg.gerdjika.jarvis.core.Words
import bg.gerdjika.jarvis.tools.Guard
import bg.gerdjika.jarvis.tools.Music
import bg.gerdjika.jarvis.tools.Triggers
import bg.gerdjika.jarvis.tools.press

/** Lets Jarvis read messages aloud, answer them, and announce who is calling. */
class JarvisNotifications : NotificationListenerService() {

    class Note(val sbn: StatusBarNotification, val app: String, val title: String, val text: String, val at: Long)

    private val players = MediaSessionManager.OnActiveSessionsChangedListener { runCatching { Music.learn() } }

    override fun onListenerConnected() {
        self = this
        JLog.i("notes", "connected")
        runCatching { activeNotifications?.forEach(::tidy) }
        runCatching { getSystemService(MediaSessionManager::class.java).addOnActiveSessionsChangedListener(players, ComponentName(this, JarvisNotifications::class.java)) }
    }

    override fun onListenerDisconnected() {
        self = null
        runCatching { getSystemService(MediaSessionManager::class.java).removeOnActiveSessionsChangedListener(players) }
    }

    override fun onDestroy() {
        self = null
        super.onDestroy()
    }

    /** Puts away the notification that only says "I am here", for ten years. Android then keeps it hidden by itself, after a restart too. */
    private fun tidy(s: StatusBarNotification) {
        if (s.packageName != packageName || s.id != JarvisService.SILENT) return tidyOrb(s)
        runCatching { snoozeNotification(s.key, 10L * 365 * 24 * 3600_000) }.onSuccess { JLog.i("notes", "put my own notification away") }.onFailure { JLog.w("notes", "putting my own notification away", it) }
    }

    /** Android itself remarks that "Jarvis is displaying over other apps" for as long as the orb is there. He can see that. */
    private fun tidyOrb(s: StatusBarNotification) {
        if (s.packageName != "android" || !s.notification.channelId.orEmpty().let { "AlertWindow" in it && packageName in it }) return
        runCatching { snoozeNotification(s.key, 10L * 365 * 24 * 3600_000) }.onSuccess { JLog.i("notes", "put the remark about the orb away") }.onFailure { JLog.w("notes", "putting the remark about the orb away", it) }
    }

    /** Is it still there for everybody to see? Null when he is not allowed to look. */
    fun untidy(): Boolean? = runCatching { activeNotifications?.any { it.packageName == packageName && it.id == JarvisService.SILENT } }.getOrNull()

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName == packageName || sbn.packageName == "android") return tidy(sbn)
        val n = sbn.notification
        val fresh = System.currentTimeMillis() - n.`when` < 60_000 || n.`when` == 0L
        if (n.category == Notification.CATEGORY_CALL) {
            JarvisService.live?.onIncomingCall(describe(sbn), n)
        } else if (fresh && !sbn.isOngoing && n.flags and Notification.FLAG_GROUP_SUMMARY == 0 && replyAction(n) != null) {
            val note = describe(sbn)
            JarvisService.live?.onMessage(note)
            if (Triggers.wants("message")) Triggers.happened("message", note.title, note.app, "${note.title} ${note.app}")
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        if (sbn.notification.category == Notification.CATEGORY_CALL && (Caller.note == null || Caller.note?.sbn?.key == sbn.key)) JarvisService.live?.onCallGone()
    }

    /** The call that is waiting to be answered, if one of the notifications is about that. */
    fun call(): Pair<Note, Notification>? = runCatching { activeNotifications }.getOrNull()
        ?.firstOrNull { it.packageName != packageName && it.notification.category == Notification.CATEGORY_CALL && Caller.wants(it.notification) }?.let { describe(it) to it.notification }

    fun describe(s: StatusBarNotification): Note {
        val e = s.notification.extras
        val pm = packageManager
        val app = runCatching { pm.getApplicationLabel(pm.getApplicationInfo(s.packageName, 0)).toString() }.getOrDefault(s.packageName)
        val title = (e.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE) ?: e.getCharSequence(Notification.EXTRA_TITLE))?.toString().orEmpty()
        val big = e.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()
        val msgs = runCatching {
            @Suppress("DEPRECATION")
            Notification.MessagingStyle.Message.getMessagesFromBundleArray(e.getParcelableArray(Notification.EXTRA_MESSAGES))
                .takeLast(4).joinToString(" / ") { m -> (m.senderPerson?.name?.let { "$it: " } ?: "") + m.text }
        }.getOrDefault("")
        val text = msgs.ifEmpty { big ?: e.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty() }
        return Note(s, app, title, Guard.hideCodes(text).take(600), s.postTime)
    }

    fun list(): List<Note> = runCatching { activeNotifications.toList() }.getOrDefault(emptyList())
        .filter { !it.isOngoing && it.packageName != packageName && it.notification.flags and Notification.FLAG_GROUP_SUMMARY == 0 }
        .filter { !Guard.isPrivate(it.packageName) && it.packageName != "android" && it.packageName != "com.android.systemui" }
        .map { describe(it) }.filter { it.title.isNotBlank() || it.text.isNotBlank() }
        .sortedByDescending { it.at }

    private fun replyAction(n: Notification): Notification.Action? =
        n.actions?.firstOrNull { a -> a.remoteInputs?.any { it.allowFreeFormInput } == true }

    fun hasFrom(pkg: String, since: Long) = pkg.isNotEmpty() && runCatching { activeNotifications.any { it.packageName == pkg && it.postTime >= since } }.getOrDefault(false)

    /** Which of these apps is at work at this moment, whether or not it is in front: the navigation says so for as long as it guides him. */
    fun ongoing(of: Set<String>): String? = runCatching { activeNotifications.filter { it.packageName in of && it.isOngoing }.maxByOrNull { it.postTime }?.packageName }.getOrNull()

    fun findReplyable(who: String): Note? {
        val l = list().filter { replyAction(it.sbn.notification) != null }
        if (who.isBlank()) return l.firstOrNull()
        return Words.best(who, l, 0.7) { listOf(it.title, it.app, "${it.title} ${it.app}") }.firstOrNull()?.first
    }

    fun reply(note: Note, text: String): Boolean {
        val a = replyAction(note.sbn.notification) ?: return false
        val inputs = a.remoteInputs
        val i = Intent().addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
        val b = Bundle()
        for (r in inputs) b.putCharSequence(r.resultKey, text)
        RemoteInput.addResultsToIntent(inputs, i, b)
        return a.actionIntent.press(i)
    }

    fun clear(app: String): Int {
        val l = list().filter { app.isBlank() || Words.score(app, it.app) > 0.75 || Words.score(app, it.title) > 0.8 }
        for (n in l) runCatching { cancelNotification(n.sbn.key) }
        return l.size
    }

    companion object {
        @Volatile var self: JarvisNotifications? = null
            private set
    }
}
