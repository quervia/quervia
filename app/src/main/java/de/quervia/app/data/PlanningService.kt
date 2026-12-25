package de.quervia.app.data

import de.quervia.app.guidance.NBSP
import de.quervia.app.guidance.RouteStep
import de.quervia.app.guidance.Turn
import de.quervia.app.guidance.Way
import de.quervia.app.guidance.distanceLabel
import de.quervia.app.guidance.withSameWays
import de.quervia.app.map.worldStyle
import de.quervia.app.place.isStation
import de.quervia.app.place.placeKind
import de.quervia.app.planner.Endpoint
import de.quervia.app.transit.NearStop
import de.quervia.app.transit.PassedStop
import de.quervia.app.transit.PlanningZone
import de.quervia.app.transit.Rental
import de.quervia.app.transit.StopDepartures
import de.quervia.app.transit.StopLine
import de.quervia.app.transit.StopRef
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.TransitLeg
import de.quervia.app.transit.TransitStop
import de.quervia.app.transit.TripRef
import de.quervia.app.transit.TripStatus
import de.quervia.app.transit.dayLabel
import de.quervia.app.transit.minutes
import de.quervia.app.transit.parseLineColor
import de.quervia.app.transit.parseNearStop
import de.quervia.app.transit.parseStopDepartures
import de.quervia.app.transit.parseStopLines
import de.quervia.app.transit.requestLocalTime
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZonedDateTime
import java.util.Locale
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal data class MapPoint(val latitude: Double, val longitude: Double) {
    init {
        require(latitude.isFinite() && latitude in -MAX_LATITUDE..MAX_LATITUDE)
        require(longitude.isFinite() && longitude in -MAX_LONGITUDE..MAX_LONGITUDE)
    }
}

/**
 * A route on the street, by bicycle, by car or on foot. [steps] is empty when the service gives no turn-by-turn guidance; the route
 * can still be followed on the map.
 */
internal data class BicycleRoute(
    val points: List<MapPoint>,
    val meters: Double,
    val seconds: Double,
    val steps: List<RouteStep> = emptyList(),
    /** The motorway jams the route drives through, in order; null when nothing is known about jams (bicycle, no fresh reports). */
    val jams: List<Jam>? = null,
    /**
     * By bicycle the metres on ways closed to cars and on roads shared with them, which add up to [meters]; null when the
     * service cannot tell for enough of the route.
     */
    val bikeMeters: Double? = null,
    val roadMeters: Double? = null,
    /** By bicycle the metres the route climbs and descends; null when the service knows no heights. */
    val climb: Climb? = null,
    /** Closures, roadworks and accidents on the route and the closures it goes around; null when nothing is known about them. */
    val incidents: Incidents? = null
) {
    /** How long the route takes: [seconds] on free roads plus what the jams cost. */
    val travelSeconds: Double get() = seconds + jams.orEmpty().sumOf { it.delaySeconds }
}

internal data class Climb(val upMeters: Int, val downMeters: Int)

/** What the traffic reports say about a car route: [onRoute] in order along it, the closures it was planned around ([avoided]). */
internal data class Incidents(val onRoute: List<Incident>, val avoided: List<AvoidedClosure>)

/**
 * A closure ([closed]) or a notice of roadworks, an accident or an obstruction from [fromMeters] to [toMeters] along the route, on
 * [road] ("A1"), of [kind] as the report names it, with the report's own [text].
 */
internal data class Incident(
    val fromMeters: Double,
    val toMeters: Double,
    val road: String?,
    val kind: String?,
    val text: String,
    val closed: Boolean
)

/** A closure the route goes around, on [road], with the report's own [text]. */
internal data class AvoidedClosure(val road: String?, val text: String)

/** A jam on a route: from [fromMeters] to [toMeters] along it, [delaySeconds] lost in it, on [road] ("A5"); [standing] traffic stands. */
internal data class Jam(val fromMeters: Double, val toMeters: Double, val delaySeconds: Double, val road: String?, val standing: Boolean)

/** [station] marks a railway station: transit is then planned from its train stop rather than from the point on the map. */
internal data class Place(
    val name: String,
    val locality: String?,
    val kind: String?,
    val point: MapPoint,
    val station: Boolean = false,
    val details: PlaceDetails? = null,
    /** For a stop: the lines that leave there in the next hours, as the search found them. */
    val lines: List<StopLine> = emptyList(),
    /** The nearest stop within about ten minutes on foot, as the place view names it. */
    val nearStop: NearStop? = null
) {
    /** [Endpoint.detail] keeps kind and place, so the search can show them for saved destinations too. */
    fun endpoint() = Endpoint(
        point,
        name,
        station,
        details?.openingHours,
        detail = listOfNotNull(kind, locality).joinToString(" · ").ifEmpty {
            null
        }
    )
}

/**
 * What OSM knows about a place beyond its name, as far as the own search has it. [wheelchair] is "yes", "limited"
 * or "no"; [website] is always http or https, checked by the gateway and again here.
 */
internal data class PlaceDetails(
    val openingHours: String? = null,
    val phone: String? = null,
    val website: String? = null,
    val wheelchair: String? = null
) {
    val empty get() = openingHours == null && phone == null && website == null && wheelchair == null
}

internal fun placeDetails(json: JSONObject?): PlaceDetails? {
    json ?: return null
    fun text(key: String, limit: Int) =
        json.optString(key).trim().takeIf { it.isNotEmpty() && it.length <= limit && it.none(Char::isISOControl) }
    val website = text("website", OSM_TAG_MAX_LENGTH)?.takeIf { url ->
        planningResult {
            URI(url)
        }.getOrNull()?.let { (it.scheme == "https" || it.scheme == "http") && !it.host.isNullOrEmpty() && it.userInfo == null } == true
    }
    val phone = text("phone", limit = 40)?.takeIf { Regex("""\+?[0-9][0-9 ()/.\-]{2,30}""").matches(it) }
    val wheelchair = text("wheelchair", limit = 10)?.takeIf { it in setOf("yes", "limited", "no") }
    return PlaceDetails(text("openingHours", OSM_TAG_MAX_LENGTH), phone, website, wheelchair).takeUnless { it.empty }
}

