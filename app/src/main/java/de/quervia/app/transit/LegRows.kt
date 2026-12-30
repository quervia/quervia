package de.quervia.app.transit

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import de.quervia.app.guidance.FirstLine
import de.quervia.app.guidance.LegTimes
import de.quervia.app.guidance.stepDistanceLabel
import de.quervia.app.ui.Glyphs
import de.quervia.app.ui.JoinedText
import de.quervia.app.ui.Quervia
import de.quervia.app.ui.SEP
import de.quervia.app.ui.WithPalette
import java.time.temporal.ChronoUnit

internal fun TransitLeg?.streetStretch() = when {
    this == null -> RailStretch.None
    cycling -> RailStretch.Cycle
    else -> RailStretch.Walk
}

@Composable
internal fun RideLine(leg: TransitLeg, ride: RailStretch.Ride) {
    val colors = Quervia.colors
    BandRow(Rail(ride), railTag = "rideRail") {
        val vehicle = modeLabel(leg.mode)
        val line = if (leg.lineLabel == vehicle) vehicle else "$vehicle ${leg.lineLabel}"
        val said = listOfNotNull(line, leg.headsign?.let { "Richtung $it" }).joinToString(" · ")
        // Read as before: the vehicle, its line and where it goes; the pill shows the line as in the list.
        // The pill stands at the first line of the direction, as in the head, not at the middle of the lines it wraps to.
        val words = remember { FirstLine() }
        Row(
            Modifier.testTag("rideLine").clearAndSetSemantics { text = AnnotatedString(said) },
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            val unmuted = LocalBehind.current
            Box(Modifier.alignBy(FirstLine.Beside)) {
                if (unmuted != null) {
                    WithPalette(unmuted) { LinePill(leg, state = LineState.BEHIND) }
                } else {
                    LinePill(leg, state = leg.ownState())
                }
            }
            leg.headsign?.let {
                JoinedText(
                    "Richtung $it",
                    style = SmallStyle,
                    color = colors.muted,
                    onTextLayout = words::laidOut,
                    modifier = Modifier.weight(1f, fill = false).alignBy(FirstLine.Centre).then(words.line)
                )
            }
        }
    }
}

@Composable
internal fun TransferRow(connection: TransitConnection, index: Int, times: List<LegTimes>?) {
    val colors = Quervia.colors
    val leg = connection.legs[index]
    val now = times?.getOrNull(index)
    connection.transferAfter(leg)?.let { planned ->
        // During guidance the transfer is as long as the live times leave it.
        val next = (index + 1 until connection.legs.size).firstOrNull { !connection.legs[it].onStreet }
        val seconds = next?.let { n ->
            times?.getOrNull(
                n
            )?.departure
        }?.let { now?.arrival?.until(it, ChronoUnit.SECONDS) } ?: planned.seconds
        val transfer = planned.copy(seconds = seconds)
        val walk = if (planned.walkSeconds > 0) ", davon ${spokenMinutes(planned.walkSeconds)} Fußweg" else ""
        BandRow(Rail(RailStretch.None, node = RailNode.CAPSULE_MIDDLE)) {
            val tight = transfer.tight()
            val shown = transferText(seconds, planned.walkSeconds, tight)
            val place = planned.at?.let { " in ${it.name}" }.orEmpty()
            val said = "Umstieg$place: ${spokenMinutes(seconds)}$walk" + if (tight) ", knapp" else ""
            // A tight transfer says why: the minutes it leaves against the walk in them, with the sign, never in colour alone.
            Row(
                Modifier.testTag("transferTime").clearAndSetSemantics {
                    text = AnnotatedString(shown)
                    contentDescription = said
                },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (tight) Icon(Glyphs.Alert, contentDescription = null, tint = colors.transfer, modifier = Modifier.size(18.dp))
                Text(
                    shown,
                    style = SmallStyle,
                    fontWeight = FontWeight.Bold,
                    color = if (tight) colors.transfer else colors.text
                )
            }
        }
    }
}

private fun TransitConnection.walkDestination(index: Int): String {
    val leg = legs[index]
    // A walk to a rental bicycle ends at its station, which is no stop.
    val rental = legs.getOrNull(index + 1)?.takeIf { it.rented }?.rental
    return leg.to?.label(leg.mode)?.let { " zu $it" }
        ?: rental?.let { r -> r.pickUp?.let { " zur Leihradstation $it" } ?: " zum Leihrad" }
        ?: if (index == legs.lastIndex) " zum Ziel" else ""
}

