package de.quervia.app.guidance

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.quervia.app.transit.LinePill
import de.quervia.app.transit.LineState
import de.quervia.app.transit.PillGround
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.TransitLeg
import de.quervia.app.transit.clock
import de.quervia.app.transit.ownState
import de.quervia.app.ui.Quervia
import de.quervia.app.ui.SEP
import de.quervia.app.ui.inControl
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.launch

/**
 * What the head of the guidance says during a connection: [large] is the one thing that counts now, [line] stands below it.
 * With a [ride] its pill stands before [line]; riding in it the head takes its line colour, else it is the ink banner.
 * [spoken] is what TalkBack says for [large] where the short words on screen need [line] to make a sentence.
 */
internal data class GuidanceHead(val large: String, val line: String, val ride: TransitLeg? = null, val spoken: String? = null)

/**
 * The head for the stage of a connection; null while walking turn by turn, where the head shows the next turn as on a bicycle.
 * [now] is the guidance's clock, [destination] the name of where the connection ends.
 */
internal fun TransitProgress.head(
    walk: NavigationProgress?,
    now: Instant,
    destination: String?,
    connection: TransitConnection? = null
): GuidanceHead? = when (val stage = stage) {
    is TransitStage.Walk -> stage.head(walk)
    is TransitStage.Wait -> GuidanceHead(
        untilDeparture(now, stage.departure),
        listOfNotNull(stage.ride.headsign?.let { "Richtung $it" }, stage.ride.from?.platform?.let(::platformLabel)).joinToString(SEP)
            .ifEmpty { "ab ${stage.ride.from?.name ?: "hier"}" },
        stage.ride
    )
    // At the last ride the line names the end of the trip.
    is TransitStage.Ride -> stage.head(last = connection?.legs?.drop(stage.leg + 1)?.all { it.onStreet } == true)
    TransitStage.Arrived -> GuidanceHead("Ziel erreicht", destination.orEmpty())
}

/**
 * On the last stretch, or off the planned way, the stop or the destination itself is named, off the way with the distance in a
 * straight line; null while walking turn by turn.
 */
private fun TransitStage.Walk.head(walk: NavigationProgress?): GuidanceHead? {
    val turning = walk?.takeIf { !it.arrived }
    if (away == null && turning != null && turning.next.turn != Turn.ARRIVE) return null
    val large = metersShown?.let(::distanceLabel) ?: when {
        rental != null -> "Mit dem Leihrad"
        cycling -> "Mit dem Rad"
        else -> "Zu Fuß"
    }
    return GuidanceHead(large, goal())
}

private fun TransitStage.Ride.head(last: Boolean): GuidanceHead {
    val name = ride.to?.name ?: "Ausstieg"
    val exit = "$name$SEP${clock(arrival)}" + if (last) "${SEP}dein Ziel" else ""
    return when {
        exitSoon -> GuidanceHead("Jetzt aussteigen", exit, ride)
        // Large stands what to do, in one line as in every other moment; below it where and when.
        getOffNext -> GuidanceHead("Gleich aussteigen", "Nächster Halt: $exit", ride, spoken = "Nächster Halt $name, dort aussteigen")
        // The exit next but still far off: never "Noch 1 Halt", which reads as getting off at the stop after the next.
        else -> GuidanceHead(if (exitNext) NEXT_STOP else "Noch $stopsLeft Halte", if (last) exit else "Aussteigen: $exit", ride)
    }
}

internal const val NEXT_STOP = "Nächster Halt"

/** "in 4 Min." until a departure, "jetzt" in its last minute; never broken within. */
internal fun untilDeparture(now: Instant, departure: Instant) =
    Duration.between(now, departure).toMinutes().let { if (it < 1) "jetzt" else "in$NBSP$it${NBSP}Min." }

/** A no-break space: in the guidance "Gleis 1", "in 6 Min." and "1 Min. später" never break within. */
internal const val NBSP = '\u00A0'

/** "Gleis 1" that never breaks within. */
internal fun platformLabel(platform: String) = "Gleis$NBSP$platform"

/**
 * The delay at the destination that the footer names, in seconds behind the timetable: that of the last ride, as the live data and
 * the way along its line know it. Null while it is less than [DELAY_ROW_SECONDS], or nothing live is known.
 */
