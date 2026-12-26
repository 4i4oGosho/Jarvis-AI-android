package bg.gerdjika.jarvis.tools

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.util.Base64
import bg.gerdjika.jarvis.BuildConfig
import bg.gerdjika.jarvis.core.Bus
import bg.gerdjika.jarvis.core.Card
import bg.gerdjika.jarvis.core.JLog
import bg.gerdjika.jarvis.core.Prefs
import bg.gerdjika.jarvis.core.Vault
import bg.gerdjika.jarvis.core.Words
import bg.gerdjika.jarvis.service.JarvisService
import bg.gerdjika.jarvis.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.coroutines.resume

/** The television at home: found on the network, introduced once with the code it shows, then it obeys like the phone does. */
object Tv {
    class Found(val name: String, val host: String)

    sealed class Step {
        data object Idle : Step()
        data object Looking : Step()
        class Pick(val list: List<Found>) : Step()
        class Code(val name: String, val wrong: Boolean) : Step()
        class Wait(val text: String) : Step()
        class Failed(val why: String) : Step()
    }

    val step = MutableStateFlow<Step>(Step.Idle)
    /** Moves whenever a television has been introduced or forgotten. */
    val known = MutableStateFlow(0)
    val paired get() = Prefs.tvHost.isNotEmpty() && Prefs.tvPrint.isNotEmpty()

    private val ctx get() = Kit.ctx
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val one = Mutex()

    // ------------------------------------------------------------------ who Jarvis is to the television

    @Volatile private var identity: TvWire.Identity? = null

    private fun me(): TvWire.Identity = identity ?: synchronized(this) {
        identity ?: run {
            fun d(s: String) = Base64.decode(s, Base64.NO_WRAP)
            val k = Vault.get("tvKey")
            val c = Vault.get("tvCert")
            val old = if (k.isEmpty() || c.isEmpty()) null else runCatching { TvWire.load(d(k), d(c)) }.getOrNull()
            (old ?: TvWire.create("Jarvis").also {
                val (key, cert) = it.save()
                Vault.put("tvKey", Base64.encodeToString(key, Base64.NO_WRAP))
                Vault.put("tvCert", Base64.encodeToString(cert, Base64.NO_WRAP))
            }).also { identity = it }
        }
    }

    // ------------------------------------------------------------------ where it is

