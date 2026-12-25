package de.quervia.app.guidance

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.TransitLeg
import de.quervia.app.transit.clock
import de.quervia.app.transit.delayLabel
import de.quervia.app.transit.delayWords
import de.quervia.app.transit.goneState
import de.quervia.app.transit.minutes
import de.quervia.app.transit.ownState
import de.quervia.app.ui.JoinedText
import de.quervia.app.ui.Quervia
import de.quervia.app.ui.SEP
import java.time.Duration
import java.time.Instant

/**
 * Where the rows below the head stand: [vertical] across, where in the vehicle the stops up to the one to get off at stand one
 * below the other in at most [stopsRoom] pixels and [stopsHeight] learns the height they take; the departure strip keeps its
 * second line where it fits in the [detail] room. A held transfer's notice takes the [notice] form.
 */
internal class StageRoom(
    val vertical: Boolean = false,
    val stopsRoom: Int = Int.MAX_VALUE,
    val stopsHeight: (Int) -> Unit = {},
    val detail: LineRoom = LineRoom(),
    val notice: NoticeForm = NoticeForm()
)

/** A line that stands whole in [room] pixels or not at all: [height] learns the height it takes, [missing] how many pixels it lacked. */
internal class LineRoom(val room: Int = Int.MAX_VALUE, val height: (Int) -> Unit = {}, val missing: (Int) -> Unit = {})

/**
 * The row below the head for the stage of a connection: on the way to a stop the departure strip of the ride there, at the stop
 * its departure, in the vehicle the next stops, before getting off the walk to and the departure of the next ride. A ride gone for
 * sure is shown as gone: struck through and muted, without minutes to its departure or how punctual it runs. Below the strip, the
 * notice when a delay touches a transfer that still holds. The ride of leg [offered], a replacement the rider has not taken yet, has
 * no strip: the offer below is its countdown, and a strip in its line colour would say it was taken.
 */
@Composable
internal fun TransitStageRow(
    connection: TransitConnection,
    transit: TransitProgress,
    now: Instant,
    room: StageRoom = StageRoom(),
    offered: Int? = null
) {
    when (val stage = transit.stage) {
        is TransitStage.Walk -> if (stage.progress?.arrived != true) WalkStageRow(connection, transit, stage, now, room, offered)
        is TransitStage.Wait -> if (stage.leg != offered) WaitStageRow(connection, transit, stage, room)
        is TransitStage.Ride -> {
            if (stage.getOffNext) GetOffRow(connection, transit, stage, now, offered)
            stageHoldNotice(connection, transit, offered)?.let { RowNotice(it, room.notice) }
            if (room.vertical) {
                StopColumn(stage, transit.times.getOrNull(stage.leg), now, room.stopsRoom, room.stopsHeight)
            } else if (!stage.getOffNext) {
                NextStops(stage, transit.times.getOrNull(stage.leg), now)
            }
        }
        TransitStage.Arrived -> Unit
    }
}

@Composable
private fun WalkStageRow(
    connection: TransitConnection,
    transit: TransitProgress,
    stage: TransitStage.Walk,
    now: Instant,
    room: StageRoom,
    offered: Int?
) {
    val legs = connection.legs
    val ride = stage.ride
    val rideLeg = (stage.leg until legs.size).firstOrNull { !legs[it].onStreet }
    val why = transit.problem?.shown
    val rideGone = rideLeg != null && rideLeg == transit.goneRide()
    when {
        ride == null || rideLeg == null || stage.cycling || stage.pickUp != null -> ThenRow(stage, ride, why.takeIf { rideGone })
        rideGone -> {
            val departure = stage.departure ?: ride.departure
            val text = listOfNotNull(
                "ab ${ride.from?.name?.let { "$it " }.orEmpty()}${clock(departure)}",
                ride.from?.platform?.let(::platformLabel)
            ).joinToString(SEP)
            DepartureRow(ride, text, null, why, cancelled = transit.cancelledAt(rideLeg))
        }
        rideLeg == offered -> Unit
        else -> {
            val walk = stage.walkSeconds(legs, rideLeg)
            DepartureStripRow(departureStrip(ride, transit.times.getOrNull(rideLeg), now, now, walk), room)
            stageHoldNotice(connection, transit, offered)?.let { RowNotice(it, room.notice) }
        }
    }
}

/** What follows a bicycle ride or a walk to a rental bicycle: leaving the bicycle and the ride, or the destination. */
@Composable
private fun ThenRow(stage: TransitStage.Walk, ride: TransitLeg?, gone: String?) {
    GuidanceRow(Modifier.testTag("thenManeuver").semantics(mergeDescendants = true) {}) {
        val departure = ride?.let {
            val platform = it.from?.platform?.let { p -> "$SEP${platformLabel(p)}" }.orEmpty()
            "${lineOf(it)}$platform$SEP${clock(stage.departure ?: it.departure)}"
        }
        val text = stage.then { departure.orEmpty() }
        // Only the ride is struck through; leaving the bicycle stays to do.
        JoinedText(
            if (gone != null && departure != null) struckPart(text, departure, Quervia.colors.muted) else AnnotatedString(text),
            style = Quervia.type.body,
            fontWeight = FontWeight.Medium,
            modifier = if (gone != null) Modifier.semantics { contentDescription = "$text. $gone" } else Modifier
        )
    }
}

