package de.quervia.app.planner

import de.quervia.app.data.MapPoint
import de.quervia.app.guidance.TransitStage
import de.quervia.app.guidance.platformLabel
import de.quervia.app.transit.TransitConnection

/**
 * A stop's name on the route: [next] is the stop the rider acts at next, in bold with its [action] below it; the others are
 * quiet. The [platform] stands on a line of its own below the name, in the regular weight.
 */
internal data class StopLabel(
    val at: MapPoint,
    val text: String,
    val next: Boolean = false,
    val action: String? = null,
    val platform: String? = null,
    val rank: NameRank = if (next) NameRank.NEXT else NameRank.TRANSFER
) {
    /** The lines of the name as the map sets them, top to bottom. */
    val lines get() = listOfNotNull(text, platform, action)
}

/**
 * Which stop names the map keeps first where room is short: the stop acted at next, in a vehicle where the next ride is boarded
 * after it, where an offered ride is boarded, the destination, the transfers, then the stops a ride only passes.
 */
internal enum class NameRank { NEXT, BOARD_NEXT, OFFER, DESTINATION, TRANSFER, PASSED }

/**
 * The names of the stops the trip boards and leaves at, and while riding of the stops on the ride still ahead of the vehicle.
 * The stop the rider acts at next stands out: the stop to board at on the way there, the stop to get off at in the vehicle, with
 * "Aussteigen" below it. What lies behind the rider has no name: neither the stops of the stages over, nor where the ride the
 * rider is on was boarded. Each carries its [NameRank]: in a vehicle the stop where the next ride is boarded, and the boarding
 * stop of the first ride a [replacement] offers, rank right after the next one.
 */
internal fun TransitConnection.stopLabels(stage: TransitStage?, gone: Int?, replacement: Replacement?): List<StopLabel> {
    val labels = mutableListOf<StopLabel>()
    val nextBoard = nextBoarding(stage, gone)
    val ride = stage as? TransitStage.Ride
    val riding = ride?.leg
    val current = stage?.let(::legOf) ?: -1
    val offered = replacement?.let { r -> legs.indexOfFirst { r.offers(it) && it.points.size >= 2 } }?.takeIf { it >= 0 }
    val last = legs.indexOfLast { it.drawnRide }
    // In a vehicle: the ride boarded after getting off.
    val boardAfter = riding?.let { rideAfter(it, gone) }
    legs.forEachIndexed { i, leg ->
        if (leg.onStreet || leg.points.size < 2 || i < current) return@forEachIndexed
        leg.from?.takeIf { i != riding }?.let { from ->
            labels += StopLabel(
                leg.points.first(),
                from.name,
                next = i == nextBoard,
                platform = from.platform?.let(::platformLabel),
                rank = ranked(i == nextBoard, boardingRank(i, offered, boardAfter))
            )
        }
        if (ride != null && i == riding) labels += ride.stopsAhead()
        leg.to?.let { to ->
            labels += StopLabel(
                leg.points.last(),
                to.name,
                next = i == riding,
                action = "Aussteigen".takeIf { i == riding },
                rank = ranked(i == riding, if (i == last) NameRank.DESTINATION else NameRank.TRANSFER)
            )
        }
    }
    // Where two rides meet at one stop of one name, the name keeps the higher rank.
    return labels.groupBy { it.at to it.text }.values.map { same -> same.minBy { it.rank } }
}

/** The first ride after leg [i], where it still runs and is not [gone]. */
private fun TransitConnection.rideAfter(i: Int, gone: Int?) =
    (i + 1 until legs.size).firstOrNull { legs[it].drawnRide }?.takeIf { (gone == null || it < gone) && !legs[it].cancelled }

/** The names of the stops the ride passes still ahead of the vehicle. */
private fun TransitStage.Ride.stopsAhead() =
    ride.stops.drop(nextStop.coerceAtLeast(0)).mapNotNull { stop -> stop.name?.let { StopLabel(stop.point, it, rank = NameRank.PASSED) } }

/** The rank of the name where ride [i] is boarded, other than the next: the [offered] ride's, the one boarded [after] getting off. */
private fun boardingRank(i: Int, offered: Int?, after: Int?) = when (i) {
    offered -> NameRank.OFFER
    after -> NameRank.BOARD_NEXT
    else -> NameRank.TRANSFER
}

/** The rank of a stop's name: first where it is acted at [next], else [otherwise]. */
private fun ranked(next: Boolean, otherwise: NameRank) = if (next) NameRank.NEXT else otherwise