/** The same planning interface is used by the app, deterministic UI tests and real integration. */
internal interface PlanningService {
    val mapStyle: String
    suspend fun search(query: String): List<Place>

    /** Places near [near] rank first; services without that preference answer as for the query alone. */
    suspend fun search(query: String, near: MapPoint?): List<Place> = search(query)

    /** The search entry of a place tapped on the map, by its [name] near its symbol at [point]; null when the search has none. */
    suspend fun place(name: String, point: MapPoint): Place? = null
    suspend fun bicycleRoute(start: MapPoint, destination: MapPoint): BicycleRoute

    /** By car on the own service's roads, with the motorway jams it drives through when the service knows them. */
    suspend fun carRoute(start: MapPoint, destination: MapPoint): BicycleRoute =
        throw PlanningException(NO_CAR_SERVICE, Recovery.CHANGE_MODE)

    /** The whole way on foot; stairs are steps of their own. */
    suspend fun walkRoute(start: MapPoint, destination: MapPoint): BicycleRoute =
        throw PlanningException(NO_WALK_SERVICE, Recovery.CHANGE_MODE)

    /**
     * Up to three scheduled connections departing at or after [time], or with [arriveBy] arriving at or before it.
     * [time] is one instant; it is requested as a local time in [PlanningZone].
     */
    suspend fun transitConnections(
        start: MapPoint,
        destination: MapPoint,
        time: ZonedDateTime,
        arriveBy: Boolean
    ): List<TransitConnection> = throw PlanningException(NO_TRANSIT_SERVICE, Recovery.CHANGE_MODE)

    /**
     * As above; a service that knows stations is told which endpoint is one. [regionalOnly] leaves out what a Deutschlandticket
     * does not cover.
     */
    suspend fun transitConnections(
        start: Endpoint,
        destination: Endpoint,
        time: ZonedDateTime,
        arriveBy: Boolean,
        regionalOnly: Boolean = false
    ): List<TransitConnection> = transitConnections(start.point, destination.point, time, arriveBy)

    /** Like [transitConnections], but by bicycle to the first stop instead of on foot; the bicycle stays there (Bike & Ride). */
    suspend fun bikeAndRideConnections(
        start: MapPoint,
        destination: MapPoint,
        time: ZonedDateTime,
        arriveBy: Boolean
    ): List<TransitConnection> = throw PlanningException("Rad + ÖPNV ist an diesem Dienst nicht verfügbar.")

    /** As above; a destination that is a station is named as one. */
    suspend fun bikeAndRideConnections(
        start: Endpoint,
        destination: Endpoint,
        time: ZonedDateTime,
        arriveBy: Boolean,
        regionalOnly: Boolean = false
    ): List<TransitConnection> = bikeAndRideConnections(start.point, destination.point, time, arriveBy)

    /**
     * Like [transitConnections], but also with a rental bicycle to the first stop and from the last one; only services whose
     * [DataStatus.rental] is set plan it.
     */
    suspend fun rentalConnections(
        start: Endpoint,
        destination: Endpoint,
        time: ZonedDateTime,
        arriveBy: Boolean,
        regionalOnly: Boolean = false
    ): List<TransitConnection> = throw PlanningException(NO_RENTAL_SERVICE)

    /**
     * Live state of up to six rides, in the same order; null for a ride the service could not ask about, and null for all of them where it
     * has no fresh live data. Neither says anything about how they run.
     */
    suspend fun tripStatus(trips: List<TripRef>): List<TripStatus?>? = throw PlanningException("Kein Live-Stand verfügbar.")

    /**
     * The next [limit] departures (1 to 20) of a stop from [time] or now, and the lines that serve it; refused when the service
     * has no transit or no stop there.
     */
    suspend fun departures(stop: StopRef, limit: Int = 3, time: ZonedDateTime? = null): StopDepartures =
        throw PlanningException(NO_DEPARTURES)

    /** The service's data stand, or null when it cannot say; then the app makes no claim about it. */
    suspend fun dataStatus(): DataStatus? = null

    /**
     * The city the service places this connection in by its IP address, for the map's first view without a known
     * position; null when it cannot say. Only a rough guess: the service looks the address up in its own table.
     */
    suspend fun roughLocation(): MapPoint? = null
}

/** Exactly what the active data release of the own service states; unknown parts stay null. */
internal data class DataStatus(
    val maintenance: Boolean,
    val releaseId: String?,
    val firstDay: LocalDate?,
    val lastDay: LocalDate?,
    val feedVersion: String?,
    val osmTimestamp: Instant?,
    val mapDate: LocalDate? = null,
    val planningArea: String? = null,
    val transitAttribution: String? = null,
    val realtime: Boolean = false,
    /** What search, bicycle routes and transit each cover; a service from before the split names [planningArea] for all three. */
    val searchArea: String? = planningArea,
    val bicycleArea: String? = planningArea,
    val transitArea: String? = planningArea,
    /** Only services with car routes name an area for them; without it the app offers no car mode. */
    val carArea: String? = null,
    /** The active data marks long-distance trains, so transit can be planned without them. */
    val regionalOnly: Boolean = false,
    /** The service plans with rental bicycles; [rentalAttribution] names their source. */
    val rental: Boolean = false,
    val rentalAttribution: String? = null,
    /** The bicycle routes know heights and say how far they climb. */
    val heights: Boolean = false,
    /** The service plans whole ways on foot, over the area of [transitArea]; without it the app offers no such mode. */
    val walk: Boolean = false
) {
    /** The day of the map data: the release's own date, else the day of its OpenStreetMap extract. */
    val mapDay: LocalDate? get() = mapDate ?: osmTimestamp?.atZone(PlanningZone)?.toLocalDate()
}

