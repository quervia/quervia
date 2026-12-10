package de.quervia.app.map

import de.quervia.app.data.MapPoint
import de.quervia.app.planner.Vehicle

/**
 * What the following camera keeps in view while riding: the whole track ahead of the vehicle, which begins where it is and ends at
 * the stop to get off at, the stop the rider acts at next; from "Gleich aussteigen" on, with a walk after it, also that walk's
 * first [walk] metres.
 */
internal fun rideFrame(vehicle: Vehicle, walk: Double = WALK_ON_METERS): List<MapPoint> {
    val onFoot = if (vehicle.getOff) vehicle.walk.within(walk) else emptyList()
    return vehicle.ahead + onFoot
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