@Composable
private fun WaitStageRow(connection: TransitConnection, transit: TransitProgress, stage: TransitStage.Wait, room: StageRoom) {
    val gone = stage.leg == transit.goneRide()
    val delay = transit.times.getOrNull(stage.leg)?.departureDelay
    val planned = stage.departure.minusSeconds(delay ?: 0L)
    val late = delay?.let(::delayLabel)
    // Across above font scale 1.3 "5 Min. später" beside the departure says it, so the row keeps to one line; a ride that is gone
    // has none beside it.
    val short = room.vertical && LocalDensity.current.fontScale > LARGE_FONT && !gone
    // Gone, it is struck through as it was planned; across above font scale 1.3 the row keeps to the departure alone.
    val text = waitText(stage, planned.takeIf { late != null && !short }, far = !gone && !short)
    DepartureRow(null, text, delay, transit.problem?.shown.takeIf { gone })
    stageHoldNotice(connection, transit, offered = null)?.let { RowNotice(it, room.notice) }
}

/** Before getting off with a ride ahead: the walk to it and its departure, or that it is gone. */
@Composable
private fun GetOffRow(connection: TransitConnection, transit: TransitProgress, stage: TransitStage.Ride, now: Instant, offered: Int?) {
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
    val walkSeconds = between.sumOf { Duration.between(it.departure, it.arrival).seconds }
    val meters = between.sumOf { it.meters }
    val arrival = transit.times.getOrNull(stage.leg)?.arrival ?: stage.arrival
    TransferStrip(
        departureStrip(legs[next], transit.times.getOrNull(next), now, arrival, walkSeconds),
        walkTo = legs[next].from?.name?.takeIf { meters >= 1.0 },
        walk = "${minutes(walkSeconds)}$SEP${distanceLabel(meters)}"
    )
}

/**
 * A departure with the line's number before it and on the right how punctual it runs, "ohne Live-Daten" where that is not known.
 * With [gone], why the ride is gone for sure, it is struck through and muted as a cancelled ride in the list, without punctuality.
 */
@Composable
private fun DepartureRow(ride: TransitLeg?, text: String, delay: Long?, gone: String? = null, cancelled: Boolean = false) {
    val colors = Quervia.colors
    GuidanceRow(Modifier.testTag("thenManeuver").semantics(mergeDescendants = true) {}) {
        ride?.let { RidePill(it, if (gone != null) it.goneState(cancelled) else it.ownState()) }
        if (gone != null) {
            JoinedText(
                struckPart(text, text, colors.muted),
                style = Quervia.type.body,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f)
                    .semantics { contentDescription = "$text. $gone" }
            )
            return@GuidanceRow
        }
        JoinedText(text, style = Quervia.type.body, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
        val late = delay?.let(::delayLabel)
        Text(
            delayWords(delay),
            style = Quervia.type.bodySmall,
            // On time is the quiet case, muted like "ohne Live-Daten"; a delay is said in bold ink.
            fontWeight = if (late != null) FontWeight.Bold else FontWeight.Normal,
            color = if (late != null) colors.text else colors.muted,
            maxLines = 1,
            modifier = Modifier.testTag("departurePunctuality")
        )
    }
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

/** [stageHoldNotice] for the connection guided along, with its offered replacement. */
internal fun Navigation.heldTransfer(): HoldNotice? =
    connection?.let { connection -> transit?.let { stageHoldNotice(connection, it, offeredRide()) } }

/** The first ride of a replacement offered but not taken yet, which has no strip of its own; null without one. */
internal fun Navigation.offeredRide(): Int? = replan?.takeIf { it.pending }?.replaced?.let { connection?.firstNewRide(it.trips) }

/**
 * The notice on a delayed transfer that still holds, for the stage the rows show it at: the ride walked to, waited for or sat
 * in. None for a ride gone for sure, an offered one, or while cycling or fetching a rental bicycle.
 */
internal fun stageHoldNotice(connection: TransitConnection, transit: TransitProgress, offered: Int?): HoldNotice? {
    val gone = transit.goneRide()
    val leg = when (val stage = transit.stage) {
        is TransitStage.Walk -> (stage.leg until connection.legs.size).firstOrNull { !connection.legs[it].onStreet }
            ?.takeIf { stage.progress?.arrived != true && stage.ride != null && !stage.cycling && stage.pickUp == null && it != offered }
        is TransitStage.Wait -> stage.leg.takeIf { it != offered }
        is TransitStage.Ride -> stage.leg
        TransitStage.Arrived -> null
    }
    return leg?.takeIf { it != gone }?.let { holdNotice(connection, transit.times, it) }
}
