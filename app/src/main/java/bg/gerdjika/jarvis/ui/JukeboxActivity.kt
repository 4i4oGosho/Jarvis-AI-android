package bg.gerdjika.jarvis.ui

import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.content.Intent
import android.os.Bundle
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import bg.gerdjika.jarvis.BuildConfig
import bg.gerdjika.jarvis.brain.Gemini
import bg.gerdjika.jarvis.core.Bus
import bg.gerdjika.jarvis.core.JLog
import bg.gerdjika.jarvis.core.Prefs
import bg.gerdjika.jarvis.service.JarvisService
import bg.gerdjika.jarvis.tools.Apps
import bg.gerdjika.jarvis.tools.Music
import bg.gerdjika.jarvis.tools.Jukebox
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.Request
import org.json.JSONObject
import org.json.JSONTokener

/** The song above the lock screen, see [Jukebox]: YouTube's own player, and under it what it is called and three buttons. */
class JukeboxActivity : ComponentActivity() {
    private var web: WebView? = null
    /** It is really in front of him. */
    @Volatile var seen = false
        private set
    private var touched = 0L
    private var idle = 0L

    override fun onCreate(b: Bundle?) {
        enableEdgeToEdge(SystemBarStyle.dark(0), SystemBarStyle.dark(0))
        super.onCreate(b)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val id = intent.getStringExtra("id").orEmpty()
        val w = if (id.isEmpty()) null else runCatching { player(id) }.onFailure { JLog.w("jukebox", "this phone has no such window", it) }.getOrNull()
        if (w == null) { Jukebox.came(null); finishAndRemoveTask(); return }
        web = w
        touched = System.currentTimeMillis()
        Jukebox.came(this)
        // the screen he came from says goodbye a moment after this one has come
        lifecycleScope.launch { repeatOnLifecycle(Lifecycle.State.STARTED) { while (true) { Bus.screenOpen.value = true; delay(200) } } }
        lifecycleScope.launch { while (true) { delay(300); if (seen) ask(); lights() } }
        setContent { JarvisTheme { Scene(w, { Jukebox.close() }, ::further) } }
    }

