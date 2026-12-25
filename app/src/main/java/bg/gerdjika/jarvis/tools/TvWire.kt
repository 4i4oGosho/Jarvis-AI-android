package bg.gerdjika.jarvis.tools

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.InputStream
import java.math.BigInteger
import java.net.InetSocketAddress
import java.net.Socket
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Principal
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509TrustManager

/**
 * The language of the remote control that Google's own phone app speaks with every television running Android: a paired
 * certificate, then short messages over TLS. Nothing here depends on Android, so it is tested on any computer.
 */
object TvWire {

    // ------------------------------------------------------------------ messages

    /** Just enough of the protocol buffer format: numbers, texts and messages inside messages. */
    class Msg {
        private val o = ByteArrayOutputStream()
        private fun varint(v: Long) {
            var x = v
            while (x and 0x7FL.inv() != 0L) { o.write(((x and 0x7F) or 0x80).toInt()); x = x ushr 7 }
            o.write(x.toInt())
        }

        fun num(field: Int, v: Int) = apply { varint((field shl 3).toLong()); varint(v.toLong()) }
        fun raw(field: Int, b: ByteArray) = apply { varint(((field shl 3) or 2).toLong()); varint(b.size.toLong()); o.write(b) }
        fun text(field: Int, s: String) = raw(field, s.toByteArray())
        fun msg(field: Int, m: Msg) = raw(field, m.bytes())
        fun bytes(): ByteArray = o.toByteArray()

        /** With its length in front, as it goes over the wire. */
        fun framed(): ByteArray = ByteArrayOutputStream().also { f ->
            val b = bytes()
            var n = b.size
            while (n >= 0x80) { f.write((n and 0x7F) or 0x80); n = n ushr 7 }
            f.write(n)
            f.write(b)
        }.toByteArray()
    }

    class Field(val id: Int, val num: Long, val data: ByteArray)

    fun fields(b: ByteArray): List<Field> {
        val out = ArrayList<Field>()
        var i = 0
        fun varint(): Long {
            var r = 0L
            var s = 0
            while (i < b.size) {
                val x = b[i++].toInt()
                r = r or ((x and 0x7F).toLong() shl s)
                if (x and 0x80 == 0) break
                s += 7
            }
            return r
        }
        while (i < b.size) {
            val key = varint().toInt()
            when (key and 7) {
                0 -> out += Field(key ushr 3, varint(), ByteArray(0))
                2 -> { val n = varint().toInt().coerceIn(0, b.size - i); out += Field(key ushr 3, 0, b.copyOfRange(i, i + n)); i += n }
                1 -> i += 8
                5 -> i += 4
                else -> return out
            }
        }
        return out
    }

    private fun InputStream.frame(): ByteArray? {
        var n = 0
        var s = 0
        while (true) {
            val x = read()
            if (x < 0) return null
            n = n or ((x and 0x7F) shl s)
            if (x and 0x80 == 0) break
            s += 7
            if (s > 28) return null
        }
        if (n > 1_000_000) return null
        val b = ByteArray(n)
        var got = 0
        while (got < n) {
            val k = read(b, got, n - got)
            if (k < 0) return null
            got += k
        }
        return b
    }

    // ------------------------------------------------------------------ identity

    class Identity(val key: PrivateKey, val cert: X509Certificate) {
        fun save(): Pair<ByteArray, ByteArray> = key.encoded to cert.encoded
    }

