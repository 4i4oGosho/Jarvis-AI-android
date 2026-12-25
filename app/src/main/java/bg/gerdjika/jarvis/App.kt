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
        Vault.init(this)
        Voice.init(this)

        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CH_LISTEN, "Джарвис слуша", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Постоянното известие, докато Джарвис чака да го повикате"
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
            prev?.uncaughtException(t, e)
        }
    }

    companion object {
        lateinit var self: App
            private set
        const val CH_LISTEN = "listen"
        const val CH_REMIND = "remind"
        const val CH_WAKE = "wake"
    }
}
