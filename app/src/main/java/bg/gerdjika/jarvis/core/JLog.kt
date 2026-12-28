package bg.gerdjika.jarvis.core

import android.content.Context
import android.util.Log
import bg.gerdjika.jarvis.BuildConfig
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** A small on-phone diary: the only way to find out what went wrong on a device nobody can plug into a debugger. */
object JLog {
    private const val TAG = "Jarvis"
    private const val LIMIT = 400_000L
    private lateinit var out: File
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "jlog").apply { isDaemon = true } }
    private val stamp = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)

    fun init(ctx: Context) {
        out = File(ctx.filesDir, "jarvis.log")
        i("app", "start ${BuildConfig.VERSION_NAME} sdk ${android.os.Build.VERSION.SDK_INT} ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}")
    }

    fun i(where: String, msg: String) = write("I", where, msg)
    fun w(where: String, msg: String, e: Throwable? = null) = write("W", where, if (e == null) msg else "$msg: ${e.javaClass.simpleName}: ${e.message}")

    fun crash(thread: String, e: Throwable) {
        val sw = StringWriter()
        e.printStackTrace(PrintWriter(sw))
        val line = "${stamp.format(Date())} CRASH [$thread] ${clean(sw.toString()).take(6000)}\n"
        Log.e(TAG, line)
        runCatching { out.appendText(line) }
    }

    private fun write(level: String, where: String, msg: String) {
        val text = clean(msg).take(1500)
        if (level == "W") Log.w(TAG, "$where: $text") else Log.i(TAG, "$where: $text")
        if (!::out.isInitialized) return
        val now = Date()
        io.execute {
            runCatching {
                if (out.length() > LIMIT) {
                    val tail = out.readText().takeLast((LIMIT / 2).toInt())
                    out.writeText(tail)
                }
                out.appendText("${stamp.format(now)} $level $where: $text\n")
            }
        }
    }

    /** API keys never reach the log, even inside an error message or a URL. */
    private fun clean(s: String): String =
        s.replace(Regex("AIza[0-9A-Za-z_\\-]{10,}"), "AIza***")
            .replace(Regex("sk-ant-[0-9A-Za-z_\\-]{6,}"), "sk-ant-***")
            .replace(Regex("AQ\\.[0-9A-Za-z_\\-]{10,}"), "AQ.***")
            .replace(Regex("(?i)(key=)[^&\\s\"]+"), "$1***")

    /** All of it. The lines of the last moment may still be on their way to the disk, and they are usually the interesting ones. */
    fun all(): String {
        runCatching { io.submit {}.get(3, TimeUnit.SECONDS) }
        return runCatching { out.readText() }.getOrDefault("")
    }
}
