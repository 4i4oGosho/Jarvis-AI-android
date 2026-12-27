package bg.gerdjika.jarvis.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import bg.gerdjika.jarvis.core.Bus
import bg.gerdjika.jarvis.core.JLog
import bg.gerdjika.jarvis.core.Prefs
import bg.gerdjika.jarvis.core.Vault
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.launch
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Test levers for the emulator. Registered only in QA builds; the published app never contains a way in. */
@OptIn(DelicateCoroutinesApi::class)
class Qa : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) {
        val s = JarvisService.live ?: return
        when (i.getStringExtra("do")) {
            "base" -> Prefs.qaBase = i.getStringExtra("v").orEmpty()
            "key" -> Vault.put("gemini", i.getStringExtra("v").orEmpty())
            "text" -> s.text(i.getStringExtra("v").orEmpty())
            "talk" -> s.talk(false)
            "say" -> kotlinx.coroutines.GlobalScope.launch { bg.gerdjika.jarvis.voice.Voice.say(i.getStringExtra("v").orEmpty()) }
            "tongue" -> { Prefs.replyLanguage = i.getStringExtra("v").orEmpty(); bg.gerdjika.jarvis.voice.Voice.refresh() }
            "wit" -> Prefs.wit = i.getStringExtra("v")?.toIntOrNull() ?: 2
            "stop" -> s.stopTalking()
            "live" -> Prefs.liveMode = i.getStringExtra("v") == "1"
            "calm" -> { Prefs.qaCalm = i.getStringExtra("v") == "1"; Prefs.qaFine = !Prefs.qaCalm }
            "panel" -> { Bus.mini.value = i.getStringExtra("v") == "mini"; Bus.panel.value = i.getStringExtra("v") != "off" }
            "premium" -> bg.gerdjika.jarvis.voice.Premium.start(ctx)
            "seed" -> { Prefs.setupSeen = true; Prefs.homeTown = "Plovdiv"; Prefs.qaBase = i.getStringExtra("v").orEmpty() }
            "stub" -> Prefs.qaStub = i.getStringExtra("v") == "1"
            "tv" -> Prefs.qaTv = i.getStringExtra("v").orEmpty()
            "place" -> Prefs.qaPlace = i.getStringExtra("v").orEmpty()
            "morning" -> kotlinx.coroutines.GlobalScope.launch { bg.gerdjika.jarvis.service.Herald.morning(force = true)?.let { s.interject(it, "Добро утро, сър") } }
            "card" -> Bus.card.value = null
            "fresh" -> bg.gerdjika.jarvis.brain.Gemini.evenHands()
            "rest" -> bg.gerdjika.jarvis.brain.Gemini.lost()
            "notice" -> { Prefs.hideNotice = i.getStringExtra("v") == "1"; s.applyListening() }
            "pause" -> if (i.getStringExtra("v") == "1") s.pause(60) else { Prefs.pausedUntil = 0; s.applyListening() }
            "fall" -> android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ error("QA CRASH, on purpose") }, 300)
            "vigil" -> JarvisService.start(ctx, JarvisService.VIGIL)
            "yes" -> Prefs.askYesSir = i.getStringExtra("v") == "1"
            "private" -> Prefs.openWhenLocked = i.getStringExtra("v") == "1"
            "narrow" -> Prefs.qaNarrow = i.getStringExtra("v") == "1"
            "drive" -> bg.gerdjika.jarvis.tools.Road.mark(i.getStringExtra("v") == "1")
            "refused" -> bg.gerdjika.jarvis.tools.World.refused()
            "claps" -> { Prefs.claps = i.getStringExtra("v") ?: "off"; s.applyListening() }
            "arrived" -> bg.gerdjika.jarvis.tools.Road.longAgo()
            "order" -> s.carryOut(i.getStringExtra("v").orEmpty(), aloud = false)
            "hear" -> {
                val b = File(ctx.filesDir, i.getStringExtra("v") ?: return).takeIf { it.exists() }?.readBytes() ?: return JLog.w("qa", "no such clip")
                val sh = ShortArray((b.size - 44) / 2)
                ByteBuffer.wrap(b, 44, b.size - 44).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(sh)
                s.mic.inject(sh)
            }
        }
        JLog.i("qa", "${i.getStringExtra("do")} phase=${Bus.phase.value} hits=${Bus.wakeHits.value}")
    }
}
