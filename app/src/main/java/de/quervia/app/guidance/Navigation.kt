package de.quervia.app.guidance

import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.EARTH_RADIUS_METERS
import de.quervia.app.data.FULL_CIRCLE_DEGREES
import de.quervia.app.data.Incident
import de.quervia.app.data.Jam
import de.quervia.app.data.LocationOutcome
import de.quervia.app.data.METERS_PER_DEGREE_LATITUDE
import de.quervia.app.data.METERS_PER_KILOMETER
import de.quervia.app.data.MINUTES_PER_HOUR
import de.quervia.app.data.MapPoint
import de.quervia.app.data.SECONDS_PER_MINUTE
import de.quervia.app.data.metersPerDegreeLongitude
import java.util.Locale
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

internal enum class Turn {
    DEPART,
    CONTINUE,
    SLIGHT_LEFT,
    LEFT,
    SHARP_LEFT,
    SLIGHT_RIGHT,
    RIGHT,
    SHARP_RIGHT,
    UTURN,
    ROUNDABOUT,
    KEEP_LEFT,
    KEEP_RIGHT,
    ARRIVE
}

/** The kind of way a step without a street name leads onto, as the own service tells it from the map's road class. */
internal enum class Way { CYCLEWAY, PATH, TRACK, SERVICE, ROAD }

/**
 * One manoeuvre of a route: what to do at [point], then follow [street] for [meters]. By car the step may also name the road
 * number [ref], the destinations on the signs [towards] with their road number [towardsRef], and the motorway [junction].
 * By bicycle a step without a street name may name the kind of [way] it leads onto; [sameWay] when the step before it was
 * on the same kind of unnamed way.
 */
internal data class RouteStep(
    val turn: Turn,
    val street: String?,
    val point: MapPoint,
    val meters: Double,
    val exit: String? = null,
    val ref: String? = null,
    val towards: String? = null,
    val towardsRef: String? = null,
    val junction: String? = null,
    val way: Way? = null,
    val sameWay: Boolean = false
)

/** Marks each step that stays on the same kind of unnamed way as the step before it. */
internal fun List<RouteStep>.withSameWays(): List<RouteStep> = mapIndexed { index, step ->
    val before = getOrNull(index - 1)
    step.copy(sameWay = step.street == null && step.way != null && before?.street == null && before?.way == step.way)
}

/**
 * Where the step leads: the street by name, else the road the signs name ("auf die A 3"), else the kind of way without a name
 * („auf den Radweg“, „auf den Weg“, and „, weiter auf dem Radweg“ when the same kind of way goes on after a turn).
 */
internal fun RouteStep.onto(): String = street?.let { " auf $it" } ?: (towardsRef ?: ref)?.let { " auf die $it" } ?: wayName()?.let {
    if (sameWay) ", weiter auf dem $it" else " auf den $it"
}.orEmpty()

/** The kind of way a rider can tell apart; service roads and other roads without a name are not named. */
private fun RouteStep.wayName(): String? = when (way) {
    Way.CYCLEWAY -> "Radweg"
    Way.PATH, Way.TRACK -> "Weg"
    Way.SERVICE, Way.ROAD, null -> null
}

/** Signs list destinations separated by commas or semicolons; a few are enough to recognise the sign. */
internal fun RouteStep.destinations(limit: Int): List<String> =
    towards?.split(',', ';')?.map { it.trim() }?.filter { it.isNotEmpty() }?.distinct()?.take(limit).orEmpty()

/** Motorway interchanges are named as such ("Kreuz Köln-Ost"), every other junction is an exit. */
internal fun RouteStep.junctionLabel(): String? = junction?.let {
    if (it.startsWith("Kreuz") || it.startsWith("Dreieck") || it.startsWith("Autobahn")) it else "Ausfahrt $it"
}