/** One line on how far the own service reaches compared with the world map; it names only what the service states. */
internal fun coverageText(status: DataStatus?): String {
    val search = status?.searchArea
    val bicycle = status?.bicycleArea
    val transit = status?.transitArea
    val onFoot = status?.walk == true
    return when {
        search == null || bicycle == null || transit == null ->
            "Karte: ganze Welt. Suche und Routing bisher nur ${status?.planningArea ?: "im Planungsgebiet des eigenen Dienstes"}."
        search == bicycle && bicycle == transit -> "Karte: ganze Welt. Suche und Routing bisher nur $search."
        search == bicycle -> "Karte: ganze Welt. Suche und Fahrrad: $search. ÖPNV${if (onFoot) " und Fußwege" else ""} bisher nur $transit."
        bicycle == transit ->
            "Karte: ganze Welt. Suche: $search. ${if (onFoot) "Fahrrad, ÖPNV und Fußwege" else "Fahrrad und ÖPNV"} bisher nur $transit."
        else -> "Karte: ganze Welt. Suche: $search. Fahrrad: $bicycle. ÖPNV${if (onFoot) " und Fußwege" else ""}: $transit."
    }
}

/** What the user can do so that the next attempt can succeed; the inputs themselves always stay. */
internal enum class Recovery { RETRY, CHANGE_TIME, CHANGE_START, CHANGE_DESTINATION, CHANGE_MODE, NONE }

internal data class PlanningProblem(val message: String, val recovery: Recovery)

/** [outage]: the service answers nothing at the moment, whatever it is asked: out of reach, too slow, overrun or in maintenance. */
internal class PlanningException(val userMessage: String, val recovery: Recovery = Recovery.NONE, val outage: Boolean = false) :
    Exception(userMessage) {
    val problem get() = PlanningProblem(userMessage, recovery)
}

/** The longest value OpenStreetMap stores in a tag; anything longer did not come from there. */
internal const val OSM_TAG_MAX_LENGTH = 255
private const val AREA_NAME_MAX_LENGTH = 60
private const val SIGN_MAX_LENGTH = 120

/** Shorter waits are said in seconds, longer ones in started minutes. */
private const val SECONDS_SAID_BELOW = 120
private const val CONNECT_TIMEOUT_MS = 10_000
private const val STATUS_TIMEOUT_MS = 10_000

/** The start view does not wait long for a rough position; it starts without one. */
private const val LOCATE_TIMEOUT_MS = 5_000
private const val HTTP_UNPROCESSABLE = 422
private val STOP_NAME_LENGTH = 2..200
private const val HTTP_TOO_MANY_REQUESTS = 429

internal const val NO_CONNECTION =
    "Keine ÖPNV-Verbindung für diese Punkte zur gewählten Zeit gefunden. Andere Zeit wählen oder Start bzw. Ziel ändern."
internal const val NO_REGIONAL_CONNECTION =
    "Nur mit Nahverkehr keine Verbindung für diese Punkte zur gewählten Zeit gefunden. " +
        "Andere Zeit wählen oder „Nur Nahverkehr“ ausschalten."
internal const val NO_REGIONAL_SERVICE =
    "Der eigene Dienst kann gerade nicht nur mit Nahverkehr planen. „Nur Nahverkehr“ ausschalten, um alle Verbindungen zu sehen."
internal const val MAINTENANCE =
    "Der eigene Dienst wird gerade auf neue Karten- und Fahrplandaten umgestellt. " +
        "Start, Ziel und Zeit bleiben erhalten – bitte in ein paar Minuten erneut versuchen."

internal const val NO_DEPARTURES = "Der eigene Dienst zeigt gerade keine Abfahrten."
internal const val NO_STOP = "Hier kennt der Fahrplan keine Haltestelle."

// Bike & Ride is only a suggestion beside transit; these refusals leave it out and are never shown.
internal const val NO_BIKE_AND_RIDE_SERVICE = "Der eigene Dienst plant Rad + ÖPNV noch nicht."
internal const val NO_BIKE_AND_RIDE = "Keine Verbindung mit Rad und ÖPNV für diese Punkte zur gewählten Zeit gefunden."
internal const val CYCLING_FASTER = "Mit dem Rad direkt bist du schneller am Ziel"

// Rental bicycles are only a suggestion as well; these refusals are never shown either.
internal const val NO_RENTAL_SERVICE = "Der eigene Dienst plant gerade nicht mit Leihrädern."
internal const val NO_RENTAL = "Keine Verbindung mit Leihrad und ÖPNV für diese Punkte zur gewählten Zeit gefunden."
internal const val NO_ROUTE = "Für diese Punkte wurde keine Fahrradroute gefunden. Start oder Ziel an einer anderen Stelle wählen."
internal const val NO_CAR_ROUTE = "Für diese Punkte wurde keine Autoroute gefunden. Start oder Ziel an einer anderen Stelle wählen."
internal const val NO_WALK_ROUTE = "Für diese Punkte wurde kein Fußweg gefunden. Start oder Ziel an einer anderen Stelle wählen."
internal const val WALK_TOO_FAR = "Zu Fuß ist das zu weit: Fußwege gibt es bis 6${NBSP}Stunden, das sind etwa 25${NBSP}km."
internal const val NO_TRANSIT_SERVICE = "Dieser Server bietet keine Fahrpläne an. Wähle Rad oder Auto."
internal const val NO_CAR_SERVICE = "Dieser Server bietet keine Autorouten an. Wähle Rad oder Bus und Bahn."
internal const val NO_WALK_SERVICE = "Dieser Server bietet keine Fußwege an. Wähle Rad oder Bus und Bahn."

/** The own gateway slows down one sender that asks too much in a short time; Retry-After says when the next attempt passes. */
internal fun rateLimited(retryAfter: String?): String {
    val seconds = retryAfter?.trim()?.toLongOrNull()?.takeIf { it in 1..SECONDS_PER_HOUR }
    val wait = when {
        seconds == null -> "gleich"
        seconds == 1L -> "in einer Sekunde"
        seconds < SECONDS_SAID_BELOW -> "in $seconds Sekunden"
        else -> "in ${(seconds + SECONDS_PER_MINUTE - 1) / SECONDS_PER_MINUTE} Minuten"
    }
    return "Zu viele Anfragen in kurzer Zeit – der eigene Dienst bremst kurz, damit er für alle erreichbar bleibt. " +
        "Eingaben bleiben erhalten, bitte $wait erneut versuchen."
}

/**
 * Reasons the own gateway proves in a 422 answer. Anything it does not state stays [nothing], so a generic failure is
 * never presented as missing coverage or as an outdated timetable.
 */
