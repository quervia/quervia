package de.quervia.app.guidance

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import de.quervia.app.data.SECONDS_PER_MINUTE
import de.quervia.app.transit.NO_LIVE
import de.quervia.app.transit.TIGHT_TRANSFER_SECONDS
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.TransitLeg
import de.quervia.app.transit.clock
import de.quervia.app.transit.delayLabel
import de.quervia.app.transit.minutes
import de.quervia.app.transit.ownState
import de.quervia.app.transit.tightTransfer
import de.quervia.app.transit.unbroken
import de.quervia.app.ui.Glyphs
import de.quervia.app.ui.JoinedText
import de.quervia.app.ui.Quervia
import de.quervia.app.ui.SEP
import java.time.Duration
import java.time.Instant

/**
 * A departure to catch, as a deadline: [countdown] ("in 4 Min.", "jetzt"), [later] how much it runs behind ("5 Min. später"),
 * [tight] whether the way there leaves less than the transfer rule's margin, [detail] the second line ("10:24 ab Neumarkt, Gleis 2
 * · noch 3 Min. Fußweg", delayed "10:29 statt 10:24 ab Neumarkt, Gleis 2", and "ohne Live-Daten" where nothing is known of it),
 * [brief] the same in one row after the countdown and [departs] its clock time alone.
 */
internal data class DepartureStrip(
    val ride: TransitLeg,
    val countdown: String,
    val later: String?,
    val tight: Boolean,
    val detail: String,
    val brief: String,
    val departs: String
) {
    /**
     * Beside the countdown on the way to the stop: nothing where the [detail] stands below it ([detailShown]), else the clock time
     * as the strip before a transfer has it. Never how much later: the footer alone says how much later the rider arrives.
     */
    fun besideCountdown(detailShown: Boolean) = departs.takeIf { !detailShown }
}

/**
 * The strip for [ride] leaving as [times] know it, or without them as the ride itself says, counted from [now]; [from] is when the
 * way to it starts (now on foot, the arrival when getting off) and [walkSeconds] how long that way still takes. Tight is the rule of
 * a transfer, [TIGHT_TRANSFER_SECONDS], also where it is only so by the departure the guidance decides by.
 */
internal fun departureStrip(ride: TransitLeg, times: LegTimes?, now: Instant, from: Instant, walkSeconds: Long): DepartureStrip {
    val running = times?.let(ride::at) ?: ride
    val departure = running.departure
    val delay = running.departureDelay
    val later = delay?.let(::delayLabel)
    val unknown = NO_LIVE.takeIf { delay == null }
    val planned = departure.minusSeconds(delay ?: 0)
    val platform = ride.from?.platform?.let(::platformLabel)
    val where = listOfNotNull(ride.from?.name?.let { "ab $it" }, platform).joinToString(", ")
    val time = if (later != null) "${clock(departure)} statt ${clock(planned)}" else clock(departure)
    val walk = walkMinutes(walkSeconds)?.takeIf { later == null }?.let { "noch $it Fußweg" }
    return DepartureStrip(
        ride = ride,
        countdown = untilDeparture(now, departure),
        later = later,
        tight = tightTransfer(Duration.between(from, minOf(departure, times?.leaves ?: departure)).seconds, walkSeconds),
        detail = listOfNotNull(listOf(time, where).filter { it.isNotEmpty() }.joinToString(" "), unknown, walk).joinToString(SEP),
        brief = listOfNotNull(clock(departure), platform, unknown).joinToString(SEP),
        departs = clock(departure)
    )
}

/**
 * A delay of the ride before a transfer that the next ride's own delay makes up for: [line] stays reachable, [why] says how.
 * [tight] when what is left besides the walk is less than the transfer rule's margin, as the trip and the list judge it: then the
 * transfer is "knapp", never confirmed with a check mark.
 */
internal data class HoldNotice(val line: String, val why: String, val tight: Boolean) {
    val headline get() = if (tight) "Anschluss $line wird knapp." else "Anschluss $line bleibt erreichbar."
}

/**
 * The notice for the transfer after the ride of leg [ride], when its delay touches the next ride and the next ride runs late
 * enough itself for the transfer to hold. Null when nothing is late, the transfer was never at stake, or it no longer holds.
 */
