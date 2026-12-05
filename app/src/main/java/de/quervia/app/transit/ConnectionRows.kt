package de.quervia.app.transit

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import de.quervia.app.guidance.distanceLabel
import de.quervia.app.ui.OpenMaps
import java.time.Instant
import kotlin.math.roundToInt

/** Space between the pieces of a line band; the same 3 dp as the gaps of a network diagram's line ribbon. */
private val BAND_GAP = 3.dp

/** A walk is at least a few dots wide, so even a short one reads as walking. */
private val WALK_MIN = 10.dp

private val PunctualityStyle = OpenMaps.type.bodySmall.copy(fontWeight = FontWeight.Bold)

/**
 * The fixed column for "pünktlich" or "+12 Min.": measured in the row's own type, so it grows with the font. A width in sp would not:
 * Android scales large sp values less than small ones (non-linear font scaling), and at 1.3 the text no longer fitted.
 */
@Composable
private fun punctualityWidth(): Dp {
    val measurer = rememberTextMeasurer()
    val style = LocalTextStyle.current.merge(PunctualityStyle)
    val density = LocalDensity.current
    return remember(measurer, style, density) {
        with(density) { listOf("pünktlich", "+88 Min.", "−88 Min.").maxOf { measurer.measure(it, style).size.width }.toDp() + 2.dp }
    }
}

/** What the band shows, in words for screen readers: transfers, cycling and walking. */
private fun TransitConnection.bandSummary() = buildList {
    if (rides.isNotEmpty()) add(if (transfers == 1) "1 Umstieg" else "$transfers Umstiege")
    if (cycleMeters > 0) add("${distanceLabel(cycleMeters)} ${if (rented) "Leihrad" else "Rad"} (${minutes(cycleSeconds)})")
    if (walkMeters > 0) add("${walkMeters.roundToInt()} m Fußweg (${minutes(walkSeconds)})")
}.joinToString(" · ")

/**
 * One connection in the list: the times and the duration, below them its line band and on the right how punctual it runs.
 * Rows are parted by fine lines, not drawn as cards; the row the map strip shows is [shown] on a quiet tint. Tapping opens the
 * connection as the view of the chosen trip.
 *
 * [liveColumn] keeps the right column in every row once any row has live data, so the bands of all rows end at the same place.
 * [note] is an extra quiet line below the band, such as the rental system a connection needs.
 */
