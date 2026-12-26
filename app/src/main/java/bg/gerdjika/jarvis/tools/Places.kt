package bg.gerdjika.jarvis.tools

import android.net.Uri
import bg.gerdjika.jarvis.core.Bus
import bg.gerdjika.jarvis.core.Card
import bg.gerdjika.jarvis.core.JLog
import bg.gerdjika.jarvis.core.Prefs
import bg.gerdjika.jarvis.core.Words
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/** Where things are, how far, and where the light comes from. OpenStreetMap data through free public servers. */
object Places {

    fun metres(a: Double, b: Double, c: Double, d: Double): Double {
        val r = PI / 180
        val h = sin((c - a) * r / 2).pow(2) + cos(a * r) * cos(c * r) * sin((d - b) * r / 2).pow(2)
        return 12_742_000 * asin(sqrt(h))
    }

    private fun far(m: Double) = if (m < 950) "${(m / 50).roundToInt() * 50} м" else "%.1f км".format(Locale("bg"), m / 1000)

    private suspend fun geocode(q: String, near: World.Spot?): World.Spot? = runCatching {
        val bias = if (near == null) "" else "&lat=${near.lat}&lon=${near.lon}"
        val f = JSONObject(World.get("https://photon.komoot.io/api/?limit=1&lang=en$bias&q=" + Uri.encode(q))).getJSONArray("features")
        f.optJSONObject(0)?.let {
            val p = it.getJSONObject("properties")
            val c = it.getJSONObject("geometry").getJSONArray("coordinates")
            val name = listOf(p.optString("name").ifEmpty { listOf(p.optString("street"), p.optString("housenumber")).filter { s -> s.isNotEmpty() }.joinToString(" ") }, p.optString("city"))
                .filter { s -> s.isNotEmpty() }.distinct().joinToString(", ")
            World.Spot(c.getDouble(1), c.getDouble(0), name.ifEmpty { q }, q, name.substringBefore(","))
        }
    }.onFailure { JLog.w("places", "geocode", it) }.getOrNull() ?: World.find(q)

    // ------------------------------------------------------------------ places with a name of their own

    private val homeWords = setOf("home", "my home", "my house", "house", "у дома", "вкъщи", "дома", "къщи", "нас", "у нас")
    fun isHome(w: String) = w.trim().lowercase() in homeWords
    private fun shelf(): JSONObject = runCatching { JSONObject(Prefs.places) }.getOrDefault(JSONObject())

    /** The names he has given to places. */
    fun names(): List<String> = shelf().keys().asSequence().filter { it != "home" }.toList()

    fun saved(w: String): World.Spot? {
        val s = shelf()
        val key = if (isHome(w)) "home" else s.keys().asSequence().filter { it != "home" }.map { it to Words.score(w, it) }.filter { it.second > .82 }.maxByOrNull { it.second }?.first ?: return null
        val o = s.optJSONObject(key) ?: return null
        return World.Spot(o.getDouble("lat"), o.getDouble("lon"), key, if (key == "home") "Вкъщи" else key, key)
    }

    /** By whatever he calls it: here, home, a name he has given it, a town or an address. The name of a town begins with "town:". */
    suspend fun known(w: String): World.Spot? {
        val q = w.trim()
        if (q.isEmpty() || q.lowercase() in setOf("here", "тук")) return World.here(exact = true)
        saved(q)?.let { return it }
        if (isHome(q)) return null
        if (q.none { it.isDigit() } && q.split(' ', ',').size <= 3) World.find(q)?.takeIf { Words.score(q, it.town) > .85 }?.let { return World.Spot(it.lat, it.lon, "town:" + it.name, it.label, it.town) }
        return geocode(q, World.here())
    }

    private val anyOf = Regex("бензиностанц|аптек|банкомат|паркинг|супермаркет|магазин|ресторант|кафе|болниц|хотел|най-?близ|nearest|petrol|gas station|parking|pharmacy", RegexOption.IGNORE_CASE)