internal fun notPlannable(answer: JSONObject?, nothing: PlanningException, planning: String = "suchen und planen"): PlanningException =
    when (answer?.optString("error")) {
        "outside_area" -> {
            val points = answer.optJSONArray(
                "points"
            )?.let { array -> (0 until array.length()).map { array.optString(it) }.toSet() }.orEmpty()
            val name = answer.optString(
                "area"
            ).trim().takeIf { !answer.isNull("area") && it.isNotEmpty() && it.length <= AREA_NAME_MAX_LENGTH }
            val area = "außerhalb des Gebiets${name?.let { " $it" }.orEmpty()}, in dem der eigene Dienst bisher $planning kann"
            when {
                "start" in points && "destination" in points -> PlanningException(
                    "Start und Ziel liegen $area. Beide im Planungsgebiet suchen oder auf der Karte antippen.",
                    Recovery.CHANGE_START
                )
                "start" in points -> PlanningException(
                    "Der Start liegt $area. Start im Planungsgebiet suchen oder auf der Karte antippen.",
                    Recovery.CHANGE_START
                )
                "destination" in points -> PlanningException(
                    "Das Ziel liegt $area. Ziel im Planungsgebiet suchen oder auf der Karte antippen.",
                    Recovery.CHANGE_DESTINATION
                )
                else -> nothing
            }
        }
        "outside_schedule" -> outsideSchedule(answer)
        else -> nothing
    }

private fun outsideSchedule(answer: JSONObject): PlanningException {
    val days = planningResult {
        val array = answer.getJSONArray("serviceDays")
        LocalDate.parse(array.getString(0)) to LocalDate.parse(array.getString(1))
    }.getOrNull()?.takeIf { (first, last) -> !last.isBefore(first) }
    val loaded = days?.let { (first, last) ->
        " Geladen ist der Fahrplan von ${dayLabel(
            first,
            year = true
        )} bis ${dayLabel(last, year = true)}."
    }
        ?: " Bitte eine andere Zeit wählen."
    return PlanningException("Für diese Zeit liegt kein Fahrplan vor.$loaded", Recovery.CHANGE_TIME)
}

/** Every connection with the bicycle took longer than cycling the whole way; gateways before it never send this. */
internal fun cyclingFaster(answer: JSONObject?): PlanningException? {
    if (answer?.optString("error") != "cycling_faster") return null
    val cycling = answer.optJSONObject("cycling")
    return cyclingFaster(cycling?.optLong("seconds", -1L) ?: -1L, cycling?.optDouble("meters", Double.NaN) ?: Double.NaN)
}

/** The same in words; without a sensible way by bicycle only the comparison is said. */
internal fun cyclingFaster(seconds: Long, meters: Double): PlanningException {
    val sensible = seconds in 1..SECONDS_PER_DAY && meters.isFinite() && meters > 0
    val way = if (sensible) " (${minutes(seconds)}, ${distanceLabel(meters)})" else ""
    return PlanningException("$CYCLING_FASTER$way als mit jeder Verbindung mit Rad und ÖPNV. Modus Fahrrad wählen.", Recovery.NONE)
}

/** Text above the endpoint field; the adb-reverse address only helps developers, so release builds leave it out. */
internal fun endpointHint(debug: Boolean): String = if (debug) {
    "Nur dein eigener Server. Im Emulator mit adb reverse: http://127.0.0.1:18750. Andere Server benötigen HTTPS."
} else {
    "Nur dein eigener Server. Andere Server benötigen HTTPS."
}

internal fun validateEndpoint(value: String): String {
    val uri = URI(value.trim())
    require(uri.host != null && uri.userInfo == null && uri.query == null && uri.fragment == null)
    require(uri.path.isNullOrEmpty() || uri.path == "/")
    require(uri.scheme == "https" || (uri.scheme == "http" && uri.host in setOf("127.0.0.1", "localhost", "10.0.2.2")))
    return uri.toASCIIString().trimEnd('/')
}

internal inline fun <T> planningResult(block: () -> T): Result<T> =
    runCatching(block).onFailure { if (it is CancellationException || it !is Exception) throw it }

internal suspend fun <T> HttpURLConnection.cancellable(request: () -> T): T = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation {
        // Cancellation may originate on the UI thread, and closing a socket can block.
        Dispatchers.IO.asExecutor().execute {
            try {
                disconnect()
            } catch (_: RuntimeException) {
                // The request may already have closed the connection in its finally block.
            }
        }
    }
    if (continuation.isActive) {
        continuation.resumeWith(
            runCatching {
                try {
                    request()
                } finally {
                    disconnect()
                }
            }
        )
    }
}

private const val MAX_RESPONSE_BYTES = 8 * 1024 * 1024

private fun InputStream.readJson(): JSONObject = use { input ->
    val bytes = ByteArrayOutputStream()
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    while (true) {
        val count = input.read(buffer, 0, minOf(buffer.size, MAX_RESPONSE_BYTES - bytes.size() + 1))
        if (count < 0) break
        require(bytes.size() + count <= MAX_RESPONSE_BYTES)
        bytes.write(buffer, 0, count)
    }
    JSONObject(bytes.toString("UTF-8"))
}

internal class HttpPlanningService(endpoint: String) : PlanningService {
    private val base = validateEndpoint(endpoint)
    override val mapStyle: String = worldStyle(base)

    override suspend fun search(query: String): List<Place> = search(query, null)

    override suspend fun search(query: String, near: MapPoint?): List<Place> {
        val body = JSONObject().put("query", query).apply { near?.let { put("near", it.json()) } }
        val json = post("/search", body, readTimeout = 15_000, "Die Suche") { status, _ ->
            if (status == HttpURLConnection.HTTP_BAD_REQUEST) {
                PlanningException(
                    "Diesen Suchtext kann die Suche nicht verarbeiten. Bitte kürzer und ohne Sonderzeichen eingeben."
                )
            } else {
                null
            }
        }
        val places = json.getJSONArray("places")
        return (0 until places.length()).mapNotNull { placeFrom(places.getJSONObject(it)) }
    }

    override suspend fun place(name: String, point: MapPoint): Place? {
        val body = JSONObject().put("name", name).put("point", point.json())
        val json = post("/place", body, readTimeout = 15_000, "Die Suche") { status, _ ->
            if (status == HttpURLConnection.HTTP_BAD_REQUEST) {
                PlanningException(
                    "Zu diesem Ort kann die Suche nichts nachschlagen."
                )
            } else {
                null
            }
        }
        return json.optJSONObject("place")?.let(::placeFrom)
    }