internal fun TransitProgress.lateAtDestination(connection: TransitConnection): Long? {
    val last = connection.legs.indices.lastOrNull { !connection.legs[it].onStreet } ?: return null
    return times.getOrNull(last)?.arrivalDelay?.takeIf { it >= DELAY_ROW_SECONDS }
}

/**
 * The leg whose ride is gone for sure: cancelled, missed, or a transfer to it missed, as long as it is not behind the rider
 * and the guidance follows the connection it belongs to. Its departure, its pill on the band and the time of arrival then no longer
 * stand as if it ran. Null with only a foreseen problem, such as a delay or a tight transfer, and at the destination.
 */
internal fun TransitProgress.goneRide(): Int? {
    val problem = problem?.takeIf { it.certain } ?: return null
    val at = when (val stage = stage) {
        is TransitStage.Walk -> stage.leg
        is TransitStage.Wait -> stage.leg
        is TransitStage.Ride -> stage.leg
        TransitStage.Arrived -> return null
    }
    return problem.leg.takeIf { it >= at }
}

/** From three minutes on the footer names a delay at the destination; smaller ones only show beside the departure. */
internal const val DELAY_ROW_SECONDS = 180L

/** From ten minutes on a delay at the destination puts "Andere Verbindungen" in a row of its own; below that it is in "Schritte". */
internal const val REPLAN_ROW_SECONDS = 600L

/**
 * A row below the head of the guidance: on the surface, or on [background], over the full width, parted from the next by a
 * hairline, for what comes then and for notes and warnings; [compact] closer above and below.
 */
@Composable
internal fun GuidanceRow(
    modifier: Modifier = Modifier,
    background: Color? = null,
    compact: Boolean = false,
    content: @Composable RowScope.() -> Unit
) {
    GuidanceBlock(modifier, background) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 40.dp).padding(horizontal = 16.dp, vertical = if (compact) 2.dp else 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            content = content
        )
    }
}

/** The surface of a [GuidanceRow] for content of its own, such as the new search for a connection. */
@Composable
internal fun GuidanceBlock(modifier: Modifier = Modifier, background: Color? = null, content: @Composable () -> Unit) {
    val colors = Quervia.colors
    Surface(modifier.fillMaxWidth(), shape = RectangleShape, color = background ?: colors.surface, contentColor = colors.text) {
        Column {
            content()
            HorizontalDivider(color = if (background != null) background else colors.line)
        }
    }
}

/** A button with an edge in the role `control`, as in the bar at the bottom, for "Andere Verbindungen" beside a delay. */
@Composable
internal fun EdgeButton(
    text: String,
    tag: String,
    enabled: Boolean = true,
    height: Dp = 40.dp,
    spoken: String? = null,
    onClick: () -> Unit
) {
    val colors = Quervia.colors
    // On the surface also where it stands on the tint of a warning.
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(20.dp),
        border = BorderStroke(1.dp, colors.edgeOf(enabled)),
        colors = ButtonDefaults.outlinedButtonColors(containerColor = colors.surface, disabledContainerColor = colors.surface),
        contentPadding = PaddingValues(horizontal = 14.dp),
        modifier = Modifier.height(height).testTag(tag).semantics { spoken?.let { contentDescription = it } }
    ) {
        Text(
            text,
            style = Quervia.type.bodySmall.inControl(),
            fontWeight = FontWeight.SemiBold,
            color = colors.labelOf(enabled),
            maxLines = 1
        )
    }
}

/**
 * Buttons side by side from the start with a gap of 8 dp where they all fit, the last at the end where [lastAtEnd], else one below
 * the other, over the full width where [stretch].
 */
@Composable
internal fun SideBySideOrStacked(
    modifier: Modifier = Modifier,
    stretch: Boolean = true,
    lastAtEnd: Boolean = false,
    content: @Composable () -> Unit
) {
    Layout(content, modifier) { measurables, constraints ->
        val gap = 8.dp.roundToPx()
        val fits = measurables.sumOf {
            it.maxIntrinsicWidth(constraints.maxHeight)
        } + gap * (measurables.size - 1).coerceAtLeast(0) <= constraints.maxWidth
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val placeables = measurables.map { it.measure(if (fits || !stretch) loose else loose.copy(minWidth = constraints.maxWidth)) }
        val height = if (fits) {
            placeables.maxOfOrNull {
                it.height
            } ?: 0
        } else {
            placeables.sumOf { it.height } + gap * (placeables.size - 1).coerceAtLeast(0)
        }
        layout(constraints.maxWidth, height) {
            var x = 0
            var y = 0
            placeables.forEach {
                if (fits) {
                    val end = lastAtEnd && it === placeables.last()
                    it.placeRelative(if (end) constraints.maxWidth - it.width else x, (height - it.height) / 2)
                    x += it.width + gap
                } else {
                    it.placeRelative(0, y)
                    y += it.height + gap
                }
            }
        }
    }
}

