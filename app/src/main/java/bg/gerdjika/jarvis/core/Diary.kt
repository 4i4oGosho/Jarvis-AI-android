package bg.gerdjika.jarvis.core

import android.app.ActivityManager
import android.app.NotificationManager
import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.core.content.FileProvider
import bg.gerdjika.jarvis.BuildConfig
import bg.gerdjika.jarvis.brain.Claude
import bg.gerdjika.jarvis.service.JarvisAccessibility
import bg.gerdjika.jarvis.service.JarvisNotifications
import bg.gerdjika.jarvis.service.JarvisService
import bg.gerdjika.jarvis.tools.Apps
import bg.gerdjika.jarvis.tools.Music
import bg.gerdjika.jarvis.ui.Steps
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** The log as a file that can leave the phone, and only by the owner's own hand. The first page says what kind of phone it comes from. */
object Diary {
    const val NAME = "Jarvis-log.txt"

    private fun head(ctx: Context) = buildString {
        fun line(what: String, f: () -> Any?) { append(what).append(": ").append(runCatching { f().toString() }.getOrElse { "? $it" }).append('\n') }
        val at = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US)
        line("jarvis") { "${BuildConfig.VERSION_NAME} ${if (BuildConfig.FULL) "full" else "lite"}, written ${at.format(Date())}" }
        line("phone") { "${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (${Build.VERSION.SDK_INT}), ${Build.DISPLAY}" }
        line("claude") { "key ${Claude.hasKey}, wanted ${Prefs.claude}, ready ${Claude.ready}${Prefs.claudeWhy.let { if (it.isEmpty()) "" else ", trouble with the $it" }}, ${Prefs.claudeAsked} questions for ${Claude.price(Claude.spent)} of ${Prefs.claudeCap}" }
        line("mind") { "${Vault.geminiKeys.size} keys, hears through ${Prefs.recognizer}, live ${Prefs.liveMode}, answers in ${Prefs.replyLanguage}" }
        line("ear") {
            val s = JarvisService.live
            "sent away ${Prefs.off}, service ${s != null}, hearing ${s?.hearing}, waiting for the name ${s?.mic?.wakeOn}, wanted ${Prefs.listening}, only while charging ${Prefs.onlyCharging}, threshold ${Prefs.wakeThreshold}, taught ${Prefs.wakeCalibrated}, his level ${Prefs.hisLevel}"
        }
        line("hands") { "${JarvisAccessibility.self != null}, notifications ${JarvisNotifications.self != null}" }
        line("missing") { Steps.all.filter { !it.done(ctx) }.joinToString { it.key }.ifEmpty { "nothing" } }
        line("notification") { "hidden ${Prefs.hideNotice}, allowed ${ctx.getSystemService(NotificationManager::class.java).areNotificationsEnabled()}" }
        line("players") { "${Music.names.filter { Apps.has(it.key) }.values.joinToString()}; prefers ${Prefs.musicApp}, last ${Prefs.lastMusicApp}" }
        line("voice") { "${Prefs.voiceEngine}, speed ${Prefs.voiceSpeed}" }
        // why the phone has ended him before: his own mistakes, freezing, or somebody saving battery
        runCatching {
            for (x in ctx.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(null, 0, 10))
                append("ended: ").append(at.format(Date(x.timestamp))).append(" reason ").append(x.reason).append(", importance ").append(x.importance).append(", ").append(x.description).append('\n')
        }
    }

    private fun text(ctx: Context) = head(ctx) + "\n" + JLog.all()

    /** Through any app he picks. What travels is a copy; the living file is out of everybody's reach. */
    fun share(ctx: Context) {
        val f = File(File(ctx.cacheDir, "share").apply { mkdirs() }, NAME)
        f.writeText(text(ctx))
        val u = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
        val i = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_STREAM, u).putExtra(Intent.EXTRA_SUBJECT, NAME).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        i.clipData = ClipData.newRawUri(NAME, u)
        ctx.startActivity(Intent.createChooser(i, "Изпрати дневника").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION))
        JLog.i("diary", "offered to other apps, ${f.length() / 1024} KB")
    }

    /** Into Downloads, where every app looks first. An older copy makes room for the new one. Returns the name it was given. */
    fun save(ctx: Context): String {
        val r = ctx.contentResolver
        val shelf = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        runCatching { r.delete(shelf, "${MediaStore.Downloads.DISPLAY_NAME} LIKE ?", arrayOf("Jarvis-log%")) }       // only ever finds his own
        val u: Uri = r.insert(shelf, ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, NAME)
            put(MediaStore.Downloads.MIME_TYPE, "text/plain")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }) ?: error("Downloads did not take the file")
        r.openOutputStream(u)!!.use { it.write(text(ctx).toByteArray()) }
        r.update(u, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
        val name = r.query(u, arrayOf(MediaStore.Downloads.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } ?: NAME
        JLog.i("diary", "saved as $name")
        return name
    }
}
