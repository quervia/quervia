package de.quervia.app.transit

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import de.quervia.app.guidance.distanceLabel
import de.quervia.app.ui.LocalCutRows
import de.quervia.app.ui.Quervia
import de.quervia.app.ui.cutRowKey
import java.time.Instant
import kotlin.math.roundToInt

/** Space between the pieces of a line band; the same 3 dp as the gaps of a network diagram's line ribbon. */
private val BAND_GAP = 3.dp

/** A walk is at least a few dots wide, so even a short one reads as walking. */
private val WALK_MIN = 10.dp

private val PunctualityStyle = Quervia.type.bodySmall.copy(fontWeight = FontWeight.Bold)

/** The right column of a list once any of its rows has live data, holding every label it shows, "pünktlich" among them. */
internal data class LiveColumn(val labels: List<String>)

/** Null while no connection has live data, so the bands take the whole width. */
internal fun liveColumnOf(connections: List<TransitConnection>): LiveColumn? =
    connections.mapNotNull { it.punctuality()?.text }.takeIf { it.isNotEmpty() }?.let { LiveColumn((listOf(ON_TIME) + it).distinct()) }

/**
 * The column's width: its widest label in the row's own type, so "12 Min. später" or "120 Min. später" stays whole and the
 * bands keep what a shorter label leaves. A width in sp would not grow with the font: Android scales large sp values less than
 * small ones (non-linear font scaling), and at 1.3 the text no longer fitted.
 */
@Composable
private fun punctualityWidth(column: LiveColumn): Dp {
    val measurer = rememberTextMeasurer()
    val style = LocalTextStyle.current.merge(PunctualityStyle)
    val density = LocalDensity.current
    return remember(measurer, style, density, column) {
        with(density) { column.labels.maxOf { measurer.measure(it, style).size.width }.toDp() + 2.dp }
    }
}

/** The instants a row is read against: the requested [day] for "(+1)" marks and [now] for when to set off. */
internal class RowTimes(val day: Instant?, val now: Instant)

/** The marked row's 4 dp rule in [color] at its left edge, over its full height. */
private fun Modifier.markedRow(color: Color) = drawBehind { drawRect(color, size = Size(MARK_WIDTH.toPx(), size.height)) }

private val MARK_WIDTH = 4.dp

/** What the band shows, in words for screen readers: transfers, cycling and walking. */
private fun TransitConnection.bandSummary() = buildList {
    if (rides.isNotEmpty()) add(if (transfers == 1) "1 Umstieg" else "$transfers Umstiege")
    if (cycleMeters > 0) add("${distanceLabel(cycleMeters)} ${if (rented) "Leihrad" else "Rad"} (${minutes(cycleSeconds)})")
    if (walkMeters > 0) add("${walkMeters.roundToInt()} m Fußweg (${minutes(walkSeconds)})")
}.joinToString(" · ")

/**
 * One connection in the list: the times, when to set off and the duration, below them its line band and on the right how
 * punctual it runs. Rows are parted by fine lines, not drawn as cards; the row the transit field stands for is [marked] with an
 * ink rule at its left edge. Tapping opens the connection as the view of the chosen trip.
 *
 * [liveColumn] keeps the right column in every row once any row has live data, so the bands of all rows end at the same place;
 * null without live data.
 * [note] is an extra quiet line below the band, such as the rental system a connection needs.
 */
@Composable
internal fun ConnectionRow(
    connection: TransitConnection,
    times: RowTimes,
    marked: Boolean,
    liveColumn: LiveColumn?,
    note: String? = null,
    noteTag: String? = null,
    open: () -> Unit
) {
    val colors = Quervia.colors
    // In a list that keeps cut rows whole to their first line, a sliver of this row, its mark with it, is covered.
    val cut = LocalCutRows.current
    val key = cutRowKey()
    Column(
        Modifier.fillMaxWidth().then(cut?.run { Modifier.cutRow(key) } ?: Modifier)
            .then(if (marked) Modifier.markedRow(colors.text).testTag("markedConnection") else Modifier)
    ) {
        HorizontalDivider(color = colors.line)
        Column(
            Modifier.testTag("connection").clickable(onClickLabel = "Fahrt ansehen", role = Role.Button, onClick = open)
                // The mark is a bar beside the row: TalkBack hears it in words.
                .semantics { if (marked) stateDescription = "im Feld Öffis" }
                .padding(horizontal = 16.dp).padding(top = 10.dp, bottom = 12.dp)
        ) {
            ConnectionHead(connection, times.day, times.now) { cut?.firstLinePlaced(key, it) }
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                LineBand(connection, Modifier.weight(1f))
                liveColumn?.let { column ->
                    val punctuality = connection.punctuality()
                    Text(
                        punctuality?.text.orEmpty(),
                        style = PunctualityStyle,
                        textAlign = TextAlign.End,
                        maxLines = 1,
                        softWrap = false,
                        // A delay is a word, not an alarm: the red is for a break in the guidance's head.
                        color = if (punctuality?.late == true) colors.text else colors.muted,
                        modifier = Modifier.padding(start = 10.dp).width(punctualityWidth(column)).testTag("punctuality")
                            // Read out in full: which rides the live data cover.
                            .semantics { connection.liveSummary()?.let { contentDescription = it } }
                    )
                }
            }
            ConnectionWarnings(connection)
            note?.let {
                Text(
                    it,
                    style = Quervia.type.note,
                    color = colors.muted,
                    modifier = Modifier.padding(top = 6.dp).then(noteTag?.let { tag -> Modifier.testTag(tag) } ?: Modifier)
                )
            }
        }
    }
}

