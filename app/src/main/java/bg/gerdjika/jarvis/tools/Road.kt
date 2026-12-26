package bg.gerdjika.jarvis.tools

import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.PowerManager
import bg.gerdjika.jarvis.core.Bus
import bg.gerdjika.jarvis.core.JLog
import bg.gerdjika.jarvis.core.Prefs
import bg.gerdjika.jarvis.core.Words
import bg.gerdjika.jarvis.service.JarvisAccessibility
import bg.gerdjika.jarvis.service.JarvisNotifications
import kotlinx.coroutines.delay

/** Behind the wheel the navigation belongs in front of him. Whatever has to be done elsewhere is done quickly, and then the map is back. */
object Road {
    const val WAZE = "com.waze"
    const val MAPS = "com.google.android.apps.maps"
    private val guides = setOf(WAZE, MAPS, "com.sygic.aura", "app.organicmaps", "com.here.app.maps", "net.osmand", "net.osmand.plus", "cz.seznam.mapy")
    private val am get() = Kit.ctx.getSystemService(AudioManager::class.java)

    /** The navigation he is looking at; in driving mode also the one that something else has just covered. */
    fun guide(): String? {
        val a = JarvisAccessibility.self?.app() ?: Bus.front.value
        if (a in guides) return a
        return if (driving) JarvisNotifications.self?.ongoing(guides) else null
    }

    fun busy() = guide() != null

    /** Cheap enough for the ear, which asks at every word that sounds like his name. */
    val on get() = driving || Bus.front.value in guides

    // ------------------------------------------------------------------ when the journey is over

    private const val MIN = 60_000L
    /** When the map was last in front of him. */
    @Volatile private var mapAt = 0L
    @Volatile private var looked = 0L

    /** Told by whoever sees the apps come and go, before [pkg] takes the place of the one that was there. */
    fun seen(pkg: String) { if (pkg in guides || Bus.front.value in guides) mapAt = System.currentTimeMillis() }

