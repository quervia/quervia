package de.quervia.app.guidance

import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.EARTH_RADIUS_METERS
import de.quervia.app.data.FULL_CIRCLE_DEGREES
import de.quervia.app.data.Jam
import de.quervia.app.data.LocationOutcome
import de.quervia.app.data.METERS_PER_DEGREE_LATITUDE
import de.quervia.app.data.METERS_PER_KILOMETER
import de.quervia.app.data.MILLIS_PER_SECOND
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

/**
 * The kind of way a step without a street name leads onto, as the own service tells it from the map's road class. On foot [STAIRS]
 * also come with a street name.
 */
internal enum class Way { CYCLEWAY, PATH, TRACK, SERVICE, ROAD, STAIRS }

/**
 * One manoeuvre of a route: what to do at [point], then follow [street] for [meters]. By car the step may also name the road
 * number [ref], the destinations on the signs [towards] with their road number [towardsRef], and the motorway [junction].
 * By bicycle a step without a street name may name the kind of [way] it leads onto; [sameWay] when the step before it was
 * on the same kind of unnamed way. On foot stairs are always a step of their own.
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

/** Whether there is nothing to do at the step: the way only goes on, and not onto stairs. */
internal val RouteStep.goesOn get() = (turn == Turn.CONTINUE || turn == Turn.DEPART) && way != Way.STAIRS

/** Whether the way begins with something to do: on stairs. */
private val List<RouteStep>.startsOnStairs get() = firstOrNull()?.let { it.turn == Turn.DEPART && !it.goesOn } == true

/** Marks each step that stays on the same kind of unnamed way as the step before it. */
internal fun List<RouteStep>.withSameWays(): List<RouteStep> = mapIndexed { index, step ->
    val before = getOrNull(index - 1)
    step.copy(sameWay = step.street == null && step.way != null && before?.street == null && before?.way == step.way)
}

internal fun durationLabel(seconds: Double) = durationMinutes(shownMinutes(seconds))

/** [space] joins a minutes-only label. With hours, each number stays with its unit and the pairs may wrap. */
internal fun durationMinutes(minutes: Int, space: Char = ' '): String {
    val hours = minutes / MINUTES_PER_HOUR
    val rest = minutes % MINUTES_PER_HOUR
    return when {
        hours == 0 -> "$minutes${space}Min."
        rest == 0 -> "$hours${NBSP}Std."
        else -> "$hours${NBSP}Std. $rest${NBSP}Min."
    }
}

internal fun spokenDuration(minutes: Int): String {
    fun spokenMinutes(count: Int) = if (count == 1) "eine Minute" else "$count Minuten"
    val hours = minutes / MINUTES_PER_HOUR
    val rest = minutes % MINUTES_PER_HOUR
    if (hours == 0) return spokenMinutes(minutes)
    val spokenHours = if (hours == 1) "1 Stunde" else "$hours Stunden"
    return if (rest == 0) spokenHours else "$spokenHours ${spokenMinutes(rest)}"
}

/** Match the list's nearest minute for transit and the preview's started minute for road routes. */
internal fun switchMinutes(seconds: Double, transit: Boolean) =
    if (transit) (seconds / SECONDS_PER_MINUTE).roundToInt() else shownMinutes(seconds)

/** As short as the switch needs it, so that no field breaks its duration: „48 Min.“, from one hour „2:35 h“. */
internal fun switchDuration(seconds: Double, transit: Boolean): String {
    val minutes = switchMinutes(seconds, transit)
    if (minutes < MINUTES_PER_HOUR) return durationMinutes(minutes, NBSP)
    return "${minutes / MINUTES_PER_HOUR}:${"%02d".format(Locale.ROOT, minutes % MINUTES_PER_HOUR)}${NBSP}h"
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
) {
    /** [next] and all steps after it, each with how far ahead of the rider it comes. */
    val ahead get() = listOf(next to metersToNext) + upcoming.map { (step, after) -> step to metersToNext + after }
}

/**
 * Follows a rider along one route, travelled at [pace]. Fixes are placed on the nearest stretch of the route ahead; the position
 * never jumps back by more than a few metres, so one stray fix does not undo progress, and fixes less precise than [maxAccuracy]
 * are ignored.
 */