/** What runs worse than planned: the cancelled rides, else a transfer the live times endanger; the same in the list and the trip. */
@Composable
internal fun ConnectionWarnings(connection: TransitConnection) {
    val colors = Quervia.colors
    if (connection.cancelled) {
        connection.liveSummary()?.let { gone ->
            Text(
                gone,
                style = Quervia.type.note,
                fontWeight = FontWeight.Bold,
                // The struck pill and times carry the state; the words say which ride.
                color = colors.text,
                modifier = Modifier.padding(top = 6.dp).testTag("cancelledRides")
            )
        }
    }
    connection.endangeredConnection()?.takeIf { !connection.cancelled }?.let { ride ->
        Text(
            "Anschluss an ${ride.lineLabel} ist laut Live-Daten gefährdet.",
            style = Quervia.type.note,
            fontWeight = FontWeight.Bold,
            color = colors.transfer,
            modifier = Modifier.padding(top = 6.dp).testTag("endangeredConnection")
        )
    }
}

/**
 * The quiet stand-in while Bike & Ride or the rental bicycle is still asked for: as high as the row that replaces it, so its
 * answer moves nothing, and when no suggestion comes its place simply closes below everything else. Its head is laid out like
 * the arriving one, from [leave], [seconds] and [wayNote]: in the narrow column beside the map that head may take two lines.
 */
@Composable
internal fun PendingRow(text: String, tag: String, liveColumn: LiveColumn?, leave: String?, seconds: Long, wayNote: String) {
    val colors = Quervia.colors
    Column(Modifier.fillMaxWidth()) {
        HorizontalDivider(color = colors.line)
        Column(
            Modifier.testTag(tag).semantics(mergeDescendants = true) {}.padding(horizontal = 16.dp).padding(top = 10.dp, bottom = 12.dp)
        ) {
            PendingHead(leave, seconds, wayNote) {
                Text(text, style = Quervia.type.time, color = colors.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    PillFrame(PillLook(colors.line, null, 0.dp, false, colors.text, null), Modifier.fillMaxWidth(.6f)) {
                        Text("", style = Quervia.type.lineNumber, modifier = Modifier.clearAndSetSemantics {})
                    }
                }
                liveColumn?.let { column ->
                    Text(
                        "",
                        style = PunctualityStyle,
                        modifier = Modifier.padding(
                            start = 10.dp
                        ).width(punctualityWidth(column)).clearAndSetSemantics {
                        }
                    )
                }
            }
        }
    }
}

/**
 * The line band: each ride a pill with its number, a cycled stretch an ink pill "Rad", walking a dotted ink line; each as wide as
 * its share of the time, a pill at least as wide as its number. During guidance [here] puts a dot in ink where the rider is; the
 * pieces before it are behind the rider, grey pills and grey dots. [gone]: the piece of a ride that is gone for sure during guidance,
 * the cancelled pill if it was cancelled, else the lost one, as every ride after it; [goneText] says why, after the band's summary.
 * [goneCancelled]: the ride at [gone] is cancelled, not only out of reach. Without [gone], the rides after a cancelled one are lost.
 * [kept]: while a replacement is only offered, the trips it keeps as planned; its other rides are offered.
 */
