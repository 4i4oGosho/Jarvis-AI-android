package bg.gerdjika.stub

import android.app.Activity
import android.content.Intent
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

private fun Activity.log(s: String) { Log.i("Stub", "$packageName: $s") }

/**
 * A conversation the way Viber shows it: the words of the link stand in the box, and nothing is sent until the button is pressed. That
 * button has no name for those who listen to the screen, and beside it are others that must not be touched.
 */
class Chat : Activity() {
    private val hand = Handler(Looper.getMainLooper())

    override fun onCreate(b: Bundle?) { super.onCreate(b); open(intent) }
    override fun onNewIntent(i: Intent) { super.onNewIntent(i); open(i) }

    private fun open(i: Intent?) {
        val to = i?.data?.getQueryParameter("number").orEmpty()
        val words = i?.data?.getQueryParameter("draft").orEmpty()
        log("chat with $to, draft of ${words.length} letters")
        setContentView(TextView(this).apply { text = "Viber"; textSize = 24f; gravity = Gravity.CENTER })
        if (to.endsWith("999")) return                                          // somebody who does not use it
        hand.postDelayed({ show(to, if (to.endsWith("888")) "" else words, shy = to.endsWith("777")) }, 1800)
    }

    /** [shy]: the button only believes a real finger. */
    private fun show(to: String, words: String, shy: Boolean) {
        val talk = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(40, 40, 40, 40) }
        fun bubble(s: String) = talk.addView(TextView(this).apply { text = s; textSize = 17f; setPadding(20, 20, 20, 20) })
        listOf("Здрасти", "Как си?", "Това е тест").forEach { bubble(it) }
        val box = EditText(this).apply { id = R.id.send_text; hint = "Type a message…"; setText(words); layoutParams = LinearLayout.LayoutParams(0, -2, 1f) }
        fun send() {
            val s = box.text.toString()
            if (s.isBlank()) return log("WRONG a voice message is being recorded")
            log("sent to $to: $s")
            bubble(s)
            box.setText("")
        }
        val button = TextView(this).apply {
            id = R.id.btn_send; text = "\u25B6"; textSize = 26f; gravity = Gravity.CENTER; setPadding(30, 10, 30, 10); isClickable = true
            layoutParams = LinearLayout.LayoutParams(150, 150)
            if (shy) setOnTouchListener { _, e -> if (e.action == MotionEvent.ACTION_UP) send(); true } else setOnClickListener { send() }
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(0, 160, 0, 150)
            addView(TextView(context).apply { text = to; textSize = 20f; setPadding(40, 20, 40, 20) })
            addView(ScrollView(context).apply { addView(talk); layoutParams = LinearLayout.LayoutParams(-1, 0, 1f) })
            addView(LinearLayout(context).apply {
                addView(TextView(context).apply { id = R.id.btn_sticker; text = "\u263A"; textSize = 26f; setPadding(20, 10, 20, 10); setOnClickListener { this@Chat.log("WRONG sticker") } })
                addView(box)
                addView(button)
            })
        })
    }
}

/** The other door: a picture for everybody to see. Words for one person must never go through it. */
class StoryShare : Activity() {
    override fun onCreate(b: Bundle?) { super.onCreate(b); log("WRONG DOOR stories"); finish() }
}

/** Instagram's list of people for something that has been shared: tick one, press Send at the bottom. */
class DirectShareHandler : Activity() {
    private val people = listOf("boko.films" to "Boko", "reni_petrova" to "Рени Петрова", "dimitar.visionary" to "Dimitar Ivanov", "maria.ph" to "Maria", "cafe_face" to "Face Cafe")

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val words = intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
        log("share list with ${words.length} letters")
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; layoutParams = LinearLayout.LayoutParams(-1, 0, 1f) }
        var chosen = ""
        val send = TextView(this).apply { text = "Send"; textSize = 22f; gravity = Gravity.CENTER; setPadding(20, 40, 20, 40); visibility = View.GONE }
        send.setOnClickListener { log("direct to $chosen: $words"); finish() }
        fun fill(q: String) {
            list.removeAllViews()
            for ((user, name) in people.filter { q.isNotEmpty() && (it.first.contains(q, true) || it.second.contains(q, true)) || q.isEmpty() && it.first != "dimitar.visionary" }) list.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; setPadding(30, 26, 30, 26)
                addView(TextView(context).apply { text = name; textSize = 18f }); addView(TextView(context).apply { text = user; textSize = 14f })
                setOnClickListener { chosen = user; send.visibility = View.VISIBLE; this@DirectShareHandler.log("ticked $user") }
            })
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(20, 160, 20, 150)
            addView(EditText(context).apply {
                hint = "Search"
                addTextChangedListener(object : android.text.TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
                    override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
                    override fun afterTextChanged(s: android.text.Editable?) = fill(s.toString())
                })
            })
            addView(list)
            addView(send)
        })
        fill("")
    }
}