    private fun home() = ctx.getSystemService(ConnectivityManager::class.java).let { cm ->
        @Suppress("DEPRECATION")
        cm.allNetworks.firstOrNull { n -> cm.getNetworkCapabilities(n)?.let { it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || it.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) } == true }
    }

    private fun address(): String? = home()?.let { n ->
        ctx.getSystemService(ConnectivityManager::class.java).getLinkProperties(n)?.linkAddresses?.map { it.address }?.filterIsInstance<Inet4Address>()?.firstOrNull { it.isSiteLocalAddress }?.hostAddress
    }

    private fun wire() {
        TvWire.socket = { home()?.let { n -> runCatching { n.socketFactory.createSocket() }.getOrNull() } ?: Socket() }
    }

    /** Televisions announce themselves; this listens for it. */
    private suspend fun announced(): List<Found> {
        val nsd = ctx.getSystemService(NsdManager::class.java) ?: return emptyList()
        val seen = Channel<NsdServiceInfo>(Channel.UNLIMITED)
        val ear = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(i: NsdServiceInfo) { seen.trySend(i) }
            override fun onStartDiscoveryFailed(t: String?, e: Int) { seen.close() }
            override fun onStopDiscoveryFailed(t: String?, e: Int) = Unit
            override fun onDiscoveryStarted(t: String?) = Unit
            override fun onDiscoveryStopped(t: String?) = Unit
            override fun onServiceLost(i: NsdServiceInfo?) = Unit
        }
        val out = ArrayList<Found>()
        if (runCatching { nsd.discoverServices("_androidtvremote2._tcp", NsdManager.PROTOCOL_DNS_SD, ear) }.isFailure) return out
        try {
            withTimeoutOrNull(5500) {
                while (true) {
                    // after the first one the rest of the house gets a moment more
                    val i = (if (out.isEmpty()) seen.receiveCatching().getOrNull() else withTimeoutOrNull(1200) { seen.receiveCatching().getOrNull() }) ?: break
                    resolve(nsd, i)?.let { f -> if (out.none { it.host == f.host }) out += f }
                }
            }
        } finally {
            runCatching { nsd.stopServiceDiscovery(ear) }
        }
        return out
    }

    @Suppress("DEPRECATION")
    private suspend fun resolve(nsd: NsdManager, i: NsdServiceInfo): Found? = withTimeoutOrNull(2500) {
        suspendCancellableCoroutine { c ->
            runCatching {
                nsd.resolveService(i, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(s: NsdServiceInfo?, e: Int) { if (c.isActive) c.resume(null) }
                    override fun onServiceResolved(s: NsdServiceInfo) {
                        val h = s.host
                        if (c.isActive) c.resume(if (h is Inet4Address) Found(s.serviceName, h.hostAddress.orEmpty()) else null)
                    }
                })
            }.onFailure { if (c.isActive) c.resume(null) }
        }
    }

    /** Some routers swallow the announcements; then every door in the house gets one polite knock. */
    private suspend fun knocked(): List<Found> = coroutineScope {
        val mine = address() ?: return@coroutineScope emptyList()
        val base = mine.substringBeforeLast('.')
        val hands = Semaphore(56)
        (1..254).map { "$base.$it" }.filter { it != mine }.map { h ->
            async { hands.withPermit { if (runCatching { TvWire.socket().use { it.connect(InetSocketAddress(h, 6466), 450) } }.isSuccess) Found("Телевизор", h) else null } }
        }.awaitAll().filterNotNull()
    }

    private suspend fun find(): List<Found> = withContext(Dispatchers.IO) {
        wire()
        if (BuildConfig.QA && Prefs.qaTv.isNotEmpty()) return@withContext listOf(Found("Toshiba TV", Prefs.qaTv))
        coroutineScope {
            val a = async { announced() }
            val b = async { delay(1500); if (a.isCompleted && a.getCompletedOrNull()?.isNotEmpty() == true) emptyList() else knocked() }
            val named = a.await()
            // "Televizor, Televizor, Televizor" is no choice: those that were only knocked at are asked for their names
            val rest = b.await().filter { k -> named.none { it.host == k.host } }.take(12).map { k -> async { TvWire.nameAt(k.host, me()).let { n -> if (n.isEmpty()) k else Found(n, k.host) } } }.awaitAll()
            named + rest
        }.also { l -> JLog.i("tv", "found ${l.size}${if (l.isEmpty()) "" else ": " + l.joinToString { it.name }}") }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private fun <T> kotlinx.coroutines.Deferred<T>.getCompletedOrNull(): T? = runCatching { getCompleted() }.getOrNull()

    // ------------------------------------------------------------------ the introduction

    private var pairing: TvWire.Pairing? = null

    /** All that were found the last time, for when the code has come up on another screen than he thought. */
    private var others: List<Found> = emptyList()
    val choice get() = others.size > 1

    fun back() {
        val p = pairing
        pairing = null
        if (p != null) scope.launch { p.close() }
        if (choice) step.value = Step.Pick(others) else look()
    }

    fun look() = scope.launch {
        step.value = Step.Looking
        // a television that has been dozing does not answer the first knock, and neither do some routers
        val until = System.currentTimeMillis() + 12_000
        var l: List<Found>
        do {
            l = runCatching { find() }.getOrDefault(emptyList())
        } while (l.isEmpty() && address() != null && step.value is Step.Looking && System.currentTimeMillis() < until)
        if (step.value !is Step.Looking) return@launch
        others = l
        when {
            l.size == 1 -> greet(l[0])
            l.isNotEmpty() -> step.value = Step.Pick(l)
            address() == null -> step.value = Step.Failed("Телефонът не е свързан с Wi-Fi. Телевизорът се вижда само от домашната мрежа.")
            else -> step.value = Step.Failed("Не намерих телевизор с Android TV или Google TV. Проверете дали е включен и дали е в същата Wi-Fi мрежа като телефона.")
        }
    }

    fun greet(f: Found) = scope.launch {
        step.value = Step.Wait("Свързвам се с ${f.name}")
        JLog.i("tv", "greeting ${f.name}")
        try {
            pairing?.close()
            wire()
            val p = TvWire.Pairing(f.host, me())
            pairing = p
            Prefs.tvHost = f.host
            Prefs.tvPrint = ""
            Prefs.tvName = p.name.ifEmpty { f.name }
            step.value = Step.Code(Prefs.tvName, false)
            JLog.i("tv", "it shows a code")
        } catch (e: Exception) {
            JLog.w("tv", "pairing", e)
            step.value = Step.Failed("${f.name} не отговори. Включете го, отворете началния му екран и опитайте пак.")
        }
    }

    fun code(typed: String) = scope.launch {
        val p = pairing ?: return@launch look().let { }
        try {
            Prefs.tvPrint = p.finish(typed)
            p.close()
            pairing = null
            step.value = Step.Idle
            known.value++
            JLog.i("tv", "introduced")
            JarvisService.live?.interject("The television is at our disposal, sir. Tell me what to play on it.", "Телевизорът „${Prefs.tvName}“ е свързан", always = true)
        } catch (e: Exception) {
            JLog.w("tv", "code", e)
            if (e.message == "wrong code" || e.message.orEmpty().startsWith("the code has")) step.value = Step.Code(Prefs.tvName, true)
            else {
                p.close()
                pairing = null
                step.value = Step.Failed("Телевизорът отказа кода. Опитайте отначало, той ще покаже нов.")
            }
        }
    }

    fun leave() {
        val p = pairing
        pairing = null
        if (p != null) scope.launch { p.close() }
        if (!paired) Prefs.tvHost = ""
        step.value = Step.Idle
    }

    fun forget() {
        Prefs.tvHost = ""
        Prefs.tvPrint = ""
        Prefs.tvName = ""
        hangUp()
        step.value = Step.Idle
        known.value++
    }

    // ------------------------------------------------------------------ commands

    @Volatile private var line: TvWire.Remote? = null
    private var idle: Job? = null

    private fun hangUp() {
        val l = line
        line = null
        if (l != null) scope.launch { l.close() }
    }

    private suspend fun dial(): TvWire.Remote {
        line?.takeIf { it.alive }?.let { return it }
        wire()
        return try {
            TvWire.Remote(Prefs.tvHost, me(), Prefs.tvPrint)
        } catch (e: Exception) {
            if (e !is java.io.IOException && e !is TvWire.Stranger) throw e
            // the router may have given it another address since yesterday
            val l = find().filter { it.host != Prefs.tvHost }
            l.firstNotNullOfOrNull { f -> runCatching { TvWire.Remote(f.host, me(), Prefs.tvPrint) }.getOrNull()?.also { Prefs.tvHost = f.host } } ?: throw e
        }.also { line = it }
    }

    /** The connection stays open for a while: "louder" is seldom said once. */
    private suspend fun <T> talk(f: suspend (TvWire.Remote) -> T): T = withContext(Dispatchers.IO) {
        one.withLock {
            idle?.cancel()
            try {
                try { f(dial()) } catch (e: java.io.IOException) {
                    if (line == null) throw e
                    line?.close()
                    line = null
                    f(dial())
                }
            } finally {
                idle = scope.launch { delay(45_000); hangUp() }
            }
        }
    }

    private suspend fun TvWire.Remote.press(code: Int, times: Int = 1) = repeat(times) { if (it > 0) delay(110); key(code) }

    private suspend fun TvWire.Remote.wake(): Boolean {
        if (on) return true
        key(26)
        if (settle(6000) { on }) { delay(1500); return true }
        return on
    }

    /** From the buttons on the screen. */
    fun button(name: String) = scope.launch {
        runCatching { talk { r -> if (name == "power" || r.on || !r.wake()) r.press(TvWire.keys.getValue(name)) } }
            .onFailure { JLog.w("tv", name, it); step.value = Step.Failed("Телевизорът не отговаря. Може да е изключен от контакта или в друга мрежа.") }
            .onSuccess { if (step.value is Step.Failed) step.value = Step.Idle }
    }

    /** What the best known apps on a television answer to. */
    private val doors = mapOf(
        "youtube" to "https://www.youtube.com", "netflix" to "https://www.netflix.com/title", "prime video" to "https://app.primevideo.com", "disney plus" to "https://www.disneyplus.com", "hbo max" to "https://play.hbomax.com",
        "spotify" to "spotify://", "plex" to "plex://", "twitch" to "twitch://home", "skyshowtime" to "https://www.skyshowtime.com/deeplink", "apple tv" to "https://tv.apple.com", "kodi" to "market://launch?id=org.xbmc.kodi",
        "vlc" to "market://launch?id=org.videolan.vlc", "play store" to "https://play.google.com/store/"
    )

    private fun open(what: String): Pair<String, String>? {
        val w = what.trim()
        if (w.startsWith("http://") || w.startsWith("https://") || Regex("^[a-z][a-z0-9+.-]*://").containsMatchIn(w)) return w to "the link"
        if (Regex("^[a-z]\\w*(\\.\\w+){2,}$").matches(w)) return "market://launch?id=$w" to w
        return doors.entries.map { it to maxOf(Words.score(w, it.key), if (it.key == "hbo max") Words.score(w, "max") else 0.0) }.filter { it.second > .72 }.maxByOrNull { it.second }?.let { (e, _) -> e.value to e.key.split(' ').joinToString(" ") { s -> s.replaceFirstChar { it.uppercase() } } }
    }

    suspend fun run(action: String, what: String, number: Int): Out {
        if (action == "connect" || !paired) {
            val i = android.content.Intent(ctx, MainActivity::class.java).putExtra("page", "TV")
            if (!Apps.start(i)) return fail("The television page did not open.")
            look()
            return Out(true, "The television page of Jarvis is open and he is looking for the television. The owner has to type in the code that the television will show; then he can ask again.", "Let me find the television, sir. It will show a code, type it in here.", end = true)
        }
        return try {
            talk { r -> act(r, action, what, number) }
        } catch (e: TvWire.Refused) {
            JLog.w("tv", action, e)
            fail("The television \"${Prefs.tvName}\" does not let Jarvis in (${e.message}). It has to be connected again: call tv with action connect.")
        } catch (e: java.io.IOException) {
            JLog.w("tv", action, e)
            fail("The television \"${Prefs.tvName}\" does not answer. ${if (address() == null) "The phone is not on the home wifi." else "It may be switched off completely; it has to be turned on once with its own remote control."}")
        }
    }

    private suspend fun act(r: TvWire.Remote, action: String, what: String, number: Int): Out {
        if (action == "off") {
            if (!r.on) return ok("It was already off.", "It is already off, sir.")
            r.key(26)
            return if (r.settle(4000) { !r.on }) ok("The television is off.", "The television is off, sir.") else ok("The power button was pressed, but the television has not confirmed it.")
        }
        if (action == "status") return ok("The television ${Prefs.tvName} is ${if (r.on) "on" else "off"}${if (r.on && r.app.isNotEmpty()) ", app in front: ${r.app}" else ""}${if (r.most > 0) ", volume ${r.volume} of ${r.most}${if (r.muted) ", muted" else ""}" else ""}.")
        if (!r.wake()) return fail("The television did not turn on.")
        val n = number.coerceIn(0, 100)
        return when (action) {
            "on" -> ok("The television is on.", "The television is on, sir.")
            "play" -> {
                if (what.isBlank()) return fail("What should be played? Ask him.")
                val t = withTimeoutOrNull(7000) { runCatching { Music.find(what, "video") }.getOrNull() } ?: return fail("Nothing on YouTube matches \"$what\".")
                r.open("https://www.youtube.com/watch?v=${t.id}")
                Bus.card.value = Card.Tune(t.title, t.artist, t.art, Prefs.tvName.ifEmpty { "Телевизорът" })
                ok("Sent to the television: ${t.title} by ${t.artist}. If YouTube asks who is watching, one press of ok goes on.", "${t.title.replace(Regex("\\s*[(\\[|].*"), "").trim().ifEmpty { t.title }.take(70)}, on the big screen, sir.")
            }
            "open" -> {
                val (link, name) = open(what) ?: return fail("Known on the television: ${doors.keys.joinToString()}. Others open with their package name or from its home screen with the arrows.")
                r.open(link)
                ok("$name was sent to the television. If that app is not installed there, nothing happens.", if (name == "the link") "It is on its way to the television, sir." else bg.gerdjika.jarvis.core.Lines.named(name))
            }
            "type" -> {
                if (what.isBlank()) return fail("What should be typed?")
                r.type(what)
                ok("Typed on the television. Press ok or enter to go on.", "Typed, sir.")
            }
            "volume" -> {
                r.settle(1500) { r.most > 0 }
                if (r.most <= 0) return fail("The television does not tell its volume, so it cannot be set to a number. Use volume_up or volume_down.")
                val want = (n * r.most + 50) / 100
                val d = want - r.volume
                r.press(if (d > 0) 24 else 25, kotlin.math.abs(d).coerceAtMost(100))
                r.settle(1500) { r.volume == want }
                ok("The volume of the television is ${r.volume} of ${r.most}.", "Done, sir.")
            }
            "volume_up", "volume_down" -> { r.press(TvWire.keys.getValue(action), if (n == 0) 4 else n.coerceAtMost(40)); ok("Done.", "Done, sir.") }
            "mute" -> { r.key(164); ok("Done.", "Muted, sir.") }
            else -> {
                val k = TvWire.keys[action] ?: return fail("There is no such button.")
                r.press(k, maxOf(1, n).coerceAtMost(30))
                delay(120)
                ok("Pressed.", "Done, sir.")
            }
        }
    }
}

val tvTools = listOf(
    Tool(
        "tv", "The owner's television (Android TV / Google TV) at home: play a video, a song or a trailer on it, open its apps, volume, power and every button of its remote control. Use it only when he speaks of the television.",
        schema(
            str("action", "What", true, listOf("play", "open", "type", "on", "off", "volume", "volume_up", "volume_down", "mute", "pause", "play_pause", "stop", "next", "previous", "forward", "rewind", "home", "back", "up", "down", "left", "right", "ok", "channel_up", "channel_down", "input", "status", "connect")),
            str("what", "play: what to find on YouTube, artist and title or the name of the video; open: Netflix, YouTube, HBO Max, Disney Plus, Prime Video, Spotify or a link; type: the text"),
            int("number", "volume: 0 to 100; for buttons: how many times"), ALSO
        )
    ) { a -> Tv.run(a.s("action"), a.s("what"), a.i("number", 0)) },
)
