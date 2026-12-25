package de.quervia.app.guidance

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import de.quervia.app.transit.ON_TIME
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.TransitLeg
import de.quervia.app.transit.clock
import de.quervia.app.transit.delayWords
import de.quervia.app.transit.minutes
import de.quervia.app.transit.ownState
import de.quervia.app.transit.platformWord
import de.quervia.app.transit.stopsLabel
import de.quervia.app.transit.unbroken
import de.quervia.app.ui.JoinedText
import de.quervia.app.ui.Quervia
import de.quervia.app.ui.SEP
import java.time.Duration
import java.time.Instant

/** A row of "Danach" across: when, the ride's pill where it is one, and what happens ("2 Halte bis Barbarossaplatz"). */
internal data class LaterStep(val time: String, val ride: TransitLeg?, val text: String)

/**
 * The steps of the trip after the one shown at the top, at most [MAX_LATER] and the destination last: rides with their direction
 * at boarding and how they run, walks with their minutes. [from] is the first leg after what the strip or the head already show;
 * [inStrip] the ride whose strip says how it runs.
 */
internal fun laterSteps(connection: TransitConnection, times: List<LegTimes>, from: Int, inStrip: Int? = null): List<LaterStep> {
    val legs = connection.legs
    val steps = (from until legs.size).mapNotNull { index ->
        val leg = legs[index]
        val departure = times.getOrNull(index)?.departure ?: leg.departure
        val arrival = times.getOrNull(index)?.arrival ?: leg.arrival
        when {
            !leg.onStreet -> LaterStep(
                clock(departure),
                leg,
                listOfNotNull(
                    leg.headsign?.let { "Richtung $it" },
                    "${stopsTo(leg)}${SEP}an ${clock(arrival)}",
                    delayWords(times.getOrNull(index)?.departureDelay).takeIf { it != ON_TIME && index != inStrip }
                ).joinToString(SEP)
            )
            index == legs.lastIndex -> null
            leg.meters < 1.0 -> null
            else -> LaterStep(clock(departure), null, walkText(legs, index))
        }
    }
    val end = legs.lastOrNull()?.let { last ->
        val arrival = times.getOrNull(legs.lastIndex)?.arrival ?: last.arrival
        LaterStep(clock(arrival), null, listOfNotNull(last.to?.name, "dein Ziel").joinToString(SEP))
    }
    return steps.take(MAX_LATER - 1) + listOfNotNull(end)
}

/**
 * The walk of leg [index] as "Danach" says it: between two rides at stops of one name a transfer, "Umsteigen · 3 Min. zu Gleis 2"
 * where the next ride's platform is known, else "Umsteigen · 3 Min. Fußweg"; to a stop of another name "Zu Fuß zu Köln Hbf · 3 Min.".
 */
private fun walkText(legs: List<TransitLeg>, index: Int): String {
    val leg = legs[index]
    val time = unbroken(minutes(Duration.between(leg.departure, leg.arrival).seconds))
    val next = legs.getOrNull(index + 1)
    val stop = next?.from?.name ?: leg.to?.name
    val arrivedAt = legs.getOrNull(index - 1)?.takeIf { !it.onStreet }?.to?.name
    val ride = next?.takeIf { !it.onStreet && stop != null && arrivedAt == stop }
        ?: return "Zu Fuß zu ${stop ?: "Haltestelle"}$SEP$time"
    val platform = ride.from?.platform?.let { "zu ${platformWord(ride.mode)}$NBSP$it" } ?: "Fußweg"
    return "Umsteigen$SEP$time $platform"
}

/**
 * Waiting for the ride: its departure, [planned] as the timetable has it where given, and with [far] how far it takes the rider,
 * which the head's countdown does not say: "Abfahrt 10:06 · 1 Halt bis Köln Heumarkt", counted as the head and "Danach" count, the
 * exit included.
 */
internal fun waitText(stage: TransitStage.Wait, planned: Instant?, far: Boolean): String {
    val departure = "Abfahrt ${clock(stage.departure)}" + planned?.let { " statt ${clock(it)}" }.orEmpty()
    return if (far) "$departure$SEP${stopsTo(stage.ride)}" else departure
}

/** How far a ride goes, as "Danach" and the waiting row say it: "2 Halte bis Barbarossaplatz". */
private fun stopsTo(ride: TransitLeg) = "${stopsLabel(ride).replace(' ', NBSP)} bis ${ride.to?.name ?: "Ausstieg"}"

internal const val MAX_LATER = 4

/**
 * "Danach" across: the steps after the top as rows of time, pill and text, as many whole rows from the first as fit in [room]
 * pixels, and the title only with at least one; [shown] learns the height they take.
 */
@Composable
internal fun LaterRows(steps: List<LaterStep>, room: Int, shown: (Int) -> Unit) {
    if (steps.isEmpty()) return
    WholeRows(room, shown) {
        // A title, not a row: low, so the room under the stage holds one more step.
        Text(
            "Danach",
            style = Quervia.type.note,
            color = Quervia.colors.muted,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 2.dp)
        )
        steps.forEach { step ->
            GuidanceRow(Modifier.testTag("laterStep").semantics(mergeDescendants = true) {}) {
                Text(step.time, style = Quervia.type.bodySmall, fontWeight = FontWeight.SemiBold, maxLines = 1)
                step.ride?.let { RidePill(it, it.ownState()) }
                JoinedText(step.text, style = Quervia.type.bodySmall, modifier = Modifier.weight(1f))
            }
        }
    }
}

/**
 * The first leg "Danach" starts with: after what the head and the strip already show, and waiting after the ride waited for, which
 * the head and its row name. Null at the destination.
 */
internal fun TransitStage.laterFrom(connection: TransitConnection): Int? {
    val legs = connection.legs
    fun nextRide(after: Int) = (after + 1 until legs.size).firstOrNull { !legs[it].onStreet }
    return when (this) {
        is TransitStage.Walk -> leg + 1
        is TransitStage.Wait -> leg + 1
        is TransitStage.Ride -> if (getOffNext) nextRide(leg)?.let { it + 1 } ?: (leg + 1) else leg + 1
        TransitStage.Arrived -> null
    }
}
