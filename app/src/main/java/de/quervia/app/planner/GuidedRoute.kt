package de.quervia.app.planner

import de.quervia.app.data.BicycleRoute
import de.quervia.app.guidance.NavigationProgress
import de.quervia.app.guidance.Pace
import de.quervia.app.guidance.Turn
import de.quervia.app.map.metersBetween

/**
 * A bicycle or car route as the map draws it: in planning ([progress] null) whole in ink; in the guidance what lies behind the
 * rider grey, and the next manoeuvre marked until the destination is reached.
 */
internal fun BicycleRoute.mapRoute(pace: Pace, progress: NavigationProgress?): MapRoute {
    val (ahead, behind) = when (pace) {
        Pace.BICYCLE -> RouteLook.BIKE to RouteLook.RIDDEN
        Pace.CAR -> RouteLook.CAR to RouteLook.DRIVEN
    }
    return when {
        points.size < 2 -> MapRoute(emptyList())
        progress == null -> MapRoute(listOf(MapLeg(points, street = false, look = ahead)))
        else -> {
            // The guidance measures the route on the sphere, the map flat: the same share of the way is the same place.
            val (before, after) = splitAtMeters(points, progress.traveledShare * points.zipWithNext(::metersBetween).sum())
            val turn = progress.next.takeIf { !progress.arrived && it.turn != Turn.ARRIVE }?.point
            MapRoute(listOf(MapLeg(before, street = false, look = behind), MapLeg(after, street = false, look = ahead)), turn = turn)
        }
    }
}