@Composable
internal fun LineBand(
    connection: TransitConnection,
    modifier: Modifier,
    here: BandSpot? = null,
    gone: Int? = null,
    goneText: String? = null,
    kept: Set<String>? = null,
    goneCancelled: Boolean = false
) {
    val colors = Quervia.colors
    val pieces = remember(connection) { connection.bandPieces() }
    val states = bandStates(pieces, here, gone, kept, goneCancelled)
    Layout(
        content = {
            pieces.forEachIndexed { index, piece ->
                val leg = piece.leg
                if (leg == null) {
                    BandWalk(
                        if (states[index] == LineState.BEHIND) colors.control else colors.text
                    )
                } else {
                    LinePill(leg, state = states[index])
                }
            }
            if (here != null) BandHere(colors.text, colors.surface)
        },
        modifier = modifier.clipToBounds().testTag("lineBand").semantics {
            contentDescription = listOfNotNull(connection.bandSummary(), goneText?.takeIf { gone != null }).joinToString(". ")
        }
    ) { measurables, constraints ->
        val gap = BAND_GAP.roundToPx()
        val width = constraints.maxWidth
        val parts = measurables.take(pieces.size)
        val pills = parts.filterIndexed { index, _ -> pieces[index].leg != null }
        val height = pills.maxOfOrNull { it.minIntrinsicHeight(Constraints.Infinity) } ?: 22.dp.roundToPx()
        val minimums = parts.mapIndexed { index, part ->
            if (pieces[index].leg == null) {
                WALK_MIN.roundToPx()
            } else {
                part.maxIntrinsicWidth(height)
            }
        }
        val widths = bandWidths(pieces.map { it.seconds }, minimums, (width - gap * (pieces.size - 1)).coerceAtLeast(0))
        val placeables = parts.mapIndexed { index, part -> part.measure(Constraints.fixed(widths[index], height)) }
        val dot = here?.let { measurables.last().measure(Constraints.fixed(HERE_WIDTH.roundToPx(), HERE_HEIGHT.roundToPx())) }
        // The marker stands above the band, pointing down at where the rider is.
        val above = dot?.let { it.height + HERE_GAP.roundToPx() } ?: 0
        layout(width, height + above) {
            val top = above
            var x = 0
            val starts = placeables.map {
                val start = x
                it.place(x, top)
                x += it.width + gap
                start
            }
            if (dot != null && here != null) {
                val piece = here.piece.coerceIn(0, placeables.lastIndex)
                val center = starts[piece] + (placeables[piece].width * here.fraction.coerceIn(0f, 1f)).roundToInt()
                dot.place((center - dot.width / 2).coerceIn(0, (width - dot.width).coerceAtLeast(0)), 0)
            }
        }
    }
}

/** The state of each of the band's [pieces], with [here], [gone], [kept] and [goneCancelled] as in [LineBand]. */
private fun bandStates(pieces: List<BandPiece>, here: BandSpot?, gone: Int?, kept: Set<String>?, goneCancelled: Boolean): List<LineState> {
    val lost = gone ?: pieces.indexOfFirst { it.leg?.cancelled == true }.takeIf { it >= 0 }
    return pieces.mapIndexed { index, piece ->
        val behind = here != null && index < here.piece
        bandState(piece.leg, behind, lost != null && index >= lost, kept, cancelled = goneCancelled && index == gone)
    }
}

/**
 * The state of a piece of the band, a ride or, without [leg], a walk: [behind] the rider, [lost] as the ride gone for sure or one
 * after it, else its own; [cancelled] where the live data cancelled it.
 */
private fun bandState(leg: TransitLeg?, behind: Boolean, lost: Boolean, kept: Set<String>?, cancelled: Boolean): LineState = when {
    behind -> LineState.BEHIND
    leg == null -> LineState.AHEAD
    kept != null && !leg.onStreet && leg.trip !in kept -> LineState.OFFERED
    leg.cancelled || cancelled -> LineState.CANCELLED
    lost -> LineState.LOST
    else -> LineState.AHEAD
}

/** The rider on the line band: a marker in ink above it, pointing down, edged by the surface so it stands on any ground. */
@Composable
private fun BandHere(ink: Color, surface: Color) {
    Canvas(Modifier.testTag("bandHere")) {
        val marker = Path().apply {
            moveTo(0f, 0f)
            lineTo(size.width, 0f)
            lineTo(size.width / 2, size.height)
            close()
        }
        drawPath(marker, surface, style = Stroke(width = 2.dp.toPx(), join = StrokeJoin.Round))
        drawPath(marker, ink)
    }
}

/** The marker of the rider above the line band. */
private val HERE_WIDTH = 14.dp
private val HERE_HEIGHT = 9.dp
private val HERE_GAP = 2.dp

/** Walking, also when it includes waiting for the next ride: round ink dots along the middle of the band. */
@Composable
private fun BandWalk(ink: Color, modifier: Modifier = Modifier) {
    Canvas(modifier.testTag("bandWalk")) {
        val dot = 2.6.dp.toPx()
        val y = size.height / 2
        drawLine(
            ink,
            Offset(dot / 2, y),
            Offset(size.width - dot / 2, y),
            strokeWidth = dot,
            cap = StrokeCap.Round,
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(0f, dot * 2.2f))
        )
    }
}