internal fun RouteStep.instruction(): String {
    if (turn == Turn.KEEP_LEFT || turn == Turn.KEEP_RIGHT) {
        val side = if (turn == Turn.KEEP_LEFT) "Links halten" else "Rechts halten"
        val towards = destinations(limit = 3).takeIf { it.isNotEmpty() }?.let { " Richtung ${it.joinToString(", ")}" }.orEmpty()
        return side + onto() + towards + junctionLabel()?.let { " – $it" }.orEmpty()
    }
    val on = onto()
    return when (turn) {
        Turn.DEPART -> if (on.isEmpty()) "Losfahren" else "Los$on"
        Turn.CONTINUE -> when {
            on.isEmpty() -> "Geradeaus weiter"
            sameWay && wayName() != null -> "Weiter auf dem ${wayName()}"
            else -> "Weiter$on"
        }
        Turn.SLIGHT_LEFT -> "Leicht links$on"
        Turn.LEFT -> "Links abbiegen$on"
        Turn.SHARP_LEFT -> "Scharf links$on"
        Turn.SLIGHT_RIGHT -> "Leicht rechts$on"
        Turn.RIGHT -> "Rechts abbiegen$on"
        Turn.SHARP_RIGHT -> "Scharf rechts$on"
        Turn.UTURN -> "Wenden$on"
        Turn.ROUNDABOUT -> (exit?.let { "Im Kreisverkehr $it. Ausfahrt" } ?: "In den Kreisverkehr") + on
        Turn.KEEP_LEFT, Turn.KEEP_RIGHT -> error("handled above")
        Turn.ARRIVE -> "Zum Ziel"
    }
}

/** Started minutes; from an hour on as hours and minutes, which long car routes need. */
internal fun durationLabel(seconds: Double): String {
    val minutes = shownMinutes(seconds)
    return when {
        minutes < MINUTES_PER_HOUR -> "$minutes Min."
        minutes % MINUTES_PER_HOUR == 0 -> "${minutes / MINUTES_PER_HOUR} Std."
        else -> "${minutes / MINUTES_PER_HOUR} Std. ${minutes % MINUTES_PER_HOUR} Min."
    }
}

/**
 * The duration in a field of the mode switch, in the words of the summary above it but short: "34 Min.", "1 Std. 32" (the
 * minutes without their unit), "2 Std."; never broken. Routes count started minutes like [durationLabel]; connections are rounded
 * like their row in the list, so both say the same.
 */
internal fun switchDuration(seconds: Double, transit: Boolean): String {
    val minutes = if (transit) (seconds / SECONDS_PER_MINUTE).roundToInt() else shownMinutes(seconds)
    return if (minutes < MINUTES_PER_HOUR) {
        "$minutes${NBSP}Min."
    } else {
        val rest = minutes % MINUTES_PER_HOUR
        "${minutes / MINUTES_PER_HOUR}${NBSP}Std." + if (rest > 0) "$NBSP$rest" else ""
    }
}

/** Distances are shown and spoken in steps a rider can judge: 10 m below 100 m, 50 m below 1 km, then tenths of a kilometre. */
internal object DistanceSteps {
    /** 95 m would round to 100 m, which is already the next step; 975 m likewise to 1 km. */
    const val FINE_BELOW_METERS = 95
    const val COARSE_BELOW_METERS = 975
    const val FINE_METERS = 10
    private const val COARSE_METERS = 50
    const val TENTHS_PER_KILOMETER = 10
    private const val METERS_PER_TENTH_KILOMETER = 100

    fun fine(meters: Double) = (meters / FINE_METERS).roundToInt() * FINE_METERS

    fun coarse(meters: Double) = (meters / COARSE_METERS).roundToInt() * COARSE_METERS

    fun tenthsOfKilometer(meters: Double) = (meters / METERS_PER_TENTH_KILOMETER).roundToInt()
}

internal fun distanceLabel(meters: Double): String = when {
    meters < DistanceSteps.FINE_BELOW_METERS -> "${max(0, DistanceSteps.fine(meters))} m"
    meters < DistanceSteps.COARSE_BELOW_METERS -> "${DistanceSteps.coarse(meters)} m"
    else -> String.format(Locale.GERMANY, "%.1f km", meters / METERS_PER_KILOMETER)
}

