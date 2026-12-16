package de.quervia.app.planner

import de.quervia.app.data.MapPoint
import de.quervia.app.guidance.TransitStage
import de.quervia.app.map.metersBetween
import de.quervia.app.transit.TransitConnection

/**
 * On the way to the stop where ride [boarding] is boarded, the dotted link from the [rider] to what is left of the walk there, at
 * its nearest point, or, with no walk left, to the stop; none where the rider is within [LINK_LEAST_METERS] of it. Lighter while
 * the ride is an offer not taken yet. [meters] is how far along the walk the rider is, where known.
 */
internal fun TransitConnection.walkLink(
    stage: TransitStage?,
    boarding: Int?,
    rider: MapPoint?,
    meters: Double?,
    replacement: Replacement?
): MapLeg? {
    val toStop = stage is TransitStage.Walk || stage is TransitStage.Wait
    if (boarding == null || rider == null || !toStop) return null
    val current = legOf(stage)
    // The nearest point of each walk left: on the one walked now where the rider stands on it, on those ahead where it comes closest.
    val nearest = (current until boarding).filter { legs[it].walking && legs[it].points.size >= 2 }.mapNotNull { i ->
        val walked = i == current && stage is TransitStage.Walk
        splitAt(legs[i].points, rider, meters.takeIf { walked }).second.takeIf { !walked || it.size >= 2 }?.firstOrNull()
    }
        .ifEmpty { listOfNotNull(legs[boarding].points.firstOrNull()) }
        .minByOrNull { metersBetween(it, rider) }
        ?.takeIf { metersBetween(it, rider) > LINK_LEAST_METERS }
    val offered = replacement?.offers(legs[boarding]) == true
    return nearest?.let { MapLeg(listOf(rider, it), street = true, look = if (offered) RouteLook.OFFERED_WALK else RouteLook.WALK) }
}

/** Closer than this to the walk or the stop, in metres, the rider needs no link to it. */
private const val LINK_LEAST_METERS = 10.0
