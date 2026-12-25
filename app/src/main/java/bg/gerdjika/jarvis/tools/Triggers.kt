package bg.gerdjika.jarvis.tools

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import bg.gerdjika.jarvis.core.Bus
import bg.gerdjika.jarvis.core.Card
import bg.gerdjika.jarvis.core.JLog
import bg.gerdjika.jarvis.core.Words
import bg.gerdjika.jarvis.service.JarvisAccessibility
import bg.gerdjika.jarvis.service.JarvisNotifications
import bg.gerdjika.jarvis.service.JarvisService
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/** "Когато …, направи …": commands that wait for something to happen instead of for a time. */
object Triggers {
    /** [from] and [to] are minutes of the day, -1 for any time. [often] is always, daily or once. [near] is how many metres from a place count as being there. */
    class Rule(
        val id: Int, val on: String, val what: String, val command: String, val aloud: Boolean, val often: String,
        val from: Int = -1, val to: Int = -1, val lat: Double = 0.0, val lon: Double = 0.0, val near: Int = 170, val last: Long = 0L,
    ) {
        fun at(t: Long) = Rule(id, on, what, command, aloud, often, from, to, lat, lon, near, t)
    }

    val kinds = listOf("charger_on", "charger_off", "battery_below", "headphones_on", "headphones_off", "wifi_on", "wifi_off", "message", "app_opened", "unlocked", "arrive", "leave")

    private val ctx get() = Kit.ctx
    private val file get() = File(ctx.filesDir, "triggers.json")
    private val main = Handler(Looper.getMainLooper())

    @Volatile private var memory: List<Rule>? = null

    @Synchronized
    fun all(): List<Rule> = memory ?: load().also { memory = it }

    private fun load(): List<Rule> = runCatching {
        val a = JSONArray(file.readText())
        (0 until a.length()).map { a.getJSONObject(it) }.map { o ->
            Rule(
                o.getInt("id"), o.getString("on"), o.optString("what"), o.getString("command"), o.optBoolean("aloud"), o.optString("often", "always"),
                o.optInt("from", -1), o.optInt("to", -1), o.optDouble("lat", 0.0), o.optDouble("lon", 0.0), o.optInt("near", 170), o.optLong("last")
            )
        }
    }.getOrDefault(emptyList())

    @Synchronized
    private fun save(l: List<Rule>) {
        memory = l
        file.writeText(json(l))
    }

    private fun json(l: List<Rule>) = JSONArray().apply {
        l.forEach { r ->
            put(
                JSONObject().put("id", r.id).put("on", r.on).put("what", r.what).put("command", r.command).put("aloud", r.aloud).put("often", r.often)
                    .put("from", r.from).put("to", r.to).put("lat", r.lat).put("lon", r.lon).put("near", r.near).put("last", r.last)
            )
        }
    }.toString()

    // ------------------------------------------------------------------ does it fit

    /** Words that say what kind of thing it is, but not which one. */
    private val plain = listOf(
        "слушалки", "слушалките", "колона", "колонка", "колонката", "колата", "кола", "моите", "моята", "ми", "на", "от", "мрежата", "приложението", "съобщение",
        "headphones", "headset", "earbuds", "speaker", "car", "the", "my", "any", "wifi", "network", "app", "message", "from"
    ).map { Words.norm(it) }.toSet()

    /** A name as he says it against the name the phone knows: "слушалките ми JBL" and "JBL TUNE 760NC". */
    fun fits(wanted: String, name: String): Boolean {
        val b = Words.norm(name)
        if (b.isBlank()) return false
        val a = Words.norm(wanted).split(' ').filter { it.length >= 2 && it !in plain }
        if (a.isEmpty()) return true
        val there = b.split(' ')
        if (a.all { x -> there.any { y -> x == y || x.length >= 4 && Words.score(x, y) > .82 } }) return true
        val flat = a.joinToString("")
        return flat.length >= 5 && flat in b.replace(" ", "") || Words.score(wanted, name) > .85
    }

    fun within(now: Int, from: Int, to: Int): Boolean = if (from < 0 || to < 0 || from == to) true else if (from < to) now in from until to else now >= from || now < to

    /** Which rules this wakes at the moment [now]; nothing fires twice within [REST], so that a rule cannot chase its own tail. */
    fun due(l: List<Rule>, on: String, names: List<String>, now: Long, minute: Int): List<Rule> = l.filter { r ->
        r.on == on && (r.what.isBlank() || names.isEmpty() || names.any { fits(r.what, it) }) && within(minute, r.from, r.to) && now - r.last > REST &&
            (r.often != "daily" || day(r.last) != day(now))
    }

