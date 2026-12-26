package bg.gerdjika.stub

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Person
import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.sin

/** Behaves like the player it stands for: YouTube Music starts what a link names, Spotify only shows what it has found. */
class Player : Activity() {
    private lateinit var session: MediaSession
    private lateinit var page: LinearLayout
    private val hand = Handler(Looper.getMainLooper())
    private var track: AudioTrack? = null
    private val spotify get() = packageName == "com.spotify.music"
    private var title = ""
    private var searches = 0
    private var fetching = false

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(40, 160, 40, 40); setBackgroundColor(0xFF101418.toInt()) }
        setContentView(page)
        session = MediaSession(this, "stub").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() {
                    log("play pressed")
                    if (fetching) {                                             // the real one does the same: "play" is taken for "go on with what was there"
                        log("WRONG the old song has come back")
                        hand.removeCallbacksAndMessages(null)
                        fetching = false
                    }
                    if (title.isNotEmpty()) sound()
                }
                override fun onPause() { log("pause pressed"); state(PlaybackState.STATE_PAUSED); track?.pause() }
                override fun onSkipToNext() { log("next pressed"); play("Thunderstruck", "AC/DC", 300) }
                override fun onSeekTo(pos: Long) = log("seek to $pos")
                override fun onPlayFromSearch(q: String?, e: Bundle?) {
                    log("search from outside: $q")
                    // while nobody can see the screen the real ones simply play, as they do for a car or a watch
                    if (getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked) play("Back In Black", "AC/DC", 900)
                }
            })
            isActive = true
        }
        if (spotify) {                                                          // what he listened to yesterday is still in the player
            title = "Summer"
            session.setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, title).putString(MediaMetadata.METADATA_KEY_ARTIST, "Calvin Harris").build())
            state(PlaybackState.STATE_PAUSED)
        }
        open(intent)
    }

    override fun onNewIntent(i: Intent) {
        super.onNewIntent(i)
        open(i)
    }

    private fun log(s: String) { Log.i("Stub", "$packageName: $s") }

    private fun line(big: String, small: String, tap: (() -> Unit)? = null) = page.addView(LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(20, 28, 20, 28)
        addView(TextView(context).apply { text = big; textSize = 20f; setTextColor(-1) })
        addView(TextView(context).apply { text = small; textSize = 14f; setTextColor(0xFF9AA4AE.toInt()) })
        if (tap != null) setOnClickListener { tap() }
    })

    private fun open(i: Intent?) {
        page.removeAllViews()
        val u = i?.data?.toString().orEmpty()
        log("opened with ${i?.action} $u ${i?.getStringExtra("query").orEmpty()}")
        if (spotify) {
            val q = i?.getStringExtra("query") ?: u.substringAfter("spotify:search:", "")
            if (u.startsWith("spotify:playlist:")) return list("Summer Vibes 2023")
            if (q.isEmpty()) return home()
            // on a cold start there is at first only what he has looked for before; what he wants now comes much later
            line("Search", "What do you want to listen to?")
            line("AC/DC", "Artist") { log("WRONG ROW artist") }
            line("Back In Black", "Album • AC/DC") { log("WRONG ROW album") }
            val me = ++searches
            hand.postDelayed({
                if (me != searches) return@postDelayed
                log("results are here")
                line("Back In Black", "Song • AC/DC") { log("song pressed"); play("Back In Black - Remastered 2003", "AC/DC", 2200, slow = true) }
                line("Back In Black Radio", "Playlist") { log("WRONG ROW playlist") }
            }, if (me == 1) 9000 else 2500)
        } else {
            val id = i?.data?.getQueryParameter("v").orEmpty()
            val list = i?.data?.getQueryParameter("list").orEmpty()
            if (id.isEmpty() && list.isEmpty()) return line("Test Music", "Nothing to play")
            line("Now playing", id.ifEmpty { list })
            // the player has the song but does not start by itself, the way real ones sometimes do
            play(if (id.isEmpty()) "Thunderstruck" else "Back In Black", "AC/DC", 700, shy = list.isEmpty() && first)
            first = false
        }
    }

    // ---- the parts of Spotify that one walks through to get to a playlist of one's own

    private fun tab(name: String, n: Int, on: Boolean, go: () -> Unit) = TextView(this).apply {
        text = name; textSize = 12f; setTextColor(-1); gravity = 17; contentDescription = "$name, Tab $n of 3"; isSelected = on
        layoutParams = LinearLayout.LayoutParams(0, 170, 1f)
        setOnClickListener { go() }
    }

    /** Whatever was playing before waits at the bottom of every page with a play button of its own. */
    private fun foot(on: Int) {
        page.addView(LinearLayout(this).apply {
            setBackgroundColor(0xFF3A2A20.toInt()); setPadding(20, 20, 20, 20)
            addView(TextView(context).apply { text = "Summer • Calvin Harris"; setTextColor(-1); layoutParams = LinearLayout.LayoutParams(0, 90, 1f) })
            addView(TextView(context).apply { text = "▶"; contentDescription = "Play"; setTextColor(-1); setPadding(30, 0, 30, 0); setOnClickListener { log("WRONG PLAY the old song"); play("Summer", "Calvin Harris", 300) } })
        })
        page.addView(LinearLayout(this).apply { addView(tab("Home", 1, on == 1) { home() }); addView(tab("Search", 2, on == 2) { log("WRONG TAB search") }); addView(tab("Your Library", 3, on == 3) { library("") }) })
    }

    private fun rows(l: List<Pair<String, String>>, tap: (String) -> Unit) = page.addView(android.widget.ScrollView(this).apply {
        layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            for ((a, b) in l) addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL; setPadding(20, 26, 20, 26)
                addView(TextView(context).apply { text = a; textSize = 18f; setTextColor(-1) })
                addView(TextView(context).apply { text = b; textSize = 13f; setTextColor(0xFF9AA4AE.toInt()) })
                setOnClickListener { tap(a) }
            })
        })
    })

    private fun home() {
        page.removeAllViews(); page.setPadding(40, 160, 40, 60)
        rows(listOf("Good evening" to "Home", "Summer Hits" to "Playlist • Spotify", "Discover Weekly" to "Playlist • Spotify")) { log("WRONG ROW $it") }
        foot(1)
    }

    private val mine = listOf("Liked Songs", "Gym", "Summer Vibes 2022", "Drive", "Чалга микс", "Study", "Rap BG", "House 2024", "Кафе", "Old Rock", "Party 2021", "Road Trip", "Sleep", "Coding", "Jazz", "Summer Vibes 2023", "Winter")

    private fun library(filter: String) {
        log("library ${if (filter.isEmpty()) "opened" else "searched for $filter"}")
        page.removeAllViews()
        page.addView(LinearLayout(this).apply {
            addView(TextView(context).apply { text = "Your Library"; textSize = 24f; setTextColor(-1); layoutParams = LinearLayout.LayoutParams(0, 120, 1f) })
            addView(TextView(context).apply { text = "⌕"; textSize = 26f; contentDescription = "Search Your Library"; setTextColor(-1); setPadding(30, 0, 30, 0); setOnClickListener { find() } })
        })
        rows(mine.filter { it.contains(filter, true) }.map { it to "Playlist • boko" }) { list(it) }
        foot(3)
    }

    private fun find() {
        page.removeAllViews()
        val out = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; layoutParams = LinearLayout.LayoutParams(-1, 0, 1f) }
        page.addView(android.widget.EditText(this).apply {
            hint = "Search in your library"; setTextColor(-1); requestFocus()
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
                override fun afterTextChanged(s: android.text.Editable?) {
                    out.removeAllViews()
                    log("library searched for $s")
                    for (m in mine.filter { s.toString().isNotEmpty() && it.contains(s.toString(), true) }) out.addView(LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL; setPadding(20, 26, 20, 26); setOnClickListener { list(m) }
                        addView(TextView(context).apply { text = m; textSize = 18f; setTextColor(-1) }); addView(TextView(context).apply { text = "Playlist • boko"; setTextColor(-1) })
                    })
                }
            })
        })
        page.addView(out)
        foot(3)
    }

    private fun list(name: String) {
        log("list opened: $name")
        page.removeAllViews()
        page.addView(TextView(this).apply { text = name; textSize = 26f; setTextColor(-1) })
        page.addView(LinearLayout(this).apply {
            addView(TextView(context).apply { text = "⇄"; contentDescription = "Shuffle"; setTextColor(-1); setPadding(30, 30, 30, 30); setOnClickListener { log("shuffle pressed") } })
            addView(TextView(context).apply { text = "▶"; textSize = 34f; contentDescription = "Play $name"; setTextColor(0xFF1ED760.toInt()); setPadding(60, 20, 60, 20); setOnClickListener { log("list playing: $name"); play("One Kiss", "Dua Lipa", 700) } })
        })
        rows(listOf("One Kiss" to "Dua Lipa", "Summer" to "Calvin Harris", "Levels" to "Avicii")) { log("WRONG ROW song $it") }
        foot(3)
    }

    /** [slow]: for a while nothing can be seen of the new song, only that the old one is still paused. */
    private fun play(t: String, by: String, after: Long, shy: Boolean = false, slow: Boolean = false) {
        if (slow) fetching = true else state(PlaybackState.STATE_BUFFERING)
        hand.postDelayed({
            fetching = false
            title = t
            session.setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, t).putString(MediaMetadata.METADATA_KEY_ARTIST, by).build())
            if (shy) { log("waiting for somebody to press play"); state(PlaybackState.STATE_PAUSED) } else sound()
        }, after)
    }

    private fun state(s: Int) = session.setPlaybackState(
        PlaybackState.Builder().setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SEEK_TO or PlaybackState.ACTION_PLAY_FROM_SEARCH)
            .setState(s, 42_000, if (s == PlaybackState.STATE_PLAYING) 1f else 0f).build()
    )

    private val at = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
    private val focus by lazy {
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(at).setOnAudioFocusChangeListener { f ->
            log("focus $f")
            if (isDestroyed) return@setOnAudioFocusChangeListener
            if (f == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT || f == AudioManager.AUDIOFOCUS_LOSS) { state(PlaybackState.STATE_PAUSED); track?.pause() }
            else if (f == AudioManager.AUDIOFOCUS_GAIN) { state(PlaybackState.STATE_PLAYING); track?.play() }
        }.build()
    }

    private fun sound() {
        getSystemService(AudioManager::class.java).requestAudioFocus(focus)
        track?.play()
        log("playing $title")
        state(PlaybackState.STATE_PLAYING)
        if (track == null) track = AudioTrack.Builder().setAudioAttributes(at).setAudioFormat(AudioFormat.Builder().setSampleRate(22050).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(44100).build().apply {
                write(ShortArray(22050) { (sin(it * .06) * 900).toInt().toShort() }, 0, 22050)
                setLoopPoints(0, 22050, -1)
                play()
            }
    }

    override fun onDestroy() {
        getSystemService(AudioManager::class.java).abandonAudioFocusRequest(focus)
        track?.release()
        track = null
        session.release()
        super.onDestroy()
    }

    companion object { private var first = true }
}