internal data class NavigationProgress(
    val position: MapPoint,
    val bearing: Double,
    val offRouteMeters: Double,
    val next: RouteStep,
    val metersToNext: Double,
    /** The manoeuvre right after [next] when it follows closely enough to prepare for both, and how far after [next] it comes. */
    val then: RouteStep?,
    val thenAfterMeters: Double?,
    val remainingMeters: Double,
    val remainingSeconds: Double,
    val arrived: Boolean,
    /** The next jam not yet passed, and how far ahead it begins (0 inside it). */
    val jam: JamAhead? = null,
    /** The next jam not yet reached, also while inside another one. */
    val nextJam: JamAhead? = null,
    /** The steps after [next], each with how far after [next] it comes, however far: the row below the head and across the rows below. */
    val upcoming: List<Pair<RouteStep, Double>> = emptyList(),
    /** The next closure, roadworks or accident not yet passed, and how far ahead it begins (0 inside it). */
    val incident: IncidentAhead? = null,
    /** The next one not yet reached, also while inside another one. */
    val nextIncident: IncidentAhead? = null,
    /** The share of the route's length the rider has come, 0 to 1. */
    val traveledShare: Double = 0.0
)

/**
 * Follows a rider along one route. Fixes are placed on the nearest stretch of the route ahead; the position never jumps
 * back by more than a few metres, so one stray fix does not undo progress, and fixes less precise than [maxAccuracy] are ignored.
 */
internal class Navigator(private val route: BicycleRoute, val maxAccuracy: Float = 50f, private val closeFollow: Double = CLOSE_FOLLOW) {
    private val origin = route.points.first()
    private val metersPerLon = metersPerDegreeLongitude(origin.latitude)
    private val xy = route.points.map(::project)

    // Lengths on the sphere: the flat projection around the first point is off by several percent on a route across Germany.
    private val along = DoubleArray(
        xy.size
    ).also { a -> for (i in 1 until xy.size) a[i] = a[i - 1] + meters(route.points[i - 1], route.points[i]) }
    private val total = along.last()
    private val speed = if (route.seconds > 0) total / route.seconds else 4.5
    private val steps: List<Pair<RouteStep, Double>> = buildList {
        var from = 0.0
        for (step in route.steps.drop(1)) {
            val at = snap(project(step.point), from, Double.MAX_VALUE).along
            add(step to at)
            from = at
        }
        add(RouteStep(Turn.ARRIVE, null, route.points.last(), 0.0) to total)
    }
    private var traveled = 0.0
    var progress: NavigationProgress? = null
        private set

    fun update(fix: LocationOutcome.Fix): NavigationProgress? {
        if ((fix.accuracyMeters ?: 0f) > maxAccuracy) return progress
        val hit = snap(project(fix.point), traveled - BACKTRACK, traveled + LOOKAHEAD)
            .takeIf { it.distance <= OFF_ROUTE } ?: snap(project(fix.point), traveled - BACKTRACK, Double.MAX_VALUE)
        // Off the route a fix says nothing about progress along it.
        if (hit.distance <= OFF_ROUTE) traveled = max(traveled, hit.along)
        val index = steps.indexOfFirst { it.second > traveled + PASSED }.let { if (it < 0) steps.lastIndex else it }
        val (next, at) = steps[index]
        val following = steps.getOrNull(index + 1)?.takeIf { it.second - at < closeFollow }
        val remaining = max(0.0, total - traveled)
        val jams = route.jams.orEmpty().filter { it.toMeters > traveled }
        return NavigationProgress(
            // Away from the route the rider is shown where they are, not on the route they left.
            position = when {
                hit.distance > OFF_ROUTE -> fix.point
                hit.along < traveled -> unproject(pointAt(traveled))
                else -> unproject(hit.point)
            },
            bearing = hit.bearing, offRouteMeters = hit.distance,
            next = next,
            metersToNext = max(
                0.0,
                at - traveled
            ),
            then = following?.first, thenAfterMeters = following?.let { it.second - at },
            remainingMeters = remaining, remainingSeconds = remaining / speed + delayAhead(jams),
            arrived = remaining < ARRIVED || dist(project(fix.point), xy.last()) < ARRIVED,
            jam = jams.firstOrNull()?.let(::ahead),
            nextJam = jams.firstOrNull { it.fromMeters > traveled }?.let(::ahead),
            upcoming = steps.drop(index + 1).map { it.first to it.second - at },
            incident = route.incidents?.onRoute?.firstOrNull { it.toMeters > traveled }?.let(::ahead),
            nextIncident = route.incidents?.onRoute?.firstOrNull { it.fromMeters > traveled }?.let(::ahead),
            traveledShare = if (total > 0) min(traveled, total) / total else 0.0
        ).also { progress = it }
    }

