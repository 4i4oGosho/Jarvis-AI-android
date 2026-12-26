package bg.gerdjika.stub

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.LinearLayout
import android.widget.TextView

/** The navigation: given a point it sets off, given a name it only shows what it has found, and it says for as long as it is at work that it is. */
class Guide : Activity() {
    private val hand = Handler(Looper.getMainLooper())
    private lateinit var page: LinearLayout
    private var way = ""

    private fun log(s: String) { Log.i("Stub", "waze: $s") }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(40, 320, 40, 40); setBackgroundColor(0xFF22303C.toInt()) }
        setContentView(page)
        open(intent)
    }

    override fun onNewIntent(i: Intent) { super.onNewIntent(i); open(i) }
    override fun onResume() { super.onResume(); log("in front") }
    override fun onPause() { super.onPause(); log("covered") }

    private fun line(t: String, tap: (() -> Unit)? = null) = page.addView(TextView(this).apply {
        text = t; textSize = 22f; setTextColor(-1); setPadding(20, 40, 20, 40)
        if (tap != null) setOnClickListener { tap() }
    })

    private fun drive(to: String) {
        way = to
        log("NAVIGATING to $to")
        page.removeAllViews()
        line("3.2 km  Е-79"); line("Към $to")
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("way", "Way", NotificationManager.IMPORTANCE_LOW))
        nm.notify(3, Notification.Builder(this, "way").setSmallIcon(android.R.drawable.ic_menu_directions).setContentTitle("Waze").setOngoing(true).build())
    }

    private fun open(i: Intent?) {
        val u = i?.data
        log("opened with ${i?.action} ${u ?: ""}")
        if (u == null) { if (way.isEmpty()) { page.removeAllViews(); line("Накъде?") }; return }
        u.getQueryParameter("ll")?.let { return drive(it) }
        val q = u.getQueryParameter("q").orEmpty()
        page.removeAllViews()
        line("Търся…")
        hand.postDelayed({
            page.removeAllViews()
            line("Reklama 24, 0.4 km") { log("WRONG RESULT") }
            line("$q, бул. Марица 5, 3 km") {
                log("result pressed")
                page.removeAllViews()
                line(q); line("Добави спирка") { log("WRONG BUTTON") }; line("Тръгни") { drive(q) }
            }
            line("Нещо друго, 9 km") { log("WRONG RESULT") }
        }, 1500)
    }
}