    /** Somewhere one can set off for without asking back: a place of his own, a town, or an address that is really called so. */
    suspend fun target(w: String): World.Spot? {
        val q = w.trim()
        saved(q)?.let { return it }
        if (q.isEmpty() || anyOf.containsMatchIn(q)) return null
        val me = World.here()
        fun near(s: World.Spot, km: Int) = me == null || metres(me.lat, me.lon, s.lat, s.lon) < km * 1000
        if (q.none { it.isDigit() } && q.split(' ', ',').count { it.isNotEmpty() } <= 3) World.find(q)?.takeIf { Words.score(q, it.town) > .85 && near(it, 900) }?.let { return it }
        val plain = q.replace(Regex("(^|\\s)(улица|булевард|площад|квартал|ул|бул|пл|кв|жк|ж\\.к|гр|с)\\.?\\s+", RegexOption.IGNORE_CASE), " ").trim()
        return geocode(q, me)?.takeIf { Words.score(plain, it.name) > .8 && near(it, 400) }
    }

    suspend fun keep(name: String, where: String): Out {
        if (name.isBlank()) return fail("What shall the place be called? Ask him.")
        val s = (if (where.isBlank()) World.here(exact = true) else geocode(where, World.here())) ?: return fail(if (where.isBlank()) "The location is unknown. Tell the owner to allow location in the Jarvis setup screen." else "No place called $where was found.")
        val key = if (isHome(name)) "home" else name.trim().take(40)
        Prefs.places = shelf().put(key, JSONObject().put("lat", s.lat).put("lon", s.lon)).toString()
        return ok("Kept: \"$key\" is at ${s.name}. It can be used for the way there and in rules (when_happens arrive, leave).", if (key == "home") "So this is home. Noted, sir." else "Noted, sir.")
    }

    /** Time and distance on the road, without traffic. */
    suspend fun travel(to: String, from: String, mode: String): Out {
        val me = if (from.isBlank()) World.here(exact = true) else World.find(from) ?: geocode(from, null)
        me ?: return fail("The starting point is unknown. Ask where he starts from.")
        // "Бургас" is the town, not the street of that name round the corner; an address or a landmark is looked for nearby
        if (isHome(to) && saved(to) == null) return fail("Jarvis does not know where home is. When he is at home he can say once: remember that this is home.")
        val there = saved(to) ?: (if (to.none { it.isDigit() } && to.trim().split(' ', ',').size <= 3) World.find(to) else null) ?: geocode(to, me) ?: return fail("No place called $to was found.")
        JLog.i("places", "way to ${there.name}, ${(metres(me.lat, me.lon, there.lat, there.lon) / 1000).roundToInt()} km as the crow flies")
        val kind = when (mode) { "walk" -> "routed-foot" to "foot"; "bike" -> "routed-bike" to "bike"; else -> "routed-car" to "driving" }
        val way = "${me.lon},${me.lat};${there.lon},${there.lat}?overview=false"
        val urls = listOf("https://routing.openstreetmap.de/${kind.first}/route/v1/driving/$way") + if (kind.second == "driving") listOf("https://router.project-osrm.org/route/v1/driving/$way") else emptyList()
        val r = urls.firstNotNullOfOrNull { u -> runCatching { JSONObject(World.get(u)).getJSONArray("routes").getJSONObject(0) }.onFailure { JLog.w("places", "route", it) }.getOrNull() }
            ?: return fail("The route service did not answer.")
        val km = r.getDouble("distance") / 1000
        val min = (r.getDouble("duration") / 60).roundToInt()
        val time = if (min < 60) "$min мин" else "${min / 60} ч ${min % 60} мин"
        Bus.card.value = Card.Figure("${me.label.ifEmpty { me.town.ifEmpty { "Оттук" } }} → ${there.label.ifEmpty { there.name }}", time, "%.0f км, без трафик. Докоснете за навигация.".format(Locale("bg"), km)) { Kit.scope.launch { World.navigate(to, "", mode) } }
        return ok(JSONObject().put("from", me.name).put("to", there.name).put("km", (km * 10).roundToInt() / 10.0).put("minutes", min).put("note", "typical time without traffic").toString())
    }

