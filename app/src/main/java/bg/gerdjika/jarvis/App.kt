package bg.gerdjika.jarvis

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.media.AudioAttributes
import bg.gerdjika.jarvis.core.JLog
import bg.gerdjika.jarvis.core.Prefs
import bg.gerdjika.jarvis.core.Vault
import bg.gerdjika.jarvis.voice.Voice

class App : Application() {

    override fun onCreate() {
        super.onCreate()
        self = this
        JLog.init(this)
        Prefs.init(this)
        if (!Prefs.offKnown) {                                           // whoever has pressed the old button meant the new one
            Prefs.offKnown = true
            if (Prefs.setupSeen && !Prefs.listening) { Prefs.off = true; Prefs.listening = true }
        }
        Vault.init(this)
        Voice.init(this)
        runCatching { bg.gerdjika.jarvis.brain.Past.show() }
        // test builds: a small orb from the very first picture on, on a machine that has no graphics chip
        if (BuildConfig.QA && android.provider.Settings.Global.getInt(contentResolver, "jarvis_calm", 0) == 1) Prefs.qaCalm = true

        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CH_LISTEN, "Запис, пауза и радио", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Показва се, докато записва, свири радио, на пауза е или не може да слуша"
                setShowBadge(false)
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_QUIET, "Джарвис е на линия", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Казва само, че Джарвис чака да го повикате. Може спокойно да го изключите, той ще продължи да слуша."
                setShowBadge(false)
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_REMIND, "Напомняния", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Напомнянията, които сте поискали от Джарвис"
                enableVibration(true)
                setSound(
                    android.provider.Settings.System.DEFAULT_NOTIFICATION_URI,
                    AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_EVENT).build()
                )
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_WAKE, "Събуждане на екрана", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Показва Джарвис върху заключен екран"
                setSound(null, null)
                enableVibration(false)
            }
        )

        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            JLog.crash(t.name, e)
            runCatching { Prefs.sp.edit().putLong("fellAt", System.currentTimeMillis()).commit() }      // at once: there is no later
            prev?.uncaughtException(t, e)
        }
    }

    companion object {
        lateinit var self: App
            private set
        const val CH_LISTEN = "listen"
        const val CH_QUIET = "quiet"
        const val CH_REMIND = "remind"
        const val CH_WAKE = "wake"
    }
}
