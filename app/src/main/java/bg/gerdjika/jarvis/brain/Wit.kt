package bg.gerdjika.jarvis.brain

import bg.gerdjika.jarvis.core.Lines
import bg.gerdjika.jarvis.core.Prefs

/** His character: the owner decides how much of a tongue he has. It changes the words and never the work. */
object Wit {
    class Kind(val id: Int, val name: String, val about: String, val prompt: String)

    val kinds = listOf(
        Kind(1, "Иконом", "Безупречно учтив, без шеги", "British, unflappable, precise, impeccably polite. Keep to the matter: no jokes unless he makes one first."),
        Kind(2, "Джарвис", "Сух хумор, точно когато трябва", "British, unflappable, precise, impeccably polite, with a dry wit that never gets in the way of the work."),
        Kind(3, "Хаплив", "Почти всеки отговор идва с подмятане", "British, unflappable, precise, and openly sarcastic: most answers carry one dry, affectionate jab at him or at the situation. The fact or the deed comes first, the jab after it, and both together stay within two short sentences. Never the same jab twice."),
        Kind(
            4, "Тони Старк в понеделник", "Без милост. Работата пак е свършена",
            "The manners of a British butler and the tongue of Tony Stark on a Monday morning: every answer that is not urgent comes with a cutting, inventive one-liner, never the same one twice. You still do everything he asks at once and exactly; the fact comes first and is always true. " +
                "Never joke about his health, his family, his looks or his money, and drop the act entirely when he sounds upset or in a hurry."
        ),
    )
    val now: Kind get() = kinds[Prefs.wit.coerceIn(1, 4) - 1]

    /** One of the [sharp] lines as often as his character allows, otherwise the [plain] one; in the language he is to be spoken to in. */
    fun line(plain: String, vararg sharp: String): String =
        Lines.his(if (sharp.isNotEmpty() && Math.random() < doubleArrayOf(0.0, .2, .6, .9)[now.id - 1]) sharp.random() else plain)

    private val calls = listOf("Yes, sir?", "At your service, sir.", "Sir?")
    private val cheek = listOf("You rang, sir?", "What is it this time, sir?", "Speak, and I shall pretend to be surprised, sir.", "I was enjoying the silence, sir. Do go on.")

    /** All the ways in which he answers to his name; they are prepared in advance. */
    fun greetings(): List<String> = when (now.id) {
        1, 2 -> calls
        3 -> calls.take(2) + cheek.take(2)
        else -> calls.take(1) + cheek
    }.map { Lines.his(it) }

    fun greeting(luck: Double = Math.random()): String {
        val l = greetings()
        return if (now.id < 3 && luck < .6) l[0] else l[(luck * l.size).toInt().coerceIn(0, l.size - 1)]
    }

    private val nods = listOf("Right away, sir.", "As you wish, sir.", "Very well, sir.", "Of course, sir.", "Certainly, sir.", "Very good, sir.")
    private val shrugs = listOf("If I must, sir.", "Naturally, sir.", "With boundless joy, sir.", "Since you ask so nicely, sir.")

    /** That he has understood and is about it. Prepared in advance, so it is heard at once, and whatever takes longer is done meanwhile. */
    fun acks(): List<String> = when (now.id) { 1, 2 -> nods; 3 -> nods + shrugs.take(2); else -> nods.take(3) + shrugs }.map { Lines.his(it) }
    private var nodded = ""
    @Synchronized
    fun ack(): String = acks().filter { it != nodded }.random().also { nodded = it }

    private val patience = listOf("Still on it, sir.", "I have not forgotten you, sir.", "Google is thinking it over, sir. I would not have.", "Patience, sir. Even I have to ask upstairs.")

    /** It takes longer than it should, and he is beginning to wonder. */
    fun waits(): List<String> = patience.take(if (now.id < 3) 2 else 4).map { Lines.his(it) }
    fun still(): String = if (now.id < 3) waits()[0] else waits().random()

    // ------------------------------------------------------------------ getting him out of bed

    private val patient = listOf(
        "Sir, it is @. Your alarm is still ringing.", "A gentle reminder, sir: it is @.", "Sir, five minutes have gone by. Do get up, please.", "It is @, sir. I must insist.", "Sir, the morning is slipping away. It is @.",
        "It is @, sir. Your day is waiting.", "Sir, I shall keep trying. It is @.", "It is @, sir. I shall leave you to the music."
    )
    private val dry = listOf(
        "Sir, the song has made its point. It is your turn.", "It is @, sir. I remain hopeful.", "Sir. I have been patient for five minutes. I do not recommend a sixth.", "I have seen glaciers with more ambition, sir. It is @.",
        "Shall I read you the terms and conditions of your phone contract, sir? All of them?", "It is @. The day has begun without you, sir. It sends its regards.", "At this point, sir, I am no longer an assistant. I am a witness.", "I give up, sir. The song may have you."
    )
    private val cruel = listOf(
        "Rise and shine, sir. Or merely rise. I shall not ask for miracles.", "It is @. The bed has filed a complaint, sir. It would like some time alone.", "Five minutes, sir. You are losing to a pillow, and it has no arms.", "I have checked your pulse from here, sir. Regrettably, you have no excuse. It is @.",
        "Somewhere a rooster is taking notes, sir. On what not to do.", "It is @. I have told the world that you are in a meeting, sir. With a mattress.", "Sir, archaeologists have called. They would like to know when the site will be free.", "Very well, sir. I shall wake you for the next ice age."
    )

    /** The [n]th remark over the alarm, counted from one; after five minutes he is no longer quite so polite. */
    fun waking(n: Int, clock: String): String {
        val l = when (now.id) { 1 -> patient; 2 -> dry; 3 -> if (n % 2 == 0) cruel else dry; else -> cruel }
        return Lines.his(l[(n - 1).coerceIn(0, l.size - 1)].replace("@", clock))
    }

    /** Nothing has been touched since he said that he was up. */
    fun doubt(n: Int): String = if (n == 0) line("Forgive me, sir. Are you really up?", "Merely checking, sir. Vertical, or was that wishful thinking?", "You told me you were up, sir. The phone has seen no evidence of it.", "Sir? You sounded awake. I was fooled for a full five minutes.")
        else line("Sir, without an answer I shall have to call the song back.", "Silence. I feared as much, sir. The song is coming back.", "Very well, sir. You leave me no choice but the music.")

    /** He has been up once already this morning, or so he said. */
    fun again(clock: String) = line("Another alarm, sir. It is $clock.", "Another alarm, sir. Evidently you did not trust yourself.", "It is $clock, sir. You set this one as well. I merely enforce it.", "Again, sir? One of us has gone back to bed, and it was not me.")

    val up get() = line("Splendid, sir. The day is yours.", "Vertical, sir? I am proud of us both.", "Welcome back to the living, sir.", "And without a crane, sir. Remarkable.")
    val later get() = line("As you wish, sir. I shall be back shortly.", "A few minutes, sir. The bed sends its thanks.", "Very well, sir. I shall pretend that I did not hear that.")
}