    private fun placeFrom(place: JSONObject): Place? = planningResult {
        Place(
            name = place.getString("name").also { name -> require(name.isNotBlank()) },
            locality = if (place.isNull("locality")) null else place.getString("locality").takeIf { locality -> locality.isNotBlank() },
            kind = placeKind(place.optString("category"), place.optString("type")),
            point = MapPoint(place.getDouble("lat"), place.getDouble("lon")),
            station = isStation(place.optString("category"), place.optString("type")),
            details = placeDetails(place.optJSONObject("details")),
            // What only adds to a place never costs the place itself.
            lines = planningResult { parseStopLines(place.optJSONArray("lines")) }.getOrDefault(emptyList()),
            nearStop = planningResult { parseNearStop(place.optJSONObject("nearestStop")) }.getOrNull()
        )
    }.getOrNull()

    override suspend fun bicycleRoute(start: MapPoint, destination: MapPoint): BicycleRoute =
        route(start, destination, mode = null) { notPlannable(it, PlanningException(NO_ROUTE), "Fahrradrouten planen") }

    override suspend fun carRoute(start: MapPoint, destination: MapPoint): BicycleRoute =
        route(start, destination, mode = "car") { answer ->
            if (answer?.optString("error") == "no_car") {
                PlanningException(NO_CAR_SERVICE, Recovery.CHANGE_MODE)
            } else {
                notPlannable(answer, PlanningException(NO_CAR_ROUTE), "Autorouten planen")
            }
        }

    override suspend fun walkRoute(start: MapPoint, destination: MapPoint): BicycleRoute =
        route(start, destination, mode = "walk", unknownMode = PlanningException(NO_WALK_SERVICE, Recovery.CHANGE_MODE)) { answer ->
            if (answer?.optString("error") == "too_far") {
                PlanningException(WALK_TOO_FAR, Recovery.CHANGE_MODE)
            } else {
                notPlannable(answer, PlanningException(NO_WALK_ROUTE), "Fußwege planen")
            }
        }

    /**
     * [mode] as the service names it, null for its default, the bicycle; [refused] says why it plans no such route, [unknownMode] what
     * a service means that does not know the mode at all and answers 400.
     */
    private suspend fun route(
        start: MapPoint,
        destination: MapPoint,
        mode: String?,
        unknownMode: PlanningException? = null,
        refused: (JSONObject?) -> PlanningException
    ): BicycleRoute {
        val body = JSONObject().put("start", start.json()).put("destination", destination.json()).putOpt("mode", mode)
        val json = post("/route", body, readTimeout = 25_000, "Die Routenplanung") { status, answer ->
            when (status) {
                HTTP_UNPROCESSABLE -> refused(answer)
                HttpURLConnection.HTTP_BAD_REQUEST -> unknownMode
                else -> null
            }
        }
        val route = planningResult { parseRoute(json) }.getOrNull()
        return route?.takeIf {
            it.points.size >= 2 && it.meters.isFinite() && it.seconds.isFinite() && it.meters >= 0 && it.seconds >= 0
        } ?: throw PlanningException("Die Route lässt sich gerade nicht berechnen.", Recovery.RETRY)
    }

    override suspend fun transitConnections(
        start: MapPoint,
        destination: MapPoint,
        time: ZonedDateTime,
        arriveBy: Boolean
    ): List<TransitConnection> = transitConnections(Endpoint(start), Endpoint(destination), time, arriveBy)

    override suspend fun transitConnections(
        start: Endpoint,
        destination: Endpoint,
        time: ZonedDateTime,
        arriveBy: Boolean,
        regionalOnly: Boolean
    ): List<TransitConnection> = connections(TransitQuery(start, destination, time, arriveBy, regionalOnly), Access.WALK)

    override suspend fun bikeAndRideConnections(
        start: MapPoint,
        destination: MapPoint,
        time: ZonedDateTime,
        arriveBy: Boolean
    ): List<TransitConnection> = bikeAndRideConnections(Endpoint(start), Endpoint(destination), time, arriveBy)

    override suspend fun bikeAndRideConnections(
        start: Endpoint,
        destination: Endpoint,
        time: ZonedDateTime,
        arriveBy: Boolean,
        regionalOnly: Boolean
    ): List<TransitConnection> = connections(TransitQuery(start, destination, time, arriveBy, regionalOnly), Access.BIKE_AND_RIDE)

    override suspend fun rentalConnections(
        start: Endpoint,
        destination: Endpoint,
        time: ZonedDateTime,
        arriveBy: Boolean,
        regionalOnly: Boolean
    ): List<TransitConnection> = connections(TransitQuery(start, destination, time, arriveBy, regionalOnly), Access.RENTAL)

    /** How the stops are reached: on foot, with the own bicycle left at the first stop, or also with a rental bicycle. */
    private enum class Access(val bicycle: String?) { WALK(null), BIKE_AND_RIDE("park"), RENTAL("rental") }

    /** What a transit search asks for, whatever the way to the stops. */
    private class TransitQuery(
        val start: Endpoint,
        val destination: Endpoint,
        val time: ZonedDateTime,
        val arriveBy: Boolean,
        val regionalOnly: Boolean
    ) {
        fun json(access: Access): JSONObject {
            val local = requestLocalTime(time, arriveBy)
            return JSONObject().put("start", start.transitJson()).put("destination", destination.transitJson())
                .put("date", local.toLocalDate().toString())
                .put("time", String.format(Locale.ROOT, "%02d:%02d", local.hour, local.minute))
                .put("arriveBy", arriveBy)
                .apply { access.bicycle?.let { put("bicycle", it) } }
                .apply { if (regionalOnly) put("regionalOnly", true) }
        }
    }