    private val tags = mapOf(
        "pharmacy" to "amenity:pharmacy", "petrol" to "amenity:fuel", "atm" to "amenity:atm", "bank" to "amenity:bank", "parking" to "amenity:parking", "cafe" to "amenity:cafe", "restaurant" to "amenity:restaurant",
        "fast_food" to "amenity:fast_food", "bar" to "amenity:bar", "nightclub" to "amenity:nightclub", "supermarket" to "shop:supermarket", "bakery" to "shop:bakery", "florist" to "shop:florist", "hospital" to "amenity:hospital",
        "police" to "amenity:police", "hotel" to "tourism:hotel", "gym" to "leisure:fitness_centre", "park" to "leisure:park", "cinema" to "amenity:cinema", "viewpoint" to "tourism:viewpoint", "car_wash" to "amenity:car_wash",
        "car_repair" to "shop:car_repair", "charging" to "amenity:charging_station", "post_office" to "amenity:post_office", "bus_stop" to "highway:bus_stop", "train_station" to "railway:station", "toilets" to "amenity:toilets",
        "photo_shop" to "shop:photo", "electronics" to "shop:electronics"
    )
    val kinds = tags.keys.toList()

    suspend fun nearby(kind: String): Out {
        val tag = tags[kind] ?: return fail("Unknown kind of place. Known: ${kinds.joinToString()}")
        val me = World.here(exact = true) ?: return fail("The location is unknown. Tell the owner to allow location in the Jarvis setup screen.")
        class Hit(val name: String, val street: String, val m: Double, val lat: Double, val lon: Double)

        var hits = emptyList<Hit>()
        for (radius in listOf(3, 15)) {
            val j = runCatching { JSONObject(World.get("https://photon.komoot.io/reverse?limit=12&lang=en&lat=${me.lat}&lon=${me.lon}&radius=$radius&osm_tag=$tag")) }
                .getOrElse { return fail("The map service did not answer: ${it.message}") }
            val f = j.getJSONArray("features")
            hits = (0 until f.length()).map { i ->
                val p = f.getJSONObject(i).getJSONObject("properties")
                val c = f.getJSONObject(i).getJSONObject("geometry").getJSONArray("coordinates")
                Hit(p.optString("name"), listOf(p.optString("street"), p.optString("housenumber")).filter { it.isNotEmpty() }.joinToString(" "), metres(me.lat, me.lon, c.getDouble(1), c.getDouble(0)), c.getDouble(1), c.getDouble(0))
            }.sortedBy { it.m }.distinctBy { it.name + it.street }.take(6)
            if (hits.isNotEmpty()) break
        }
        if (hits.isEmpty()) return ok("Nothing of that kind is on the map within 15 km.")
        Bus.card.value = Card.Rows("Наблизо", hits.take(4).map { h -> Card.Row(far(h.m), h.name.ifEmpty { "Без име" }, h.street) { go(h.lat, h.lon, h.name) } })
        val a = JSONArray()
        hits.forEach { a.put(JSONObject().put("name", it.name.ifEmpty { "(no name on the map)" }).put("street", it.street).put("metres", it.m.roundToInt()).put("navigate_to", "%.6f,%.6f".format(Locale.US, it.lat, it.lon))) }
        return ok("$a\nNearest first, straight line distance. Opening hours are not known. Offer to start navigation.")
    }

    fun go(lat: Double, lon: Double, name: String) {
        val p = "%.6f,%.6f".format(Locale.US, lat, lon)
        if (Prefs.navApp == "waze" && Apps.view("https://waze.com/ul?ll=$p&navigate=yes", "com.waze")) return
        if (!Apps.view("google.navigation:q=$p", "com.google.android.apps.maps")) Apps.view("geo:$p?q=$p(${Uri.encode(name)})")
    }

