package de.quervia.app.planner

import de.quervia.app.data.MapPoint
import de.quervia.app.guidance.TransitStage
import de.quervia.app.transit.LineColors
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.lineColors

/**
 * The vehicle while the rider is on board: a disc in the line's colours at [at], its chevron turned to [heading], the bearing of
 * the track there in degrees from north. [ahead] is the track from it to the stop to get off at, [getOff] whether that stop comes
 * next, and [walk] the way on foot from there, where the trip goes on walking.
 */
internal data class Vehicle(
    val at: MapPoint,
    val heading: Double,
    val line: LineColors,
    val ahead: List<MapPoint> = emptyList(),
    val getOff: Boolean = false,
    val walk: List<MapPoint> = emptyList()
)

/** The vehicle of [stage]'s ride at the start of the track [after] it, running at [heading]. */
internal fun TransitConnection.vehicleOn(stage: TransitStage.Ride, after: List<MapPoint>, heading: Double): Vehicle {
    val walk = legs.getOrNull(stage.leg + 1)?.takeIf { it.walking }?.points.orEmpty()
    return Vehicle(after.first(), heading, legs[stage.leg].lineColors(), after, stage.getOffNext || stage.exitSoon, walk)
}