/** YouTube: a link starts a video at once, and the first page is full of things, not all of them videos. On some phones it shows nobody that it is playing. */
class Tube : Activity() {
    private lateinit var session: MediaSession
    private val hidden by lazy { android.provider.Settings.Global.getInt(contentResolver, "tube_hidden", 0) == 1 }
    private var track: android.media.AudioTrack? = null
    private val at = android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_MEDIA).setContentType(android.media.AudioAttributes.CONTENT_TYPE_MOVIE).build()
    private val focus by lazy {
        android.media.AudioFocusRequest.Builder(android.media.AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(at).setOnAudioFocusChangeListener { f ->
            log("tube focus $f")
            when (f) {
                android.media.AudioManager.AUDIOFOCUS_GAIN -> { track?.play(); log("tube goes on") }
                android.media.AudioManager.AUDIOFOCUS_LOSS -> { track?.pause(); log("tube has stopped for good"); buttons(false) }
                else -> { track?.pause(); log("tube waits") }
            }
        }.build()
    }

    /** What one hears of a clip that shows no player. */
    private fun sound() {
        getSystemService(android.media.AudioManager::class.java).requestAudioFocus(focus)
        if (track == null) track = android.media.AudioTrack.Builder().setAudioAttributes(at)
            .setAudioFormat(android.media.AudioFormat.Builder().setSampleRate(22050).setEncoding(android.media.AudioFormat.ENCODING_PCM_16BIT).setChannelMask(android.media.AudioFormat.CHANNEL_OUT_MONO).build())
            .setTransferMode(android.media.AudioTrack.MODE_STATIC).setBufferSizeInBytes(44100).build().apply { write(ShortArray(22050) { (kotlin.math.sin(it * .05) * 900).toInt().toShort() }, 0, 22050); setLoopPoints(0, 22050, -1) }
        track?.play()
        log("tube can be heard")
    }

    /** Its buttons only show themselves when the picture is touched. */
    private fun buttons(on: Boolean) {
        val page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        page.addView(TextView(this).apply {
            text = "the picture"; textSize = 20f; gravity = Gravity.CENTER; setBackgroundColor(0xFF000000.toInt()); setTextColor(-1); layoutParams = LinearLayout.LayoutParams(-1, 620)
            setOnClickListener { if (!on) buttons(true) }
        })
        if (on) page.addView(TextView(this).apply { text = "▶"; contentDescription = "Play video"; textSize = 40f; setPadding(60, 40, 60, 40); setOnClickListener { log("play video pressed"); sound() } })
        setContentView(page)
    }

    override fun onDestroy() { track?.release(); track = null; super.onDestroy() }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        session = MediaSession(this, "tube").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() { log("play pressed"); state(PlaybackState.STATE_PLAYING) }
                override fun onPause() { log("pause pressed"); state(PlaybackState.STATE_PAUSED) }
            })
            isActive = true
        }
        open(intent)
    }

    override fun onNewIntent(i: Intent) { super.onNewIntent(i); open(i) }

    private fun state(s: Int) = session.setPlaybackState(PlaybackState.Builder().setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE).setState(s, 0, 1f).build())

    private fun watch(title: String) {
        if (hidden) {
            session.isActive = false
            session.release()
            buttons(false)
            return sound()
        }
        setContentView(TextView(this).apply { text = title; textSize = 22f; setPadding(40, 700, 40, 40) })
        Handler(Looper.getMainLooper()).postDelayed({
            session.setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, title).build())
            log("video playing: $title")
            state(PlaybackState.STATE_PLAYING)
        }, 900)
    }

    private fun open(i: Intent?) {
        val v = i?.data?.getQueryParameter("v")
        log("tube opened with ${i?.data}")
        if (v != null) return watch("Video $v")
        setContentView(ScrollView(this).apply {
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL; setPadding(0, 160, 0, 100)
                fun card(label: String, tap: () -> Unit) = addView(TextView(context).apply { text = "\u25A0"; textSize = 60f; contentDescription = label; setPadding(40, 60, 40, 60); setOnClickListener { tap() } })
                card("Buy more things - Sponsored - 30 seconds - Shop - play video") { this@Tube.log("WRONG an advertisement") }
                card("Funny cat, 2.1 million views - play Short") { this@Tube.log("WRONG a short") }
                card("Why black holes sing - 12 minutes, 34 seconds - Go to channel - Cosmos - 1.2M views - 3 days ago - play video") { watch("Why black holes sing") }
                card("Rebuilding an old Golf - 21 minutes - Go to channel - Garage - 310K views - 1 week ago - play video") { watch("Rebuilding an old Golf") }
            })
        })
    }

    override fun onDestroy() { session.release(); super.onDestroy() }
}