/** [text] with [part] in it struck through and in [color]; the rest as it is. */
internal fun struckPart(text: String, part: String, color: Color): AnnotatedString = buildAnnotatedString {
    val start = text.indexOf(part).takeIf { it >= 0 } ?: return AnnotatedString(text)
    append(text)
    addStyle(SpanStyle(textDecoration = TextDecoration.LineThrough, color = color), start, start + part.length)
}

/**
 * Scrolls this into view in the scrolling rows across once it is laid out and placed, and again when [key] changes: asked
 * before that, e.g. from an effect as it comes up, the request finds no bounds yet and nothing scrolls. [below] is brought into
 * view with it, e.g. the row after it, where the room holds both.
 */
@Composable
internal fun Modifier.inViewWhenPlaced(key: Any?, below: TextUnit = 0.sp): Modifier {
    val requester = remember { BringIntoViewRequester() }
    val scope = rememberCoroutineScope()
    val asked = remember(key) { booleanArrayOf(false) }
    val extra = with(LocalDensity.current) { below.toPx() }
    return bringIntoViewRequester(requester).onPlaced { placed ->
        if (!asked[0]) {
            asked[0] = true
            val size = placed.size
            scope.launch { requester.bringIntoView(Rect(0f, 0f, size.width.toFloat(), size.height + extra)) }
        }
    }
}

/**
 * Which stops the column across shows: the passed one or not, the first [kept] of those ahead, and [folded] after them, in
 * a [row] of their own or, where there is no room for one, left out; the [exit] unless not even its row fits.
 */
internal data class StopFold(val passed: Boolean, val kept: Int, val folded: Int, val row: Boolean = folded > 0, val exit: Boolean = true)

/**
 * The stops of the column in at most [fit] rows: all where they fit; else without the passed stop; else the next stop, a row for
 * the stops folded, the exit and, where there is room, the passed stop and more of the stops ahead. A fold takes at least two
 * stops, as one row for one stop would gain nothing. With room for less than those three rows, the next stop and the exit
 * alone; with room for one row the exit alone, and with none no stop at all: a row stands whole or not at all, the head names
 * the exit and its time anyway.
 */
internal fun foldStops(ahead: Int, passed: Boolean, fit: Int): StopFold {
    if (fit < 1) return StopFold(false, 0, ahead, row = false, exit = false)
    if (fit < 2) return StopFold(false, 0, ahead, row = false)
    if ((if (passed) 1 else 0) + ahead + 1 <= fit) return StopFold(passed, ahead, 0)
    if (ahead + 1 <= fit) return StopFold(false, ahead, 0)
    if (fit < FOLD_ROWS) return minOf(ahead, 1).let { StopFold(false, it, ahead - it, row = false) }
    var room = fit - FOLD_ROWS
    val withPassed = passed && room >= 1
    if (withPassed) room--
    val kept = 1 + room.coerceIn(0, ahead - 1 - LEAST_FOLD)
    return StopFold(withPassed, kept, ahead - kept)
}

/** The next stop, the fold and the exit. */
private const val FOLD_ROWS = 3

/** One row for one stop would gain nothing. */
private const val LEAST_FOLD = 2

/** The room beside a stop's name in the short band, on each side. */
internal const val STOP_NAME_SIDE = 2

/** The least width a stop between keeps in the short band, cut short, before it would read as nothing at all. */
internal const val STOP_LEAST_WIDTH = 56

/** A stop in the short band: its [name], the [need] in pixels to show it whole on at most two lines, and its part. */
internal data class BandStop(val name: String, val need: Float, val passed: Boolean = false, val exit: Boolean = false)

/**
 * The width a name needs on at most two lines, broken after a space or a hyphen as the text will be: the smaller of its width on one
 * line and the wider line of its best break. [width] measures a piece of text on one line.
 */
internal fun twoLineWidth(name: String, width: (String) -> Float): Float {
    val breaks = name.indices.filter { name[it] == ' ' || name[it] == '-' }.map { i ->
        maxOf(width(name.substring(0, if (name[i] == '-') i + 1 else i).trimEnd()), width(name.substring(i + 1).trimStart()))
    }
    return (breaks + width(name)).min()
}