    suspend fun parking(save: Boolean): Out {
        if (save) {
            val s = World.here(exact = true) ?: return fail("The location is unknown. Tell the owner to allow location in the Jarvis setup screen.")
            Prefs.carLat = s.lat.toFloat()
            Prefs.carLon = s.lon.toFloat()
            Prefs.carAt = System.currentTimeMillis()
            return ok("Saved: the car is at ${s.name}.", "Noted, sir. The car is ${if (s.name.first().isDigit()) "here" else "on " + s.name.substringBefore(",")}.")
        }
        if (Prefs.carAt == 0L) return fail("The owner has never said where he parked. Next time he can say: remember where I parked.")
        val p = "%.6f,%.6f".format(Locale.US, Prefs.carLat, Prefs.carLon)
        val opened = Apps.view("google.navigation:q=$p&mode=w", "com.google.android.apps.maps") || Apps.view("geo:$p?q=$p(${Uri.encode("Колата")})")
        val h = Duration.ofMillis(System.currentTimeMillis() - Prefs.carAt).toHours()
        return if (opened) Out(true, "Walking directions to the car are open. It was parked $h hours ago.", "This way to the car, sir.", end = true) else fail("No maps app is installed. The car is at $p.")
    }

    // ------------------------------------------------------------------ light

    /** Position of the sun: elevation and azimuth in degrees. Good to a fraction of a degree, which is a minute or two of time. */
    fun sun(lat: Double, lon: Double, utc: LocalDateTime): Pair<Double, Double> {
        val d = Duration.between(LocalDateTime.of(2000, 1, 1, 12, 0), utc).seconds / 86400.0
        val r = PI / 180
        val g = (357.529 + 0.98560028 * d) * r
        val q = 280.459 + 0.98564736 * d
        val l = (q + 1.915 * sin(g) + 0.020 * sin(2 * g)) * r
        val e = (23.439 - 0.00000036 * d) * r
        val ra = atan2(cos(e) * sin(l), cos(l))
        val dec = asin(sin(e) * sin(l))
        val gmst = (18.697374558 + 24.06570982441908 * d) % 24
        val ha = (gmst * 15 + lon) * r - ra
        val alt = asin(sin(lat * r) * sin(dec) + cos(lat * r) * cos(dec) * cos(ha))
        val az = atan2(-sin(ha), tan(dec) * cos(lat * r) - sin(lat * r) * cos(ha))
        return alt / r to ((az / r) + 360) % 360
    }

    class Light(val sunrise: LocalDateTime?, val sunset: LocalDateTime?, val blueMorning: LocalDateTime?, val goldMorningEnd: LocalDateTime?, val goldEvening: LocalDateTime?, val blueEveningEnd: LocalDateTime?, val noon: Double, val setAzimuth: Double, val riseAzimuth: Double)

    /** Golden light is the sun lower than six degrees, the blue hour is the sun four to six degrees below the horizon. */
    fun light(lat: Double, lon: Double, day: LocalDate, zone: ZoneId): Light {
        val start = day.atStartOfDay(zone).withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime()
        val alt = DoubleArray(1441) { sun(lat, lon, start.plusMinutes(it.toLong())).first }
        fun local(m: Int) = day.atStartOfDay().plusMinutes(m.toLong())
        fun cross(h: Double, up: Boolean): LocalDateTime? {
            for (i in 1..1440) if (up && alt[i - 1] < h && alt[i] >= h || !up && alt[i - 1] >= h && alt[i] < h) return local(i)
            return null
        }
        fun az(t: LocalDateTime?) = if (t == null) 0.0 else sun(lat, lon, start.plusMinutes(Duration.between(day.atStartOfDay(), t).toMinutes())).second
        val rise = cross(-0.833, true)
        val set = cross(-0.833, false)
        return Light(rise, set, cross(-6.0, true), cross(6.0, true), cross(6.0, false), cross(-6.0, false), alt.max(), az(set), az(rise))
    }

    private val winds = listOf("north", "north-east", "east", "south-east", "south", "south-west", "west", "north-west")
    private val sides = listOf("север", "североизток", "изток", "югоизток", "юг", "югозапад", "запад", "северозапад")
    private fun side(az: Double) = ((az + 22.5) % 360 / 45).toInt()

