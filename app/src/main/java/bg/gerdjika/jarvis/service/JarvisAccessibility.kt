package bg.gerdjika.jarvis.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import bg.gerdjika.jarvis.core.JLog
import bg.gerdjika.jarvis.core.Words
import bg.gerdjika.jarvis.tools.Triggers
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream

/** The hands: reads what is on the screen and touches it, only while carrying out a spoken command. */
class JarvisAccessibility : AccessibilityService() {

    class Item(val node: AccessibilityNodeInfo, val label: String, val kind: String, val box: Rect, val secret: Boolean)

    private var items: List<Item> = emptyList()

    override fun onServiceConnected() {
        self = this
        JLog.i("hands", "connected")
    }

    override fun onAccessibilityEvent(e: AccessibilityEvent?) {
        if (e?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val p = e.packageName?.toString() ?: return
            if (p != packageName && p != "com.android.systemui") {
                Triggers.opened(p)
                front = p
                bg.gerdjika.jarvis.tools.Modes.appeared(p, this)
            }
        }
    }

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        self = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        self = null
        super.onDestroy()
    }

    /** The app the owner is looking at, ignoring our own floating panel. */
    fun app(): String {
        val w = runCatching { windows }.getOrDefault(emptyList())
        val top = w.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }.maxByOrNull { it.layer }
        return top?.root?.packageName?.toString() ?: rootInActiveWindow?.packageName?.toString() ?: front
    }

    private fun roots(): List<AccessibilityNodeInfo> {
        if (Build.VERSION.SDK_INT >= 33) clearCache()                // Android hands out the picture it has kept, and in it the list that was on the screen a moment ago
        val w = runCatching { windows }.getOrDefault(emptyList())
        val high = resources.displayMetrics.heightPixels
        // the clock, the signal bars and the navigation strip are not what he is asking about
        fun bar(i: AccessibilityWindowInfo) = i.type == AccessibilityWindowInfo.TYPE_SYSTEM && Rect().also { i.getBoundsInScreen(it) }.height() < high / 6
        val r = w.filter { (it.type == AccessibilityWindowInfo.TYPE_APPLICATION || it.type == AccessibilityWindowInfo.TYPE_SYSTEM) && !bar(it) }
            .sortedByDescending { it.layer }
            .mapNotNull { it.root }
            .filter { it.packageName != packageName }
        return r.ifEmpty { listOfNotNull(rootInActiveWindow) }
    }

    private fun label(n: AccessibilityNodeInfo): String =
        (n.text?.toString()?.takeIf { t -> t.any { it.isLetterOrDigit() } }              // "▶" says less than the name its makers gave it
            ?: n.contentDescription?.toString()?.takeIf { it.isNotBlank() } ?: n.text?.toString()?.takeIf { it.isNotBlank() }
            ?: n.hintText?.toString()?.takeIf { it.isNotBlank() } ?: "").replace('\n', ' ').trim()

    private fun deepLabel(n: AccessibilityNodeInfo, depth: Int = 0): String {
        val own = label(n)
        if (own.isNotEmpty() || depth > 4) return own
        val sb = StringBuilder()
        for (i in 0 until n.childCount) {
            val c = n.getChild(i) ?: continue
            val l = deepLabel(c, depth + 1)
            if (l.isNotEmpty()) sb.append(if (sb.isEmpty()) "" else ", ").append(l)
            if (sb.length > 90) break
        }
        return sb.toString()
    }

    fun scan(limit: Int = 90): List<Item> {
        val out = ArrayList<Item>()
        val dm = resources.displayMetrics
        val covered = HashSet<String>()
        fun walk(n: AccessibilityNodeInfo?, inside: Boolean) {
            if (n == null || out.size >= limit * 2) return
            if (!n.isVisibleToUser) return
            val b = Rect()
            n.getBoundsInScreen(b)
            val onScreen = b.width() > 4 && b.height() > 4 && b.right > 0 && b.bottom > 0 && b.left < dm.widthPixels && b.top < dm.heightPixels + 200
            val acts = n.isClickable || n.isCheckable || n.isLongClickable
            val l = if (acts || n.isEditable) deepLabel(n) else label(n)
            val kind = when {
                n.isEditable -> "field"
                n.isCheckable -> if (n.isChecked) "switch on" else "switch off"
                n.isScrollable -> "list"
                acts -> "button"
                else -> "text"
            }
            val useful = onScreen && (n.isEditable || acts && l.isNotEmpty() || (kind == "text" && l.isNotEmpty() && !inside))
            if (useful) {
                val key = "$kind|$l|${b.centerX() / 12}|${b.centerY() / 12}"
                if (covered.add(key)) out += Item(n, if (n.isPassword) "(password field)" else l.take(110), kind, b, n.isPassword)
            }
            for (i in 0 until n.childCount) walk(n.getChild(i), inside || acts && l.isNotEmpty())
        }
        for (r in roots().take(2)) walk(r, false)
        items = out.sortedWith(compareBy({ it.box.top / 24 }, { it.box.left })).take(limit)
        return items
    }

    /** Something to press by the name its makers gave it inside the app; that does not depend on the language of the phone. */
    fun named(vararg tails: String): Item? {
        val dm = resources.displayMetrics
        fun walk(n: AccessibilityNodeInfo?): Item? {
            if (n == null || !n.isVisibleToUser) return null
            val id = n.viewIdResourceName?.substringAfter('/').orEmpty()
            if (id in tails) {
                val b = Rect().also { n.getBoundsInScreen(it) }
                if (b.width() > 4 && b.centerY() < dm.heightPixels * .84f) return Item(n, id, "button", b, false)
            }
            for (i in 0 until n.childCount) walk(n.getChild(i))?.let { return it }
            return null
        }
        return roots().take(2).firstNotNullOfOrNull { walk(it) }
    }

    fun describe(): String {
        val l = scan()
        if (l.isEmpty()) return "Nothing readable on the screen."
        return l.mapIndexed { i, it -> "[$i] ${it.kind}: ${it.label.ifEmpty { "(no label)" }}${if (it.node.isSelected) " (selected)" else ""}" }.joinToString("\n")
    }

    /** By number from the last description, or by the words on it. */
    fun find(target: String): Item? {
        val t = target.trim().trim('[', ']', '#')
        t.toIntOrNull()?.let { return items.getOrNull(it) }
        val l = scan(160)
        val exact = l.filter { it.kind != "text" && Words.norm(it.label) == Words.norm(t) }
        if (exact.isNotEmpty()) return exact.first()
        return Words.best(t, l, 0.74) { listOf(it.label) }
            .sortedByDescending { it.second + if (it.first.kind != "text") 0.05 else 0.0 }.firstOrNull()?.first
    }

    suspend fun tap(it: Item, long: Boolean = false): Boolean {
        it.node.refresh()
        var n: AccessibilityNodeInfo? = it.node
        var up = 0
        while (n != null && up < 6) {
            if (if (long) n.isLongClickable else n.isClickable) {
                if (n.performAction(if (long) AccessibilityNodeInfo.ACTION_LONG_CLICK else AccessibilityNodeInfo.ACTION_CLICK)) return true
            }
            n = n.parent
            up++
        }
        it.node.getBoundsInScreen(it.box)
        return touch(it.box.exactCenterX(), it.box.exactCenterY(), if (long) 700 else 60)
    }

    suspend fun touch(x: Float, y: Float, ms: Long): Boolean = gesture(Path().apply { moveTo(x, y) }, ms)

    private suspend fun gesture(p: Path, ms: Long): Boolean {
        val done = CompletableDeferred<Boolean>()
        val g = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(p, 0, ms)).build()
        val ok = dispatchGesture(g, object : GestureResultCallback() {
            override fun onCompleted(d: GestureDescription?) { done.complete(true) }
            override fun onCancelled(d: GestureDescription?) { done.complete(false) }
        }, null)
        return ok && withTimeoutOrNull(ms + 1500) { done.await() } == true
    }

    /** Direction is where the content should go to: "down" shows what is further below. */
    suspend fun swipe(direction: String, fraction: Float = 0.55f): Boolean {
        val m = resources.displayMetrics
        val w = m.widthPixels.toFloat()
        val h = m.heightPixels.toFloat()
        val p = Path()
        when (direction) {
            "down" -> { p.moveTo(w * .5f, h * (.5f + fraction / 2)); p.lineTo(w * .5f, h * (.5f - fraction / 2)) }
            "up" -> { p.moveTo(w * .5f, h * (.5f - fraction / 2)); p.lineTo(w * .5f, h * (.5f + fraction / 2)) }
            "right" -> { p.moveTo(w * .85f, h * .5f); p.lineTo(w * .15f, h * .5f) }
            else -> { p.moveTo(w * .15f, h * .5f); p.lineTo(w * .85f, h * .5f) }
        }
        return gesture(p, 260)
    }

    suspend fun type(text: String, into: String?): String {
        val field = if (into.isNullOrBlank()) {
            findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.isEditable }?.let { Item(it, "", "field", Rect(), it.isPassword) }
                ?: scan().firstOrNull { it.kind == "field" }
        } else find(into)?.takeIf { it.node.isEditable } ?: scan().firstOrNull { it.kind == "field" }
        field ?: return "There is no text field on the screen."
        if (field.secret || field.node.isPassword) return "That is a password field. Passwords are for the owner to type."
        field.node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
        if (field.node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return "typed"
        tap(field)
        delay(350)
        val again = findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        return if (again?.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args) == true) "typed" else "The field did not accept the text."
    }

    fun enter(): Boolean {
        val f = findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return false
        return f.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
    }

    suspend fun shot(maxSide: Int = 1280): ByteArray? {
        val got = CompletableDeferred<ByteArray?>()
        takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
            override fun onSuccess(r: ScreenshotResult) {
                got.complete(runCatching {
                    val hw = Bitmap.wrapHardwareBuffer(r.hardwareBuffer, r.colorSpace)!!
                    val b = hw.copy(Bitmap.Config.ARGB_8888, false)
                    r.hardwareBuffer.close()
                    val k = maxSide.toFloat() / maxOf(b.width, b.height)
                    val s = if (k < 1) Bitmap.createScaledBitmap(b, (b.width * k).toInt(), (b.height * k).toInt(), true) else b
                    ByteArrayOutputStream().also { s.compress(Bitmap.CompressFormat.JPEG, 82, it) }.toByteArray()
                }.getOrNull())
            }

            override fun onFailure(code: Int) {
                JLog.w("hands", "screenshot failed $code")
                got.complete(null)
            }
        })
        return withTimeoutOrNull(4000) { got.await() }
    }

    companion object {
        @Volatile var self: JarvisAccessibility? = null
            private set
        @Volatile var front = ""
    }
}
