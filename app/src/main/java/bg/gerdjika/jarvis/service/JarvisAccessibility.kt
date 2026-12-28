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
                bg.gerdjika.jarvis.tools.Road.seen(p)
                bg.gerdjika.jarvis.core.Bus.front.value = p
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

    /** How far down a notification reaches that has just dropped in from the top, in points of the screen. 0 when there is none; the strip with the clock ends at [clock]. */
    fun banner(clock: Int): Int {
        if (Build.VERSION.SDK_INT >= 33) clearCache()                // otherwise he is told what stood there a while ago
        val high = resources.displayMetrics.heightPixels
        val b = Rect()
        return runCatching { windows }.getOrDefault(emptyList()).filter { it.type == AccessibilityWindowInfo.TYPE_SYSTEM }.maxOfOrNull {
            it.getBoundsInScreen(b)
            if (b.top <= clock * 2 && b.bottom > clock * 3 / 2 && b.bottom < high * 2 / 5) b.bottom else 0         // anything longer is the whole shade
        } ?: 0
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

    suspend fun drag(x: Float, y: Float, toX: Float, toY: Float, ms: Long = 420): Boolean = gesture(Path().apply { moveTo(x, y); lineTo(toX, toY) }, ms)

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

    // ------------------------------------------------------------------ writing

    private fun flat(s: CharSequence?) = s?.filter { !it.isWhitespace() }?.toString().orEmpty()

    private fun seen(from: List<AccessibilityNodeInfo> = roots().take(2), visit: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        fun walk(n: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (n == null || !n.isVisibleToUser) return null
            if (visit(n)) return n
            for (i in 0 until n.childCount) walk(n.getChild(i))?.let { return it }
            return null
        }
        return from.firstNotNullOfOrNull { walk(it) }
    }

    private fun holds(n: AccessibilityNodeInfo, text: String): Boolean {
        val want = flat(text).take(60)
        return want.isNotEmpty() && !n.isShowingHintText && flat(n.text).contains(want)
    }

    /** The box in which [text] stands and waits to be sent. */
    fun holding(text: String): AccessibilityNodeInfo? = seen { it.isEditable && holds(it, text) }

    /** Everything one can write into, from the top of the page to the bottom. */
    fun boxes(): List<AccessibilityNodeInfo> {
        val l = ArrayList<Pair<AccessibilityNodeInfo, Int>>()
        seen { n -> if (n.isEditable) l += n to Rect().also { n.getBoundsInScreen(it) }.top; false }
        return l.sortedBy { it.second }.map { it.first }
    }

    private suspend fun took(n: AccessibilityNodeInfo, text: String, ms: Long): Boolean {
        val end = System.currentTimeMillis() + ms
        do {
            if (runCatching { n.refresh() }.getOrDefault(false) && holds(n, text) || holding(text) != null) return true
            delay(120)
        } while (System.currentTimeMillis() < end)
        return false
    }

    /**
     * Puts [text] into the box in place of whatever is there. The polite way works nearly everywhere; some apps only listen to a
     * keyboard, so he becomes one for a moment, and what is left is pasting. True only when the words can be seen in the box.
     */
    suspend fun write(box: AccessibilityNodeInfo, text: String): Boolean {
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
        box.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        if (box.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args) && took(box, text, 700)) return true
        tap(Item(box, "", "field", Rect().also { box.getBoundsInScreen(it) }, false))
        delay(400)
        fun active() = findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.isEditable && !it.isPassword }
        val at = active() ?: box
        if (at.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args) && took(at, text, 700)) return true
        if (Build.VERSION.SDK_INT >= 33 && asKeyboard(text) && took(at, text, 900)) {
            JLog.i("hands", "written as a keyboard")
            return true
        }
        runCatching {
            getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(android.content.ClipData.newPlainText("Jarvis", text))
            at.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, Bundle().apply { putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0); putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, at.text?.length ?: 0) })
            at.performAction(AccessibilityNodeInfo.ACTION_PASTE)
        }
        return took(at, text, 900).also { JLog.i("hands", if (it) "pasted" else "the box takes no words") }
    }

    @androidx.annotation.RequiresApi(33)
    private suspend fun asKeyboard(text: String): Boolean {
        val was = serviceInfo?.flags ?: return false
        val flag = android.accessibilityservice.AccessibilityServiceInfo.FLAG_INPUT_METHOD_EDITOR
        return runCatching {
            serviceInfo = serviceInfo.apply { flags = was or flag }
            var c: android.accessibilityservice.InputMethod.AccessibilityInputConnection? = null
            for (i in 0 until 8) { delay(150); c = inputMethod?.takeIf { it.currentInputStarted }?.currentInputConnection; if (c != null) break }
            c?.performContextMenuAction(android.R.id.selectAll)
            c?.commitText(text, 1, null)
            c != null
        }.getOrDefault(false).also { runCatching { serviceInfo = serviceInfo.apply { flags = was } } }
    }

    /** [into] is a number, the words on a field, or on something that has to be pressed before there is a field at all. */
    suspend fun type(text: String, into: String?): String {
        val meant = if (into.isNullOrBlank()) null else find(into)
        if (meant?.secret == true || meant?.node?.isPassword == true) return SECRET
        var box = meant?.node?.takeIf { it.isEditable } ?: if (meant == null) findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.isEditable } ?: boxes().firstOrNull() else null
        if (box == null && meant != null) {
            tap(meant)
            for (i in 0 until 10) { delay(220); box = findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.isEditable } ?: boxes().firstOrNull(); if (box != null) break }
        }
        box ?: return "There is no text field on the screen. If there is a magnifying glass or a button that opens one, tap that first."
        if (box.isPassword) return SECRET
        return if (write(box, text)) "typed" else "The field did not take the text."
    }

    fun enter(): Boolean {
        val f = findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return false
        return f.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
    }

    // ------------------------------------------------------------------ sending

    /**
     * The button that sends. It is known by its name inside the app, by the word on it, or, where it has neither, by its place: to the
     * right of the box in which [text] stands, where a thumb expects it. Of several the one nearest to [by].
     */
    fun sendButton(text: String?, by: Rect? = null): Item? {
        val box = text?.let { holding(it) }?.let { n -> Rect().also { n.getBoundsInScreen(it) } }
        val dm = resources.displayMetrics
        val dp = dm.density
        class Hit(val item: Item, val how: Int)
        val l = ArrayList<Hit>()
        seen { n ->
            val id = n.viewIdResourceName?.substringAfter('/').orEmpty()
            val word = label(n).trim().lowercase()
            val can = n.isClickable && n.isEnabled
            if (!n.isEditable && (can || sends(id, word))) {
                val r = Rect().also { n.getBoundsInScreen(it) }
                val sane = r.width() > 8 && r.height() > 8 && r.height() < 160 * dp && r.bottom > 0 && r.top < dm.heightPixels + 200
                val beside = box == null || kotlin.math.abs(r.centerY() - box.centerY()) < 220 * dp          // a conversation may have other things to send
                val how = when {
                    !sane || !beside || notSend.containsMatchIn(id) || notSend.containsMatchIn(word) -> 0
                    sends(id, word) -> 3
                    can && box != null && r.width() < 110 * dp && r.centerX() > box.centerX() && r.left >= box.right - 60 * dp && r.centerY() > box.top - 12 * dp && r.centerY() < box.bottom + 64 * dp -> 1
                    else -> 0
                }
                if (how > 0) l += Hit(Item(n, if (how == 3) id.ifEmpty { "by its word" } else "by its place", "button", r, false), how)
            }
            false
        }
        val best = l.maxOfOrNull { it.how } ?: return null
        val top = l.filter { it.how == best }.map { it.item }
        return if (best == 1) top.maxByOrNull { it.box.right } else if (by != null) top.minByOrNull { kotlin.math.abs(it.box.centerY() - by.centerY()) } else top.maxByOrNull { it.box.bottom }
    }

    /** What the buttons and boxes on the page are called inside the app, for the diary. Never what is written on them: that may be somebody's message. */
    fun names(): String {
        val l = LinkedHashSet<String>()
        seen { n -> if (n.isClickable || n.isEditable) l += (if (n.isEditable) "[" else "") + (n.viewIdResourceName?.substringAfter('/') ?: n.className?.toString()?.substringAfterLast('.').orEmpty()) + (if (n.isEditable) "]" else ""); l.size > 40 }
        return l.joinToString(" ").take(700)
    }

    suspend fun shot(maxSide: Int = 1280): ByteArray? {
        val alone = bg.gerdjika.jarvis.core.Bus.shy
        alone.value = true
        return try {
            delay(70)                                                     // a few frames, until the bar is out of the picture
            picture(maxSide)
        } finally {
            alone.value = false
        }
    }

    private suspend fun picture(maxSide: Int): ByteArray? {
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
        private const val SECRET = "That is a password field. Passwords are for the owner to type."

        /** What the makers of chat apps call the button that sends, and what they never mean by it. */
        private val sendId = Regex("(^|[_:./])(btn|button|composer|message|chat|fab)?_?send(_?(btn|button|message|message_button|icon|image|imagebutton|view|fab|sms|mms|text_button|arrow))?(_?(sms|mms|container|layout|wrapper|[0-9]+))?$", RegexOption.IGNORE_CASE)
        private val sendWord = Regex("^(send|изпрати|изпращане|прати)( (now|to chat|encrypted|unencrypted|шифровано|на|as))?( .{0,14})?( ?(message|sms|mms|съобщение|смс))?$")
        private val notSend = Regex("sender|resend|send_?(money|sticker|gif|location|contact|voice|photo|file|gift|later|schedule|options)|voice|record|mic|camera|sticker|emoji|attach|gallery|photo|scroll|down|payment|money|pay|гласов|микрофон|камера|стикер|емотикон|прикач|снимк|запис|надолу|пари", RegexOption.IGNORE_CASE)

        internal fun sends(id: String, word: String) = (sendId.containsMatchIn(id) || word.length < 42 && sendWord.matches(word)) && !notSend.containsMatchIn(id) && !notSend.containsMatchIn(word)

        @Volatile var self: JarvisAccessibility? = null
            private set
        @Volatile var front = ""
    }
}