/**
 * The stops the short band shows in [total] pixels and the width of each. Where every name fits a column of the same width,
 * they share the band evenly. Otherwise the stop to get off at takes the width its name needs; if the rest then does not fit, the
 * stop passed last is left out; what still does not fit is cut short, first the stops between, so the next stop keeps its name as
 * long as it can. No column gets less than [least] unless the band itself is too narrow.
 */
internal fun bandColumns(stops: List<BandStop>, total: Float, least: Float): List<Pair<BandStop, Float>> {
    if (stops.isEmpty()) return emptyList()
    if (stops.all { it.need <= total / stops.size }) return stops.map { it to total / stops.size }
    val kept = if (stops.sumOf { it.need.toDouble() } > total) stops.filterNot { it.passed } else stops
    val exit = kept.last()
    val others = kept.dropLast(1)
    val exitWidth = minOf(exit.need, total - others.size * minOf(least, total / kept.size))
    val room = total - exitWidth
    val widths: List<Float> = when {
        others.isEmpty() -> emptyList()
        others.all { it.need <= room / others.size } -> others.map { room / others.size }
        others.sumOf {
            it.need.toDouble()
        } <= room -> (room - others.sumOf { it.need.toDouble() }.toFloat()).let { slack -> others.map { it.need + slack / others.size } }
        else -> {
            // The next stop is the first after the one passed; the stops between it and the exit give way first.
            val next = others.indexOfFirst { !it.passed }.coerceAtLeast(0)
            val rest = others.size - 1
            val nextWidth = minOf(others[next].need, room - rest * minOf(least, room / others.size))
            val between = if (rest > 0) (room - nextWidth) / rest else 0f
            others.indices.map { if (it == next) nextWidth else between }
        }
    }
    return others.zip(widths) + (exit to (if (others.isEmpty()) total else exitWidth))
}

/**
 * "Andere Verbindungen" alone in a row at the start, for a delay at the destination: the footer says the arrival and by how much, so
 * the row does not say it again.
 */
@Composable
internal fun DelayRow(searching: Boolean, replan: () -> Unit, compact: Boolean = false) {
    // Across, where the column is short, it is scrolled into view when it comes up.
    GuidanceBlock(Modifier.inViewWhenPlaced(Unit).testTag("transitDelay")) {
        Row(Modifier.fillMaxWidth().heightIn(min = 40.dp).padding(horizontal = 16.dp, vertical = if (compact) 2.dp else 8.dp)) {
            EdgeButton(REPLAN, "replanDelay", enabled = !searching, onClick = replan)
        }
    }
}

/**
 * Upright, "Andere Verbindungen" for a delay at the destination stands at the thumb, above the band, where every other decision
 * of the guidance stands: outlined, at the start.
 */
@Composable
internal fun DelayButton(replan: () -> Unit) {
    Box(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp).testTag("transitDelay")) {
        EdgeButton(REPLAN, "replanDelay", height = THUMB_EDGE_HEIGHT, onClick = replan)
    }
}

/** A button at the thumb with an edge only: the least a finger needs. */
private val THUMB_EDGE_HEIGHT = 48.dp

/** The search for other connections, by one name beside a delay, a problem and in "Schritte". */
internal const val REPLAN = "Andere Verbindungen"

/** The pill in the head of its own line colour, read out as the vehicle and its line. */
@Composable
internal fun HeadPill(ride: TransitLeg, riding: Boolean, modifier: Modifier = Modifier) =
    RidePill(ride, ride.ownState(), modifier, ground = if (riding) PillGround.LINE else PillGround.BANNER)

/** A ride's pill in the guidance, read out as the vehicle and its line, and its state where the pill shows one. */
@Composable
internal fun RidePill(ride: TransitLeg, state: LineState, modifier: Modifier = Modifier, ground: PillGround = PillGround.SURFACE) {
    val spoken = listOfNotNull(lineOf(ride), state.spoken).joinToString(", ")
    Box(modifier.clearAndSetSemantics { contentDescription = spoken }) { LinePill(ride, state = state, ground = ground) }
}

/** Whether the live data say the ride at [leg] is cancelled. */
internal fun TransitProgress.cancelledAt(leg: Int) = problem?.takeIf { it.leg == leg }?.cancelled == true
