package bg.gerdjika.stub

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.io.File

/**
 * Describes the screen in the same words as Android's own uiautomator. That one waits for a screen on which nothing
 * moves, and with a level meter on the page this never happens. It lives in the stand-in so that it survives him.
 */
class Eyes : AccessibilityService() {
    override fun onServiceConnected() { self = this }
    override fun onAccessibilityEvent(e: AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit
    override fun onDestroy() { self = null; super.onDestroy() }

    fun describe(): String = buildString {
        if (android.os.Build.VERSION.SDK_INT >= 33) clearCache()                  // or he would describe the page before
        append("<?xml version='1.0' encoding='UTF-8'?><hierarchy>")
        for (w in windows.sortedByDescending { it.layer }) w.root?.let { node(it, 0) }
        append("</hierarchy>")
    }

    private fun safe(s: CharSequence?) = s?.toString().orEmpty().filter { it >= ' ' || it == '\n' }.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("\n", " ").take(400)

    private fun StringBuilder.node(n: AccessibilityNodeInfo, deep: Int) {
        if (!n.isVisibleToUser || deep > 60) return
        val r = Rect().also { n.getBoundsInScreen(it) }
        append("<node package=\"${safe(n.packageName)}\" class=\"${safe(n.className)}\" text=\"${safe(n.text)}\" content-desc=\"${safe(n.contentDescription)}\" clickable=\"${n.isClickable}\" ")
        append("checked=\"${n.isChecked}\" bounds=\"[${r.left},${r.top}][${r.right},${r.bottom}]\">")
        for (i in 0 until n.childCount) n.getChild(i)?.let { node(it, deep + 1) }
        append("</node>")
    }

    companion object { @Volatile var self: Eyes? = null }
}

class Look : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val f = File(c.filesDir, "ui.xml")
        f.delete()
        Eyes.self?.let { f.writeText(it.describe()) }
    }
}
