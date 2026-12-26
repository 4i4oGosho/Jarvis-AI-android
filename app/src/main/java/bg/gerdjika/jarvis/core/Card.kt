package bg.gerdjika.jarvis.core

import android.graphics.Bitmap

/** What the owner can look at while Jarvis talks: the same answer in a form that the eye takes in at once. */
sealed class Card {
    class Hour(val time: String, val temp: Int, val code: Int, val rain: Int)
    class Day(val name: String, val code: Int, val high: Int, val low: Int, val rain: Int)

    /** [focus] is the day the question was about: 0 today, 1 tomorrow, -1 the whole week. */
    class Sky(
        val place: String, val temp: Int, val feels: Int, val code: Int, val night: Boolean, val wind: Int, val humidity: Int,
        val hours: List<Hour>, val days: List<Day>, val focus: Int,
    ) : Card()

    class Tune(val title: String, val artist: String, val art: String, val app: String, val pic: Bitmap? = null) : Card()

    class Row(val lead: String, val text: String, val sub: String = "", val tap: (() -> Unit)? = null)
    class Rows(val title: String, val rows: List<Row>) : Card()

    /** [keep] - somebody else has to be able to scan it, so it stays until he closes it. */
    class Picture(val image: Bitmap, val title: String, val keep: Boolean = false) : Card()

    /** Somebody or something that wants a yes or a no at once. */
    class Ask(val title: String, val big: String, val sub: String, val no: String, val yes: String, val answer: (Boolean) -> Unit) : Card()

    /** One large number or word with a line under it: a result, a distance, a moment. */
    class Figure(val title: String, val big: String, val sub: String, val tap: (() -> Unit)? = null) : Card()
}