    private fun day(t: Long): LocalDate = Instant.ofEpochMilli(t).atZone(ZoneId.systemDefault()).toLocalDate()

    fun happened(on: String, vararg names: String) {
        val l = all()
        if (l.none { it.on == on }) return
        val t = LocalTime.now()
        val now = System.currentTimeMillis()
        fire(due(l, on, names.toList(), now, t.hour * 60 + t.minute), now)
    }

    fun wants(on: String) = all().any { it.on == on }

    @Volatile private var app = ""
    private val homes by lazy { ctx.packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0).map { it.activityInfo.packageName }.toSet() }

    /** A window of [p] has come to the front. A keyboard or a question of the system over an app does not mean that the app was opened anew. */
    fun opened(p: String) {
        if (p == app || !wants("app_opened")) return
        if (p in homes) { app = ""; return }
        val a = Apps.byPackage(p) ?: return
        app = p
        happened("app_opened", a.label, p)
    }

    @Synchronized
    private fun fire(hits: List<Rule>, now: Long) {
        if (hits.isEmpty()) return
        val ids = hits.map { it.id }.toSet()
        save(all().mapNotNull { if (it.id !in ids) it else if (it.often == "once") null else it.at(now) })
        for (r in hits) {
            JLog.i("when", "${r.on} ${r.what}: ${r.command.take(80)}")
            JarvisService.live?.carryOut(r.command, r.aloud)
        }
        if (hits.any { it.often == "once" }) main.post { JarvisService.live?.let { arm(it) } }
    }

    // ------------------------------------------------------------------ the senses, each only while a rule needs it

    private var sound: AudioDeviceCallback? = null
    private var net: ConnectivityManager.NetworkCallback? = null
    private var power: BroadcastReceiver? = null
    private var walk: LocationListener? = null
    @Volatile private var ssid = ""
    @Volatile private var charge = 101
    private val inside = HashMap<Int, Boolean>()

    private val ears = setOf(
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
        AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER, AudioDeviceInfo.TYPE_HEARING_AID
    )

    @Suppress("DEPRECATION")
    private fun network(): String = runCatching {
        ctx.applicationContext.getSystemService(WifiManager::class.java).connectionInfo?.ssid.orEmpty().trim('"').takeIf { "unknown ssid" !in it }.orEmpty()
    }.getOrDefault("")

    /** Called when he starts and whenever the rules change. */
    @SuppressLint("MissingPermission")
    fun arm(c: Context) {
        val need = all().map { it.on }.toSet()
        val am = c.getSystemService(AudioManager::class.java)
        if ("headphones_on" in need || "headphones_off" in need) {
            if (sound == null) sound = object : AudioDeviceCallback() {
                private var known: Set<Int>? = null                       // the first call lists what has been there all along
                override fun onAudioDevicesAdded(l: Array<AudioDeviceInfo>) {
                    val new = l.filter { it.type in ears && it.id !in known.orEmpty() }
                    val first = known == null
                    known = known.orEmpty() + l.map { it.id }
                    if (!first && new.isNotEmpty()) main.postDelayed({ happened("headphones_on", *new.map { it.productName.toString() }.toTypedArray()) }, 1500)
                }

                override fun onAudioDevicesRemoved(l: Array<AudioDeviceInfo>) {
                    known = known.orEmpty() - l.map { it.id }.toSet()
                    val gone = l.filter { it.type in ears }
                    if (gone.isNotEmpty()) happened("headphones_off", *gone.map { it.productName.toString() }.toTypedArray())
                }
            }.also { am.registerAudioDeviceCallback(it, main) }
        } else sound = sound?.let { am.unregisterAudioDeviceCallback(it); null }

        val cm = c.getSystemService(ConnectivityManager::class.java)
        if ("wifi_on" in need || "wifi_off" in need) {
            if (net == null) {
                val since = System.currentTimeMillis()
                val there = cm.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
                ssid = network()
                net = object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(n: Network) {
                        val old = there && System.currentTimeMillis() - since < 4000              // he was on it already when the rule was made
                        main.postDelayed({ ssid = network(); if (!old) happened("wifi_on", ssid) }, 2000)
                    }

                    override fun onLost(n: Network) = happened("wifi_off", ssid)
                }.also { x -> runCatching { cm.registerNetworkCallback(NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), x) }.onFailure { JLog.w("when", "wifi", it) } }
            }
        } else net = net?.let { runCatching { cm.unregisterNetworkCallback(it) }; null }

        if ("battery_below" in need) {
            if (power == null) power = object : BroadcastReceiver() {
                override fun onReceive(x: Context?, i: Intent?) {
                    val p = PhoneTools.battery().first
                    val was = charge
                    charge = p
                    if (was <= 100 && p < was) all().filter { it.on == "battery_below" }.mapNotNull { it.what.filter { d -> d.isDigit() }.toIntOrNull() }.distinct()
                        .filter { was > it && p <= it }.forEach { happened("battery_below", "$it") }
                }
            }.also { c.registerReceiver(it, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) }
        } else power = power?.let { runCatching { c.unregisterReceiver(it) }; null }

        val lm = c.getSystemService(LocationManager::class.java)
        if (("arrive" in need || "leave" in need) && Kit.may(Manifest.permission.ACCESS_FINE_LOCATION)) {
            if (walk == null) walk = LocationListener { moved(it) }.also { x ->
                for (p in listOf("fused", LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER)) if (runCatching { lm.isProviderEnabled(p) }.getOrDefault(false)) {
                    if (runCatching { lm.requestLocationUpdates(p, 120_000L, 60f, c.mainExecutor, x) }.onFailure { JLog.w("when", "place", it) }.isSuccess) break
                }
            }
        } else walk = walk?.let { lm.removeUpdates(it); null }
    }

    fun disarm(c: Context) {
        sound?.let { c.getSystemService(AudioManager::class.java).unregisterAudioDeviceCallback(it) }
        net?.let { n -> runCatching { c.getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(n) } }
        power?.let { p -> runCatching { c.unregisterReceiver(p) } }
        walk?.let { c.getSystemService(LocationManager::class.java).removeUpdates(it) }
        sound = null; net = null; power = null; walk = null
    }

    private fun moved(l: Location) {
        if (l.accuracy > 400) return
        for (r in all().filter { it.on == "arrive" || it.on == "leave" }) {
            val d = Places.metres(l.latitude, l.longitude, r.lat, r.lon)
            val was = inside[r.id]
            val now = if (d < r.near + l.accuracy / 2) true else if (d > r.near * 1.6 + l.accuracy / 2) false else was ?: continue
            inside[r.id] = now
            if (was != null && was != now && (r.on == "arrive") == now) happened(r.on, r.what)
        }
    }

    // ------------------------------------------------------------------ what he may ask for

    private fun minutes(s: String): Int = Regex("(\\d{1,2})[:.h ]?(\\d{2})?").find(s)?.let { (it.groupValues[1].toInt() % 24) * 60 + (it.groupValues[2].toIntOrNull() ?: 0) } ?: -1
    private fun clock(m: Int) = "%02d:%02d".format(m / 60, m % 60)

    private val shown = mapOf(
        "charger_on" to "Зарядното е включено", "charger_off" to "Зарядното е извадено", "battery_below" to "Батерия под", "headphones_on" to "Свързват се слушалки", "headphones_off" to "Махат се слушалки",
        "wifi_on" to "Свързва се с Wi-Fi", "wifi_off" to "Губи се Wi-Fi", "message" to "Съобщение от", "app_opened" to "Отваря се", "unlocked" to "Телефонът се отключва", "arrive" to "Стигате до", "leave" to "Тръгвате от"
    )

    private fun line(r: Rule) = "when ${r.on}${if (r.what.isEmpty()) "" else " (${r.what})"}${if (r.from >= 0 && r.to >= 0) " between ${clock(r.from)} and ${clock(r.to)}" else ""}${if (r.often == "always") "" else ", ${r.often}"}: ${if (r.aloud) "say \"${r.command}\"" else r.command}"
    fun lines() = all().map { line(it) }

    private fun show(l: List<Rule>, title: String) {
        Bus.card.value = Card.Rows(title, l.takeLast(5).map { r ->
            Card.Row("", "${shown[r.on]} ${r.what}${if (r.on == "battery_below") "%" else ""}".trim() + if (r.from >= 0 && r.to >= 0) ", ${clock(r.from)}–${clock(r.to)}" else "", (if (r.aloud) "Казвам: " else "") + r.command)
        })
    }

    suspend fun add(on: String, what: String, command: String, say: String, often: String, from: String, to: String): Out {
        if (on !in kinds) return fail("Unknown event. Known: ${kinds.joinToString()}")
        val job = say.ifBlank { command }.trim()
        if (job.isEmpty()) return fail("What should happen then? Ask him.")
        var w = what.trim()
        var lat = 0.0
        var lon = 0.0
        var near = 170
        when (on) {
            "battery_below" -> w = (w.filter { it.isDigit() }.toIntOrNull()?.coerceIn(2, 99) ?: 20).toString()
            "message" -> if (JarvisNotifications.self == null) return fail("Jarvis cannot see messages, because access to notifications is off. He can turn it on in the setup screen of Jarvis.")
            "app_opened" -> if (w.isEmpty()) return fail("Which app?") else if (JarvisAccessibility.self == null) return fail("Jarvis cannot see which app is open, because screen control is off. He can turn it on in the setup screen of Jarvis.")
            "wifi_on", "wifi_off" -> if (w.lowercase() in setOf("this", "here", "тази", "тази мрежа") || Places.isHome(w)) {
                w = network().ifEmpty { return fail("The name of this network cannot be read. Location permission has to be allowed and location switched on; or ask him for the name of the network.") }
            }
            "arrive", "leave" -> {
                if (!Kit.may(Manifest.permission.ACCESS_FINE_LOCATION)) return Kit.lacks(Manifest.permission.ACCESS_FINE_LOCATION)
                val s = Places.known(w) ?: return if (Places.isHome(w)) fail("Jarvis does not know where home is. When he is at home he should say once: this is home; or he can give the address now, and then places save_place keeps it.") else fail("No place called $w was found. Ask for the address.")
                lat = s.lat
                lon = s.lon
                if (s.name.startsWith("town:")) near = 2500
                if (w.isEmpty() || w.lowercase() in setOf("here", "тук")) w = s.town.ifEmpty { s.name }
            }
        }
        val f = minutes(from)
        val t = minutes(to)
        val r = Rule((System.currentTimeMillis() % 1_000_000_000).toInt(), on, w, job, say.isNotBlank(), if (often in listOf("daily", "once")) often else "always", if (t < 0) -1 else f, if (f < 0) -1 else t, lat, lon, near)
        synchronized(this) { save((all() + r).takeLast(40)) }
        main.post { JarvisService.live?.let { arm(it) } }
        show(listOf(r), "Ново правило")
        return ok("Kept: ${line(r)}. It works while Jarvis is on.", "Very good, sir. I shall see to it.")
    }

    fun delete(which: String): Out {
        val l = all()
        val hit = if (which == "all") l else Words.best(which, l, .45) { listOf(it.command, "${shown[it.on]} ${it.what}", "${it.on.replace('_', ' ')} ${it.what}") }.map { it.first }.take(1)
        if (hit.isEmpty()) return fail(if (l.isEmpty()) "There are no rules." else "No such rule. There are:\n" + lines().joinToString("\n"))
        synchronized(this) { save(all().filter { r -> hit.none { it.id == r.id } }) }
        main.post { JarvisService.live?.let { arm(it) } }
        return ok("Deleted: ${hit.joinToString("; ") { line(it) }}", "Done, sir.")
    }

    fun list(): Out {
        val l = all()
        if (l.isEmpty()) return ok("There are no rules yet. Example: when I plug in my headphones, play my playlist.")
        show(l, "Когато …, направи …")
        return ok(lines().joinToString("\n"))
    }

    private const val REST = 45_000L
}

