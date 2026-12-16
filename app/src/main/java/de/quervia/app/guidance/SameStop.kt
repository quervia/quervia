package de.quervia.app.guidance

import de.quervia.app.data.MapPoint
import de.quervia.app.map.metersBetween
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.TransitLeg
import de.quervia.app.transit.TransitStop
import java.time.Duration

/**
 * Whether this leg leaves from the same stop as [other]. A search from here names a stop with an id of its own feed or none at
 * all, so the same name and platform, or the same spot, count as well.
 */
internal fun TransitLeg.leavesWhere(other: TransitLeg): Boolean =
    sameStop(from, points.firstOrNull(), other.from, other.points.firstOrNull())

/**
 * Whether this walk goes from where [other] starts to where it ends: the same stop or spot at each end. A name alone does not
 * count here, as one station's name stands for platforms minutes apart.
 */
private fun TransitLeg.sameWayAs(other: TransitLeg): Boolean =
    sameSpot(from, points.firstOrNull(), other.from, other.points.firstOrNull()) &&
        sameSpot(to, points.lastOrNull(), other.to, other.points.lastOrNull())

private fun sameSpot(x: TransitStop?, p: MapPoint?, y: TransitStop?, q: MapPoint?): Boolean =
    x?.id != null && x.id == y?.id || p != null && q != null && metersBetween(p, q) <= SAME_STOP_METERS

private fun sameStop(x: TransitStop?, p: MapPoint?, y: TransitStop?, q: MapPoint?): Boolean = x != null &&
    y != null &&
    (
        x.id != null &&
            x.id == y.id ||
            x.name == y.name &&
            x.platform == y.platform ||
            p != null &&
            q != null &&
            metersBetween(p, q) <= SAME_STOP_METERS
        )

/**
 * This connection with each walk that goes the way of a walk in [followed], from the same stop to the same stop, timed as that
 * walk and still reaching its ride when it did: one walk has one time on screen. The timetable may time one way differently
 * within a trip and from a stop searched from (Köln Dom/Hbf to Köln Hbf: 3 minutes between two feeds, 5 as a footpath inside
 * one). A walk keeps its own time where the followed one would begin before the leg ahead of it ends, or before the connection
 * leaves.
 */
internal fun TransitConnection.walkedAs(followed: TransitConnection): TransitConnection {
    val walks = followed.legs.filter { it.walking }
    val timed = legs.mapIndexed { index, leg ->
        val same = walks.firstOrNull { leg.walking && it.sameWayAs(leg) }
        val free = legs.getOrNull(index - 1)?.arrival ?: departure
        val start = same?.let { leg.arrival.minus(Duration.between(it.departure, it.arrival)) }
            ?.takeIf { it != leg.departure && !it.isBefore(free) }
        start?.let { leg.copy(departure = it) } ?: leg
    }
    if (timed == legs) return this
    return copy(departure = if (timed.first() !== legs.first()) timed.first().departure else departure, legs = timed)
}

private const val SAME_STOP_METERS = 30.0