@Composable
internal fun StreetRow(connection: TransitConnection, index: Int, rides: List<Int>, here: TimelineHere?) {
    val colors = Quervia.colors
    val leg = connection.legs[index]
    val last = index == connection.legs.lastIndex
    // Between two rides the street belongs to the transfer and runs inside its capsule.
    val inTransfer = rides.any { it < index } && rides.any { it > index }
    val stretch = leg.streetStretch()
    val rail = if (inTransfer) Rail(stretch, node = RailNode.CAPSULE_MIDDLE) else Rail(stretch)
    val rental = leg.rental?.takeIf { leg.cycling }
    when {
        rental != null -> RentalLegRow(leg, rental, last, here, rail)
        leg.cycling -> BandRow(rail, railTag = "streetRail") {
            val to = leg.to?.label(leg.mode)?.let { " zu $it" } ?: if (last) " zum Ziel" else ""
            val length = stepDistanceLabel(leg.meters)?.let { "$SEP${unbroken(it)}" }.orEmpty()
            JoinedText(
                "Rad ${unbroken(minutes(leg.departure.until(leg.arrival, ChronoUnit.SECONDS)))}$length$to",
                style = SmallStyle,
                fontWeight = FontWeight.SemiBold,
                color = colors.text,
                modifier = Modifier.testTag("cycleLeg")
            )
            // The bicycle stays where the ride after it starts; the planner knows no parkings, so none is named.
            if (connection.rides.isNotEmpty() && !last) {
                Text(
                    "Rad an der Haltestelle abstellen",
                    style = SmallStyle,
                    color = colors.muted,
                    modifier = Modifier.padding(top = 2.dp).testTag("bicycleParking")
                )
            }
            here?.let { HereMarker(it) }
        }
        else -> BandRow(rail, railTag = "streetRail") {
            val to = connection.walkDestination(index)
            JoinedText(
                walkLine(leg.departure.until(leg.arrival, ChronoUnit.SECONDS), leg.meters, to),
                style = SmallStyle,
                color = colors.muted
            )
            here?.let { HereMarker(it) }
        }
    }
}

/**
 * "Umstieg 9 Min."; tight, why: "Umstieg knapp: 11 Min. für 10 Min. Fußweg", or "Umstieg knapp: 2 Min." without a walk. Each
 * number stays with its unit.
 */
internal fun transferText(seconds: Long, walkSeconds: Long, tight: Boolean) = when {
    !tight -> "Umstieg ${unbroken(minutes(seconds))}"
    walkSeconds > 0 -> "Umstieg knapp: ${unbroken(minutes(seconds))} für ${unbroken(minutes(walkSeconds))} Fußweg"
    else -> "Umstieg knapp: ${unbroken(minutes(seconds))}"
}

/** The stops of a ride up to the one to get off at, which counts, as the guidance counts them: "1 Halt", "4 Halte". */
internal fun stopsLabel(leg: TransitLeg) = (leg.stops.size + 1).let { if (it == 1) "1 Halt" else "$it Halte" }

/** A ride with a rental bicycle: where to pick it up and leave it, and the operator's own page or app to rent it. */
@Composable
private fun RentalLegRow(leg: TransitLeg, rental: Rental, last: Boolean, here: TimelineHere?, rail: Rail) {
    val colors = Quervia.colors
    val uri = LocalUriHandler.current
    val to = rental.dropOff?.let { " zur Station $it" } ?: leg.to?.label(leg.mode)?.let { " zu $it" } ?: if (last) " zum Ziel" else ""
    BandRow(rail, railTag = "streetRail") {
        Column(Modifier.testTag("rentalLeg")) {
            val facts = rentalFacts(minutes(leg.departure.until(leg.arrival, ChronoUnit.SECONDS)), leg.meters)
            JoinedText(
                "${if (rental.electric) "Leih-E-Bike" else "Leihrad"} $facts$to",
                style = SmallStyle,
                fontWeight = FontWeight.SemiBold,
                color = colors.text
            )
            val where = "${rental.pickUp?.let { "an $it ausleihen" } ?: "ausleihen"}, ${rental.giveBack}"
            Text(
                "${rental.system ?: "Leihrad"}: $where",
                style = SmallStyle,
                color = colors.muted,
                modifier = Modifier.padding(top = 2.dp).testTag("rentalWhere")
            )
            rental.link?.let { link ->
                TextButton(onClick = {
                    runCatching {
                        uri.openUri(link)
                    }
                }, contentPadding = PaddingValues(0.dp), modifier = Modifier.heightIn(min = 48.dp).testTag("rentalLink")) {
                    Text(
                        "${rental.system ?: "Leihrad"} öffnen",
                        style = SmallStyle,
                        color = colors.accent,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
            here?.let { HereMarker(it) }
        }
    }
}

/**
 * "Fußweg 5 Min. · 110 m zu Zollstockgürtel": the length as [stepDistanceLabel] gives it, so none for a way too short for metres;
 * a number never breaks from its unit.
 */
internal fun walkLine(seconds: Long, meters: Double, to: String): String {
    val length = stepDistanceLabel(meters)?.let { "$SEP${unbroken(it)}" }.orEmpty()
    return "Fußweg ${unbroken(minutes(seconds))}$length$to"
}

/** "6 Min. · 1,9 km"; where no length follows, nothing else keeps the number with its unit. */
private fun rentalFacts(time: String, meters: Double) = stepDistanceLabel(meters)?.let { "$time$SEP$it" } ?: unbroken(time)
