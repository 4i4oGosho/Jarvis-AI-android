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

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(40, 160, 40, 40); setBackgroundColor(0xFF101418.toInt()) }
        setContentView(page)
        session = MediaSession(this, "stub").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() { log("play pressed"); if (title.isNotEmpty()) sound() }
                override fun onPause() { log("pause pressed"); state(PlaybackState.STATE_PAUSED) }
                override fun onSkipToNext() { log("next pressed"); play("Thunderstruck", "AC/DC", 300) }
                override fun onSeekTo(pos: Long) = log("seek to $pos")
                override fun onPlayFromSearch(q: String?, e: Bundle?) = log("search from outside: $q")
            })
            isActive = true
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
            if (q.isEmpty()) return line("Good evening", "Home")
            line("Search", "What do you want to listen to?")
            line("AC/DC", "Artist") { log("WRONG ROW artist") }
            line("Back In Black", "Album • AC/DC") { log("WRONG ROW album") }
            line("Back In Black", "Song • AC/DC") { log("song pressed"); play("Back In Black", "AC/DC", 900) }
            line("Back In Black Radio", "Playlist") { log("WRONG ROW playlist") }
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

    private fun play(t: String, by: String, after: Long, shy: Boolean = false) {
        state(PlaybackState.STATE_BUFFERING)
        hand.postDelayed({
            title = t
            session.setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, t).putString(MediaMetadata.METADATA_KEY_ARTIST, by).build())
            if (shy) { log("waiting for somebody to press play"); state(PlaybackState.STATE_PAUSED) } else sound()
        }, after)
    }

    private fun state(s: Int) = session.setPlaybackState(
        PlaybackState.Builder().setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SEEK_TO or PlaybackState.ACTION_PLAY_FROM_SEARCH)
            .setState(s, 42_000, if (s == PlaybackState.STATE_PLAYING) 1f else 0f).build()
    )

    private fun sound() {
        val at = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
        getSystemService(AudioManager::class.java).requestAudioFocus(AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(at).setOnAudioFocusChangeListener { f ->
            log("focus $f")
            if (f == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) state(PlaybackState.STATE_PAUSED) else if (f == AudioManager.AUDIOFOCUS_GAIN) state(PlaybackState.STATE_PLAYING)
        }.build())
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
        track?.release()
        session.release()
        super.onDestroy()
    }

    companion object { private var first = true }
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
