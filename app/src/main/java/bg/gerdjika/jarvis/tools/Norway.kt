package bg.gerdjika.jarvis.tools

import bg.gerdjika.jarvis.BuildConfig
import bg.gerdjika.jarvis.brain.Gemini
import bg.gerdjika.jarvis.core.JLog
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.exp

/**
 * The second opinion about the weather. Open-Meteo counts its visitors by their address on the network, and a mobile operator lends the same
 * address to thousands of them; on such a day the Norwegian Meteorological Institute is asked. Its forecast (CC BY 4.0) is put into the words
 * of the first one here, so that nobody else has to know where it has come from.
 */
object Norway {
    private class Kept(val where: String, val at: Long, val json: JSONObject)
    @Volatile private var kept: Kept? = null

    suspend fun forecast(lat: Double, lon: Double): JSONObject {
        val where = "lat=%.3f&lon=%.3f".format(Locale.US, lat, lon)                   // a hundred metres are near enough, for the weather and for them
        val now = System.currentTimeMillis()
        val zone = ZoneId.systemDefault()
        val j = kept?.takeIf { it.where == where && now - it.at < 40 * 60_000 }?.json ?: run {
            val r = Request.Builder().url("https://api.met.no/weatherapi/locationforecast/2.0/complete?$where")
                .header("User-Agent", "Jarvis-AI-android/${BuildConfig.VERSION_NAME} https://github.com/4i4oGosho/Jarvis-AI-android").build()       // they want to know whom to write to
            val s = Gemini.cancellable(Gemini.http.newCall(r)) { if (it.isSuccessful) it.body!!.string() else error("HTTP ${it.code}") }
            JSONObject(s).also { kept = Kept(where, now, it) }
        }
        JLog.i("world", "the weather comes from Norway")
        return read(j, zone, Instant.ofEpochMilli(now)) { day -> Places.light(lat, lon, day, zone).let { it.sunrise to it.sunset } }
    }

    /** What they call the sky, in the numbers that everybody else uses for it. */
    internal fun code(symbol: String): Int {
        val s = symbol.substringBefore('_')
        val light = s.startsWith("light")
        val heavy = s.startsWith("heavy")
        return when {
            "thunder" in s -> 95
            "sleet" in s -> if (light) 68 else 69
            "snowshowers" in s -> if (heavy) 86 else 85
            "snow" in s -> if (light) 71 else if (heavy) 75 else 73
            "rainshowers" in s -> if (light) 80 else if (heavy) 82 else 81
            "rain" in s -> if (light) 61 else if (heavy) 65 else 63
            s == "fog" -> 45
            s == "clearsky" -> 0
            s == "fair" -> 1
            s == "partlycloudy" -> 2
            else -> 3
        }
    }

    private class Hour(val at: ZonedDateTime, val o: JSONObject, val code: Int, val rain: Int, val night: Boolean?, val whole: Boolean) {
        fun n(k: String) = o.optDouble(k).let { if (it.isNaN()) 0.0 else it }
        val temp get() = n("air_temperature")
        val wind get() = n("wind_speed")
    }

    internal fun read(j: JSONObject, zone: ZoneId, now: Instant, sun: (java.time.LocalDate) -> Pair<java.time.LocalDateTime?, java.time.LocalDateTime?>): JSONObject {
        val a = j.getJSONObject("properties").getJSONArray("timeseries")
        val all = (0 until a.length()).map { a.getJSONObject(it) }.mapNotNull { x ->
            val d = x.getJSONObject("data")
            val spans = listOf("next_1_hours", "next_6_hours", "next_12_hours").mapNotNull { d.optJSONObject(it) }
            val symbol = spans.firstNotNullOfOrNull { it.optJSONObject("summary")?.optString("symbol_code")?.takeIf { s -> s.isNotEmpty() } } ?: return@mapNotNull null       // the last ones have no "next" any more
            val c = code(symbol)
            val chance = spans.firstNotNullOfOrNull { it.optJSONObject("details")?.optDouble("probability_of_precipitation")?.takeIf { p -> !p.isNaN() } }
            Hour(Instant.parse(x.getString("time")).atZone(zone), d.getJSONObject("instant").getJSONObject("details"), c, (chance ?: if (c >= 51) 70.0 else 0.0).toInt(), if (symbol.endsWith("_night")) true else if (symbol.endsWith("_day")) false else null, d.has("next_1_hours"))
        }
        val here = all.lastOrNull { !it.at.toInstant().isAfter(now) } ?: all.first()
        val hour = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm")
        val light = sun(here.at.toLocalDate())
        val clock = now.atZone(zone).toLocalDateTime()
        val dark = here.night ?: (light.first != null && light.second != null && (clock.isBefore(light.first) || clock.isAfter(light.second)))
        val damp = here.n("relative_humidity") / 100 * 6.105 * exp(17.27 * here.temp / (237.7 + here.temp))
        val out = JSONObject().put(
            "current", JSONObject().put("time", here.at.format(hour)).put("temperature_2m", here.temp).put("apparent_temperature", here.temp + .33 * damp - .7 * here.wind - 4)
                .put("relative_humidity_2m", here.n("relative_humidity").toInt()).put("weather_code", here.code).put("wind_speed_10m", here.wind * 3.6).put("is_day", if (dark) 0 else 1)
        )
        val hours = all.filter { it.whole }                                      // after two days they only think in quarters of a day
        fun <T> list(l: List<T>, f: (T) -> Any) = JSONArray(l.map(f))
        out.put(
            "hourly", JSONObject().put("time", list(hours) { it.at.format(hour) }).put("temperature_2m", list(hours) { it.temp }).put("precipitation_probability", list(hours) { it.rain })
                .put("weather_code", list(hours) { it.code }).put("cloud_cover", list(hours) { it.n("cloud_area_fraction").toInt() }).put("wind_speed_10m", list(hours) { it.wind * 3.6 })
        )
        val days = all.groupBy { it.at.toLocalDate() }.entries.sortedBy { it.key }.filter { it.value.size > 2 || it.key == here.at.toLocalDate() }.take(7)
        out.put(
            "daily", JSONObject().put("time", list(days) { it.key.toString() }).put("weather_code", list(days) { d -> d.value.maxOf { it.code } })
                .put("temperature_2m_max", list(days) { d -> d.value.maxOf { it.temp } }).put("temperature_2m_min", list(days) { d -> d.value.minOf { it.temp } })
                .put("precipitation_probability_max", list(days) { d -> d.value.maxOf { it.rain } }).put("wind_speed_10m_max", list(days) { d -> d.value.maxOf { it.wind } * 3.6 })
                .put("sunrise", list(days) { d -> sun(d.key).first?.format(hour) ?: "${d.key}T--:--" }).put("sunset", list(days) { d -> sun(d.key).second?.format(hour) ?: "${d.key}T--:--" })
        )
        return out
    }
}
