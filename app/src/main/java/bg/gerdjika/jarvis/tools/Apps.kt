package bg.gerdjika.jarvis.tools

import android.app.KeyguardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.MediaStore
import android.provider.Settings
import bg.gerdjika.jarvis.core.JLog
import bg.gerdjika.jarvis.core.Words
import bg.gerdjika.jarvis.ui.AssistActivity

/** Finds and opens installed apps by the way people call them. */
object Apps {
    class Entry(val label: String, val pkg: String, val cls: String)

    @Volatile private var cached: List<Entry> = emptyList()
    @Volatile private var at = 0L

    fun all(): List<Entry> {
        if (cached.isNotEmpty() && System.currentTimeMillis() - at < 60_000) return cached
        val pm = Kit.ctx.packageManager
        val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        cached = pm.queryIntentActivities(i, PackageManager.MATCH_ALL)
            .map { Entry(it.loadLabel(pm).toString(), it.activityInfo.packageName, it.activityInfo.name) }
            .filter { it.pkg != Kit.ctx.packageName }
            .distinctBy { it.pkg + it.label }
        at = System.currentTimeMillis()
        return cached
    }

    /** Everyday names that do not resemble the label on the icon; where one of them has several words, they are parted by a stroke. */
    private val nick = mapOf(
        "com.facebook.katana" to "facebook фейсбук фейса", "com.facebook.orca" to "messenger месинджър месенджър",
        "com.instagram.android" to "instagram инстаграм инста", "com.zhiliaoapp.musically" to "tiktok|тикток|тик ток",
        "com.google.android.youtube" to "youtube ютуб ютюб", "com.google.android.apps.youtube.music" to "youtube music|yt music|ютуб мюзик|ютуб музика|ютюб мюзик",
        "com.spotify.music" to "spotify спотифай", "com.whatsapp" to "whatsapp уотсап ватсап", "com.viber.voip" to "viber вайбър",
        "org.telegram.messenger" to "telegram телеграм", "com.waze" to "waze уейз вейз", "com.google.android.apps.maps" to "maps|карти|картите|google maps|гугъл карти|гугъл мапс",
        "com.google.android.gm" to "gmail джимейл поща имейл", "com.android.chrome" to "chrome хром браузър интернет",
        "com.google.android.googlequicksearchbox" to "google гугъл", "com.android.vending" to "play store|плей стор|магазин|google play|гугъл плей",
        "com.lemon.lvoverseas" to "capcut капкът капкат", "com.discord" to "discord дискорд", "com.snapchat.android" to "snapchat снапчат",
        "com.netflix.mediaclient" to "netflix нетфликс", "com.twitter.android" to "x twitter туитър", "com.openai.chatgpt" to "chatgpt|чат джипити|джипити",
        "com.anthropic.claude" to "claude клод", "com.google.android.apps.photos" to "photos|google photos|гугъл снимки|снимки", "com.sec.android.gallery3d" to "gallery галерия снимки",
        "com.sec.android.app.camera" to "camera камера", "com.sec.android.app.popupcalculator" to "calculator калкулатор",
        "com.sec.android.app.clockpackage" to "clock часовник аларма", "com.samsung.android.calendar" to "calendar календар",
        "com.samsung.android.app.notes" to "samsung notes|бележки|самсунг ноутс", "com.sec.android.app.myfiles" to "my files|файлове|моите файлове",
        "com.samsung.android.messaging" to "messages съобщения смс", "com.google.android.apps.messaging" to "messages съобщения смс",
        "com.samsung.android.dialer" to "phone телефон набиране", "com.samsung.android.contacts" to "contacts контакти", "com.android.settings" to "settings настройки",
        "com.sec.android.app.voicenote" to "voice recorder|диктофон|гласов запис", "com.sec.android.app.sbrowser" to "samsung internet|интернет|самсунг интернет",
        "com.shazam.android" to "shazam шазам", "com.google.android.apps.docs" to "drive драйв", "com.canva.editor" to "canva канва",
        "com.adobe.lrmobile" to "lightroom лайтрум", "com.mojang.minecraftpe" to "minecraft майнкрафт", "bg.antiradar.app" to "радарче антирадар"
    )

    fun find(name: String): List<Pair<Entry, Double>> = find(name, all())

    /** The name that stands under the icon comes before every nickname: "YouTube" is never YouTube Music. */
    internal fun find(name: String, among: List<Entry>): List<Pair<Entry, Double>> =
        Words.best(name, among, 0.7) { e -> listOf(e.label) + (nick[e.pkg]?.split(if ('|' in nick[e.pkg]!!) '|' else ' ') ?: emptyList()) }
            .sortedByDescending { it.second + if (Words.norm(it.first.label) == Words.norm(name)) .2 else 0.0 }

    fun byPackage(pkg: String) = all().firstOrNull { it.pkg == pkg }
    fun has(pkg: String) = runCatching { Kit.ctx.packageManager.getLaunchIntentForPackage(pkg) != null }.getOrDefault(false)

    /** Common things that every phone has, whatever the maker calls the icon. */
    fun builtIn(name: String): Intent? = when (Words.norm(name)) {
        Words.norm("camera"), Words.norm("камера"), Words.norm("камерата") -> Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
        Words.norm("video camera"), Words.norm("видеокамера") -> Intent(MediaStore.INTENT_ACTION_VIDEO_CAMERA)
        Words.norm("settings"), Words.norm("настройки"), Words.norm("настройките") -> Intent(Settings.ACTION_SETTINGS)
        Words.norm("phone"), Words.norm("телефон"), Words.norm("dialer") -> Intent(Intent.ACTION_DIAL)
        Words.norm("contacts"), Words.norm("контакти") -> Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_CONTACTS)
        Words.norm("messages"), Words.norm("съобщения") -> Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_MESSAGING)
        Words.norm("calculator"), Words.norm("калкулатор") -> Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_CALCULATOR)
        Words.norm("calendar"), Words.norm("календар") -> Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_CALENDAR)
        Words.norm("browser"), Words.norm("браузър") -> Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_BROWSER)
        Words.norm("gallery"), Words.norm("галерия") -> Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_GALLERY)
        Words.norm("email"), Words.norm("поща") -> Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_EMAIL)
        else -> null
    }

    fun launch(e: Entry): Boolean {
        val i = Kit.ctx.packageManager.getLaunchIntentForPackage(e.pkg)
            ?: Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setClassName(e.pkg, e.cls)
        return start(i)
    }

    fun locked() = Kit.ctx.getSystemService(KeyguardManager::class.java).isKeyguardLocked

    /** Opens a screen from wherever we are. On a locked phone the owner is asked to unlock first. */
    fun start(i: Intent): Boolean {
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            val a = AssistActivity.current
            if (locked() && a != null) {
                a.unlockThen { runCatching { Kit.ctx.startActivity(i) }.onFailure { JLog.w("open", "after unlock", it) } }
            } else Kit.ctx.startActivity(i)
            true
        } catch (e: Exception) {
            JLog.w("open", "${i.action} ${i.`package` ?: ""}", e)
            false
        }
    }

    fun view(url: String, pkg: String? = null): Boolean =
        start(Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply { if (pkg != null) setPackage(pkg) })
}
