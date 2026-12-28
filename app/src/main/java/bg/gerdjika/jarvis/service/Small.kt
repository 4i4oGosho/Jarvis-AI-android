package bg.gerdjika.jarvis.service

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.RemoteViews
import androidx.core.app.NotificationCompat
import bg.gerdjika.jarvis.App
import bg.gerdjika.jarvis.R
import bg.gerdjika.jarvis.core.JLog
import bg.gerdjika.jarvis.core.Prefs
import bg.gerdjika.jarvis.tools.Modes
import bg.gerdjika.jarvis.tools.Music
import bg.gerdjika.jarvis.tools.Reminders
import bg.gerdjika.jarvis.ui.AssistActivity
import bg.gerdjika.jarvis.ui.MainActivity

/** Comes back after a restart or an update. */
class WakeReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) {
        JLog.i("boot", i.action ?: "")
        Reminders.rearm()
        // As the default assistant the phone starts us itself, with the microphone allowed. Otherwise this may be refused.
        if (Prefs.listening && JarvisService.live?.hearing != true) JarvisService.start(ctx)
    }
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) {
        if (i.action == Rooster.RING) {
            JLog.i("rooster", "it is time")
            JarvisService.start(ctx, JarvisService.ROUSE)
            return
        }
        if (i.action == Rooster.VIGIL) {
            JarvisService.start(ctx, JarvisService.VIGIL)
            return
        }
        val r = Reminders.fired(i.getIntExtra("id", 0)) ?: return
        JLog.i("remind", if (r.command) "command due" else "reminder due")
        if (!r.command) {
            val pi = PendingIntent.getActivity(ctx, r.id, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            ctx.getSystemService(android.app.NotificationManager::class.java).notify(
                r.id, NotificationCompat.Builder(ctx, App.CH_REMIND).setSmallIcon(R.drawable.ic_orb).setContentTitle("Напомняне").setContentText(r.text)
                    .setStyle(NotificationCompat.BigTextStyle().bigText(r.text)).setContentIntent(pi).setAutoCancel(true).setPriority(NotificationCompat.PRIORITY_HIGH).build()
            )
        }
        if (!JarvisService.start(ctx, JarvisService.REMIND) { putExtra("text", r.text).putExtra("command", r.command) } && r.command && r.text != Modes.FOCUS_OVER) {
            // asked for beforehand, and now there is nobody to do it: that must not pass in silence
            val what = if (r.text == Music.NAP) "спри музиката" else r.text
            val pi = PendingIntent.getActivity(ctx, r.id, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            ctx.getSystemService(android.app.NotificationManager::class.java).notify(
                r.id, NotificationCompat.Builder(ctx, App.CH_REMIND).setSmallIcon(R.drawable.ic_orb).setContentTitle("Не го направих, сър").setContentText(if (Prefs.off) "„$what“. Джарвис е спрян" else "„$what“. Отворете Jarvis")
                    .setContentIntent(pi).setAutoCancel(true).setPriority(NotificationCompat.PRIORITY_HIGH).build()
            )
        }
    }
}

/** A button in quick settings. */
class TalkTile : TileService() {
    override fun onStartListening() {
        qsTile?.apply {
            state = if (JarvisService.live != null && Prefs.listening) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            updateTile()
        }
    }

    @Suppress("DEPRECATION", "StartActivityAndCollapseDeprecated")
    override fun onClick() {
        val i = Intent(this, AssistActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= 34) startActivityAndCollapse(PendingIntent.getActivity(this, 5, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        else startActivityAndCollapse(i)
    }
}

/** The orb on the home screen: one touch and he listens. */
class OrbWidget : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, m: AppWidgetManager, ids: IntArray) {
        for (id in ids) {
            val v = RemoteViews(ctx.packageName, R.layout.orb_widget)
            v.setOnClickPendingIntent(
                R.id.widget_root,
                PendingIntent.getActivity(ctx, 6, Intent(ctx, AssistActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            )
            m.updateAppWidget(id, v)
        }
    }
}
