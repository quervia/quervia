package de.quervia.app.guidance

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.TransitLeg
import de.quervia.app.transit.clock
import de.quervia.app.transit.goneState
import de.quervia.app.transit.minutes
import de.quervia.app.transit.tightTransfer
import de.quervia.app.ui.Quervia
import de.quervia.app.ui.SEP
import java.time.Duration
import java.time.Instant

/** Before getting off with a ride ahead: the walk to it and its departure, or that it is gone. */
@Composable
internal fun GetOffRow(connection: TransitConnection, transit: TransitProgress, stage: TransitStage.Ride, now: Instant, offered: Int?) {
    val legs = connection.legs
    val next = (stage.leg + 1 until legs.size).firstOrNull { !legs[it].onStreet }?.takeIf { it != offered } ?: return
    if (next == transit.goneRide()) {
        GoneTransferRow(
            stage,
            legs[next],
            transit.times.getOrNull(next)?.departure ?: legs[next].departure,
            transit.problem?.shown,
            transit.cancelledAt(next)
        )
        return
    }
    val between = (stage.leg + 1 until next).map { legs[it] }
    val meters = between.sumOf { it.meters }
    TransferStrip(
        transferStrip(connection, transit, stage, next, now),
        walkTo = legs[next].from?.name?.takeIf { meters >= 1.0 },
        walk = listOfNotNull(minutes(between.walkSeconds()), stepDistanceLabel(meters)).joinToString(SEP)
    )
}

private fun List<TransitLeg>.walkSeconds() = sumOf { Duration.between(it.departure, it.arrival).seconds }

/**
 * The departure of the ride of leg [next], changed to from the one of [stage]; tight also where it is only so by the times the guidance
 * decides by.
 */
internal fun transferStrip(
    connection: TransitConnection,
    transit: TransitProgress,
    stage: TransitStage.Ride,
    next: Int,
    now: Instant
): DepartureStrip {
    val ride = transit.times.getOrNull(stage.leg)
    val times = transit.times.getOrNull(next)
    val walk = connection.legs.subList(stage.leg + 1, next).walkSeconds()
    val strip = departureStrip(connection.legs[next], times, now, ride?.arrival ?: stage.arrival, walk)
    if (ride == null || times == null) return strip
    return strip.copy(tight = strip.tight || tightTransfer(Duration.between(ride.arrives, times.leaves).seconds, walk))
}

/** Before getting off, a connecting ride gone for sure: no transfer to make, struck through and muted, without its minutes. */
@Composable
private fun GoneTransferRow(stage: TransitStage.Ride, next: TransitLeg, departure: Instant, gone: String?, cancelled: Boolean) {
    val colors = Quervia.colors
    val where =
        listOfNotNull(next.from?.name?.takeIf { it != stage.ride.to?.name }, next.from?.platform?.let(::platformLabel), clock(departure))
    val text = "ab ${where.joinToString(", ")}"
    GuidanceRow(Modifier.testTag("transferNext").inViewWhenPlaced(Unit).semantics(mergeDescendants = true) {}) {
        Text("Umstieg", style = Quervia.type.body, fontWeight = FontWeight.Medium, color = colors.muted)
        RidePill(next, next.goneState(cancelled))
        Text(
            struckPart(text, text, colors.muted),
            style = Quervia.type.body,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.weight(1f).semantics { contentDescription = "$text. ${gone.orEmpty()}" }
        )
    }
}
