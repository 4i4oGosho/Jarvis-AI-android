package bg.gerdjika.jarvis.ui

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.provider.Settings
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.DecelerateInterpolator
import android.widget.Toast
import bg.gerdjika.jarvis.core.JLog
import bg.gerdjika.jarvis.core.Prefs
import bg.gerdjika.jarvis.service.JarvisService
import kotlin.math.abs
import kotlin.math.hypot

/**
 * The small orb above the other apps: one touch and he listens, held a little longer it lets one write. It rests half hidden at the edge of the screen, goes where a finger
 * pulls it, and is put away by dropping it on the cross. It draws nothing while it rests, so it costs nothing.
 */
@SuppressLint("ClickableViewAccessibility")
class Bubble(private val ctx: Context) {
    private val wm = ctx.getSystemService(WindowManager::class.java)
    private val d = ctx.resources.displayMetrics.density
    private val size = (58 * d).toInt()
    private var view: Orb? = null
    private var cross: Cross? = null
    private var place: WindowManager.LayoutParams? = null
    private var slide: ValueAnimator? = null

    /** The picture of the large orb in the main screen, still and small. */
    private inner class Orb : View(ctx) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private val box = RectF()

        init {
            contentDescription = "Джарвис"
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        }

        /** It lives in the very strip where a finger means "back" to the phone; whoever pulls at the orb means the orb. */
        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            super.onLayout(changed, l, t, r, b)
            systemGestureExclusionRects = listOf(Rect(0, 0, r - l, b - t))
        }

        override fun onDraw(c: Canvas) {
            val m = width / 2f
            val r = width * .40f
            p.style = Paint.Style.FILL
            p.shader = RadialGradient(m, m, r * 1.22f, intArrayOf(0xF2030A14.toInt(), 0xE6051222.toInt(), 0x00051222), floatArrayOf(0f, .80f, 1f), Shader.TileMode.CLAMP)
            c.drawCircle(m, m, r * 1.22f, p)
            p.shader = RadialGradient(m, m, r * .74f, intArrayOf(0xFFEAFBFF.toInt(), 0xE64FD8FF.toInt(), 0x662E9BFF, 0x002E9BFF), floatArrayOf(0f, .22f, .58f, 1f), Shader.TileMode.CLAMP)
            c.drawCircle(m, m, r * .74f, p)
            p.style = Paint.Style.STROKE
            p.strokeWidth = 1.6f * d
            p.shader = SweepGradient(m, m, intArrayOf(0xFF57DEFF.toInt(), 0x3357DEFF, 0xCC2E9BFF.toInt(), 0x2257DEFF, 0xFF57DEFF.toInt()), null)
            c.drawCircle(m, m, r * .93f, p)
            p.strokeWidth = 1.1f * d
            p.shader = null
            p.color = 0x9957DEFF.toInt()
            for ((from, len, k) in listOf(Triple(20f, 64f, .74f), Triple(150f, 40f, .74f), Triple(238f, 78f, .74f), Triple(300f, 34f, .60f), Triple(78f, 50f, .60f))) {
                box.set(m - r * k, m - r * k, m + r * k, m + r * k)
                c.drawArc(box, from, len, false, p)
            }
        }

        override fun performClick(): Boolean {
            super.performClick()
            touched()
            return true
        }

        override fun onInitializeAccessibilityNodeInfo(i: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(i)
            i.className = "android.widget.Button"
            i.isClickable = true
        }
    }

    private inner class Cross : View(ctx) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        var near = false
            set(v) { if (field != v) { field = v; animate().scaleX(if (v) 1.22f else 1f).scaleY(if (v) 1.22f else 1f).setDuration(120).start(); invalidate() } }

        override fun onDraw(c: Canvas) {
            val m = width / 2f
            val r = width * .34f
            p.style = Paint.Style.FILL
            p.color = if (near) 0xE6B3261E.toInt() else 0xD90B1420.toInt()
            c.drawCircle(m, m, r, p)
            p.style = Paint.Style.STROKE
            p.strokeWidth = 2f * d
            p.strokeCap = Paint.Cap.ROUND
            p.color = Color.WHITE
            val k = r * .34f
            c.drawLine(m - k, m - k, m + k, m + k, p)
            c.drawLine(m + k, m - k, m - k, m + k, p)
        }
    }

    private fun area() = wm.currentWindowMetrics.bounds

    private fun params(w: Int, touch: Boolean) = WindowManager.LayoutParams(
        w, w, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            (if (touch) 0 else WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE),
        PixelFormat.TRANSLUCENT
    ).apply { gravity = Gravity.TOP or Gravity.START; title = "Jarvis orb" }

    /** Where it rests: a third of it beyond the edge, so that it covers next to nothing. */
    private fun restX() = area().let { if (Prefs.orbX < .5f) -size * 3 / 10 else it.width() - size * 7 / 10 }
    private fun restY() = (area().height() * Prefs.orbY.coerceIn(.08f, .86f)).toInt()

    val visible get() = view != null

    fun show() {
        if (view != null || !Settings.canDrawOverlays(ctx)) return
        val v = Orb()
        val l = params(size, touch = true).apply { x = restX(); y = restY() }
        v.setOnTouchListener(Finger())
        v.alpha = 0f
        runCatching { wm.addView(v, l) }.onFailure { JLog.w("orb", "could not appear", it) }.onSuccess {
            view = v
            place = l
            v.animate().alpha(rest()).setDuration(220).start()
        }
    }

    /** Lying down means a film or a game: there it is only a shadow. */
    private fun rest() = if (ctx.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) .22f else .72f

    fun hide() {
        slide?.cancel()
        val v = view ?: return
        view = null
        place = null
        runCatching { wm.removeViewImmediate(v) }
        away()
    }

    /** The phone has been turned. */
    fun settle() {
        val v = view ?: return
        val l = place ?: return
        l.x = restX()
        l.y = restY()
        v.alpha = rest()
        runCatching { wm.updateViewLayout(v, l) }
    }

    private fun away() {
        cross?.let { runCatching { wm.removeViewImmediate(it) } }
        cross = null
    }

    /** Held instead of touched: when speaking aloud would not do, one can write, and is answered in writing. */
    private fun held(v: View) {
        JLog.i("orb", "held")
        v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        runCatching { ctx.startActivity(Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("page", Page.HOME.name).putExtra("write", true)) }.onFailure { JLog.w("orb", "opening the page to write on", it) }
    }

    private fun touched() {
        JLog.i("orb", "touched")
        val s = JarvisService.live
        if (s != null) s.talk(byVoice = false) else JarvisService.start(ctx, JarvisService.TALK)
    }

    private inner class Finger : View.OnTouchListener {
        private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
        private var x0 = 0f
        private var y0 = 0f
        private var px = 0
        private var py = 0
        private var moving = false
        private var long = false
        private var hold: Runnable? = null
        private fun letGo(v: View) { hold?.let(v::removeCallbacks); hold = null }

        private fun target() = area().let { it.width() / 2f to it.height() - 120 * d }

        override fun onTouch(v: View, e: MotionEvent): Boolean {
            val l = place ?: return false
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    slide?.cancel()
                    x0 = e.rawX; y0 = e.rawY; px = l.x; py = l.y
                    moving = false
                    long = false
                    hold = Runnable { long = true; hold = null; v.animate().scaleX(1f).scaleY(1f).setDuration(90).start(); held(v) }.also { v.postDelayed(it, ViewConfiguration.getLongPressTimeout() + 60L) }
                    v.animate().alpha(1f).scaleX(.92f).scaleY(.92f).setDuration(90).start()
                }
                MotionEvent.ACTION_MOVE -> {
                    if (long) return true
                    if (!moving && hypot(e.rawX - x0, e.rawY - y0) > slop) {
                        moving = true
                        letGo(v)
                        v.animate().scaleX(1f).scaleY(1f).setDuration(90).start()
                        val w = (84 * d).toInt()
                        cross = Cross().also { c -> runCatching { wm.addView(c, params(w, touch = false).apply { x = (target().first - w / 2).toInt(); y = (target().second - w / 2).toInt() }) } }
                    }
                    if (moving) {
                        l.x = px + (e.rawX - x0).toInt()
                        l.y = py + (e.rawY - y0).toInt()
                        runCatching { wm.updateViewLayout(v, l) }
                        val near = near(l)
                        if (near && cross?.near == false) v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        cross?.near = near
                    }
                }
                MotionEvent.ACTION_UP -> {
                    letGo(v)
                    v.animate().scaleX(1f).scaleY(1f).setDuration(90).start()
                    if (!long && hypot(e.rawX - x0, e.rawY - y0) > slop) {                  // a flick may be over before anything has been seen of its way
                        moving = true
                        l.x = px + (e.rawX - x0).toInt()
                        l.y = py + (e.rawY - y0).toInt()
                    }
                    if (long) v.alpha = rest()
                    else if (!moving) { v.performClick(); v.animate().alpha(rest()).setDuration(500).start() }
                    else if (near(l)) dismissed() else dock(v, l)
                }
                MotionEvent.ACTION_CANCEL -> { JLog.i("orb", "the finger was taken away from me${if (moving) " on the way" else ""}"); letGo(v); v.animate().scaleX(1f).scaleY(1f).setDuration(90).start(); if (moving) dock(v, l) else v.alpha = rest() }
            }
            return true
        }

        private fun near(l: WindowManager.LayoutParams): Boolean {
            val (tx, ty) = target()
            return abs(l.x + size / 2 - tx) < 70 * d && abs(l.y + size / 2 - ty) < 80 * d
        }

        private fun dock(v: View, l: WindowManager.LayoutParams) {
            away()
            val a = area()
            Prefs.orbX = if (l.x + size / 2 < a.width() / 2) 0f else 1f
            Prefs.orbY = (l.y.toFloat() / a.height()).coerceIn(.08f, .86f)
            JLog.i("orb", "rests on the ${if (Prefs.orbX < .5f) "left" else "right"}")
            val fromX = l.x
            val fromY = l.y
            slide = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 240
                interpolator = DecelerateInterpolator()
                addUpdateListener { t ->
                    val k = t.animatedValue as Float
                    l.x = (fromX + (restX() - fromX) * k).toInt()
                    l.y = (fromY + (restY() - fromY) * k).toInt()
                    if (view === v) runCatching { wm.updateViewLayout(v, l) }
                }
                start()
            }
            v.animate().alpha(rest()).setStartDelay(900).setDuration(500).withEndAction { v.animate().startDelay = 0 }.start()
        }
    }

    private fun dismissed() {
        JLog.i("orb", "put away")
        Prefs.orb = false
        hide()
        Toast.makeText(ctx, "Кълбото е скрито. Кажете „Джарвис, покажи кълбото“, когато Ви потрябва.", Toast.LENGTH_LONG).show()
        JarvisService.live?.orb()
    }
}
