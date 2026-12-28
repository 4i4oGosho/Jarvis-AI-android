package bg.gerdjika.jarvis.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationManager
import android.app.role.RoleManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import bg.gerdjika.jarvis.App
import bg.gerdjika.jarvis.BuildConfig
import bg.gerdjika.jarvis.brain.Claude
import bg.gerdjika.jarvis.brain.Gemini
import bg.gerdjika.jarvis.core.JLog
import bg.gerdjika.jarvis.core.Prefs
import bg.gerdjika.jarvis.core.Vault
import bg.gerdjika.jarvis.service.JarvisAccessibility
import bg.gerdjika.jarvis.service.JarvisNotifications
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject

/** Everything Jarvis can be trusted with, and whether he already is. */
class Step(
    val key: String,
    val title: String,
    val why: String,
    val need: Boolean,
    val perms: List<String> = emptyList(),
    val help: String = "",
    /** Android keeps this one locked for apps that did not come from a store. */
    val gated: Boolean = false,
    val done: (Context) -> Boolean,
    val open: (Context) -> Unit = {},
)

object Steps {
    private fun has(c: Context, vararg p: String) = p.all { c.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
    private fun pkg(c: Context) = Uri.fromParts("package", c.packageName, null)

    private fun go(c: Context, vararg tries: Intent) {
        for (i in tries) {
            val ok = runCatching { c.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.onFailure { JLog.w("setup", i.action ?: "", it) }.isSuccess
            if (ok) return
        }
    }

    fun details(c: Context) = go(c, Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg(c)))

    private const val LOCKED = "Ако е сиво или пише „Отказан достъп“: докоснете го веднъж и затворете прозореца. После натиснете „Отключи“ тук и потърсете „Разрешаване на ограничените настройки“ в трите точки горе вдясно или най-долу на страницата. Потвърдете с пръст и опитайте пак."
    private val newer = Build.VERSION.SDK_INT >= 35              // since Android 15 more of them are locked

    @SuppressLint("BatteryLife")
    val all: List<Step> = listOfNotNull(
        Step(
            "mic", "Микрофон", "За да чува „Джарвис“ и командите Ви. Името се разпознава в самия телефон. Зелената точка горе вдясно ще свети постоянно: така Android показва, че той слуша.", true,
            listOf(Manifest.permission.RECORD_AUDIO) + if (Build.VERSION.SDK_INT >= 33) listOf(Manifest.permission.POST_NOTIFICATIONS) else emptyList(),
            done = { has(it, Manifest.permission.RECORD_AUDIO) }
        ),
        Step("key", "Gemini ключ", "Ушите и мозъкът. Безплатен е и не иска карта. Без него работят само основните команди.", true, done = { Vault.geminiKeys.isNotEmpty() || Claude.on }),
        Step("claude", "Claude ключ", "По-бърз и по-сигурен мозък. Платен е, но евтин: около 0,002 € за команда, и спира сам на тавана, който Вие изберете. Чува Ви пак Gemini, затова ключът му трябва и тогава.", false, done = { Claude.hasKey }),
        Step(
            "overlay", "Показване върху други приложения", "За да се появява върху каквото гледате и да отваря приложения вместо Вас.", true, help = if (newer) LOCKED else "", gated = newer,
            done = { Settings.canDrawOverlays(it) }, open = { go(it, Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, pkg(it)), Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)) }
        ),
        Step(
            "battery", "Работа на заден план", "Иначе телефонът ще го приспи след няколко часа.", true,
            help = "При Samsung направете и това: Настройки → Батерия → Ограничения за използване на заден план → Приложения, които никога не заспиват → добавете Jarvis.",
            done = { it.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(it.packageName) },
            open = { go(it, Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, pkg(it)), Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
        ),
        Step(
            "assistant", "Асистент по подразбиране", "Отваря се със страничния бутон и се връща сам след рестарт.", true,
            help = "Изберете „Приложение за дигитален асистент“ → Jarvis. При Samsung страничният бутон се сменя от Настройки → Разширени функции → Страничен бутон → Дълго натискане → Дигитален асистент." + if (newer) " $LOCKED" else "", gated = newer,
            done = { runCatching { it.getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_ASSISTANT) }.getOrDefault(false) },
            open = { go(it, Intent(Settings.ACTION_VOICE_INPUT_SETTINGS), Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)) }
        ),
        if (!BuildConfig.FULL) null else Step(
            "hands", "Управление на екрана", "За да натиска, превърта и пише в други приложения. Банковите приложения и паролите са забранени за него.", true,
            help = "Достъпност → Инсталирани приложения → Jarvis → включете. $LOCKED", gated = true,
            done = { JarvisAccessibility.self != null || enabledHands(it) }, open = { go(it, Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        ),
        if (!BuildConfig.FULL) null else Step(
            "notes", "Достъп до известия", "За да Ви чете съобщенията, да отговаря на тях и да казва кой звъни.", true, help = LOCKED, gated = true,
            done = { it.packageName in NotificationManagerCompat.getEnabledListenerPackages(it) },
            open = {
                go(
                    it, Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS).putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, ComponentName(it, JarvisNotifications::class.java).flattenToString()),
                    Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                )
            }
        ),
        Step(
            "people", "Контакти и обаждания", "За „звънни на…“ и „прати съобщение на…“. Винаги пита, преди да го направи.", true,
            listOf(Manifest.permission.READ_CONTACTS, Manifest.permission.CALL_PHONE, Manifest.permission.ANSWER_PHONE_CALLS, Manifest.permission.READ_PHONE_STATE) +
                if (BuildConfig.FULL) listOf(Manifest.permission.SEND_SMS) else emptyList(),
            done = { has(it, Manifest.permission.READ_CONTACTS, Manifest.permission.CALL_PHONE) }
        ),
        Step("cal", "Календар", "За графика и новите събития.", false, listOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR), done = { has(it, Manifest.permission.READ_CALENDAR) }),
        Step("loc", "Местоположение", "За времето навън и „къде съм“.", false, listOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION), done = { has(it, Manifest.permission.ACCESS_COARSE_LOCATION) }),
        Step(
            "pics", "Снимки", "За „какво мислиш за последната ми снимка“ и за да я изпрати вместо Вас.", false,
            if (Build.VERSION.SDK_INT >= 34) listOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) else if (Build.VERSION.SDK_INT >= 33) listOf(Manifest.permission.READ_MEDIA_IMAGES) else listOf(Manifest.permission.READ_EXTERNAL_STORAGE),
            done = { has(it, if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE) || Build.VERSION.SDK_INT >= 34 && has(it, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) }
        ),
        Step(
            "songs", "Песните в телефона", "За да пуска песните, които са файлове в телефона: при заключен и тъмен екран, и без интернет.", false,
            listOf(if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE),
            done = { has(it, if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE) }
        ),
        Step("cam", "Камера", "За „какво виждаш?“ и снимки по команда.", false, listOf(Manifest.permission.CAMERA), done = { has(it, Manifest.permission.CAMERA) }),
        Step("write", "Яркост и завъртане", "Позволява да променя тези две настройки.", false, done = { Settings.System.canWrite(it) }, open = { go(it, Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, pkg(it))) }),
        Step(
            "dnd", "„Не безпокойте“", "За „не ме безпокой“ и безшумен режим.", false,
            done = { it.getSystemService(NotificationManager::class.java).isNotificationPolicyAccessGranted }, open = { go(it, Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)) }
        ),
    )

    private fun enabledHands(c: Context) = Settings.Secure.getString(c.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
        ?.split(':')?.any { it.startsWith(c.packageName + "/") } == true

    /** Is the notification that only says "I am here" still there to be seen? */
    fun noticeSeen(c: Context): Boolean {
        val nm = c.getSystemService(NotificationManager::class.java)
        if (!nm.areNotificationsEnabled() || nm.getNotificationChannel(App.CH_QUIET)?.importance == NotificationManager.IMPORTANCE_NONE) return false
        return JarvisNotifications.self?.untidy() ?: true
    }

    /** Where the owner can switch that one off himself. */
    fun noticePage(c: Context) = go(
        c, Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, c.packageName).putExtra(Settings.EXTRA_CHANNEL_ID, App.CH_QUIET),
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, c.packageName)
    )

    fun missing(c: Context) = all.filter { it.need && !it.done(c) }
    fun runtime(c: Context) = all.flatMap { it.perms }.distinct().filter { c.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
}