/** A series that this phone sends to the television: the picture and the sound are there, only the controls are here. */
class Film : Activity() {
    private lateinit var session: MediaSession

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        fun say(x: String) { Log.i("Stub", "film: $x") }
        setContentView(TextView(this).apply { text = "The Mentalist on the television"; textSize = 24f; setPadding(60, 200, 60, 60) })
        session = MediaSession(this, "film")
        fun state(s: Int) = session.setPlaybackState(PlaybackState.Builder().setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_SEEK_TO).setState(s, 600_000, 1f).build())
        session.setCallback(object : MediaSession.Callback() {
            override fun onPlay() { say("play pressed"); state(PlaybackState.STATE_PLAYING) }
            override fun onPause() { say("pause pressed"); state(PlaybackState.STATE_PAUSED) }
            override fun onSeekTo(pos: Long) = say("seek to $pos")
        })
        session.setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, "The Mentalist").build())
        session.setPlaybackToRemote(object : android.media.VolumeProvider(VOLUME_CONTROL_ABSOLUTE, 100, 40) {})
        session.isActive = true
        state(PlaybackState.STATE_PLAYING)
        getSystemService(AudioManager::class.java).requestAudioFocus(AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setOnAudioFocusChangeListener { f ->
            say("focus $f")
            if (f == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) { say("INTERRUPTED"); state(PlaybackState.STATE_PAUSED) } else if (f == AudioManager.AUDIOFOCUS_GAIN) state(PlaybackState.STATE_PLAYING)
        }.build())
        say("playing on the television")
    }

    override fun onDestroy() { session.release(); super.onDestroy() }
}

