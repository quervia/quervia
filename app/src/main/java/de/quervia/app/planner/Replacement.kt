package de.quervia.app.planner

import de.quervia.app.transit.LineState
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.TransitLeg
import de.quervia.app.transit.lineColors

/**
 * A replacement offered and not taken yet: the trips it keeps as planned ([kept]), and the ride it stands in for ([broken]), with
 * its cancelled pill when it was [cancelled]; out of reach it carries none.
 */
internal data class Replacement(val kept: Set<String>, val broken: TransitLeg, val cancelled: Boolean) {
    fun offers(leg: TransitLeg) = !leg.onStreet && leg.trip !in kept

    fun brokenPill() = broken.takeIf { cancelled && it.points.size >= 2 }
        ?.let { RoutePill(it.lineLabel, it.lineColors(), LineState.CANCELLED, nearStart(it.points), leg = it.points) }
}

/** The further new rides of a replacement carry their offered pill on their own track; the one boarded next stands near its stop. */
private fun TransitConnection.offeredPills(replacement: Replacement, current: Int, boarding: Int?): List<RoutePill> =
    legs.indices.filter { it > current && it != boarding && legs[it].points.size >= 2 && replacement.offers(legs[it]) }
        .map { RoutePill(legs[it].lineLabel, legs[it].lineColors(), LineState.OFFERED, nearStart(legs[it].points), leg = legs[it].points) }

/**
 * The pills while a replacement is offered: the ride boarded next is the replacement's, so its pill near the stop is an offer until
 * it is taken; the broken ride keeps its cancelled pill and the further new rides carry offered ones.
 */
internal fun TransitConnection.replacedPills(
    planned: List<RoutePill>,
    replacement: Replacement,
    current: Int,
    boarding: Int?
): List<RoutePill> {
    val boardsOffer = boarding != null && replacement.offers(legs[boarding])
    return planned.map { if (boardsOffer && it.nearBoarding) it.copy(state = LineState.OFFERED) else it } +
        listOfNotNull(replacement.brokenPill()) + offeredPills(replacement, current, boarding)
}