    /** A jam is only partly ahead while driving through it; the rest of its delay is what is still to come. */
    private fun delayAhead(jams: List<Jam>) =
        jams.sumOf { it.delaySeconds * min(1.0, (it.toMeters - traveled) / (it.toMeters - it.fromMeters)) }

    private fun ahead(jam: Jam) = JamAhead(jam, max(0.0, jam.fromMeters - traveled))

    private fun ahead(incident: Incident) = IncidentAhead(incident, max(0.0, incident.fromMeters - traveled))

    private data class Hit(val point: Pair<Double, Double>, val along: Double, val distance: Double, val bearing: Double)

    private fun snap(p: Pair<Double, Double>, from: Double, to: Double): Hit {
        var best: Hit? = null
        for (i in 0 until xy.size - 1) {
            if (along[i + 1] < from || along[i] > to) continue
            val (ax, ay) = xy[i]
            val (bx, by) = xy[i + 1]
            val dx = bx - ax
            val dy = by - ay
            val length = dx * dx + dy * dy
            val t = if (length == 0.0) 0.0 else min(1.0, max(0.0, ((p.first - ax) * dx + (p.second - ay) * dy) / length))
            val q = (ax + t * dx) to (ay + t * dy)
            val d = dist(p, q)
            if (best == null || d < best.distance) {
                best = Hit(
                    q,
                    along[i] + t * (along[i + 1] - along[i]),
                    d,
                    Math.toDegrees(atan2(dx, dy)).mod(FULL_CIRCLE_DEGREES)
                )
            }
        }
        return best ?: Hit(xy.first(), 0.0, dist(p, xy.first()), 0.0)
    }

    private fun pointAt(distance: Double): Pair<Double, Double> {
        val i = (1 until xy.size).firstOrNull { along[it] >= distance } ?: return xy.last()
        val t = if (along[i] == along[i - 1]) 0.0 else (distance - along[i - 1]) / (along[i] - along[i - 1])
        return (xy[i - 1].first + t * (xy[i].first - xy[i - 1].first)) to (xy[i - 1].second + t * (xy[i].second - xy[i - 1].second))
    }

    private fun project(p: MapPoint) =
        (p.longitude - origin.longitude) * metersPerLon to (p.latitude - origin.latitude) * METERS_PER_DEGREE_LATITUDE
    private fun unproject(q: Pair<Double, Double>) =
        MapPoint(origin.latitude + q.second / METERS_PER_DEGREE_LATITUDE, origin.longitude + q.first / metersPerLon)
    private fun dist(a: Pair<Double, Double>, b: Pair<Double, Double>) = hypot(a.first - b.first, a.second - b.second)

    private fun meters(a: MapPoint, b: MapPoint): Double {
        val dLat = Math.toRadians(b.latitude - a.latitude)
        val dLon = Math.toRadians(b.longitude - a.longitude)
        val h = sin(dLat / 2).pow(2) + cos(Math.toRadians(a.latitude)) * cos(Math.toRadians(b.latitude)) * sin(dLon / 2).pow(2)
        return 2 * EARTH_RADIUS_METERS * asin(sqrt(min(1.0, h)))
    }

    companion object {
        const val CLOSE_FOLLOW = 150.0
        private const val BACKTRACK = 15.0
        private const val LOOKAHEAD = 400.0

        /** How far a fix may lie from the route and still count as on it. */
        internal const val OFF_ROUTE = 40.0
        private const val PASSED = 5.0
        private const val ARRIVED = 25.0

        /** Steps after the next kept for the rows: the one after it upright, a few more across. */
    }
}