/** A friend who writes a message, and who gets the answer. */
class Friend : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        RemoteInput.getResultsFromIntent(i)?.let {
            Log.i("Stub", "answer received: ${it.getCharSequence("words")}")
            return
        }
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("chat", "Chat", NotificationManager.IMPORTANCE_HIGH))
        val who = Person.Builder().setName("Димитър").build()
        val back = PendingIntent.getBroadcast(c, 1, Intent(c, Friend::class.java), PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val reply = Notification.Action.Builder(Icon.createWithResource(c, android.R.drawable.ic_menu_send), "Reply", back).addRemoteInput(RemoteInput.Builder("words").setLabel("Reply").build()).build()
        nm.notify(
            7, Notification.Builder(c, "chat").setSmallIcon(android.R.drawable.ic_dialog_email).setWhen(System.currentTimeMillis()).setCategory(Notification.CATEGORY_MESSAGE)
                .setStyle(Notification.MessagingStyle(Person.Builder().setName("Me").build()).addMessage(i.getStringExtra("text") ?: "Здрасти, кога ще си на снимките?", System.currentTimeMillis(), who)).addAction(reply).build()
        )
        Log.i("Stub", "message sent")
    }
}

/** Where the call button of a chat app would lead. */
class Caller : Activity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        Log.i("Stub", "viber call to ${intent.data?.lastPathSegment}")
        setContentView(TextView(this).apply { text = "Viber: calling"; textSize = 26f; setPadding(60, 200, 60, 60) })
    }
}

