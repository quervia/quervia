package de.quervia.app.planner

import de.quervia.app.data.METERS_PER_DEGREE_LATITUDE
import de.quervia.app.data.MapPoint
import de.quervia.app.data.metersPerDegreeLongitude
import de.quervia.app.guidance.TransitProgress
import de.quervia.app.guidance.TransitStage
import de.quervia.app.guidance.goneRide
import de.quervia.app.transit.LineColors
import de.quervia.app.transit.LineState
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.TransitLeg
import de.quervia.app.transit.lineColors

/**
 * How a stretch of the route is drawn. Line colour only for a ride of the trip that is still ahead or running ([RIDE]); what lies
 * behind is grey ([RIDDEN], [WALKED]); an offer dashed in its line colour, the way to it lighter dots ([OFFERED_WALK]); a
 * cancelled or unreachable ride a thin grey line; a ride without a track shape a thin straight line in its colour. Walking is
 * dotted, the bicycle a solid ink band, the car the only hollow one, its edges grey where it is driven ([DRIVEN]). Only an offer
 * is dashed, as its pill is.
 */
internal enum class RouteLook { RIDE, RIDDEN, OFFERED, CANCELLED, SCHEMATIC, WALK, WALKED, OFFERED_WALK, BIKE, CAR, DRIVEN }

/**
 * A line's pill drawn on the route: its [label] in [state], standing on its own [leg], as near to [at] as the map allows; the ride
 * boarded first or next is [nearBoarding], its pill as close past the stop where it is boarded as it may stand.
 */
internal data class RoutePill(
    val label: String,
    val line: LineColors,
    val state: LineState,
    val at: MapPoint,
    val nearBoarding: Boolean = false,
    val leg: List<MapPoint> = emptyList()
)

/**
 * What the map draws of a connection: the stretches, the pills on them, the vehicle and the names of its stops; by bicycle or car
 * in the guidance the point of the next manoeuvre, [turn]. Where the trip ends with a ride, the stop it is left at is the
 * destination the map marks, at the end of its track: [rideEnd].
 */
internal data class MapRoute(
    val legs: List<MapLeg>,
    val pills: List<RoutePill> = emptyList(),
    val vehicle: Vehicle? = null,
    val labels: List<StopLabel> = emptyList(),
    val turn: MapPoint? = null,
    val rideEnd: MapPoint? = null
) {
    /** Where the map marks the [destination]: at the end of the last ride's track where the trip ends with one. */
    fun destinationMark(destination: MapPoint?): MapPoint? = destination?.let { rideEnd ?: it }
}

/**
 * The connection as the map draws it. In planning ([progress] null) every ride is ahead and carries its pill on its own track, the
 * first one near the stop where it is boarded. In the guidance what lies behind the rider at [rider] is grey, the ride
 * the rider is on grey up to the vehicle, and a ride gone for sure and what comes after it thin and grey, with the walks that only
 * lead to it; a walk whose stage is over is not drawn at all. Only a cancelled ride carries its pill there.
 */
internal fun TransitConnection.mapRoute(progress: TransitProgress?, rider: MapPoint?, replacement: Replacement? = null): MapRoute {
    val stage = progress?.stage
    val current = stage?.let(::legOf) ?: -1
    val gone = progress?.goneRide()
    val drawn = mutableListOf<MapLeg>()
    var vehicle: Vehicle? = null
    // The ride the replacement stands in for stays on the map, thin and grey, until the replacement is taken.
    replacement?.broken?.takeIf { it.points.size >= 2 }?.let { drawn += it.mapLeg(RouteLook.CANCELLED, it.points) }
    legs.forEachIndexed { i, leg ->
        if (leg.points.size < 2) return@forEachIndexed
        val ahead = lookAhead(i, gone, replacement)
        when {
            i < current && leg.walking -> Unit
            i < current -> drawn += leg.mapLeg(behind(ahead), leg.points)
            i == current && rider != null && stage !is TransitStage.Wait -> {
                val (before, after, heading) = splitAt(leg.points, rider, progress?.rideMeters)
                drawn += leg.mapLeg(behind(ahead), before)
                drawn += leg.mapLeg(ahead, after)
                if (stage is TransitStage.Ride) vehicle = vehicleOn(stage, after, heading)
            }
            else -> drawn += leg.mapLeg(ahead, leg.points)
        }
    }
    val boarding = nextBoarding(stage, gone)
    // First, so the route still ends where the trip does.
    drawn.addAll(0, listOfNotNull(walkLink(stage, boarding, rider, progress?.rideMeters, replacement)))
    val planned = withCalledOff(progress, replacement).routePills(planning = progress == null, current, boarding, gone)
    val pills = replacement?.let { replacedPills(planned, it, current, boarding) } ?: planned
    return MapRoute(drawn, pills, vehicle, stopLabels(stage, gone, replacement), rideEnd = rideEnd)
}

/** Where the trip's last ride ends, if it ends with one. */
private val TransitConnection.rideEnd: MapPoint?
    get() = legs.lastOrNull()?.takeIf { it.drawnRide }?.points?.last()

/**
 * How leg [i] is drawn while it lies ahead: offered where the [replacement] offers it; a walk that only leads to a ride gone for
 * sure since [gone], or on from it, leads nowhere now and is grey like that ride.
 */
private fun TransitConnection.lookAhead(i: Int, gone: Int?, replacement: Replacement?): RouteLook {
    val leg = legs[i]
    val nextRide by lazy { (i until legs.size).firstOrNull { !legs[it].onStreet } ?: legs.size }
    return when {
        replacement?.offers(leg) == true -> RouteLook.OFFERED
        leg.walking && replacement == null && gone != null && nextRide >= gone -> RouteLook.WALKED
        else -> leg.lookAhead(gone != null && i >= gone)
    }
}