    private suspend fun connections(query: TransitQuery, access: Access): List<TransitConnection> {
        val json = post("/transit", query.json(access), readTimeout = 25_000, "Die Fahrplanauskunft") { status, answer ->
            if (status == HTTP_UNPROCESSABLE) transitRefusal(answer, access, query.regionalOnly) else null
        }
        val connections = planningResult {
            parseConnections(json)
        }.getOrElse {
            throw PlanningException("Verbindungen lassen sich gerade nicht laden.", Recovery.RETRY)
        }
        // A gateway from before Bike & Ride ignores the bicycle and answers with walks; those are no answer to this mode.
        if (access == Access.BIKE_AND_RIDE && connections.isNotEmpty() && connections.none { c -> c.legs.any { it.cycling } }) {
            throw PlanningException(NO_BIKE_AND_RIDE_SERVICE, Recovery.NONE)
        }
        return connections
    }

    private fun transitRefusal(answer: JSONObject?, access: Access, regionalOnly: Boolean): PlanningException = when {
        answer?.optString("error") == "regional_unavailable" -> PlanningException(NO_REGIONAL_SERVICE, Recovery.NONE)
        answer?.optString("error") == "rental_unavailable" -> PlanningException(NO_RENTAL_SERVICE, Recovery.NONE)
        access == Access.RENTAL -> notPlannable(answer, PlanningException(NO_RENTAL, Recovery.CHANGE_TIME), "mit Leihrad planen")
        access == Access.BIKE_AND_RIDE ->
            cyclingFaster(answer) ?: notPlannable(answer, PlanningException(NO_BIKE_AND_RIDE, Recovery.CHANGE_TIME), "Rad + ÖPNV planen")
        else -> notPlannable(
            answer,
            PlanningException(if (regionalOnly) NO_REGIONAL_CONNECTION else NO_CONNECTION, Recovery.CHANGE_TIME),
            "ÖPNV planen"
        )
    }

    override suspend fun tripStatus(trips: List<TripRef>): List<TripStatus?>? {
        val body = JSONObject().put(
            "trips",
            JSONArray(
                trips.map {
                    JSONObject().put("trip", it.trip).put("serviceDate", it.serviceDate).put("from", it.from).put("to", it.to)
                }
            )
        )
        val json = post("/trips", body, readTimeout = 15_000, "Die Fahrplanauskunft") { _, _ -> null }
        if (json.has("live") && json.opt("live") != true) return null
        val answers = json.getJSONArray("trips")
        return (0 until answers.length()).map { answers.getJSONObject(it) }.map { answer ->
            // An entry that does not say whether the ride is cancelled tells nothing, and must not take a cancellation back.
            (answer.opt("cancelled") as? Boolean)?.takeUnless { answer.optBoolean("timedOut", false) }
                ?.let { TripStatus(it, answer.delay("departureDelay"), answer.delay("arrivalDelay")) }
        }.also { require(it.size == trips.size) }
    }

    override suspend fun departures(stop: StopRef, limit: Int, time: ZonedDateTime?): StopDepartures {
        val body = when (stop) {
            is StopRef.Id -> JSONObject().put("stop", stop.id)
            is StopRef.Named -> JSONObject().put("point", stop.point.json()).apply {
                // The service refuses a name it cannot search by; without one it takes the nearest stop.
                stop.name?.trim()?.takeIf { it.length in STOP_NAME_LENGTH }?.let { put("name", it) }
            }
        }.put("limit", limit)
        time?.let {
            val local = requestLocalTime(it, arriveBy = false)
            body.put("date", local.toLocalDate().toString()).put("time", String.format(Locale.ROOT, "%02d:%02d", local.hour, local.minute))
        }
        val json = post("/departures", body, readTimeout = 15_000, "Die Fahrplanauskunft") { status, answer ->
            when {
                status == HTTP_UNPROCESSABLE && answer?.optString("error") == "no_stop" -> PlanningException(NO_STOP, Recovery.NONE)
                status == HTTP_UNPROCESSABLE -> notPlannable(
                    answer,
                    PlanningException(NO_DEPARTURES, Recovery.CHANGE_TIME),
                    "Abfahrten zeigen"
                )
                // A gateway from before departures knows no such path.
                status == HttpURLConnection.HTTP_NOT_FOUND -> PlanningException(NO_DEPARTURES, Recovery.NONE)
                else -> null
            }
        }
        return planningResult { parseStopDepartures(json) }.getOrElse {
            throw PlanningException("Abfahrten lassen sich gerade nicht laden.", Recovery.RETRY)
        }
    }

    override suspend fun dataStatus(): DataStatus? = withContext(Dispatchers.IO) {
        planningResult {
            val connection = URI("$base/status").toURL().openConnection() as HttpURLConnection
            connection.cancellable {
                connection.connectTimeout = CONNECT_TIMEOUT_MS
                connection.readTimeout = STATUS_TIMEOUT_MS
                connection.instanceFollowRedirects = false
                check(connection.responseCode == HttpURLConnection.HTTP_OK)
                parseDataStatus(connection.inputStream.readJson())
            }
        }.getOrNull()
    }

    override suspend fun roughLocation(): MapPoint? = withContext(Dispatchers.IO) {
        planningResult {
            val connection = URI("$base/locate").toURL().openConnection() as HttpURLConnection
            connection.cancellable {
                connection.connectTimeout = LOCATE_TIMEOUT_MS
                connection.readTimeout = LOCATE_TIMEOUT_MS
                connection.instanceFollowRedirects = false
                check(connection.responseCode == HttpURLConnection.HTTP_OK)
                roughPlace(connection.inputStream.readJson())
            }
        }.getOrNull()
    }

