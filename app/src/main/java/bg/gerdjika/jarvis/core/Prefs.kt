package bg.gerdjika.jarvis.core

import android.content.Context
import android.content.SharedPreferences
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

/** Everything the owner can change, plus the few things Jarvis has to remember between runs. */
object Prefs {
    lateinit var sp: SharedPreferences
        private set

    fun init(ctx: Context) {
        sp = ctx.getSharedPreferences("jarvis", Context.MODE_PRIVATE)
    }

    private fun bool(d: Boolean) = object : ReadWriteProperty<Any?, Boolean> {
        override fun getValue(thisRef: Any?, property: KProperty<*>) = sp.getBoolean(property.name, d)
        override fun setValue(thisRef: Any?, property: KProperty<*>, value: Boolean) = sp.edit().putBoolean(property.name, value).apply()
    }

    private fun str(d: String) = object : ReadWriteProperty<Any?, String> {
        override fun getValue(thisRef: Any?, property: KProperty<*>) = sp.getString(property.name, d) ?: d
        override fun setValue(thisRef: Any?, property: KProperty<*>, value: String) = sp.edit().putString(property.name, value).apply()
    }

    private fun flt(d: Float) = object : ReadWriteProperty<Any?, Float> {
        override fun getValue(thisRef: Any?, property: KProperty<*>) = sp.getFloat(property.name, d)
        override fun setValue(thisRef: Any?, property: KProperty<*>, value: Float) = sp.edit().putFloat(property.name, value).apply()
    }

    private fun int(d: Int) = object : ReadWriteProperty<Any?, Int> {
        override fun getValue(thisRef: Any?, property: KProperty<*>) = sp.getInt(property.name, d)
        override fun setValue(thisRef: Any?, property: KProperty<*>, value: Int) = sp.edit().putInt(property.name, value).apply()
    }

    private fun long(d: Long) = object : ReadWriteProperty<Any?, Long> {
        override fun getValue(thisRef: Any?, property: KProperty<*>) = sp.getLong(property.name, d)
        override fun setValue(thisRef: Any?, property: KProperty<*>, value: Long) = sp.edit().putLong(property.name, value).apply()
    }

    // listening
    var listening by bool(true)              // the always-on "Джарвис"
    var off by bool(false)                   // sent away with the red button: nothing but the owner's own hand brings him back
    var offKnown by bool(false)              // up to 1.0.57 that button only closed his ear and said nothing about it
    var wakeThreshold by flt(0.68f)          // classifier score that counts as a call
    var hisLevel by flt(0f)                  // how loud he usually is when he calls, in decibels; learnt from calls that were really his
    var wakeCalibrated by bool(false)
    var onlyHim by bool(false)               // answers to one voice only, once it has been learnt; see Who
    var followUp by bool(true)               // keeps the ear open for a moment after an answer
    var askYesSir by bool(true)              // "Yes, sir?" before listening
    var onlyCharging by bool(false)          // battery saver: wake word only while charging
    var vibrateOnWake by bool(true)

    // voice
    var voiceEngine by str("local")          // local | premium | android
    var voiceId by int(7)                    // speaker inside the bundled British voice
    var premiumId by int(9)
    var bgVoice by str("man")                // man | man2 | android: who speaks Bulgarian
    var voiceSpeed by flt(1.0f)
    var hologram by bool(true)
    var replyLanguage by str("en")           // en | bg

    // brain
    var recognizer by str("gemini")          // gemini | google
    var claude by bool(true)                 // Claude thinks, as soon as he has a key; off: only the free Gemini
    var claudeCap by int(5)                  // so many euro and not a cent more
    var claudeSpent by long(0L)              // in billionths of a dollar, since the book was begun
    var claudeAsked by int(0)                // and for so many questions
    var claudeRest by long(0L)               // he is not asked before this moment
    var claudeWhy by str("")                 // what only the owner can put right: key | money | model
    var euroPerDollar by flt(.934f)
    var euroAt by long(0L)                   // when that was looked up
    var liveMode by bool(false)              // real-time conversation instead of question - answer
    var liveVoice by str("Charon")
    var ownerName by str("")

