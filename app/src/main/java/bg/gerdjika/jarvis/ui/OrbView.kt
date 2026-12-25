package bg.gerdjika.jarvis.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.SurfaceTexture
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES30
import android.view.TextureView
import bg.gerdjika.jarvis.BuildConfig
import bg.gerdjika.jarvis.core.Bus
import bg.gerdjika.jarvis.core.JLog
import bg.gerdjika.jarvis.core.Phase
import bg.gerdjika.jarvis.core.Prefs
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Jarvis himself: a sphere of seven thousand points of light with measuring rings in orbit around it, drawn in real 3D.
 * It breathes when idle, follows the owner's voice while listening, turns amber while thinking and moves with every
 * syllable while speaking. Tilting the phone looks around it.
 */
@SuppressLint("ViewConstructor")
class OrbView(
    ctx: Context,
    private val opaque: Boolean,
    private val centerY: Float,          // from the bottom, 0..1
    private val radius: Float,           // of the width, 0..1
) : TextureView(ctx), TextureView.SurfaceTextureListener, SensorEventListener {

    private class Look(val a: FloatArray, val b: FloatArray, val turb: Float, val speed: Float, val swirl: Float, val alpha: Float, val spin: Float, val hum: Float)

    private val looks = mapOf(
        Phase.IDLE to Look(floatArrayOf(.05f, .42f, .72f), floatArrayOf(.45f, .92f, 1f), .05f, .45f, 0f, .88f, .16f, .05f),
        Phase.LISTENING to Look(floatArrayOf(.03f, .62f, .95f), floatArrayOf(.75f, 1f, 1f), .07f, .90f, 0f, 1f, .30f, .12f),
        Phase.THINKING to Look(floatArrayOf(.95f, .42f, .06f), floatArrayOf(1f, .86f, .45f), .10f, 1.6f, 1f, 1f, .90f, .16f),
        Phase.SPEAKING to Look(floatArrayOf(.05f, .52f, 1f), floatArrayOf(.80f, .97f, 1f), .06f, 1.1f, 0f, 1f, .35f, .10f),
        Phase.ERROR to Look(floatArrayOf(.85f, .08f, .10f), floatArrayOf(1f, .50f, .42f), .12f, 1.2f, 0f, 1f, .20f, .10f),
        Phase.OFF to Look(floatArrayOf(.12f, .19f, .26f), floatArrayOf(.36f, .44f, .52f), .03f, .22f, 0f, .62f, .05f, .0f),
    )

    @Volatile private var tiltX = 0f
    @Volatile private var tiltY = 0f
    private var baseX = 0f
    private var baseY = 0f
    private var haveBase = false
    private var painter: Painter? = null
    @Volatile private var seen = true
    /** Another page lies on top of it. */
    @Volatile var covered = false
        set(v) {
            field = v
            wake()
        }
    private val gate = Object()
    private val sensors = ctx.getSystemService(SensorManager::class.java)

    init {
        isOpaque = opaque
        surfaceTextureListener = this
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        sensors.getDefaultSensor(Sensor.TYPE_GRAVITY)?.let { sensors.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
    }

    override fun onDetachedFromWindow() {
        sensors.unregisterListener(this)
        painter?.alive = false
        wake()
        super.onDetachedFromWindow()
    }

    /** The surface outlives the screen being closed; without this the orb would go on drawing in the owner's pocket. */
    override fun onWindowVisibilityChanged(v: Int) {
        super.onWindowVisibilityChanged(v)
        seen = v == VISIBLE
        wake()
    }

    private fun wake() = synchronized(gate) { gate.notifyAll() }

    override fun onSensorChanged(e: SensorEvent) {
        val x = e.values[0] / 9.81f
        val y = e.values[1] / 9.81f
        if (!haveBase) {
            baseX = x
            baseY = y
            haveBase = true
        }
        baseX += (x - baseX) * .004f                 // whatever way the phone is held becomes "straight" after a while
        baseY += (y - baseY) * .004f
        tiltX += ((x - baseX).coerceIn(-.5f, .5f) * -1.1f - tiltX) * .12f
        tiltY += ((y - baseY).coerceIn(-.5f, .5f) * .9f - tiltY) * .12f
    }

    override fun onAccuracyChanged(s: Sensor?, a: Int) = Unit

    override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) = start(st, w, h)
    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) = start(st, w, h)
    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
        val free = painter?.leave() ?: true
        wake()
        painter = null
        return free
    }
    override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit

    private fun start(st: SurfaceTexture, w: Int, h: Int) {
        val old = painter?.also { it.alive = false }
        wake()
        val k = min(1f, 860f / w)                   // sharp enough on any phone, light enough for any GPU
        painter = Painter(st, max(2, (w * k).toInt()), max(2, (h * k).toInt()), old).apply {
            priority = Thread.NORM_PRIORITY + 1
            start()
        }
    }

    /** Draws on its own thread and lets go of the surface by itself, so the screen never waits for the last frame. */
    @Volatile private var placeY = centerY
    @Volatile private var placeR = radius

    /** Glides to another place and size. */
    fun moveTo(y: Float, r: Float) {
        placeY = y
        placeR = r
    }

    private inner class Painter(private val st: SurfaceTexture, private val w: Int, private val h: Int, private val before: Thread?) : Thread("jarvis-orb") {
        @Volatile var alive = true
        private var orphan = false
        private var over = false

        override fun run() {
            if (before != null) before.join() else sleep(90)          // the page itself comes first
            runCatching {
                var k = if (BuildConfig.QA && Prefs.qaCalm) .4f else 1f
                var first = true
                while (alive) {
                    val rw = max(2, (w * k).toInt())
                    val rh = max(2, (h * k).toInt())
                    st.setDefaultBufferSize(rw, rh)
                    if (!Renderer(this, st, rw, rh, first).run()) break
                    k *= .72f                                       // this phone cannot keep up: same picture, fewer pixels
                    first = false
                    JLog.i("orb", "drawing at ${(k * 100).toInt()} percent size")
                }
            }.onFailure { JLog.w("orb", "renderer stopped", it) }
            synchronized(this) {
                over = true
                if (orphan) st.release()
            }
        }

        /** True when nothing uses the surface any more; otherwise this thread throws it away after the last frame. */
        fun leave(): Boolean = synchronized(this) {
            alive = false
            orphan = !over
            over
        }
    }

    // ------------------------------------------------------------------ OpenGL

    private inner class Renderer(private val by: Painter, private val st: SurfaceTexture, private val w: Int, private val h: Int, private val first: Boolean) {
        private lateinit var dpy: EGLDisplay
        private lateinit var egl: EGLContext
        private lateinit var srf: EGLSurface

        private inner class Prog(v: String, f: String) {
            val id = GLES30.glCreateProgram()
            private val locs = HashMap<String, Int>()

            init {
                for ((t, n) in listOf(GLES30.GL_VERTEX_SHADER to v, GLES30.GL_FRAGMENT_SHADER to f)) {
                    val s = GLES30.glCreateShader(t)
                    GLES30.glShaderSource(s, context.assets.open("shaders/$n").bufferedReader().readText())
                    GLES30.glCompileShader(s)
                    val ok = IntArray(1)
                    GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, ok, 0)
                    if (ok[0] == 0) error("$n: ${GLES30.glGetShaderInfoLog(s)}")
                    GLES30.glAttachShader(id, s)
                    GLES30.glDeleteShader(s)
                }
                GLES30.glLinkProgram(id)
                val ok = IntArray(1)
                GLES30.glGetProgramiv(id, GLES30.GL_LINK_STATUS, ok, 0)
                if (ok[0] == 0) error("$v+$f: ${GLES30.glGetProgramInfoLog(id)}")
            }

            fun use() = GLES30.glUseProgram(id)
            private fun at(n: String) = locs.getOrPut(n) { GLES30.glGetUniformLocation(id, n) }
            fun f(n: String, v: Float) = GLES30.glUniform1f(at(n), v)
            fun i(n: String, v: Int) = GLES30.glUniform1i(at(n), v)
            fun v2(n: String, x: Float, y: Float) = GLES30.glUniform2f(at(n), x, y)
            fun v3(n: String, c: FloatArray, k: Float = 1f) = GLES30.glUniform3f(at(n), c[0] * k, c[1] * k, c[2] * k)
            fun m3(n: String, m: FloatArray) = GLES30.glUniformMatrix3fv(at(n), 1, false, m, 0)
            fun m4(n: String, m: FloatArray) = GLES30.glUniformMatrix4fv(at(n), 1, false, m, 0)
        }

        private inner class Target(val w: Int, val h: Int) {
            val tex: Int
            val fbo: Int

            init {
                val t = IntArray(1)
                GLES30.glGenTextures(1, t, 0)
                tex = t[0]
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex)
                GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, w, h, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null)
                for ((k, v) in listOf(
                    GLES30.GL_TEXTURE_MIN_FILTER to GLES30.GL_LINEAR, GLES30.GL_TEXTURE_MAG_FILTER to GLES30.GL_LINEAR,
                    GLES30.GL_TEXTURE_WRAP_S to GLES30.GL_CLAMP_TO_EDGE, GLES30.GL_TEXTURE_WRAP_T to GLES30.GL_CLAMP_TO_EDGE
                )) GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, k, v)
                GLES30.glGenFramebuffers(1, t, 0)
                fbo = t[0]
                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo)
                GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, tex, 0)
            }
        }

        private fun buffer(a: FloatArray): Int {
            val b: FloatBuffer = ByteBuffer.allocateDirect(a.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().put(a)
            b.rewind()
            val id = IntArray(1)
            GLES30.glGenBuffers(1, id, 0)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, id[0])
            GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, a.size * 4, b, GLES30.GL_STATIC_DRAW)
            return id[0]
        }

        private fun open() {
            dpy = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            val v = IntArray(2)
            check(EGL14.eglInitialize(dpy, v, 0, v, 1)) { "eglInitialize" }
            val cfg = arrayOfNulls<EGLConfig>(1)
            val n = IntArray(1)
            EGL14.eglChooseConfig(
                dpy, intArrayOf(
                    EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
                    EGL14.EGL_RENDERABLE_TYPE, 0x40, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT, EGL14.EGL_NONE
                ), 0, cfg, 0, 1, n, 0
            )
            check(n[0] > 0) { "no EGL config" }
            egl = EGL14.eglCreateContext(dpy, cfg[0], EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
            check(egl != EGL14.EGL_NO_CONTEXT) { "no EGL context" }
            srf = EGL14.eglCreateWindowSurface(dpy, cfg[0], st, intArrayOf(EGL14.EGL_NONE), 0)
            check(srf != EGL14.EGL_NO_SURFACE) { "no EGL surface" }
            check(EGL14.eglMakeCurrent(dpy, srf, srf, egl)) { "eglMakeCurrent" }
            EGL14.eglSwapInterval(dpy, 1)
        }

        private fun close() {
            EGL14.eglMakeCurrent(dpy, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            EGL14.eglDestroySurface(dpy, srf)
            EGL14.eglDestroyContext(dpy, egl)
            EGL14.eglReleaseThread()
        }

        private fun mul(a: FloatArray, b: FloatArray) = FloatArray(9).also { o ->
            for (i in 0 until 3) for (j in 0 until 3) {
                var s = 0f
                for (k in 0 until 3) s += a[k * 3 + j] * b[i * 3 + k]
                o[i * 3 + j] = s
            }
        }

        private fun rx(a: Float): FloatArray { val c = cos(a); val s = sin(a); return floatArrayOf(1f, 0f, 0f, 0f, c, s, 0f, -s, c) }
        private fun ry(a: Float): FloatArray { val c = cos(a); val s = sin(a); return floatArrayOf(c, 0f, -s, 0f, 1f, 0f, s, 0f, c) }
        private fun rz(a: Float): FloatArray { val c = cos(a); val s = sin(a); return floatArrayOf(c, s, 0f, -s, c, 0f, 0f, 0f, 1f) }

        /** True when it should be started again in a smaller size. */
        fun run(): Boolean {
            open()
            return try {
                draw()
            } finally {
                close()
            }
        }

        private fun draw(): Boolean {
            val points = Prog("points.vert", "points.frag")
            val ring = Prog("ring.vert", "ring.frag")
            val core = Prog("quad.vert", "core.frag")
            val bright = Prog("quad.vert", "bright.frag")
            val blur = Prog("quad.vert", "blur.frag")
            val compose = Prog("quad.vert", "compose.frag")
            val dust = Prog("dust.vert", "points.frag")

            val cx = w / 2f
            var cy = h * placeY
            var rad = w * placeR
            val count = if (rad < 90) 2600 else 7000

            var seed = 1L
            fun rnd(): Float { seed = seed * 16807 % 2147483647; return seed / 2147483647f }
            val pts = FloatArray(count * 7)
            for (i in 0 until count) {
                val y = 1 - 2 * (i + .5f) / count
                val r = sqrt(1 - y * y)
                val a = i * 2.399963229728653
                pts[i * 7] = (cos(a) * r).toFloat(); pts[i * 7 + 1] = y; pts[i * 7 + 2] = (sin(a) * r).toFloat()
                for (k in 3..6) pts[i * 7 + k] = rnd()
            }
            val pb = buffer(pts)
            val seg = 384
            val ra = FloatArray((seg + 1) * 4)
            for (i in 0..seg) {
                val a = (i.toDouble() / seg * PI * 2 * 0.999999).toFloat()
                ra[i * 4] = a; ra[i * 4 + 1] = -1f; ra[i * 4 + 2] = a; ra[i * 4 + 3] = 1f
            }
            val rb = buffer(ra)
            val qb = buffer(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))

            val scene = Target(w, h)
            val a1 = Target(max(2, w / 4), max(2, h / 4))
            val a2 = Target(max(2, w / 4), max(2, h / 4))
            val b1 = Target(max(2, w / 10), max(2, h / 10))
            val b2 = Target(max(2, w / 10), max(2, h / 10))
            val ids = IntArray(1)
            GLES30.glGenFramebuffers(1, ids, 0)
            val ms = ids[0]
            GLES30.glGenRenderbuffers(1, ids, 0)
            GLES30.glBindRenderbuffer(GLES30.GL_RENDERBUFFER, ids[0])
            GLES30.glRenderbufferStorageMultisample(GLES30.GL_RENDERBUFFER, 4, GLES30.GL_RGBA8, w, h)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, ms)
            GLES30.glFramebufferRenderbuffer(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_RENDERBUFFER, ids[0])

            fun quad() {
                GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, qb)
                GLES30.glEnableVertexAttribArray(0)
                GLES30.glDisableVertexAttribArray(1)
                GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 0, 0)
                GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
            }
            fun cloud(n: Int) {
                GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, pb)
                GLES30.glEnableVertexAttribArray(0)
                GLES30.glEnableVertexAttribArray(1)
                GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 28, 0)
                GLES30.glVertexAttribPointer(1, 4, GLES30.GL_FLOAT, false, 28, 12)
                GLES30.glDrawArrays(GLES30.GL_POINTS, 0, n)
            }
            fun pass(p: Prog, from: Target, to: Target, dx: Float = 0f, dy: Float = 0f) {
                p.use()
                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, to.fbo)
                GLES30.glViewport(0, 0, to.w, to.h)
                GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, from.tex)
                p.i("uTex", 0)
                if (dx != 0f || dy != 0f) p.v2("uDir", dx, dy)
                quad()
            }

            fun lens(): FloatArray {
                val f = 5 * rad * 2 / h
                return floatArrayOf(f * h / w, 0f, 0f, 0f, 0f, f, 0f, 0f, -(cx / w * 2 - 1), -(cy / h * 2 - 1), -1.02f, -1f, 0f, 0f, -.2f, 0f)
            }
            var proj = lens()
            var px = max(.45f, rad / 157f)

            var look = looks.getValue(Bus.phase.value)
            val ca = look.a.copyOf()
            val cb = look.b.copyOf()
            var turb = look.turb
            var speed = look.speed
            var swirl = 0f
            var alpha = if (first) 0f else look.alpha
            var spin = look.spin
            var level = 0f
            var time = 6f                               // starts from an interesting angle
            var flow = 0f
            var turn = 0f
            var twist = 0f
            var last = System.nanoTime()
            val born = last
            var frames = 0
            var busy = 0L
            val real = IntArray(2)
            var hideAt = 0L

            while (by.alive) {
                if (!covered) hideAt = 0L else if (hideAt == 0L) hideAt = System.nanoTime() + 450_000_000L       // the page change is over
                if (!seen || hideAt != 0L && System.nanoTime() > hideAt) {
                    synchronized(gate) { while (by.alive && (!seen || covered)) gate.wait(5000) }
                    last = System.nanoTime() - 16_000_000L
                    continue
                }
                val now = System.nanoTime()
                val gone = (now - last) / 1e9f
                val dt = gone.coerceIn(.001f, .05f)
                last = now
                look = looks.getValue(Bus.phase.value)
                val k = 1 - exp(-dt * 4.2f)
                val kc = 1 - exp(-gone.coerceIn(.001f, .3f) * 6.5f)     // colours change fast: blue and amber meet in grey
                for (i in 0..2) {
                    ca[i] += (look.a[i] - ca[i]) * kc
                    cb[i] += (look.b[i] - cb[i]) * kc
                }
                val toY = h * placeY
                val toR = w * placeR
                if (kotlin.math.abs(toY - cy) > .3f || kotlin.math.abs(toR - rad) > .3f) {          // making room for something, or coming back
                    val kp = 1 - exp(-dt * 5f)
                    cy += (toY - cy) * kp
                    rad += (toR - rad) * kp
                    proj = lens()
                    px = max(.45f, rad / 157f)
                }
                turb += (look.turb - turb) * k
                speed += (look.speed - speed) * k
                swirl += (look.swirl - swirl) * k
                alpha += (look.alpha - alpha) * k
                spin += (look.spin - spin) * k
                val breath = look.hum * (.75f + .25f * sin(time * 1.3f))
                val want = max(breath, Bus.level * .85f)
                level += (want - level) * (1 - exp(-dt * if (want > level) 22f else 6.5f))
                time += dt
                flow += dt * speed
                turn += dt * spin
                twist += dt * .7f
                val boot = if (first) ((now - born) / 1e9f / 2.3f).coerceIn(0f, 1f) else 1f
                val since = (System.currentTimeMillis() - Bus.burstAt) / 1000f
                val burst = if (since in 0f..1.05f) since / 1.05f else 0f
                val tx = tiltX
                val ty = tiltY
                val view = mul(rx(.28f + ty), ry(tx))

                GLES30.glEnable(GLES30.GL_BLEND)
                GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE)
                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, ms)
                GLES30.glViewport(0, 0, w, h)
                GLES30.glClearColor(0f, 0f, 0f, 0f)
                GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)

                if (opaque) {
                    dust.use()
                    dust.m4("uProj", proj); dust.v2("uTilt", tx, ty); dust.f("uTime", time); dust.f("uPx", h / 1170f * 1.6f); dust.f("uBoot", boot)
                    dust.v3("uColA", ca); dust.v3("uColB", cb)
                    cloud(260)
                }

                core.use()
                core.v2("uRes", w.toFloat(), h.toFloat()); core.v2("uCenter", cx, cy); core.f("uTime", flow); core.f("uLevel", level); core.f("uRad", rad)
                core.f("uAlpha", alpha * (boot * 2 - 1).coerceIn(0f, 1f)); core.f("uSpeed", 1f); core.v3("uColA", ca); core.v3("uColB", cb)
                GLES30.glEnable(GLES30.GL_SCISSOR_TEST)
                val reach = (rad * 2.6f).toInt()
                GLES30.glScissor((cx - reach).toInt().coerceAtLeast(0), (cy - reach).toInt().coerceAtLeast(0), reach * 2, reach * 2)
                quad()
                GLES30.glDisable(GLES30.GL_SCISSOR_TEST)

                points.use()
                points.m4("uProj", proj); points.m3("uRot", mul(view, ry(turn)))
                points.f("uTime", flow); points.f("uLevel", level); points.f("uBoot", boot); points.f("uSpeed", 1f); points.f("uTurb", turb)
                points.f("uPx", px); points.f("uBurst", burst); points.f("uScale", 1f); points.f("uSwirl", swirl * sin(twist))
                points.v3("uColA", ca, alpha); points.v3("uColB", cb, alpha)
                cloud(count)

                ring.use()
                ring.m4("uProj", proj)
                GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, rb)
                GLES30.glEnableVertexAttribArray(0)
                GLES30.glDisableVertexAttribArray(1)
                GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 0, 0)
                ring.f("uTime", time); ring.f("uLevel", level); ring.f("uScale", 1f)
                ring.v3("uColA", floatArrayOf(ca[0] * .6f + cb[0] * .4f, ca[1] * .6f + cb[1] * .4f, ca[2] * .6f + cb[2] * .4f)); ring.v3("uColB", cb)
                fun orbit(dir: Float, lean: Float, sp: Float) = mul(view, mul(rz(dir), mul(rx(lean), rz(sp))))
                val flat = mul(rx(ty * .6f), ry(tx * .6f))
                fun hoop(i: Int, r: Float, wd: Float, style: Int, al: Float, m: FloatArray) {
                    ring.f("uRadius", r); ring.f("uWidth", wd); ring.i("uStyle", style); ring.f("uAlpha", al * alpha)
                    ring.f("uSweep", ((boot * 2.2f - .5f - i * .14f) * 1.05f).coerceIn(0f, 1.05f)); ring.m3("uRot", m)
                    GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, (seg + 1) * 2)
                }
                hoop(0, 1.24f, .085f, 0, 1f, orbit(.30f + time * .045f, 1.10f, 0f))
                hoop(1, 1.40f, .13f, 1, .95f, orbit(-.72f - time * .03f, 1.02f, -time * .10f))
                hoop(2, 1.55f, .07f, 0, .85f, orbit(1.28f + time * .02f, 1.16f, -time * .2f))
                hoop(3, 1.60f, .12f, 2, .85f, orbit(-.12f + time * .025f, 1.22f, time * .12f))
                hoop(4, 1.46f, .14f, 3, 1f, flat)
                hoop(5, 1.70f, .035f, 0, .40f, mul(flat, rz(time * .05f)))

                GLES30.glDisable(GLES30.GL_BLEND)
                GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, ms)
                GLES30.glBindFramebuffer(GLES30.GL_DRAW_FRAMEBUFFER, scene.fbo)
                GLES30.glBlitFramebuffer(0, 0, w, h, 0, 0, w, h, GLES30.GL_COLOR_BUFFER_BIT, GLES30.GL_NEAREST)

                pass(bright, scene, a1)
                pass(blur, a1, a2, 1f / a1.w); pass(blur, a2, a1, 0f, 1f / a1.h)
                pass(blur, a1, b1, 1.5f / a1.w); pass(blur, b1, b2, 1.2f / b1.w); pass(blur, b2, b1, 0f, 1.2f / b1.h)
                pass(blur, b1, b2, 2.2f / b1.w); pass(blur, b2, b1, 0f, 2.2f / b1.h)

                compose.use()
                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
                // coming back to the screen, Android may resize the buffer without telling anyone
                EGL14.eglQuerySurface(dpy, srf, EGL14.EGL_WIDTH, real, 0)
                EGL14.eglQuerySurface(dpy, srf, EGL14.EGL_HEIGHT, real, 1)
                if (real[0] > 0 && real[0] != w) st.setDefaultBufferSize(w, h)
                GLES30.glViewport(0, 0, if (real[0] > 0) real[0] else w, if (real[1] > 0) real[1] else h)
                GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
                listOf(scene, a1, b1).forEachIndexed { i, t ->
                    GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + i)
                    GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, t.tex)
                }
                compose.i("uTex", 0); compose.i("uBloom", 1); compose.i("uBloom2", 2)
                compose.v2("uRes", w.toFloat(), h.toFloat()); compose.v2("uCenter", cx, cy); compose.f("uBloomAmt", .85f)
                compose.f("uOpaque", if (opaque) 1f else 0f); compose.f("uTime", time % 97f); compose.f("uRad", rad)
                compose.v3("uBgTop", floatArrayOf(.016f, .028f, .046f)); compose.v3("uBgBot", floatArrayOf(.006f, .010f, .018f)); compose.v3("uColA", ca)
                quad()

                if (!EGL14.eglSwapBuffers(dpy, srf)) break
                val used = (System.nanoTime() - now) / 1_000_000
                if (frames++ > 24) busy += used
                if (frames == 85) {
                    if (busy / 60 > 27 && w > 330 && !(BuildConfig.QA && (Prefs.qaFine || Prefs.qaCalm))) return true
                    frames = 24
                    busy = 0
                }
                if (BuildConfig.QA) Thread.sleep(if (Prefs.qaCalm) 260L else if (Prefs.qaFine) 500L else 0L)     // the emulator draws on the processor
                // sixty frames while something happens, thirty while he rests
                val resting = (Bus.phase.value == Phase.IDLE || Bus.phase.value == Phase.OFF) && boot >= 1f && burst == 0f
                val pace = if (resting) 32L else 15L
                if (used < pace) Thread.sleep(pace - used)
            }
            return false
        }
    }
}
