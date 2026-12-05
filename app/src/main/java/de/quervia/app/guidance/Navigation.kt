package de.quervia.app.guidance

import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.LocationOutcome
import de.quervia.app.data.MapPoint
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.ceil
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

/**
 * One manoeuvre of a route: what to do at [point], then follow [street] for [meters]. By car the step may also name the road
 * number [ref], the destinations on the signs [towards] with their road number [towardsRef], and the motorway [junction].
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
    val junction: String? = null
)

/** Where the step leads: the street by name, else the road the signs name ("auf die A 3"). */
internal fun RouteStep.onto(): String = street?.let { " auf $it" } ?: (towardsRef ?: ref)?.let { " auf die $it" }.orEmpty()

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
        val towards = destinations(3).takeIf { it.isNotEmpty() }?.let { " Richtung ${it.joinToString(", ")}" }.orEmpty()
        return side + onto() + towards + junctionLabel()?.let { " – $it" }.orEmpty()
    }
    val on = onto()
    return when (turn) {
        Turn.DEPART -> if (on.isEmpty()) "Losfahren" else "Los$on"
        Turn.CONTINUE -> if (on.isEmpty()) "Geradeaus weiter" else "Weiter$on"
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
    val minutes = ceil(seconds / 60).toInt()
    return when {
        minutes < 60 -> "$minutes Min."
        minutes % 60 == 0 -> "${minutes / 60} Std."
        else -> "${minutes / 60} Std. ${minutes % 60} Min."
    }
}

/**
 * The duration in a field of the mode switch: "34 Min." or "1:32 Std.". Routes count started minutes like [durationLabel];
 * connections are rounded like their row in the list, so both say the same.
 */
internal fun switchDuration(seconds: Double, transit: Boolean): String {
    val minutes = if (transit) (seconds / 60).roundToInt() else ceil(seconds / 60).toInt()
    return if (minutes < 60) "$minutes Min." else String.format(java.util.Locale.GERMANY, "%d:%02d Std.", minutes / 60, minutes % 60)
}

/** Distances are shown in steps a rider can judge: 10 m below 100 m, 50 m below 1 km, then tenths of a kilometre. */
internal fun distanceLabel(meters: Double): String = when {
    meters < 95 -> "${max(0, (meters / 10).roundToInt() * 10)} m"
    meters < 975 -> "${(meters / 50).roundToInt() * 50} m"
    else -> String.format(java.util.Locale.GERMANY, "%.1f km", meters / 1000)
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
    val arrived: Boolean
)

/**
 * Follows a rider along one route. Fixes are placed on the nearest stretch of the route ahead; the position never jumps
 * back by more than a few metres, so one stray fix does not undo progress, and fixes less precise than [maxAccuracy] are ignored.
 */
internal class Navigator(private val route: BicycleRoute, val maxAccuracy: Float = 50f, private val closeFollow: Double = CLOSE_FOLLOW) {
    private val origin = route.points.first()
    private val metersPerLon = 111_320.0 * cos(Math.toRadians(origin.latitude))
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
            remainingMeters = remaining, remainingSeconds = remaining / speed,
            arrived = remaining < ARRIVED || dist(project(fix.point), xy.last()) < ARRIVED
        ).also { progress = it }
    }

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
                    Math.toDegrees(atan2(dx, dy)).mod(360.0)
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

    private fun project(p: MapPoint) = (p.longitude - origin.longitude) * metersPerLon to (p.latitude - origin.latitude) * 110_574.0
    private fun unproject(q: Pair<Double, Double>) =
        MapPoint(origin.latitude + q.second / 110_574.0, origin.longitude + q.first / metersPerLon)
    private fun dist(a: Pair<Double, Double>, b: Pair<Double, Double>) = hypot(a.first - b.first, a.second - b.second)

    private fun meters(a: MapPoint, b: MapPoint): Double {
        val dLat = Math.toRadians(b.latitude - a.latitude)
        val dLon = Math.toRadians(b.longitude - a.longitude)
        val h = sin(dLat / 2).pow(2) + cos(Math.toRadians(a.latitude)) * cos(Math.toRadians(b.latitude)) * sin(dLon / 2).pow(2)
        return 2 * 6_371_000.0 * asin(sqrt(min(1.0, h)))
    }

    companion object {
        const val CLOSE_FOLLOW = 150.0
        private const val BACKTRACK = 15.0
        private const val LOOKAHEAD = 400.0

        /** How far a fix may lie from the route and still count as on it. */
        internal const val OFF_ROUTE = 40.0
        private const val PASSED = 5.0
        private const val ARRIVED = 25.0
    }
}