/** Tells the owner when a newer build is on GitHub. Nothing is downloaded without his tap. */
object Updates {
    class Found(val name: String, val url: String)

    val found = MutableStateFlow<Found?>(null)
    val status = MutableStateFlow("")

    suspend fun check(ctx: Context, force: Boolean = false) = withContext(Dispatchers.IO) {
        if (BuildConfig.QA && !force) return@withContext
        if (!force && Prefs.updateBuild > BuildConfig.VERSION_CODE) found.value = link(Prefs.updateBuild)
        runCatching {
            val j = Gemini.http.newCall(Request.Builder().url("https://api.github.com/repos/${BuildConfig.REPO}/releases/latest").header("Accept", "application/vnd.github+json").build())
                .execute().use { if (it.isSuccessful) JSONObject(it.body!!.string()) else error("HTTP ${it.code}") }
            val n = j.getString("tag_name").filter { it.isDigit() }.toIntOrNull() ?: 0
            Prefs.updateBuild = n
            found.value = if (n > BuildConfig.VERSION_CODE) link(n) else null
            status.value = if (n > BuildConfig.VERSION_CODE) "Има нова версия 1.0.$n" else "Имате най-новата версия"
        }.onFailure {
            JLog.w("update", "check", it)
            status.value = "Проверката не успя"
        }
        Unit
    }

    private fun link(n: Int) = Found("1.0.$n", "https://github.com/${BuildConfig.REPO}/releases/latest/download/" + if (BuildConfig.FULL) "Jarvis.apk" else "Jarvis-Lite.apk")
}