/** Somebody calls inside a chat app: a notification with two buttons, and "Answer" opens a screen, as it does in Viber. */
class Ringer : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val nm = c.getSystemService(NotificationManager::class.java)
        if (i.action == "decline") {
            nm.cancel(9)
            Log.i("Stub", "app call: declined")
            return
        }
        nm.createNotificationChannel(NotificationChannel("calls", "Calls", NotificationManager.IMPORTANCE_HIGH))
        val who = i.getStringExtra("who") ?: "Рени"
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val screen = PendingIntent.getActivity(c, 1, Intent(c, InCall::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), flags)
        val decline = PendingIntent.getBroadcast(c, 2, Intent(c, Ringer::class.java).setAction("decline"), flags)
        nm.notify(
            9, Notification.Builder(c, "calls").setSmallIcon(android.R.drawable.sym_call_incoming).setContentTitle(who).setContentText("Incoming call").setCategory(Notification.CATEGORY_CALL).setOngoing(true)
                .setFullScreenIntent(screen, true).addAction(Notification.Action.Builder(null, "Decline", decline).build()).addAction(Notification.Action.Builder(null, "Answer", screen).build()).build()
        )
        Log.i("Stub", "app call: ringing")
    }
}

/** The line is open. */
class InCall : Activity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        getSystemService(NotificationManager::class.java).cancel(9)
        getSystemService(AudioManager::class.java).mode = AudioManager.MODE_IN_COMMUNICATION
        Log.i("Stub", "app call: answered")
        setContentView(TextView(this).apply { text = "In a call"; textSize = 26f; setPadding(60, 200, 60, 60) })
    }

    override fun onDestroy() {
        getSystemService(AudioManager::class.java).mode = AudioManager.MODE_NORMAL
        super.onDestroy()
    }
}

/** Takes whatever is shared with it and says how much of it could really be read. */
class Inbox : android.app.Activity() {
    override fun onCreate(b: android.os.Bundle?) {
        super.onCreate(b)
        @Suppress("DEPRECATION") val u = intent.getParcelableExtra<android.net.Uri>(android.content.Intent.EXTRA_STREAM)
        val r = runCatching { contentResolver.openInputStream(u!!)!!.use { it.readBytes().decodeToString() } }
        android.util.Log.i("Stub", "inbox: " + r.fold({ "got ${it.length} letters, first line ${it.lineSequence().firstOrNull()}" }, { "UNREADABLE $it" }))
        finish()
    }
}
