package de.quervia.app.planner

import de.quervia.app.data.BicycleRoute
import de.quervia.app.guidance.Navigation
import de.quervia.app.guidance.NavigationProgress
import de.quervia.app.guidance.Pace
import de.quervia.app.guidance.TransitStage
import de.quervia.app.guidance.Turn
import de.quervia.app.guidance.goneRide
import de.quervia.app.map.metersBetween
import de.quervia.app.transit.TravelMode
import de.quervia.app.transit.lineColors
import de.quervia.app.transit.mapStops

/** How a route on the street is travelled in this mode; null for transit. */
internal val TravelMode.pace get() = when (this) {
    TravelMode.BICYCLE -> Pace.BICYCLE
    TravelMode.CAR -> Pace.CAR
    TravelMode.WALK -> Pace.WALK
    TravelMode.TRANSIT -> null
}

/**
 * A bicycle, car or walking route as the map draws it, on foot as dots: in planning ([progress] null) whole in ink; in the
 * guidance what lies behind the rider grey, and the next manoeuvre marked until the destination is reached.
 */
internal fun BicycleRoute.mapRoute(pace: Pace, progress: NavigationProgress?): MapRoute {
    val (ahead, behind) = when (pace) {
        Pace.BICYCLE -> RouteLook.BIKE to RouteLook.RIDDEN
        Pace.CAR -> RouteLook.CAR to RouteLook.DRIVEN
        Pace.WALK -> RouteLook.WALK to RouteLook.WALKED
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

/** The guided route as the map draws it: the connection with its rides, else the street route as it is travelled. */
internal fun Navigation.mapRoute(): MapRoute = connection?.mapRoute(
    transit,
    rider,
    replan?.takeIf { it.pending }?.replaced?.let { Replacement(it.trips, it.ride, it.cancelled) }
) ?: route.mapRoute(pace, progress)

/** The stops of the guided connection, and on board those the vehicle passes, grey once behind it; none on a street route. */
internal fun Navigation.mapStops(): List<MapStop> {
    val connection = connection ?: return emptyList()
    val stage = transit?.stage
    val riding = stage as? TransitStage.Ride
    val passed = riding?.let { aboard ->
        aboard.ride.stops.mapIndexed { n, stop ->
            MapStop(stop.point, aboard.ride.lineColors(), ridden = n < aboard.nextStop, passed = true)
        }
    }
    return connection.mapStops(transit?.goneRide(), stage?.let(connection::legOf) ?: -1, aboard = riding != null) + passed.orEmpty()
}

/**
 * All the map of the guidance knows: what is guided and where it ends. What the planning beside it holds, e.g. another destination
 * from a link or an opened place, never gets there. A route followed without a chosen place ends at its last point.
 */
internal fun Navigation.mapState() =
    PlannerState(navigation = this, destination = goal ?: route.points.lastOrNull()?.let { Endpoint(it, destination) })