    fun load(key: ByteArray, cert: ByteArray) = Identity(
        KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(key)), CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(cert)) as X509Certificate
    )

    private fun der(tag: Int, vararg parts: ByteArray): ByteArray {
        val body = ByteArrayOutputStream().also { o -> parts.forEach { o.write(it) } }.toByteArray()
        val o = ByteArrayOutputStream()
        o.write(tag)
        if (body.size < 128) o.write(body.size) else {
            val l = BigInteger.valueOf(body.size.toLong()).toByteArray().dropWhile { it.toInt() == 0 }
            o.write(0x80 or l.size)
            l.forEach { o.write(it.toInt()) }
        }
        o.write(body)
        return o.toByteArray()
    }

    /** A certificate signed by itself; the television remembers it when the owner types the code. */
    fun create(name: String): Identity {
        val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048, SecureRandom()) }.generateKeyPair()
        fun int(v: BigInteger) = der(2, v.toByteArray())
        fun time(ms: Long) = SimpleDateFormat("yyyyMMddHHmmss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(ms)).let { if (it.take(4).toInt() < 2050) der(0x17, it.drop(2).toByteArray()) else der(0x18, it.toByteArray()) }
        val sha256Rsa = der(0x30, der(6, byteArrayOf(0x2A, 0x86.toByte(), 0x48, 0x86.toByte(), 0xF7.toByte(), 0x0D, 1, 1, 11)), der(5))
        val who = der(0x30, der(0x31, der(0x30, der(6, byteArrayOf(0x55, 4, 3)), der(0x0C, name.toByteArray()))))
        val now = System.currentTimeMillis()
        val body = der(
            0x30, der(0xA0, der(2, byteArrayOf(2))), int(BigInteger(63, SecureRandom()).add(BigInteger.ONE)), sha256Rsa, who, der(0x30, time(now - 86_400_000L), time(now + 20L * 365 * 86_400_000L)), who, pair.public.encoded,
            der(0xA3, der(0x30, der(0x30, der(6, byteArrayOf(0x55, 0x1D, 0x13)), der(4, der(0x30, der(1, byteArrayOf(-1)))))))      // may stand for itself
        )
        val sign = Signature.getInstance("SHA256withRSA").apply { initSign(pair.private); update(body) }.sign()
        val cert = der(0x30, body, sha256Rsa, der(3, byteArrayOf(0) + sign))
        return load(pair.private.encoded, cert)
    }

    /** Lets the phone send this over the home network even when mobile data is the default way out. */
    @Volatile var socket: () -> Socket = { Socket() }

    /** The television writes its own name into its certificate. */
    private fun nameIn(c: X509Certificate): String {
        val all = c.subjectX500Principal.getName("RFC1779").split(',').map { it.trim() }
        val cn = all.firstOrNull { it.startsWith("CN=") }?.drop(3)?.trim('"').orEmpty().split('/')
        val dn = all.firstOrNull { "2.5.4.46" in it.substringBefore('=') || it.startsWith("DNQ", true) }?.substringAfter('=')?.trim('"').orEmpty().trimEnd('/').split('/')
        return (if (cn.size > 2) cn[cn.size - 2] else dn.last()).trim()
    }

    /** Always shows the same card. The usual one keeps silent when the television names authorities it has never heard of. */
    private class Card(val me: Identity) : X509ExtendedKeyManager() {
        override fun chooseClientAlias(t: Array<out String>?, i: Array<out Principal>?, s: Socket?) = "me"
        override fun chooseEngineClientAlias(t: Array<out String>?, i: Array<out Principal>?, e: SSLEngine?) = "me"
        override fun getClientAliases(t: String?, i: Array<out Principal>?) = arrayOf("me")
        override fun getCertificateChain(a: String?) = arrayOf(me.cert)
        override fun getPrivateKey(a: String?) = me.key
        override fun chooseServerAlias(t: String?, i: Array<out Principal>?, s: Socket?): String? = null
        override fun getServerAliases(t: String?, i: Array<out Principal>?): Array<String>? = null
    }

    private fun connect(host: String, port: Int, me: Identity, wait: Int): SSLSocket {
        // Televisions sign their own certificates. Who is at the other end is proven by the code on its screen instead.
        val any = object : X509TrustManager {
            override fun checkClientTrusted(c: Array<out X509Certificate>?, a: String?) = Unit
            override fun checkServerTrusted(c: Array<out X509Certificate>?, a: String?) = Unit
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        val ctx = SSLContext.getInstance("TLS").apply { init(arrayOf(Card(me)), arrayOf(any), SecureRandom()) }
        fun open(s: Socket) = s.apply { connect(InetSocketAddress(host, port), wait); soTimeout = 12_000; tcpNoDelay = true }
        // a home network that has no way out at the moment sometimes refuses to be chosen by name; the ordinary way may still lead there
        val plain = runCatching { open(socket()) }.getOrElse { if (it is java.net.ConnectException || it is java.net.NoRouteToHostException) open(Socket()) else throw it }
        return (ctx.socketFactory.createSocket(plain, host, port, true) as SSLSocket).apply {
            useClientMode = true
            try { startHandshake() } catch (e: SSLException) { plain.close(); throw Refused("it does not recognise Jarvis") }
        }
    }

    private fun print(c: X509Certificate) = MessageDigest.getInstance("SHA-256").digest(c.encoded).joinToString("") { "%02x".format(it) }

    // ------------------------------------------------------------------ pairing

    open class Refused(m: String) : Exception(m)
    class Stranger : Refused("another device answers at its address")

    private fun envelope() = Msg().num(1, 2).num(2, 200)

    /** What the television calls itself, from no more than a look at its card; nothing appears on its screen. */
    fun nameAt(host: String, me: Identity): String =
        runCatching { connect(host, 6467, me, 2000).use { nameIn(it.session.peerCertificates[0] as X509Certificate) } }.getOrDefault("")

    /** While it is open, the television shows a code of six letters and digits. */
    class Pairing(host: String, private val me: Identity, port: Int = 6467) : Closeable {
        private val s = connect(host, port, me, 5000)
        val name: String = nameIn(s.session.peerCertificates[0] as X509Certificate)

        init {
            send(envelope().msg(10, Msg().text(1, "atvremote").text(2, "Jarvis")))
            val hex = Msg().num(1, 3).num(2, 6)
            while (true) {
                val f = read()
                if (f.any { it.id == 11 }) send(envelope().msg(20, Msg().msg(1, hex).num(3, 1)))                 // the code is typed here
                else if (f.any { it.id == 20 }) send(envelope().msg(30, Msg().msg(1, hex).num(2, 1)))
                else if (f.any { it.id == 31 }) break
            }
        }

        private fun send(m: Msg) { s.outputStream.write(m.framed()); s.outputStream.flush() }
        private fun read(): List<Field> {
            val f = fields(s.inputStream.frame() ?: throw Refused("the television hung up"))
            val st = f.firstOrNull { it.id == 2 }?.num ?: 200L
            if (st != 200L) throw Refused("the television answered $st")
            return f
        }

        /** Returns the fingerprint of the television, or throws when the code is wrong. */
        fun finish(code: String): String {
            val c = code.uppercase().filter { it in "0123456789ABCDEF" }
            if (c.length != 6) throw Refused("the code has six characters, digits and the letters from A to F")
            val typed = ByteArray(3) { c.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
            val tv = s.session.peerCertificates[0] as X509Certificate
            val d = MessageDigest.getInstance("SHA-256")
            fun add(k: PublicKey) = (k as RSAPublicKey).let { for (v in listOf(it.modulus, it.publicExponent)) d.update(v.toByteArray().let { b -> if (b[0].toInt() == 0) b.copyOfRange(1, b.size) else b }) }
            add(me.cert.publicKey)
            add(tv.publicKey)
            d.update(typed, 1, 2)
            val h = d.digest()
            if (h[0] != typed[0]) throw Refused("wrong code")
            send(envelope().msg(40, Msg().raw(1, h)))
            while (read().none { it.id == 41 }) Unit
            return print(tv)
        }

        override fun close() { runCatching { s.close() } }
    }

    // ------------------------------------------------------------------ the remote control

    /** One connection for one errand. [known] is the fingerprint from the pairing: nobody else gets to hear the commands. */
    class Remote(host: String, me: Identity, known: String?, port: Int = 6466) : Closeable {
        private val s = connect(host, port, me, 3000)
        @Volatile var on = false
            private set
        @Volatile var volume = -1
            private set
        @Volatile var most = 0
            private set
        @Volatile var muted = false
            private set
        @Volatile var app = ""
            private set
        val alive get() = ear.isAlive && !s.isClosed
        @Volatile private var ready = false
        @Volatile private var ime = 0
        @Volatile private var field = 0
        @Volatile private var error: Exception? = null
        private val gate = Object()
        private val ear: Thread

        init {
            if (known != null && print(s.session.peerCertificates[0] as X509Certificate) != known) {
                s.close()
                throw Stranger()
            }
            ear = Thread({ runCatching { listen() }.onFailure { error = it as? Exception ?: Exception(it) }; synchronized(gate) { gate.notifyAll() } }, "jarvis-tv").apply { isDaemon = true; start() }
            val end = System.currentTimeMillis() + 6000
            synchronized(gate) { while (!ready && error == null && ear.isAlive && System.currentTimeMillis() < end) gate.wait(200) }
            if (!ready) {
                close()
                val e = error
                throw if (e == null || e is SSLException) Refused("it does not recognise Jarvis") else e
            }
        }

        private fun send(m: Msg) = synchronized(s) { s.outputStream.write(m.framed()); s.outputStream.flush() }

        private fun listen() {
            while (true) {
                val f = fields(s.inputStream.frame() ?: break)
                for (x in f) when (x.id) {
                    1 -> {
                        val can = fields(x.data).firstOrNull { it.id == 1 }?.num?.toInt() ?: FEATURES
                        features = FEATURES and can
                        send(Msg().msg(1, Msg().num(1, features).msg(2, Msg().num(3, 1).text(4, "1").text(5, "atvremote").text(6, "1.0.0"))))
                    }
                    2 -> send(Msg().msg(2, Msg().num(1, features)))
                    8 -> send(Msg().msg(9, Msg().num(1, fields(x.data).firstOrNull { it.id == 1 }?.num?.toInt() ?: 0)))
                    20 -> for (y in fields(x.data)) when (y.id) {
                        1 -> fields(y.data).let { a ->
                            a.firstOrNull { it.id == 12 }?.let { app = it.data.toString(Charsets.UTF_8) }
                            ime = a.firstOrNull { it.id == 1 }?.num?.toInt() ?: 0
                        }
                        2 -> field = fields(y.data).firstOrNull { it.id == 1 }?.num?.toInt() ?: 0
                    }
                    21 -> fields(x.data).let { v ->
                        if (ime == 0) ime = v.firstOrNull { it.id == 1 }?.num?.toInt() ?: 0
                        if (field == 0) field = v.firstOrNull { it.id == 2 }?.num?.toInt() ?: 0
                    }
                    22 -> fields(x.data).firstOrNull { it.id == 2 }?.let { v -> field = fields(v.data).firstOrNull { it.id == 1 }?.num?.toInt() ?: 0 }
                    40 -> {
                        on = fields(x.data).firstOrNull { it.id == 1 }?.num == 1L
                        ready = true
                    }
                    50 -> fields(x.data).let { v ->
                        most = v.firstOrNull { it.id == 6 }?.num?.toInt() ?: 0
                        volume = v.firstOrNull { it.id == 7 }?.num?.toInt() ?: 0
                        muted = v.firstOrNull { it.id == 8 }?.num == 1L
                    }
                }
                synchronized(gate) { gate.notifyAll() }
            }
        }

        @Volatile private var features = FEATURES

        fun key(code: Int) = send(Msg().msg(10, Msg().num(1, code).num(2, 3)))
        fun open(link: String) = send(Msg().msg(90, Msg().text(1, link)))

        /** Into whatever text field has the cursor on the television. */
        fun type(t: String) = send(Msg().msg(21, Msg().num(1, ime).num(2, field).msg(3, Msg().num(1, 1).msg(2, Msg().num(1, t.length).num(2, t.length).text(3, t)))))

        /** Waits for the television to say something about itself. */
        fun settle(ms: Long, until: () -> Boolean): Boolean {
            val end = System.currentTimeMillis() + ms
            synchronized(gate) { while (!until() && ear.isAlive && System.currentTimeMillis() < end) gate.wait(100) }
            return until()
        }

        override fun close() { runCatching { s.close() } }
    }

    private const val FEATURES = 1 or 2 or 4 or 32 or 64 or 512          // ping, keys, which app is open, power, volume, links

    val keys = mapOf(
        "home" to 3, "back" to 4, "up" to 19, "down" to 20, "left" to 21, "right" to 22, "ok" to 23, "volume_up" to 24, "volume_down" to 25, "power" to 26, "stop" to 86, "next" to 87, "previous" to 88,
        "rewind" to 89, "forward" to 90, "play" to 126, "pause" to 127, "play_pause" to 85, "mute" to 164, "channel_up" to 166, "channel_down" to 167, "input" to 178, "sleep" to 223, "wake" to 224
    )
}
