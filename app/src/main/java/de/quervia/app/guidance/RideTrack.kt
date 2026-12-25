package de.quervia.app.guidance

import de.quervia.app.data.EARTH_RADIUS_METERS
import de.quervia.app.data.LocationOutcome
import de.quervia.app.data.METERS_PER_DEGREE_LATITUDE
import de.quervia.app.data.MapPoint
import de.quervia.app.data.metersPerDegreeLongitude
import de.quervia.app.transit.Expected
import de.quervia.app.transit.TransitLeg
import java.time.Duration
import java.time.Instant
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Where a rider is along one ride. Precise fixes are laid onto the ride's line and turned into metres along it; every
 * stop gets its metres once. While such fixes come in, they alone say which stops lie behind and when the ride ends, so a
 * vehicle that runs later than the timetable or the live data know is followed where it really is. Comparing the metres with
 * the timetable gives the observed delay; without fixes on the line (tunnel, underground, a fix beside the line) the clock goes
 * on with it instead of the delay from the feed.
 */
internal class RideTrack(private val leg: TransitLeg) {
    private val origin = leg.points.first()
    private val metersPerLon = metersPerDegreeLongitude(origin.latitude)
    private val xy = leg.points.map(::project)

    // Lengths on the sphere, as in Navigator: a flat projection is off by several percent on a long train ride.
    private val along = DoubleArray(
        xy.size
    ).also { a -> for (i in 1 until xy.size) a[i] = a[i - 1] + meters(leg.points[i - 1], leg.points[i]) }
    private val total = along.last()

    /** Metres along the line of each passed stop, in their order; a stop never lies before the one ahead of it. */
    val stopMeters: List<Double> = buildList {
        var from = 0.0
        for (stop in leg.stops) {
            from = nearest(project(stop.point), from).first
            add(from)
        }
    }

    // The timetable along the line: when the vehicle is due at which metre (seconds since the epoch).
    private val knots: List<Pair<Double, Double>> = buildList {
        add(0.0 to leg.departure.epochSecond.toDouble())
        leg.stops.forEachIndexed { k, stop -> add(stopMeters[k] to stop.arrival.epochSecond.toDouble()) }
        add(total to leg.arrival.epochSecond.toDouble())
    }

    /** The furthest metre a fix on the line has reached; it never goes back. */
    var traveled = 0.0
        private set
    private var lastOnLine: Instant? = null

    /** Seconds the vehicle runs behind the timetable at the last fix on the line; null before the first one after departure. */
    var delay: Long? = null
        private set

    /** The last delays the service had told when [delay] was seen: what it tells later is newer than the position. */
    var seenAfter: Expected? = null
        private set

    /** When the last precise fix came, on the line or not. */
    var lastFix: Instant? = null
        private set

    /** Since when precise fixes lie away from the line ahead without a break; null while the last one is on it. */
    var awaySince: Instant? = null
        private set

    /** Where the last precise fix put the rider. */
    var lastPoint: MapPoint? = null
        private set

    fun update(fix: LocationOutcome.Fix?, now: Instant, told: Expected? = null) {
        if (fix == null || (fix.accuracyMeters ?: 0f) > PRECISE_ENOUGH) return
        lastFix = now
        lastPoint = fix.point
        val at = locate(project(fix.point))
        if (at == null) {
            if (awaySince == null) awaySince = now
            return
        }
        awaySince = null
        traveled = max(traveled, at)
        lastOnLine = now
        // Waiting at the stop before the planned departure says nothing about the vehicle.
        if (!now.isBefore(leg.departure)) {
            observe(now)
            seenAfter = told
        }
    }

    /**
     * The ride [shown] on a longer [leg] that starts with its line, as when the rider stays in the vehicle past the stop
     * they meant to get off at: what the fixes have shown so far stays.
     */
    constructor(leg: TransitLeg, shown: RideTrack) : this(leg) {
        traveled = shown.traveled
        lastOnLine = shown.lastOnLine
        delay = shown.delay
        seenAfter = shown.seenAfter
        lastFix = shown.lastFix
        awaySince = shown.awaySince
        lastPoint = shown.lastPoint
    }

    /** A precise fix on the line came in lately: the position decides, not the clock. */
    fun onLine(now: Instant) = lastOnLine?.let { Duration.between(it, now).seconds <= FRESH_SECONDS } == true

