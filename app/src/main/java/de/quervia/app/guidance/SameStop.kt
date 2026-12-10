package de.quervia.app.guidance

import de.quervia.app.map.metersBetween
import de.quervia.app.transit.TransitLeg

/**
 * Whether this leg leaves from the same stop as [other]. A search from here names a stop with an id of its own feed or none at
 * all, so the same name and platform, or the same spot, count as well.
 */
internal fun TransitLeg.leavesWhere(other: TransitLeg): Boolean {
    val (x, y) = from to other.from
    val (p, q) = points.firstOrNull() to other.points.firstOrNull()
    return x != null &&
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
}

private const val SAME_STOP_METERS = 30.0
