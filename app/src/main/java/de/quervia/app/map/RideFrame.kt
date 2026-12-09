package de.quervia.app.map

import de.quervia.app.data.MapPoint
import de.quervia.app.planner.Vehicle

/**
 * What the following camera keeps in view while riding: the vehicle and the track ahead of it, up to [ahead] metres, so more of
 * the map lies ahead of it than behind; from "Gleich aussteigen" on the whole track to the stop to get off at, and with a walk
 * after it that walk's first [walk] metres.
 */
internal fun rideFrame(vehicle: Vehicle, ahead: Double = RIDE_AHEAD_METERS, walk: Double = WALK_ON_METERS): List<MapPoint> {
    val track = if (vehicle.getOff) vehicle.ahead else vehicle.ahead.within(ahead)
    val onFoot = if (vehicle.getOff) vehicle.walk.within(walk) else emptyList()
    return listOf(vehicle.at) + track + onFoot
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

/** How much of the track ahead the map shows while riding: a stop or two in town, at street level. */
private const val RIDE_AHEAD_METERS = 800.0

/** Of the walk after getting off, enough to see which way it leaves the stop. */
private const val WALK_ON_METERS = 150.0