/**
 * A ride the live data calls off keeps its timetable leg, and only the problem says it does not run: here it is cancelled. An
 * offered [replacement] carries the broken ride's pill itself.
 */
private fun TransitConnection.withCalledOff(progress: TransitProgress?, replacement: Replacement?): TransitConnection {
    val off = progress?.problem?.takeIf { it.certain && it.cancelled && replacement == null }?.leg ?: return this
    return copy(legs = legs.mapIndexed { i, leg -> if (i == off) leg.copy(cancelled = true) else leg })
}

/** The leg a stage of the guidance is on; past the last one at the destination. */
internal fun TransitConnection.legOf(stage: TransitStage) = when (stage) {
    is TransitStage.Walk -> stage.leg
    is TransitStage.Wait -> stage.leg
    is TransitStage.Ride -> stage.leg
    TransitStage.Arrived -> legs.size
}

/**
 * The pills on the route, each on its own track: in [planning] each running ride's, the first near the stop where it is boarded.
 * In the guidance only the cancelled pill on a cancelled ride ahead (by timetable or live), and the pill of the ride boarded next
 * ([boarding]) near its stop, as what to do there; a ride out of reach since [gone] carries none.
 */
private fun TransitConnection.routePills(planning: Boolean, current: Int, boarding: Int?, gone: Int?): List<RoutePill> {
    // In planning the pill of the first ride that runs stands where it is boarded.
    val first = legs.indexOfFirst { it.drawnRide && !it.cancelled }
    return legs.mapIndexedNotNull { i, leg ->
        val line = leg.lineColors()
        when {
            !leg.drawnRide -> null
            leg.cancelled && i >= current -> RoutePill(
                leg.lineLabel,
                line,
                LineState.CANCELLED,
                if (planning) middle(leg.points) else nearStart(leg.points),
                leg = leg.points
            )
            leg.cancelled || (gone != null && i >= gone) -> null
            planning && i != first -> RoutePill(leg.lineLabel, line, LineState.AHEAD, middle(leg.points), leg = leg.points)
            planning || i == boarding -> RoutePill(
                leg.lineLabel,
                line,
                LineState.AHEAD,
                leg.points.first(),
                nearBoarding = true,
                leg = leg.points
            )
            else -> null
        }
    }
}

/** A ride with a course on the map. */
internal val TransitLeg.drawnRide get() = !onStreet && points.size >= 2

/** The ride boarded next: on the way to its stop or waiting there; none once it is gone for sure ([gone]). */
internal fun TransitConnection.nextBoarding(stage: TransitStage?, gone: Int? = null) = when (stage) {
    is TransitStage.Walk -> (stage.leg until legs.size).firstOrNull { !legs[it].onStreet }
    is TransitStage.Wait -> stage.leg
    else -> null
}?.takeIf { gone == null || it < gone }

/** How a leg is drawn while it lies ahead: walking dotted, cycling in ink, a ride gone for sure thin and grey. */
private fun TransitLeg.lookAhead(gone: Boolean) = when {
    walking -> RouteLook.WALK
    cycling -> RouteLook.BIKE
    cancelled || gone -> RouteLook.CANCELLED
    points.size <= 2 -> RouteLook.SCHEMATIC
    else -> RouteLook.RIDE
}

/** The same stretch once it lies behind: walking as grey dots, everything else a grey line; a gone ride stays as it is. */
private fun behind(look: RouteLook) = when (look) {
    RouteLook.WALK, RouteLook.WALKED, RouteLook.OFFERED_WALK -> RouteLook.WALKED
    RouteLook.CANCELLED -> RouteLook.CANCELLED
    else -> RouteLook.RIDDEN
}

private fun TransitLeg.mapLeg(look: RouteLook, points: List<MapPoint>) = MapLeg(
    points,
    street = onStreet,
    line = if (onStreet) null else lineColors(),
    cycled = cycling,
    look = look
)

/**
 * [points] cut where [at] lies nearest to them, or [meters] along them where the rider's metres on the line are known: the part
 * before, the part after (both holding the cut point) and the bearing of the track there in degrees from north.
 */
internal fun splitAt(points: List<MapPoint>, at: MapPoint, meters: Double? = null): Triple<List<MapPoint>, List<MapPoint>, Double> {
    if (meters != null) return splitAtMeters(points, meters)
    val perLon = metersPerDegreeLongitude(at.latitude)
    fun x(p: MapPoint) = p.longitude * perLon
    fun y(p: MapPoint) = p.latitude * METERS_PER_DEGREE_LATITUDE
    var best = 0
    var bestShare = 0.0
    var bestDistance = Double.MAX_VALUE
    for (i in 0 until points.size - 1) {
        val a = points[i]
        val b = points[i + 1]
        val dx = x(b) - x(a)
        val dy = y(b) - y(a)
        val length = dx * dx + dy * dy
        val share = if (length == 0.0) 0.0 else (((x(at) - x(a)) * dx + (y(at) - y(a)) * dy) / length).coerceIn(0.0, 1.0)
        val px = x(a) + dx * share - x(at)
        val py = y(a) + dy * share - y(at)
        val distance = px * px + py * py
        if (distance < bestDistance) {
            bestDistance = distance
            best = i
            bestShare = share
        }
    }
    return cutAt(points, best, bestShare)
}

internal const val FULL_TURN = 360.0