internal fun holdNotice(connection: TransitConnection, times: List<LegTimes>, ride: Int): HoldNotice? {
    val legs = connection.legs
    val next = (ride + 1 until legs.size).firstOrNull { !legs[it].onStreet }
    val arrival = times.getOrNull(ride)?.takeIf { (it.arrivalDelay ?: 0) >= SECONDS_PER_MINUTE }
    val departure = next?.let { times.getOrNull(it) }?.takeIf { (it.departureDelay ?: 0) >= SECONDS_PER_MINUTE }
    if (next == null || arrival == null || departure == null) return null
    val walk = (ride + 1 until next).sumOf { Duration.between(legs[it].departure, legs[it].arrival).seconds }
    val planned = departure.departure.minusSeconds(departure.departureDelay ?: 0)
    val between = Duration.between(arrival.arrival, departure.departure).seconds
    val touched = tightTransfer(Duration.between(arrival.arrival, planned).seconds, walk)
    return heldBy(legs[next], between, walk, departure.departure, planned).takeIf { touched && between >= walk }
}

/** The notice for a transfer to [next], held with [between] seconds for [walk] seconds on foot: it leaves at [departs], not [planned]. */
private fun heldBy(next: TransitLeg, between: Long, walk: Long, departs: Instant, planned: Instant): HoldNotice {
    val line = next.lineLabel
    val later = "$line fährt selbst später: ${clock(departs)} statt ${clock(planned)}."
    val tight = tightTransfer(between, walk)
    val why = when {
        // In the words of the chosen trip's "Umstieg knapp".
        tight && walk > 0 -> "${unbroken(minutes(between))} für ${unbroken(minutes(walk))} Fußweg."
        tight -> "${unbroken(minutes(between))} zum Umsteigen."
        else -> "${if (next.from?.platform != null) "Am Gleis" else "An der Haltestelle"} bleiben dir " +
            "${durationMinutes(((between - walk) / SECONDS_PER_MINUTE).toInt(), NBSP)}"
    }
    return HoldNotice(line, "$later $why", tight)
}

/**
 * The departure strip below the head: pill, countdown as the largest text and the state at the right edge as sign and word;
 * below it [DepartureStrip.detail] and the direction where they fit whole in the [room]'s detail room, which go first where room
 * is short, and the clock time then beside the countdown.
 */
@Composable
internal fun DepartureStripRow(strip: DepartureStrip, room: StageRoom = StageRoom()) {
    var detailShown by remember { mutableStateOf(true) }
    GuidanceBlock(Modifier.testTag("thenManeuver").semantics(mergeDescendants = true) {}) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                RidePill(strip.ride, strip.ride.ownState())
                Countdown(
                    strip.countdown,
                    later = null,
                    brief = strip.besideCountdown(detailShown),
                    Modifier.weight(1f),
                    Quervia.type.headlineSmall,
                    FontWeight.Bold
                )
                StripState(strip.tight)
            }
            WholeOrNothing(room.detail.room, { height ->
                detailShown = height > 0
                room.detail.height(height)
            }, room.detail.missing) {
                Spacer(Modifier.height(3.dp))
                // The direction only where it fits beside the rest: a line that holds no more drops it.
                JoinedText(
                    strip.detail,
                    style = Quervia.type.bodySmall,
                    color = Quervia.colors.muted,
                    spare = strip.ride.headsign?.let { "Richtung $it" }
                )
            }
        }
    }
}

/**
 * „in 9 Min. · 5 Min. später · 10:29“: the delay [later] in bold small type after the [countdown], on its baseline, and [brief]
 * the departure in muted small type after it; on lines of their own, without the dot, where they do not fit beside each other.
 */
@Composable
private fun Countdown(countdown: String, later: String?, brief: String?, modifier: Modifier, style: TextStyle, weight: FontWeight) {
    val small = Quervia.type.bodySmall.fontSize
    val text = buildAnnotatedString {
        append(countdown)
        later?.let { withStyle(SpanStyle(fontSize = small, fontWeight = FontWeight.Bold)) { append("$SEP$it") } }
        brief?.let {
            withStyle(SpanStyle(fontSize = small, fontWeight = FontWeight.Normal, color = Quervia.colors.muted)) { append("$SEP$it") }
        }
    }
    JoinedText(text, modifier.testTag("departureCountdown"), style = style, fontWeight = weight)
}