    // habits
    var navApp by str("waze")                // waze | maps
    var musicApp by str("auto")              // auto | spotify | ytmusic | youtube
    var announceCalls by bool(true)
    var announceMessages by bool(false)
    var homeTown by str("")
    var claps by str("off")                  // what two claps mean: off | call | home
    var clapTaught by bool(false)            // he has shown on the page how he claps; the next three come from there, see Claps
    var clapSure by flt(0f)
    var clapFloor by flt(-38f)
    var clapFade by flt(-3f)
    var jukebox by bool(true)                // on a locked phone he puts the song on himself, above the lock screen; off: he waits for a finger
    var behind by str("{}")                  // which players do as they are told behind the lock screen, and which way they want to be told
    var openWhenLocked by bool(false)        // private things even while the phone is locked
    var clockBehind by bool(false)           // the clock of this phone has been seen to take an alarm behind the lock screen
    var lastMusicApp by str("")              // the package that really played last
    var radio by str("")                     // the station he listened to last
    var lastSong by str("")                  // its number on YouTube, the seed for "play some music"
    var seen by str("")                      // the videos he has been shown lately, so that "put something on" is not the same thing twice
    var morning by bool(true)                // "Good morning, sir" when the phone is first unlocked
    var morningDay by str("")
    var rooster by bool(true)                // speaks over the song of the phone's own alarm
    var wakeCheck by bool(true)              // when a word has stopped that alarm: is he really up?
    var vigil by long(0L)                    // since when that is in question, 0 when it is not
    var vigilStep by int(0)
    var rings by str("")                     // when that alarm was to go off, the last few times
    var island by bool(true)                 // above other apps he is a black bar at the top; off: the large orb at the bottom
    var boardKeys by str("music,torch,home,write")      // the buttons on the board on his home screen, see Board
    var boardBack by str("solid")            // what lies under it: solid | glass | none
    var boardDay by bool(true)               // what is still ahead today is written on it
    var boardSky by str("")                  // the weather that is on it: how warm, how it feels, the sky, at night, when
    var orb by bool(true)                    // the small orb above the other apps
    var orbX by flt(1f)                      // which edge, 0 left, 1 right
    var orbY by flt(.58f)                    // and how far down
    var ringWas by int(0)                    // the volume of the ringtone while it steps back for his voice
    var wit by int(2)                        // 1 an impeccable butler ... 4 Tony Stark on a Monday
    var doomed by str("")                    // the alarm about whose battery he has warned already
    var lowBattery by bool(true)             // says it once when the battery is running out
    var readMessages by bool(false)          // the text too, not only who it is from
    var driving by bool(false)               // reads messages aloud and offers to answer
    var driveFrom by long(0L)                // since when
    var driveCar by bool(false)              // the sound went to a car, or to something else on Bluetooth
    var shelf by str("[]")                   // the playlists that have been seen in his libraries, and where
    var lastList by str("")                  // the one he listened to last, by name
    var wavOnly by bool(false)               // Google has refused a packed recording: from then on they go as they are

    // working in peace
    var focusUntil by long(0L)
    var focusFrom by long(0L)
    var focusWhat by str("")
    var focusTries by int(0)
    var focusDnd by bool(false)              // he turned "do not disturb" on himself, so he turns it off again
    var focusLoud by bool(true)              // the phone was not silenced when it began, so he may speak up

    // the television
    var tvHost by str("")
    var tvName by str("")
    var tvPrint by str("")                   // fingerprint of its certificate, from the introduction

    // on set
    var slateVoice by bool(true)             // calls the scene and the take before the clap
    var promptSpeed by int(120)
    var promptSize by int(38)
    var promptMirror by bool(false)

    // where the car is
    var carLat by flt(0f)
    var carLon by flt(0f)
    var carAt by long(0L)
    var places by str("")                    // places he has given a name: home, the university
    var chosen by str("{}")                  // whom he means by a name that several people have

    // bookkeeping
    var setupSeen by bool(false)
    var lastLat by flt(0f)
    var lastLon by flt(0f)
    var pausedUntil by long(0L)
    var hideNotice by bool(true)             // the notification that only says "I am here" stays out of sight
    var fellAt by long(0L)                   // when he last closed because of an error of his own
    var updateBuild by int(0)
    var newsSeen by int(0)                   // which "what is new" he has looked at
    var qaBase by str("")                    // test server, honoured only in QA builds
    var qaCalm by bool(false)                // QA builds: a small, slow orb, because the emulator has no graphics chip
    var qaFine by bool(false)                // QA builds: full quality for the pictures, however slow
    var qaTv by str("")                      // QA builds: where the test television is, since the emulator's network has no neighbours
    var qaPlace by str("")                   // QA builds: where the test phone is, "42.13,24.74"
    var qaNarrow by bool(false)              // QA builds: as on the road, with a weak signal
    var qaStub by bool(false)                // QA builds: a stand-in for YouTube Music, which wants an account
}