@Composable
internal fun ConnectionRow(
    connection: TransitConnection,
    day: Instant?,
    shown: Boolean,
    liveColumn: Boolean,
    note: String? = null,
    noteTag: String? = null,
    open: () -> Unit
) {
    val colors = OpenMaps.colors
    Column(Modifier.fillMaxWidth().background(if (shown) colors.track else Color.Transparent)) {
        HorizontalDivider(color = colors.line)
        Column(
            Modifier.testTag("connection").clickable(onClickLabel = "Fahrt ansehen", role = Role.Button, onClick = open)
                .padding(horizontal = 16.dp).padding(top = 10.dp, bottom = 12.dp)
        ) {
            val struck = if (connection.cancelled) TextDecoration.LineThrough else null
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
                // Marks relate to the requested day, so a planned date and a change of day stay visible.
                val times = "${clock(connection.departure, day)} – ${clock(connection.arrival, day ?: connection.departure)}"
                Text(
                    times,
                    fontWeight = FontWeight.Bold,
                    style = OpenMaps.type.time,
                    textDecoration = struck,
                    modifier = Modifier.weight(1f)
                        .then(if (connection.cancelled) Modifier.semantics { contentDescription = "laut Fahrplan $times" } else Modifier)
                )
                val duration = listOfNotNull(minutes(connection.seconds), connection.wayNote()).joinToString(" · ")
                Text(
                    duration,
                    fontWeight = FontWeight.SemiBold,
                    style = OpenMaps.type.bodySmall,
                    textDecoration = struck,
                    textAlign = TextAlign.End,
                    modifier = Modifier.padding(start = 12.dp).testTag("connectionDuration")
                )
            }
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                LineBand(connection, Modifier.weight(1f))
                if (liveColumn) {
                    val punctuality = connection.punctuality()
                    Text(
                        punctuality?.text.orEmpty(),
                        style = PunctualityStyle,
                        textAlign = TextAlign.End,
                        maxLines = 1,
                        softWrap = false,
                        color = if (punctuality?.late == true) colors.warn else colors.live,
                        modifier = Modifier.padding(start = 10.dp).width(punctualityWidth()).testTag("punctuality")
                            // Read out in full: which rides the live data cover.
                            .semantics { connection.liveSummary()?.let { contentDescription = it } }
                    )
                }
            }
            ConnectionWarnings(connection)
            note?.let {
                Text(
                    it,
                    style = OpenMaps.type.note,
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
    val colors = OpenMaps.colors
    if (connection.cancelled) {
        connection.liveSummary()?.let { gone ->
            Text(
                gone,
                style = OpenMaps.type.note,
                fontWeight = FontWeight.Bold,
                color = colors.warn,
                modifier = Modifier.padding(top = 6.dp).testTag("cancelledRides")
            )
        }
    }
    connection.endangeredConnection()?.takeIf { !connection.cancelled }?.let { ride ->
        Text(
            "Anschluss an ${ride.lineLabel} ist laut Live-Daten gefährdet.",
            style = OpenMaps.type.note,
            fontWeight = FontWeight.Bold,
            color = colors.transfer,
            modifier = Modifier.padding(top = 6.dp).testTag("endangeredConnection")
        )
    }
}

/**
 * The quiet stand-in while Bike & Ride or the rental bicycle is still asked for: as high as a connection row, so the row
 * that replaces it moves nothing, and when no suggestion comes its place simply closes below everything else.
 */
@Composable
internal fun PendingRow(text: String, tag: String, liveColumn: Boolean) {
    val colors = OpenMaps.colors
    Column(Modifier.fillMaxWidth()) {
        HorizontalDivider(color = colors.line)
        Column(
            Modifier.testTag(tag).semantics(mergeDescendants = true) {}.padding(horizontal = 16.dp).padding(top = 10.dp, bottom = 12.dp)
        ) {
            // The same type sizes as a row, so both lines are as high as there.
            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    text,
                    style = OpenMaps.type.time,
                    color = colors.muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                // Only for the height; nothing to read out.
                Text("", style = OpenMaps.type.bodySmall, modifier = Modifier.clearAndSetSemantics {})
            }
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    BandPillFrame(colors.line, null, Modifier.fillMaxWidth(.6f)) {
                        Text("", style = OpenMaps.type.lineNumber, modifier = Modifier.clearAndSetSemantics {})
                    }
                }
                if (liveColumn) {
                    Text(
                        "",
                        style = PunctualityStyle,
                        modifier = Modifier.padding(
                            start = 10.dp
                        ).width(punctualityWidth()).clearAndSetSemantics {
                        }
                    )
                }
            }
        }
    }
}

/**
 * The line band: each ride a pill in its line colours with its number, a cycled stretch an ink pill "Rad", walking a dotted
 * ink line; each as wide as its share of the time, a pill at least as wide as its number. During guidance [here] puts a dot in ink
 * where the rider is. [gone]: the piece of a ride that is gone for sure during guidance, dimmed and struck through
 * as a cancelled ride in the list, everything after it dimmed; [goneText] says why, after the band's summary.
 */