    /** [refused] names client-side reasons for a status; every other failure is reported as retryable, never guessed. */
    private suspend fun post(
        path: String,
        body: JSONObject,
        readTimeout: Int,
        service: String,
        refused: (Int, JSONObject?) -> PlanningException?
    ): JSONObject = withContext(Dispatchers.IO) {
        val connection = URI("$base$path").toURL().openConnection() as HttpURLConnection
        connection.cancellable {
            try {
                connection.requestMethod = "POST"
                connection.connectTimeout = CONNECT_TIMEOUT_MS
                connection.readTimeout = readTimeout
                connection.instanceFollowRedirects = false
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
                val status = connection.responseCode
                if (status != HttpURLConnection.HTTP_OK) {
                    val answer = planningResult { connection.errorStream?.readJson() }.getOrNull()
                    val error = answer?.optString("error")
                    if (status == HttpURLConnection.HTTP_UNAVAILABLE && error == "maintenance") {
                        throw PlanningException(
                            MAINTENANCE,
                            Recovery.RETRY,
                            outage = true
                        )
                    }
                    if (status == HTTP_TOO_MANY_REQUESTS) {
                        throw PlanningException(
                            rateLimited(connection.getHeaderField("Retry-After")),
                            Recovery.RETRY,
                            outage = true
                        )
                    }
                    throw refused(
                        status,
                        answer
                    ) ?: PlanningException(
                        "$service ist gerade nicht verfügbar.",
                        Recovery.RETRY
                    )
                }
                connection.inputStream.readJson()
            } catch (error: PlanningException) {
                throw error
            } catch (_: SocketTimeoutException) {
                throw PlanningException("$service dauert gerade zu lange.", Recovery.RETRY, outage = true)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                throw PlanningException(
                    "Der Server ist nicht erreichbar. Prüfe Internetverbindung und Serveradresse.",
                    Recovery.RETRY,
                    outage = true
                )
            }
        }
    }
}

private fun MapPoint.json() = JSONObject().put("lat", latitude).put("lon", longitude)

private fun Endpoint.transitJson() = point.json().apply {
    if (station) put("station", true)
    stop?.let { put("stop", it) }
}

private fun JSONObject.text(key: String) = if (isNull(key)) null else getString(key).trim().takeIf { it.isNotEmpty() }

private fun JSONObject.delay(key: String) =
    if (!has(key) || isNull(key)) null else getLong(key).also { require(it in -SECONDS_PER_DAY..SECONDS_PER_DAY) }

private fun JSONObject.stop(key: String) = if (isNull(key)) {
    null
} else {
    getJSONObject(key).let {
        TransitStop(it.getString("name"), it.text("platform"), if (it.has("id")) it.text("id") else null)
    }
}

private fun passedStop(json: JSONObject?): PassedStop? = planningResult {
    val at = json!!.getJSONArray("at")
    PassedStop(
        if (json.has("name")) json.text("name") else null,
        MapPoint(at.getDouble(1), at.getDouble(0)),
        Instant.ofEpochMilli(json.getLong("arrival")),
        json.optBoolean("live", false)
    )
}.getOrNull()

internal fun parseConnections(json: JSONObject): List<TransitConnection> {
    val connections = json.getJSONArray("connections")
    return (0 until connections.length()).map { index ->
        val connection = connections.getJSONObject(index)
        val legs = connection.getJSONArray("legs").let { array ->
            (0 until array.length()).map { legIndex ->
                val leg = array.getJSONObject(legIndex)
                val coordinates = leg.getJSONArray("coordinates")
                require(coordinates.length() > 0)
                TransitLeg(
                    mode = leg.getString("mode"),
                    line = leg.text("line"),
                    lineName = leg.text("lineName"),
                    tripName = leg.text("tripName"),
                    headsign = leg.text("headsign"),
                    from = leg.stop("from"),
                    to = leg.stop("to"),
                    departure = Instant.ofEpochMilli(leg.getLong("departure")),
                    arrival = Instant.ofEpochMilli(leg.getLong("arrival")),
                    meters = leg.getDouble("meters").also { require(it.isFinite() && it >= 0) },
                    points = (0 until coordinates.length()).map {
                        coordinates.getJSONArray(it).let { point -> MapPoint(point.getDouble(1), point.getDouble(0)) }
                    },
                    departureDelay = leg.delay("departureDelay"),
                    arrivalDelay = leg.delay("arrivalDelay"),
                    cancelled = leg.optBoolean("cancelled", false),
                    steps = leg.optJSONArray(
                        "steps"
                    )?.let { steps -> (0 until steps.length()).mapNotNull { routeStep(steps.optJSONObject(it)) } }.orEmpty(),
                    stops = leg.optJSONArray(
                        "stops"
                    )?.let { stops -> (0 until stops.length()).mapNotNull { passedStop(stops.optJSONObject(it)) } }.orEmpty(),
                    trip = if (leg.has("trip")) leg.text("trip") else null,
                    serviceDate = if (leg.has("serviceDate")) leg.text("serviceDate") else null,
                    rental = rental(leg.optJSONObject("rental")),
                    color = parseLineColor(leg.text("color")),
                    textColor = parseLineColor(leg.text("textColor")),
                    service = leg.text("service")
                ).also { require(!it.arrival.isBefore(it.departure)) }
            }
        }
        require(legs.isNotEmpty())
        TransitConnection(
            Instant.ofEpochMilli(connection.getLong("departure")),
            Instant.ofEpochMilli(connection.getLong("arrival")),
            legs,
            live = json.optString("schedule") == "realtime"
        )
            .also { require(!it.arrival.isBefore(it.departure)) }
    }
}

/** A rental from the operator's feed; only plain https links are kept, so the app never opens anything else from it. */
private fun rental(json: JSONObject?): Rental? = json?.let {
    Rental(
        system = it.text("system"),
        pickUp = it.text("pickUp"),
        dropOff = it.text("dropOff"),
        electric = it.optBoolean("electric", false),
        returnTo = it.text("returnTo")?.takeIf { value -> value == "station" || value == "same_station" },
        link = it.text("link")?.takeIf { link ->
            planningResult {
                URI(link)
            }.getOrNull()?.let { uri -> uri.scheme == "https" && uri.host != null && uri.userInfo == null } == true
        }
    )
}

/** The gateway's answer to /locate: {"place": {"lat": …, "lon": …}} or {"place": null}. */
internal fun roughPlace(json: JSONObject): MapPoint? {
    val place = json.optJSONObject("place") ?: return null
    return planningResult { MapPoint(place.getDouble("lat"), place.getDouble("lon")) }.getOrNull()
}