    private fun car() = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP }

    fun mark(on: Boolean) {
        Prefs.driving = on
        if (!on) return
        Prefs.driveFrom = System.currentTimeMillis()
        Prefs.driveCar = car()
        looked = 0
    }

    /** For the test phone: he has arrived long ago. */
    fun longAgo() {
        Prefs.driveFrom = System.currentTimeMillis() - 120 * MIN
        mapAt = System.currentTimeMillis() - 25 * MIN
        looked = 0
    }

    /** Why the journey must be over, or null for as long as it may still be going on. [on]: how long the mode has been on; [away]: how long the map has not been in front. */
    internal fun over(on: Long, away: Long, inFront: Boolean, awake: Boolean, wifi: Boolean, running: Boolean, hadCar: Boolean, hasCar: Boolean): String? = when {
        on > 600 * MIN -> "ten hours are enough for anybody"
        inFront -> if (!awake && wifi && on > 10 * MIN) "the screen is dark and the phone is on Wi-Fi" else null
        away < 10 * MIN -> null
        wifi -> "the map has been gone for a while and the phone is on Wi-Fi"
        hadCar && !hasCar -> "the car is gone"
        away > 20 * MIN && !running -> "the map is closed"
        else -> null
    }

    /** The mode ends by itself. Nobody tells his phone that he has stopped driving, and messages read aloud are not meant for the living room. */
    val driving: Boolean
        get() {
            if (!Prefs.driving) return false
            val now = System.currentTimeMillis()
            if (now - looked < MIN / 2) return true
            looked = now
            val cm = Kit.ctx.getSystemService(ConnectivityManager::class.java)
            val wifi = cm.getNetworkCapabilities(cm.activeNetwork)?.let { it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && it.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) } == true
            val inFront = Bus.front.value in guides && !Bus.screenOpen.value
            val here = car()
            if (here) Prefs.driveCar = true
            val why = over(
                now - Prefs.driveFrom, if (inFront) 0 else now - maxOf(mapAt, Prefs.driveFrom), inFront, Kit.ctx.getSystemService(PowerManager::class.java).isInteractive,
                wifi, JarvisNotifications.self?.ongoing(guides) != null, Prefs.driveCar, here
            ) ?: return true
            Prefs.driving = false
            JLog.i("road", "the journey is over: $why")
            return false
        }

    private fun app(): String? = listOf(if (Prefs.navApp == "waze") WAZE else MAPS, WAZE, MAPS).firstOrNull { Apps.has(it) }
    private fun nice(pkg: String) = when (pkg) { WAZE -> "Waze"; MAPS -> "Google Maps"; else -> Apps.byPackage(pkg)?.label ?: "the navigation" }

    /** Said so often that they had better lie ready. */
    val lines = listOf("Driving mode, sir. Waze is up, and I shall read you your messages.", "Driving mode, sir. Waze is up.", "Welcome back, sir.", "Waze is showing what it has found, sir. One tap on the right one is left to you.")

    /** "Шофирам": messages are read to him, the sound is loud enough for an engine, and the navigation is open. */
    suspend fun start(place: String): Out {
        mark(true)
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        if (am.getStreamVolume(AudioManager.STREAM_MUSIC) < max * .7f) runCatching { am.setStreamVolume(AudioManager.STREAM_MUSIC, Math.round(max * .7f), 0) }          // never softer than he has it
        val reads = JarvisNotifications.self != null
        JLog.i("road", "driving mode on${if (place.isEmpty()) "" else ", with a destination"}${if (reads) "" else ", but no access to messages"}")
        val note = if (reads) "Messages are read aloud as they come and can be answered by voice, calls are announced." else "Messages cannot be read aloud: Jarvis has no access to notifications; it is one switch in the setup screen of Jarvis."
        if (place.isNotBlank()) return World.navigate(place, "", "drive").let { o -> if (o.ok) Out(true, "Driving mode is on. $note ${o.data}", o.speak, end = true) else Out(false, "Driving mode is on, but: ${o.data}") }
        val p = app() ?: return ok("Driving mode is on. $note No navigation app is installed.", "Driving mode, sir. I shall read your messages; you mind the road.")
        val there = JarvisAccessibility.self?.app() == p
        if (!there) {
            Lock.need()
            if (!Apps.front(p)) return ok("Driving mode is on. $note ${nice(p)} did not open.", "Driving mode, sir, but ${nice(p)} would not open.")
        }
        return Out(true, "Driving mode is on. $note ${nice(p)} is open.", if (reads) "Driving mode, sir. ${nice(p)} is up, and I shall read you your messages." else "Driving mode, sir. ${nice(p)} is up.", end = true)
    }

    fun stop(): Out {
        mark(false)
        JLog.i("road", "driving mode off")
        return Out(true, "Driving mode is off.", "Welcome back, sir.", end = true)
    }

    /** What may lead him away from the map, and is over as soon as it is done. A video he wants to see, and an app he has asked for, stay where they are. */
    fun trip(name: String, video: Boolean) = name in setOf("play_music", "send_message", "reply_to_message", "confirm", "switch_setting", "set_alarm", "set_timer", "radio") && !video

    /** Back to the map; the music goes on meanwhile. */
    suspend fun back(guide: String) {
        val h = JarvisAccessibility.self
        if (Apps.locked() || h != null && h.app() == guide || am.mode == AudioManager.MODE_IN_CALL || am.mode == AudioManager.MODE_IN_COMMUNICATION) return
        val music = am.isMusicActive
        if (!Apps.front(guide)) return
        JLog.i("road", "back to ${nice(guide)}")
        if (music) { delay(1100); Music.goOn() }
    }

    private val off = setOf("go now", "go", "drive", "start", "start now", "lets go", "тръгни", "тръгвай", "тръгваме", "тръгни сега", "давай", "старт", "отиди", "отиди сега", "напред", "навигирай", "шофирай", "започни").map { Words.norm(it) }.toSet()

    /** Given a name and no more, Waze only looks for it. The first result that is really called so is pressed, and then the button that sets off. */
    suspend fun choose(place: String): Out {
        val rest = Out(true, "Waze shows what it has found for $place, but none of it has been pressed. One tap on the right one is left for him.", "Waze is showing what it has found, sir. One tap on the right one is left to you.", end = true)
        val h = JarvisAccessibility.self ?: return rest
        Bus.mini.value = true
        val high = Kit.ctx.resources.displayMetrics.heightPixels
        val t0 = System.currentTimeMillis()
        var pressed = false
        while (System.currentTimeMillis() - t0 < 11_000) {
            delay(600)
            if (h.app() != WAZE) continue
            val l = h.scan(130).filter { it.kind != "text" && it.kind != "field" && it.label.isNotBlank() }
            l.firstOrNull { Words.norm(it.label) in off }?.let {
                h.tap(it)
                JLog.i("road", "setting off")
                return Out(true, "Navigation to $place started.", "Plotting a course, sir.", end = true)
            }
            if (pressed) continue
            val hit = l.filter { it.box.centerY() > high * .14f }.map { it to Words.score(place, it.label) }.filter { it.second > .74 }.maxByOrNull { it.second }?.first ?: continue
            h.tap(hit)
            pressed = true
            JLog.i("road", "pressed a search result")
        }
        return if (pressed) Out(true, "Waze has opened $place.", "Here it is, sir. Waze only wants your word to set off.", end = true) else rest
    }
}