val triggerTools = listOf(
    Tool(
        "when_happens", "Rules that wait for an event instead of a time: when this happens, do that (когато, щом, като стигна, ако батерията падне). For a moment on the clock use set_reminder or schedule_command.",
        schema(
            str("action", "What", true, listOf("add", "list", "delete")), str("event", "add: what to wait for", false, Triggers.kinds),
            str("what", "add: which one. headphones: name of the headphones, loudspeaker or car, empty for any. wifi: name of the network, \"this\" for the one he is on, empty for any. message: the person or the app. app_opened: the app. battery_below: percent. arrive, leave: an address or a place with its city, \"home\", or \"here\""),
            str("command", "add: what Jarvis has to do then, in plain words, as he would say it to Jarvis"), str("say", "add: instead of a command, a sentence to say aloud then, worded as Jarvis will say it; for reminders"),
            str("often", "add: how often", false, listOf("always", "daily", "once")), str("from", "add: only from this time of day, HH:MM"), str("to", "add: until this time of day, HH:MM"),
            str("which", "delete: words from the rule, or \"all\""), ALSO
        )
    ) { a ->
        when (a.s("action")) {
            "list" -> Triggers.list()
            "delete" -> Triggers.delete(a.s("which"))
            else -> Triggers.add(a.s("event"), a.s("what"), a.s("command"), a.s("say"), a.s("often"), a.s("from"), a.s("to"))
        }
    },
)
