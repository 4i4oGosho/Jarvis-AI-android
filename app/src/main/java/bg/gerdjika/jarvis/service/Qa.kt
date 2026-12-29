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

/** One face of the bar, held still for its picture: the phase, his words, the answer, the note, how loud. */
private fun pose(v: List<String>) {
    fun at(n: Int) = v.getOrElse(n) { "" }.trim()
    if (at(0) == "off") { Bus.panel.value = false; Bus.level = 0f; Bus.note.value = ""; Bus.phase.value = bg.gerdjika.jarvis.core.Phase.IDLE; return }
    Bus.card.value = null                                                // what was to be seen the last time is not part of this one
    Bus.note.value = at(3)
    Bus.level = at(4).toFloatOrNull() ?: 0f
    Bus.phase.value = bg.gerdjika.jarvis.core.Phase.valueOf(at(0))
    Bus.panel.value = true
    Bus.settle()
    if (at(1).isNotEmpty()) Bus.say(true, at(1))
    if (at(2).isNotEmpty()) Bus.say(false, at(2))
}

/** Test levers for the emulator. Registered only in QA builds; the published app never contains a way in. */
@OptIn(DelicateCoroutinesApi::class)
class Qa : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) {
        val s = JarvisService.live ?: return
        when (i.getStringExtra("do")) {
            "base" -> Prefs.qaBase = i.getStringExtra("v").orEmpty()
            "key" -> Vault.put("gemini", i.getStringExtra("v").orEmpty())
            "claude" -> { Vault.put("claude", i.getStringExtra("v").orEmpty()); Prefs.claude = true; bg.gerdjika.jarvis.brain.Claude.forgive() }
            "book" -> Prefs.claudeSpent = i.getStringExtra("v")?.toLongOrNull() ?: 0L
            "island" -> Prefs.island = i.getStringExtra("v") == "1"
            "bar" -> pose(i.getStringExtra("v").orEmpty().split('|'))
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
            "nomaps" -> bg.gerdjika.jarvis.tools.World.silence(i.getStringExtra("v")?.toLongOrNull() ?: 0L)
            "claps" -> { Prefs.claps = i.getStringExtra("v") ?: "off"; s.applyListening() }
            "behind" -> bg.gerdjika.jarvis.tools.Music.pretend(i.getStringExtra("v") == "deaf")
            "jukebox" -> i.getStringExtra("v").orEmpty().let { v ->                        // a clip by its number, or away with it
                if (v.length != 11) android.os.Handler(android.os.Looper.getMainLooper()).post { bg.gerdjika.jarvis.tools.Jukebox.close() }
                else kotlinx.coroutines.GlobalScope.launch { bg.gerdjika.jarvis.tools.Jukebox.play(listOf(bg.gerdjika.jarvis.tools.Music.Track(v, "A clip", "Somebody", ""))) }
            }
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