    /** The vehicle has left stop [k] behind: a bit past it, so the stop counts once the vehicle moves on, not while it stands there. */
    fun passed(k: Int) = traveled >= stopMeters[k] + PASSED_BY

    /** How far the line goes on to the stop to get off at. */
    val metersToExit get() = max(0.0, total - traveled)

    /** At the stop to get off at, where the line ends. */
    val atExit get() = traveled >= total - min(AT_EXIT, total / 2)

    private fun observe(now: Instant) {
        val seen = now.epochSecond - due(traveled)
        // Standing at a stop the vehicle may just wait for its departure, which the timetable here does not know: up to DWELL
        // of it is not taken as delay. Elsewhere the difference is the delay; a vehicle ahead of time is taken as on time.
        val atStop = stopMeters.any { abs(traveled - it) <= STOP_ZONE }
        val value = if (atStop) max(min(delay?.toDouble() ?: (seen - DWELL), seen), seen - DWELL) else seen
        delay = max(0L, value.roundToLong())
    }

    /** When the vehicle is due at metre [m]; where several stops share a metre, the latest of them. */
    private fun due(m: Double): Double {
        val k = knots.indexOfLast { it.first <= m }.coerceAtLeast(0)
        val (m0, t0) = knots[k]
        val (m1, t1) = knots.getOrNull(k + 1) ?: return t0
        return if (m1 <= m0) t0 else t0 + (t1 - t0) * (min(m, m1) - m0) / (m1 - m0)
    }

    /**
     * The metre of [p] on the line ahead, or null when it is too far from it. The first stretch close enough wins, not the closest
     * one further on, so a line that passes the same place twice is not followed to its second pass.
     */
    private fun locate(p: Pair<Double, Double>): Double? {
        var best: Pair<Double, Double>? = null
        var first = 0.0
        for (i in 0 until xy.size - 1) {
            if (along[i + 1] < traveled - BACKTRACK) continue
            if (best != null && along[i] > first + LOCAL) break
            val (a, d) = onSegment(p, i)
            if (d > ON_LINE) continue
            if (best == null) first = a
            if (best == null || d < best.second) best = a to d
        }
        return best?.first
    }

    private fun nearest(p: Pair<Double, Double>, from: Double): Pair<Double, Double> {
        var best: Pair<Double, Double>? = null
        for (i in 0 until xy.size - 1) {
            if (along[i + 1] < from) continue
            val hit = onSegment(p, i).let { (a, d) -> max(a, from) to d }
            if (best == null || hit.second < best.second) best = hit
        }
        return best ?: (from to 0.0)
    }

    /** Metres along the line of the point on segment [i] closest to [p], and how far [p] is from it. */
    private fun onSegment(p: Pair<Double, Double>, i: Int): Pair<Double, Double> {
        val (ax, ay) = xy[i]
        val (bx, by) = xy[i + 1]
        val dx = bx - ax
        val dy = by - ay
        val length = dx * dx + dy * dy
        val t = if (length == 0.0) 0.0 else min(1.0, max(0.0, ((p.first - ax) * dx + (p.second - ay) * dy) / length))
        return along[i] + t * (along[i + 1] - along[i]) to hypot(p.first - (ax + t * dx), p.second - (ay + t * dy))
    }

    private fun project(p: MapPoint) =
        (p.longitude - origin.longitude) * metersPerLon to (p.latitude - origin.latitude) * METERS_PER_DEGREE_LATITUDE

    private fun meters(a: MapPoint, b: MapPoint): Double {
        val dLat = Math.toRadians(b.latitude - a.latitude)
        val dLon = Math.toRadians(b.longitude - a.longitude)
        val h = sin(dLat / 2).pow(2) + cos(Math.toRadians(a.latitude)) * cos(Math.toRadians(b.latitude)) * sin(dLon / 2).pow(2)
        return 2 * EARTH_RADIUS_METERS * asin(sqrt(min(1.0, h)))
    }

    private companion object {
        const val PRECISE_ENOUGH = 40f

        /** A fix further from the line is not on this ride: a parallel road, a wrong train, or a poor fix. */
        const val ON_LINE = 100.0
        const val FRESH_SECONDS = 45L
        const val PASSED_BY = 100.0
        const val AT_EXIT = 150.0
        const val STOP_ZONE = 150.0
        const val DWELL = 60.0
        const val BACKTRACK = 50.0
        const val LOCAL = 300.0
    }
}