internal class Navigator(
    private val route: BicycleRoute,
    pace: Pace = Pace.BICYCLE,
    val maxAccuracy: Float = 50f,
    private val reached: Reached = pace.reached
) {
    private val closeFollow = max(CLOSE_FOLLOW, pace.announcing.thenWithin)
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
        if (route.steps.startsOnStairs) add(route.steps.first() to 0.0)
        for (step in route.steps.drop(1)) {
            val at = snap(project(step.point), from, Double.MAX_VALUE).along
            add(step to at)
            from = at
        }
        add(RouteStep(Turn.ARRIVE, null, route.points.last(), 0.0) to total)
    }

    /** Up to where a start on stairs is the next thing to do: the first position is rarely right at the start. */
    private val startUntil = if (route.steps.startsOnStairs) min(START_SHOWN, steps[1].second / 2) else 0.0

    /** How long the way is that holds nothing to do any more but to arrive. */
    private val lastStretch = (total - (steps.lastOrNull { (step, _) -> !step.goesOn && step.turn != Turn.ARRIVE }?.second ?: 0.0))
        .coerceIn(SHORTEST_LAST_STRETCH, LONGEST_LAST_STRETCH)
    private val held = reached.leaps?.let { RoutePlace(xy.last(), reached.destination, it, pace.speeds.max) }
    private var lastFix = 0L
    private var traveled = 0.0
    var progress: NavigationProgress? = null
        private set

    /** [now]: when [fix] came, in milliseconds; a second after the one before where nothing is said. */
    fun update(fix: LocationOutcome.Fix, now: Long = lastFix + MILLIS_PER_SECOND): NavigationProgress? {
        if ((fix.accuracyMeters ?: 0f) > maxAccuracy) return progress
        lastFix = now
        val hit = place(fix, now)
        // Off the route a fix says nothing about progress along it.
        if (hit.distance <= OFF_ROUTE) traveled = max(traveled, hit.along)
        val index = steps.indexOfFirst { (step, at) ->
            (if (step.turn == Turn.DEPART) startUntil else at) > traveled + reached.manoeuvre
        }.let { if (it < 0) steps.lastIndex else it }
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
            remainingMeters = remaining, remainingSeconds = remaining / speed + jams.delayAfter(traveled),
            arrived = arrived(fix, remaining),
            jam = jams.firstOrNull()?.aheadOf(traveled),
            nextJam = jams.firstOrNull { it.fromMeters > traveled }?.aheadOf(traveled),
            upcoming = steps.drop(index + 1).map { it.first to it.second - max(at, min(traveled, startUntil)) },
            incident = route.incidents?.onRoute?.firstOrNull { it.toMeters > traveled }?.aheadOf(traveled),
            nextIncident = route.incidents?.onRoute?.firstOrNull { it.fromMeters > traveled }?.aheadOf(traveled),
            traveledShare = if (total > 0) min(traveled, total) / total else 0.0
        ).also { progress = it }
    }

    /** Near the end of the way, or right beside the destination: a poor position may never come to lie at the end of the way. */
    private fun arrived(fix: LocationOutcome.Fix, remaining: Double): Boolean {
        val strays = (fix.accuracyMeters ?: 0f) * (reached.leaps?.strays ?: 0.0)
        return remaining < reached.destination ||
            (remaining < reached.destinationWayLeft && dist(project(fix.point), xy.last()) < max(reached.destination, strays))
    }

    /** Where on the route ahead [at] lies. */
    private fun place(at: Pair<Double, Double>) = snap(at, traveled - BACKTRACK, traveled + LOOKAHEAD)
        .takeIf { it.distance <= OFF_ROUTE } ?: snap(at, traveled - BACKTRACK, Double.MAX_VALUE)

    /** As [place], but a place much farther along may have to hold first ([RoutePlace]). */
    private fun place(fix: LocationOutcome.Fix, now: Long): Hit {
        val at = project(fix.point)
        val held = held ?: return place(at)
        held.move(at, now)
        val accuracy = (fix.accuracyMeters ?: 0f).toDouble()
        return if (reached.leaps == Leaps.HELD) walked(held, at, accuracy) else driven(held, at, accuracy)
    }

    /**
     * By bicycle and car a leap has to hold, unless the position cannot be so wrong that it fits the way on. Before the last stretch
     * it only has to fit the next position too: held longer, it would pass the turn right behind a short cut unnamed.
     */
    private fun driven(held: RoutePlace, at: Pair<Double, Double>, accuracy: Double): Hit {
        val reach = traveled + held.driven
        val hit = place(at)
        val near = snap(at, traveled - BACKTRACK, reach, exactly = true)
        val here = snap(held.average, traveled - LAGS, reach, exactly = true)
        val far = place(held.average).takeIf { it.along > reach }
        val stayed = held.hasStayed(OnWay(max(traveled, here.along), here.distance), accuracy)
        val farther = held.isFarther(here.onWay, far?.onWay, accuracy)
        val clearly = held.isClearly(near.onWay, hit.onWay, accuracy)
        val repeated = held.isRepeated(leaps = hit.along > reach)
        // Before the first position the rider may be anywhere on the way.
        val first = progress == null
        val leaps = hit.along > reach && (total - hit.along < lastStretch || !(first || repeated))
        val mostOff = OFF_ROUTE + if (first) 0.0 else accuracy
        return when {
            stayed -> Hit(xy.last(), total, 0.0, near.bearing)
            !leaps || clearly || farther || near.distance > mostOff -> hit
            near.distance > OFF_ROUTE -> Hit(at, traveled, hit.distance, near.bearing)
            else -> near
        }
    }

    /** On foot every leap has to hold. */
    private fun walked(walk: RoutePlace, at: Pair<Double, Double>, accuracy: Double): Hit {
        val near = snap(at, traveled - BACKTRACK, traveled + walk.reach)
        val here = snap(walk.average, traveled - BACKTRACK, traveled + walk.reach)
        val far = place(walk.average).takeIf { it.along > traveled + walk.reach }
        val gap = far != null && near.distance > OFF_ROUTE && far.along - traveled <= walk.reachAfterGap
        return when {
            walk.hasStayed(OnWay(max(traveled, here.along), here.distance), accuracy) -> Hit(xy.last(), total, 0.0, near.bearing)
            gap || walk.isFarther(here.onWay, far?.onWay, accuracy) -> checkNotNull(far)
            // Not off the route: only where on it is still open.
            far != null && near.distance > OFF_ROUTE -> Hit(at, traveled, far.distance, near.bearing)
            else -> near.also { walk.goOn(it.along - traveled) }
        }
    }

    private data class Hit(val point: Pair<Double, Double>, val along: Double, val distance: Double, val bearing: Double) {
        val onWay get() = OnWay(along, distance)
    }

    /** The place nearest to [p] on the stretches between [from] and [to]; [exactly]: no farther than [to] on the last of them. */
    private fun snap(p: Pair<Double, Double>, from: Double, to: Double, exactly: Boolean = false): Hit {
        var best: Hit? = null
        for (i in 0 until xy.size - 1) {
            if (along[i + 1] < from || along[i] > to) continue
            val (ax, ay) = xy[i]
            val (bx, by) = xy[i + 1]
            val dx = bx - ax
            val dy = by - ay
            val length = dx * dx + dy * dy
            val last = if (exactly && along[i + 1] > to) (to - along[i]) / (along[i + 1] - along[i]) else 1.0
            val t = if (length == 0.0) 0.0 else min(last, max(0.0, ((p.first - ax) * dx + (p.second - ay) * dy) / length))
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

    companion object {
        private const val CLOSE_FOLLOW = 150.0
        private const val BACKTRACK = 15.0
        private const val LOOKAHEAD = 400.0

        /** The averaged position of a vehicle lies behind it, in metres of the way. */
        private const val LAGS = 100.0

        /** So far before the end no straying position makes a leap an arrival; nearer than the shorter one it always may. */
        private const val LONGEST_LAST_STRETCH = 150.0
        private const val SHORTEST_LAST_STRETCH = 50.0

        /** How far along a start on stairs is still shown and named. */
        private const val START_SHOWN = 10.0

        /** How far a fix may lie from the route and still count as on it. */
        internal const val OFF_ROUTE = 40.0
    }
}

/** A jam is only partly ahead while driving through it; the rest of its delay is what is still to come. */
private fun List<Jam>.delayAfter(traveled: Double) =
    sumOf { it.delaySeconds * min(1.0, (it.toMeters - traveled) / (it.toMeters - it.fromMeters)) }

private fun dist(a: Pair<Double, Double>, b: Pair<Double, Double>) = hypot(a.first - b.first, a.second - b.second)

private fun meters(a: MapPoint, b: MapPoint): Double {
    val dLat = Math.toRadians(b.latitude - a.latitude)
    val dLon = Math.toRadians(b.longitude - a.longitude)
    val h = sin(dLat / 2).pow(2) + cos(Math.toRadians(a.latitude)) * cos(Math.toRadians(b.latitude)) * sin(dLon / 2).pow(2)
    return 2 * EARTH_RADIUS_METERS * asin(sqrt(min(1.0, h)))
}