    /** The page around the player: nothing but the player. It tells the page who has borrowed it, as YouTube wishes. */
    @SuppressLint("SetJavaScriptEnabled")
    private fun player(id: String) = WebView(this).apply {
        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        setBackgroundColor(android.graphics.Color.BLACK)
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.mediaPlaybackRequiresUserGesture = false
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        webViewClient = object : WebViewClient() {
            /** A link in the player leads to YouTube itself, and there he goes with his finger. */
            override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
                if (!r.isForMainFrame) return false
                if (r.url.scheme == "https") behindIt(r.url.toString(), null)
                return true
            }

            override fun shouldInterceptRequest(v: WebView, r: WebResourceRequest): WebResourceResponse? =
                if (!BuildConfig.QA || !Prefs.qaStub || r.url.path != "/iframe_api") null
                else runCatching { WebResourceResponse("text/javascript", "utf-8", Gemini.http.newCall(Request.Builder().url("${Prefs.qaBase}/iframe_api").build()).execute().body!!.byteStream()) }.getOrNull()

            /** The window has fallen over; without this he would fall with it. */
            override fun onRenderProcessGone(v: WebView, d: RenderProcessGoneDetail): Boolean {
                JLog.w("jukebox", "the player has fallen over, ${if (d.didCrash()) "by itself" else "for want of memory"}")
                web = null
                Jukebox.close()
                return true
            }
        }
        loadDataWithBaseURL("https://$packageName/", PAGE.replace("ID", id), "text/html", "utf-8", null)
    }

    private fun run(js: String) { web?.evaluateJavascript(js, null) }
    fun load(id: String) = run("L('$id')")
    fun go() = run("G()")
    fun pause() = run("H()")
    fun seek(s: Int) = run("K($s)")

    private fun ask() {
        web?.evaluateJavascript("typeof S=='function'?S():''") { a ->
            val o = runCatching { JSONObject(JSONTokener(a).nextValue() as String) }.getOrNull() ?: return@evaluateJavascript
            Jukebox.tick(Jukebox.Word(o.optString("w"), o.optInt("r") == 1, o.optInt("s"), o.optInt("e"), o.optInt("t"), o.optInt("d")))
        }
    }

    /** The picture stays, but nobody needs it bright for a whole evening. What nobody listens to any more goes away by itself. */
    private fun lights() {
        val now = System.currentTimeMillis()
        val on = Jukebox.on.value
        val busy = Bus.panel.value
        if (busy || on == null || on.plays) idle = now
        val f = if (now - idle < 8000) WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON else 0
        if (window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON != f) window.setFlags(f, WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val b = if (busy || on?.plays != true || now - touched < 30_000) WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE else .06f
        if (window.attributes.screenBrightness != b) window.attributes = window.attributes.apply { screenBrightness = b }
        if (now - idle > 90_000) Jukebox.close()
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        touched = System.currentTimeMillis()
        idle = touched
    }

    /** With a finger on the sensor the song goes on in the app itself, where it plays with everything else he has there. */
    private fun further() {
        val on = Jukebox.on.value ?: return
        val app = if (Apps.has(Music.YTM)) Music.YTM else null
        behindIt("https://${if (app != null) "music" else "www"}.youtube.com/watch?v=${on.track.id}&t=${on.at}", app)
    }

    private fun behindIt(url: String, app: String?) {
        val km = getSystemService(KeyguardManager::class.java)
        fun there() { Jukebox.close(); Apps.view(url, app) }
        if (!km.isKeyguardLocked) return there()
        runCatching { km.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() { override fun onDismissSucceeded() = there() }) }.onFailure { JLog.w("jukebox", "asking for his finger", it) }
    }

    override fun onNewIntent(i: Intent) {
        super.onNewIntent(i)
        touched = System.currentTimeMillis()
        i.getStringExtra("id")?.let { load(it) }
    }

    override fun onStart() {
        super.onStart()
        seen = true
        web?.onResume()
        touched = System.currentTimeMillis()
        idle = touched
    }

    override fun onStop() {
        super.onStop()
        Jukebox.hidden()
        seen = false
        Bus.screenOpen.value = false
        window.decorView.postDelayed({ if (!seen) web?.onPause() }, 700)          // it still has to hear that it is to be quiet
    }

    fun shut() = runOnUiThread { if (!isFinishing) finishAndRemoveTask() }

    override fun onDestroy() {
        Jukebox.left(this)
        web?.runCatching { stopLoading(); (parent as? ViewGroup)?.removeView(this); destroy() }
        web = null
        super.onDestroy()
    }

    private companion object {
        /** W: what has been asked for. S tells how it goes, L puts on another one, G and H go on and hold, K winds. */
        const val PAGE = """<!doctype html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><meta name="referrer" content="strict-origin-when-cross-origin">
<style>html,body{margin:0;height:100%;background:#000;overflow:hidden}#p,iframe{position:absolute;inset:0;width:100%;height:100%;border:0}</style></head><body><div id="p"></div><script>
var P=null,R=0,E=0,W='ID';
function onYouTubeIframeAPIReady(){P=new YT.Player('p',{width:'100%',height:'100%',videoId:W,playerVars:{autoplay:1,playsinline:1,rel:0,fs:0,hl:'bg',origin:location.origin},events:{
onReady:function(e){R=1;e.target.playVideo()},onStateChange:function(e){if(e.data==1)E=0},onError:function(e){E=e.data||-1}}})}
function L(v){E=0;W=v;if(R)P.loadVideoById(v)}
function G(){if(R)P.playVideo()}
function H(){if(R)P.pauseVideo()}
function K(t){if(R)P.seekTo(t,true)}
function S(){var o={w:W,r:R,e:E,s:-9,t:0,d:0};if(R)try{o.s=P.getPlayerState();o.t=P.getCurrentTime()|0;o.d=P.getDuration()|0}catch(x){}return JSON.stringify(o)}
</script><script src="https://www.youtube.com/iframe_api" onerror="E=-2"></script></body></html>"""
    }
}