/** "✓ reicht" in text, or "⚠ knapp" in the transfer colour: never the colour alone. */
@Composable
internal fun StripState(tight: Boolean) {
    val colors = Quervia.colors
    val color = if (tight) colors.transfer else colors.text
    Row(
        Modifier.testTag("departureState"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Icon(if (tight) Glyphs.Alert else Glyphs.Check, contentDescription = null, tint = color, modifier = Modifier.size(18.dp))
        Text(if (tight) "knapp" else "reicht", style = Quervia.type.body, fontWeight = FontWeight.SemiBold, color = color, maxLines = 1)
    }
}

/**
 * "✓ Anschluss RE5 bleibt erreichbar." and below it, muted, why; a transfer left tight is "⚠ Anschluss RE5 wird knapp." in the
 * colour "knapp" has everywhere, so a check mark never stands beside no minute to spare. TalkBack reads the words. [short]: the
 * first sentence alone; [compact]: with tight spacing.
 */
@Composable
internal fun HoldRow(notice: HoldNotice, short: Boolean = false, compact: Boolean = false) {
    val color = if (notice.tight) Quervia.colors.transfer else Quervia.colors.text
    GuidanceRow(Modifier.testTag("transferHolds").semantics(mergeDescendants = true) {}, compact = compact) {
        // Centred on the headline's first line, however many lines the reason below it takes.
        val words = remember { FirstLine() }
        Icon(
            if (notice.tight) Glyphs.Alert else Glyphs.Check,
            contentDescription = null,
            tint = color,
            modifier = Modifier.size(20.dp).alignBy(FirstLine.Beside)
        )
        Column(Modifier.weight(1f).alignBy(FirstLine.Centre)) {
            Text(
                notice.headline,
                style = Quervia.type.body,
                fontWeight = FontWeight.SemiBold,
                color = color,
                onTextLayout = words::laidOut,
                modifier = words.line
            )
            if (!short) Text(notice.why, style = Quervia.type.bodySmall, color = Quervia.colors.muted)
        }
    }
}

/**
 * How a held transfer's notice stands below the stage's row: [short], its first sentence alone; [compact], with tight spacing.
 * [height] learns the height it takes.
 */
internal class NoticeForm(val short: Boolean = false, val compact: Boolean = false, val height: (Int) -> Unit = {})

/** A held transfer's notice below the stage's row in [form]. */
@Composable
internal fun RowNotice(notice: HoldNotice, form: NoticeForm) {
    Box(Modifier.onSizeChanged { form.height(it.height) }) { HoldRow(notice, form.short, form.compact) }
}

/**
 * Getting off with a ride ahead: the walk to it ("Zu Fuß zu Köln Süd Bf", "10 Min. · 745 m"), when there is one, then the next
 * ride's departure in one row.
 */
@Composable
internal fun TransferStrip(strip: DepartureStrip, walkTo: String?, walk: String?) {
    GuidanceBlock(Modifier.testTag("transferNext").inViewWhenPlaced(Unit).semantics(mergeDescendants = true) {}) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            if (walkTo != null) {
                // The walk's minutes and metres move below the stop's name where both do not fit in one line, so the name keeps
                // the whole width rather than breaking into a narrow column beside them.
                FlowRow(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    itemVerticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Glyphs.Walk, contentDescription = null, modifier = Modifier.size(20.dp))
                        Text(
                            "Zu Fuß zu $walkTo",
                            style = Quervia.type.title,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.testTag("transferWalkTo")
                        )
                    }
                    walk?.let {
                        Text(
                            it,
                            style = Quervia.type.bodySmall,
                            color = Quervia.colors.muted,
                            maxLines = 1,
                            modifier = Modifier.padding(start = 8.dp).testTag("transferWalk")
                        )
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                RidePill(strip.ride, strip.ride.ownState())
                Countdown(strip.countdown, strip.later, strip.brief, Modifier.weight(1f), Quervia.type.body, FontWeight.SemiBold)
                StripState(strip.tight)
            }
        }
    }
}