    suspend fun golden(place: String, date: String): Out {
        val s = (if (place.isBlank()) World.here() else World.find(place)) ?: return fail("The place is unknown. Ask which city.")
        val day = Agenda.time(date)?.toLocalDate() ?: LocalDate.now()
        val l = light(s.lat, s.lon, day, ZoneId.systemDefault())
        if (l.sunrise == null || l.sunset == null) return fail("The sun does not rise or set there on that day.")
        val f = DateTimeFormatter.ofPattern("HH:mm")
        fun t(x: LocalDateTime?) = x?.format(f) ?: "-"
        val rows = listOf(
            Card.Row("${t(l.blueMorning)}–${t(l.sunrise)}", "Син час", "сутрин"),
            Card.Row("${t(l.sunrise)}–${t(l.goldMorningEnd)}", "Златен час", "слънцето изгрява на ${sides[side(l.riseAzimuth)]}"),
            Card.Row("${t(l.goldEvening)}–${t(l.sunset)}", "Златен час", "слънцето залязва на ${sides[side(l.setAzimuth)]}"),
            Card.Row("${t(l.sunset)}–${t(l.blueEveningEnd)}", "Син час", "вечер"),
        )
        Bus.card.value = Card.Rows("Светлината, ${s.label.ifEmpty { s.town }}, ${day.format(DateTimeFormatter.ofPattern("d MMM", Locale("bg")))}", rows)
        val o = JSONObject().put("place", s.name).put("date", "$day").put("sunrise", t(l.sunrise)).put("sunset", t(l.sunset))
            .put("golden_hour_morning", "${t(l.sunrise)}-${t(l.goldMorningEnd)}").put("golden_hour_evening", "${t(l.goldEvening)}-${t(l.sunset)}")
            .put("blue_hour_morning", "${t(l.blueMorning)}-${t(l.sunrise)}").put("blue_hour_evening", "${t(l.sunset)}-${t(l.blueEveningEnd)}")
            .put("sun_sets_in_the", winds[side(l.setAzimuth)]).put("sun_rises_in_the", winds[side(l.riseAzimuth)]).put("highest_sun_degrees", l.noon.roundToInt())
        if (day == LocalDate.now()) {
            val now = LocalDateTime.now()
            l.goldEvening?.let { if (now.isBefore(it)) o.put("minutes_until_evening_golden_hour", Duration.between(now, it).toMinutes()) else if (now.isBefore(l.sunset)) o.put("golden_hour_now_minutes_left", Duration.between(now, l.sunset).toMinutes()) }
        }
        World.clouds(s, day, l.sunset.hour)?.let { o.put("cloud_cover_percent_around_sunset", it) }
        return ok("$o\nThick cloud means there will be no golden light; say so when it matters.")
    }
}

val placeTools = listOf(
    Tool(
        "places", "Finding places and the way to them: travel_time to a place, nearest places of a kind, saving and finding the parked car, and save_place, which gives a place a name (\"remember that this is home\").",
        schema(
            str("action", "What", true, listOf("travel_time", "nearest", "save_parking", "find_car", "save_place")), str("place", "travel_time: the destination, original spelling with the city, or \"home\". save_place: the address, empty for here"),
            str("name", "save_place: what he calls it; \"home\" for where he lives"),
            str("from", "travel_time: start, empty for here"), str("mode", "travel_time: how", false, listOf("drive", "walk", "bike")), str("kind", "nearest: what kind", false, Places.kinds)
        )
    ) { a ->
        when (a.s("action")) {
            "travel_time" -> if (a.s("place").isEmpty()) fail("Where to?") else Places.travel(a.s("place"), a.s("from"), a.s("mode"))
            "nearest" -> Places.nearby(a.s("kind"))
            "save_parking" -> Places.parking(true)
            "save_place" -> Places.keep(a.s("name"), a.s("place"))
            else -> Places.parking(false)
        }
    },
    Tool(
        "golden_hour", "Sunrise, sunset, golden hour, blue hour and where the sun will be, for planning a shoot outdoors.",
        schema(str("place", "City; empty for here"), str("date", "YYYY-MM-DD, default today"))
    ) { a -> Places.golden(a.s("place"), a.s("date")) },
)