internal fun parseDataStatus(json: JSONObject): DataStatus {
    val release = json.optJSONObject("release")
    val timetable = release?.optJSONObject("timetable")
    fun day(key: String) = timetable?.text(key)?.let { planningResult { LocalDate.parse(it) }.getOrNull() }
    val planningArea = release?.text("planningArea")
    val areas = release?.optJSONObject("planningAreas")
    fun area(kind: String) = if (areas != null) areas.text(kind) else planningArea
    return DataStatus(
        maintenance = json.optBoolean("maintenance", false),
        releaseId = release?.text("id"),
        firstDay = day("firstDay"),
        lastDay = day("lastDay"),
        feedVersion = timetable?.text("feedVersion"),
        osmTimestamp = release?.text("osmTimestamp")?.let { planningResult { OffsetDateTime.parse(it).toInstant() }.getOrNull() },
        mapDate = release?.text("mapDate")?.let { planningResult { LocalDate.parse(it) }.getOrNull() },
        planningArea = planningArea,
        transitAttribution = release?.text("transitAttribution"),
        realtime = json.optBoolean("realtime", false),
        searchArea = area("search"),
        bicycleArea = area("bicycle"),
        transitArea = area("transit"),
        carArea = areas?.text("car"),
        regionalOnly = release?.optBoolean("regionalOnly", false) == true,
        rental = release?.optJSONObject("rental") != null,
        rentalAttribution = release?.optJSONObject("rental")?.text("attribution"),
        heights = release?.optBoolean("heights", false) == true,
        walk = release?.optBoolean("walk", false) == true
    )
}

/** The gateway's answer to /route; throws on anything that is no route. */
internal fun parseRoute(json: JSONObject): BicycleRoute {
    val coordinates = json.getJSONArray("coordinates")
    val steps = json.optJSONArray("steps")
    return BicycleRoute(
        points = (0 until coordinates.length()).map {
            coordinates.getJSONArray(it).let { point -> MapPoint(point.getDouble(1), point.getDouble(0)) }
        },
        meters = json.getDouble("meters"),
        seconds = json.getDouble("seconds"),
        steps = steps?.let { (0 until it.length()).mapNotNull { index -> routeStep(it.optJSONObject(index)) } }.orEmpty().withSameWays(),
        jams = json.optJSONObject("traffic")?.let(::jams),
        incidents = json.optJSONObject("incidents")?.let(::incidents)
    ).withWayShares(json).withClimb(json)
}

/** A step the app cannot place or does not know is left out rather than guessed. */
internal fun routeStep(json: JSONObject?): RouteStep? = planningResult {
    val at = json!!.getJSONArray("at")
    RouteStep(
        turn = Turn.valueOf(json.getString("turn")),
        street = json.optString("street").takeIf { !json.isNull("street") && it.isNotBlank() },
        point = MapPoint(at.getDouble(1), at.getDouble(0)),
        meters = json.getDouble("meters").takeIf { it.isFinite() && it >= 0 }!!,
        exit = json.optString("exit").takeIf { it.isNotBlank() },
        ref = json.sign("ref"),
        towards = json.sign("towards"),
        towardsRef = json.sign("towardsRef"),
        junction = json.sign("junction"),
        way = json.sign("way")?.let { way -> Way.entries.firstOrNull { it.name.lowercase() == way } }
    )
}.getOrNull()

/** The split of a bicycle route into ways for bicycles and roads, only when both are there and add up to its length. */
internal fun BicycleRoute.withWayShares(json: JSONObject): BicycleRoute {
    val bike = json.optDouble("bikeMeters").takeIf { it.isFinite() && it >= 0 }
    val road = json.optDouble("roadMeters").takeIf { it.isFinite() && it >= 0 }
    return if (bike != null && road != null && abs(bike + road - meters) <= 1.0) copy(bikeMeters = bike, roadMeters = road) else this
}

/** The climb of a bicycle route, only when both directions are there as whole metres. */
internal fun BicycleRoute.withClimb(json: JSONObject): BicycleRoute {
    val (up, down) = listOf("upMeters", "downMeters").map { key -> (json.opt(key) as? Int)?.takeIf { it >= 0 } }
    return if (up != null && down != null) copy(climb = Climb(up, down)) else this
}

/** A road number or sign text; long or odd values are left out rather than read aloud. */
private fun JSONObject.sign(key: String) =
    if (!has(key) || isNull(key)) null else optString(key).trim().takeIf { it.isNotEmpty() && it.length <= SIGN_MAX_LENGTH }

private fun JSONObject.text() = if (isNull("text")) "" else optString("text").trim()

/** A route's "incidents"; an entry the app cannot read is left out, lists it cannot read mean nothing is known. */
internal fun incidents(value: JSONObject): Incidents? {
    val closures = value.optJSONArray("closures")
    val notices = value.optJSONArray("notices")
    if (closures == null || notices == null) return null
    fun read(list: JSONArray, closed: Boolean) = (0 until list.length()).mapNotNull { index ->
        val entry = list.optJSONObject(index) ?: return@mapNotNull null
        val from = entry.optDouble("from", Double.NaN)
        val to = entry.optDouble("to", Double.NaN)
        val text = entry.text()
        val sensible = from.isFinite() && to.isFinite() && from >= 0 && to >= from && text.isNotEmpty()
        if (sensible) Incident(from, to, entry.sign("road"), entry.sign("kind"), text, closed) else null
    }
    val around = value.optJSONArray("avoided")?.let { avoided ->
        (0 until avoided.length()).mapNotNull { index ->
            avoided.optJSONObject(index)?.let { AvoidedClosure(it.sign("road"), it.text()) }
                ?.takeIf { it.road != null || it.text.isNotEmpty() }
        }
    }.orEmpty()
    return Incidents((read(closures, true) + read(notices, false)).sortedBy { it.fromMeters }, around)
}

/** The jams of a route's "traffic"; a jam the app cannot read is left out, a list it cannot read means nothing is known. */
internal fun jams(traffic: JSONObject): List<Jam>? {
    val list = traffic.optJSONArray("jams") ?: return null
    return (0 until list.length()).mapNotNull { index ->
        val jam = list.optJSONObject(index) ?: return@mapNotNull null
        val from = jam.optDouble("from", Double.NaN)
        val to = jam.optDouble("to", Double.NaN)
        val delay = jam.optDouble("delay", Double.NaN)
        val sensible = from.isFinite() && to.isFinite() && delay.isFinite() && from >= 0 && to > from && delay > 0
        if (sensible) Jam(from, to, delay, jam.sign("road"), jam.optString("kind") == "stationaryTraffic") else null
    }
}