@Composable
internal fun LineBand(
    connection: TransitConnection,
    modifier: Modifier,
    here: BandSpot? = null,
    gone: Int? = null,
    goneText: String? = null
) {
    val colors = OpenMaps.colors
    val pieces = remember(connection) { connection.bandPieces() }
    Layout(
        content = {
            pieces.forEachIndexed { index, piece ->
                val leg = piece.leg
                val after = if (gone != null && index > gone) Modifier.alpha(GONE_ALPHA) else Modifier
                when {
                    leg == null -> BandWalk(colors.text, after)
                    else -> LinePill(leg, after, gone = index == gone)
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
        val minimums = parts.mapIndexed { index, it ->
            if (pieces[index].leg == null) {
                WALK_MIN.roundToPx()
            } else {
                it.maxIntrinsicWidth(
                    height
                )
            }
        }
        val widths = bandWidths(pieces.map { it.seconds }, minimums, (width - gap * (pieces.size - 1)).coerceAtLeast(0))
        val placeables = parts.mapIndexed { index, it -> it.measure(Constraints.fixed(widths[index], height)) }
        val dot = here?.let { measurables.last().measure(Constraints.fixed(HERE_DOT.roundToPx(), HERE_DOT.roundToPx())) }
        layout(width, maxOf(height, dot?.height ?: 0)) {
            val top = (maxOf(height, dot?.height ?: 0) - height) / 2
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
                dot.place(
                    (center - dot.width / 2).coerceIn(0, (width - dot.width).coerceAtLeast(0)),
                    (maxOf(height, dot.height) - dot.height) / 2
                )
            }
        }
    }
}

/** The rider on the line band: a dot in ink, ringed by the surface and a fine ink line, so it stands out on any line colour. */
@Composable
private fun BandHere(ink: Color, surface: Color) {
    Canvas(Modifier.testTag("bandHere")) {
        val r = size.minDimension / 2
        drawCircle(ink, r)
        drawCircle(surface, r - 1.dp.toPx())
        drawCircle(ink, r - 4.dp.toPx())
    }
}

/** The dot that marks the rider on the line band. */
private val HERE_DOT = 16.dp

/**
 * A piece of the line band: a ride as a pill in its line colours with its number, a cycled stretch as an ink pill "Rad". The trip's
 * vertical band names each ride with the same pill.
 */
@Composable
internal fun LinePill(leg: TransitLeg, modifier: Modifier = Modifier, gone: Boolean = false) {
    val colors = OpenMaps.colors
    // A ride gone for sure during guidance looks as a cancelled one in the list.
    val struck = leg.cancelled || gone
    if (leg.cycling) {
        BandPill("Rad", colors.text, colors.surface, null, struck, modifier)
    } else {
        val line = leg.lineColors()
        BandPill(
            leg.lineLabel,
            line.background.asColor(),
            line.content.asColor(),
            colors.edge.takeIf { line.edged(colors.dark) },
            struck,
            modifier
        )
    }
}

/** How strongly a cancelled ride, and during guidance what comes after a ride gone for sure, is dimmed. */
internal const val GONE_ALPHA = .45f

/** The pill of a ride on ground in its own line colour, as in the head of the guidance: the colours swapped. */
@Composable
internal fun LinePillOnLine(leg: TransitLeg, modifier: Modifier = Modifier) {
    val line = leg.lineColors()
    BandPill(leg.lineLabel, line.content.asColor(), line.background.asColor(), null, leg.cancelled, modifier)
}

@Composable
private fun BandPill(label: String, background: Color, content: Color, edge: Color?, cancelled: Boolean, modifier: Modifier = Modifier) {
    // The tag lets tests read the colours of a line number, as on the badge before.
    BandPillFrame(background, edge, modifier.testTag("lineBadge").alpha(if (cancelled) GONE_ALPHA else 1f)) {
        Text(
            label,
            color = content,
            style = OpenMaps.type.lineNumber,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Clip,
            textDecoration = if (cancelled) TextDecoration.LineThrough else null
        )
    }
}

@Composable
private fun BandPillFrame(background: Color, edge: Color?, modifier: Modifier, content: @Composable () -> Unit) {
    val shape = RoundedCornerShape(50)
    Box(
        modifier.heightIn(
            min = 22.dp
        ).background(background, shape).then(if (edge != null) Modifier.border(1.dp, edge, shape) else Modifier)
            .padding(horizontal = 8.dp, vertical = 1.dp),
        contentAlignment = Alignment.Center
    ) { content() }
}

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