@Composable
private fun Scene(web: WebView, close: () -> Unit, further: () -> Unit) {
    val on by Jukebox.on.collectAsState()
    val phase by Bus.phase.collectAsState()
    val panel by Bus.panel.collectAsState()
    val lines by Bus.lines.collectAsState()
    val note by Bus.note.collectAsState()
    val tint by animateColorAsState(if (panel) C.of(phase) else C.cyan, tween(420), label = "tint")
    val since = remember(panel) { System.currentTimeMillis() - 1500 }
    val now = lines.filter { it.at >= since }
    val mine = now.lastOrNull { it.mine }
    val his = now.lastOrNull { !it.mine }?.takeIf { mine == null || it.at >= mine.at }

    BackHandler { close() }
    Column(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFF06101A), C.void))).statusBarsPadding().navigationBarsPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 14.dp, top = 8.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(7.dp).background(if (on?.plays == true) C.cyan else C.faint, CircleShape))
            GapW(9.dp)
            Hud(if (on == null) "Зарежда" else if (on?.plays == true) "Свири" else "На пауза", color = C.ink)
            Spacer(Modifier.weight(1f))
            Round(Ico.CLOSE, "Затвори", size = 42.dp, tint = C.dim, onClick = close)
        }
        // from edge to edge and with nothing on top of it: it is a guest here, and those are its conditions
        BoxWithConstraints(Modifier.fillMaxWidth()) { AndroidView({ web }, Modifier.fillMaxWidth().height(max(maxWidth * 9 / 16, 202.dp)).clipToBounds()) }       // left to itself it paints over what stands above it
        Column(Modifier.fillMaxWidth().padding(horizontal = 26.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Gap(22.dp)
            Text(on?.track?.title.orEmpty(), style = T.hero.copy(fontSize = 25.sp, lineHeight = 31.sp), color = C.ink, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Gap(4.dp)
            Text(on?.track?.artist.orEmpty(), style = T.body, color = C.dim, textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Gap(18.dp)
            val x = on
            Box(Modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(C.glass)) {
                if (x != null && x.long > 0) Box(Modifier.fillMaxWidth((x.at.toFloat() / x.long).coerceIn(0f, 1f)).fillMaxHeight().background(Brush.horizontalGradient(listOf(C.blue, C.cyan))))
            }
            Gap(6.dp)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { Hud(clock(x?.at ?: 0), color = C.faint); Hud(if (x == null || x.long == 0) "" else clock(x.long), color = C.faint) }
            Gap(10.dp)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(26.dp)) {
                Round(Ico.RETURN, "Отначало или предишната", size = 50.dp, tint = C.dim) { Jukebox.back() }
                if (x?.plays == true) Round(Ico.PAUSE, "Пауза", size = 68.dp) { Jukebox.pause() } else Round(Ico.PLAY, "Пусни", size = 68.dp) { Jukebox.go() }
                Round(Ico.NEXT, "Следваща", size = 50.dp, tint = if (x?.next == true) C.cyan else C.faint) { Jukebox.next() }
            }
        }
        Column(Modifier.fillMaxWidth().weight(1f).padding(horizontal = 26.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            if (panel) {
                Row(verticalAlignment = Alignment.CenterVertically) { Pulse(tint); GapW(12.dp); Hud(note.ifEmpty { caption(phase) }, color = tint); GapW(12.dp); Pulse(tint) }
                if (mine != null) { Gap(8.dp); Text("„${mine.text.trimEnd('.')}“", style = T.small, color = C.dim, textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                if (his != null) { Gap(4.dp); Text(his.text, style = T.title.copy(fontWeight = FontWeight.Normal, fontSize = 17.sp, lineHeight = 23.sp), color = C.ink, textAlign = TextAlign.Center, maxLines = 4, overflow = TextOverflow.Ellipsis) }
            } else Text("„Джарвис, следваща“ · „пауза“ · „спри музиката“", style = T.small, color = C.faint, textAlign = TextAlign.Center)
        }
        Pill("Продължи в YouTube Music", onClick = further)
        Gap(10.dp)
        Text("Плейърът е на YouTube и свири, докато екранът свети.", style = T.small.copy(fontSize = 12.sp), color = C.faint, textAlign = TextAlign.Center)
        Gap(14.dp)
    }
}

private fun clock(s: Int) = "%d:%02d".format(s / 60, s % 60)
