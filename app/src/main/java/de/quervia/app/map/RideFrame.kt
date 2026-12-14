package de.quervia.app.map

import de.quervia.app.data.MapPoint
import de.quervia.app.planner.Vehicle

/**
 * What the following camera keeps in view while riding: the vehicle where it is and the stop to get off at, the stop the rider
 * acts at next, at the end of the track ahead; from "Gleich aussteigen" on, with a walk after it, also that walk's first [walk]
 * metres. The track between them is not framed: on a long or winding ride it would push the map out to a whole region.
 */
internal fun rideFrame(vehicle: Vehicle, walk: Double = WALK_ON_METERS): List<MapPoint> {
    val onFoot = if (vehicle.getOff) vehicle.walk.within(walk) else emptyList()
    return listOf(vehicle.at) + listOfNotNull(vehicle.ahead.lastOrNull()) + onFoot
}

/** The points from the first on, as far as [meters] along them reach. */
internal fun List<MapPoint>.within(meters: Double): List<MapPoint> {
    var left = meters
    return take(1) + zipWithNext().takeWhile { (a, b) ->
        val reached = left > 0
        left -= metersBetween(a, b)
        reached
    }.map { it.second }
}

/** Of the walk after getting off, enough to see which way it leaves the stop. */
private const val WALK_ON_METERS = 150.0
