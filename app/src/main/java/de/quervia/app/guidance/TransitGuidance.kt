package de.quervia.app.guidance

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import de.quervia.app.transit.LinePill
import de.quervia.app.transit.LineState
import de.quervia.app.transit.PillGround
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.TransitLeg
import de.quervia.app.transit.asColor
import de.quervia.app.transit.clock
import de.quervia.app.transit.delayLabel
import de.quervia.app.transit.goneState
import de.quervia.app.transit.lineColors
import de.quervia.app.transit.ownState
import de.quervia.app.ui.Quervia
import de.quervia.app.ui.inControl
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.launch

/**
 * What the head of the guidance says during a connection: [large] is the one thing that counts now, [line] stands below it.
 * With a [ride] the head takes that ride's line colour and its number stands before [line]; without, it is the ink banner.
 * [spoken] is what TalkBack says for [large] where the short words on screen need [line] to make a sentence.
 */
internal data class GuidanceHead(val large: String, val line: String, val ride: TransitLeg? = null, val spoken: String? = null)

/**
 * The head for the stage of a connection; null while walking turn by turn, where the head shows the next turn as on a bicycle.
 * [now] is the guidance's clock, [destination] the name of where the connection ends.
 */
internal fun TransitProgress.head(walk: NavigationProgress?, now: Instant, destination: String?): GuidanceHead? = when (val stage = stage) {
    // On the last stretch the stop or the destination itself is named.
    is TransitStage.Walk -> if (walk != null && !walk.arrived && walk.next.turn != Turn.ARRIVE) {
        null
    } else {
        GuidanceHead(
            walk?.takeIf { !it.arrived }?.let { distanceLabel(it.metersToNext) }
                ?: if (stage.rental != null) {
                    "Mit dem Leihrad"
                } else if (stage.cycling) {
                    "Mit dem Rad"
                } else {
                    "Zu Fuß"
                },
            stage.goal()
        )
    }
    is TransitStage.Wait -> GuidanceHead(
        untilDeparture(now, stage.departure),
        listOfNotNull(stage.ride.headsign?.let { "Richtung $it" }, stage.ride.from?.platform?.let(::platformLabel)).joinToString(" · ")
            .ifEmpty { "ab ${stage.ride.from?.name ?: "hier"}" },
        stage.ride
    )
    is TransitStage.Ride -> {
        val name = stage.ride.to?.name ?: "Ausstieg"
        val exit = "$name · ${clock(stage.arrival)}"
        when {
            stage.exitSoon -> GuidanceHead("Jetzt aussteigen", exit, stage.ride)
            // Large stands what to do, in one line as in every other moment; below it where and when.
            stage.getOffNext -> GuidanceHead(
                "Gleich aussteigen",
                "Nächster Halt: $exit",
                stage.ride,
                spoken = "Nächster Halt $name, dort aussteigen"
            )
            else -> GuidanceHead("Noch ${stage.stopsLeft} Halte", "Aussteigen: $exit", stage.ride)
        }
    }
    TransitStage.Arrived -> GuidanceHead("Ziel erreicht", destination.orEmpty())
}

/** "in 4 Min." until a departure, "jetzt" in its last minute; never broken within. */
internal fun untilDeparture(now: Instant, departure: Instant) =
    Duration.between(now, departure).toMinutes().let { if (it < 1) "jetzt" else "in$NBSP$it${NBSP}Min." }

/** A no-break space: in the guidance "Gleis 1", "in 6 Min." and "+1 Min." never break within. */
internal const val NBSP = '\u00A0'

/** "Gleis 1" that never breaks within. */
internal fun platformLabel(platform: String) = "Gleis$NBSP$platform"

/** [delayLabel] that never breaks within, as "+1 Min." beside a departure. */
internal fun delayText(seconds: Long) = delayLabel(seconds)?.replace(' ', NBSP)

/**
 * The delay at the destination shown as its own row with "Neu berechnen", in seconds behind the timetable: that of the last
 * ride, as the live data and the way along its line know it. Null while it is less than [DELAY_ROW_SECONDS], or nothing live is known.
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

/** From three minutes on a delay is worth a new search; smaller ones only show beside the departure. */
internal const val DELAY_ROW_SECONDS = 180L

/**
 * A row below the head of the guidance: on the surface, or on [background], over the full width, parted from the next by a
 * hairline, for what comes then and for notes and warnings.
 */
@Composable
internal fun GuidanceRow(modifier: Modifier = Modifier, background: Color? = null, content: @Composable RowScope.() -> Unit) {
    GuidanceBlock(modifier, background) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 40.dp).padding(horizontal = 16.dp, vertical = 8.dp),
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

/** A button with an edge in the role `control`, as in the bar at the bottom, for "Neu berechnen" beside a warning. */
@Composable
internal fun EdgeButton(text: String, tag: String, enabled: Boolean = true, onClick: () -> Unit) {
    val colors = Quervia.colors
    // On the surface also where it stands on the tint of a warning.
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(20.dp),
        border = BorderStroke(1.dp, colors.control),
        colors = ButtonDefaults.outlinedButtonColors(containerColor = colors.surface),
        contentPadding = PaddingValues(horizontal = 14.dp),
        modifier = Modifier.height(40.dp).testTag(tag)
    ) {
        Text(text, style = Quervia.type.bodySmall.inControl(), fontWeight = FontWeight.SemiBold, color = colors.text, maxLines = 1)
    }
}

/**
 * Buttons side by side from the start with a gap of 8 dp where they all fit, else one below the other over the full width.
 */
@Composable
internal fun SideBySideOrStacked(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Layout(content, modifier) { measurables, constraints ->
        val gap = 8.dp.roundToPx()
        val fits = measurables.sumOf {
            it.maxIntrinsicWidth(constraints.maxHeight)
        } + gap * (measurables.size - 1).coerceAtLeast(0) <= constraints.maxWidth
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val placeables = measurables.map { it.measure(if (fits) loose else loose.copy(minWidth = constraints.maxWidth)) }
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
                    it.placeRelative(x, (height - it.height) / 2)
                    x += it.width + gap
                } else {
                    it.placeRelative(0, y)
                    y += it.height + gap
                }
            }
        }
    }
}

/**
 * The row below the head for the stage of a connection: on the way to a stop the ride there with its departure and how
 * punctual it is, at the stop its departure, in the vehicle the next stops, before getting off the transfer to the next ride.
 * [vertical]: across, in the vehicle the stops up to the one to get off at stand one below the other, in at most [stopsRoom]
 * pixels where they can; [stopsHeight] learns the height they take.
 */
@Composable
internal fun TransitStageRow(
    connection: TransitConnection,
    transit: TransitProgress,
    now: Instant,
    vertical: Boolean = false,
    stopsRoom: Int = Int.MAX_VALUE,
    stopsHeight: (Int) -> Unit = {}
) {
    val legs = connection.legs
    // A ride gone for sure is shown as gone: struck through and muted, without minutes to its departure or how punctual it runs.
    val gone = transit.goneRide()
    val why = transit.problem?.text
    when (val stage = transit.stage) {
        is TransitStage.Walk -> {
            if (stage.progress?.arrived == true) return
            val ride = stage.ride
            val rideLeg = (stage.leg until legs.size).firstOrNull { !legs[it].onStreet }
            val rideGone = rideLeg != null && rideLeg == gone
            if (ride != null && rideLeg != null && !stage.cycling && stage.pickUp == null) {
                val departure = stage.departure ?: ride.departure
                val text = listOfNotNull(
                    "ab ${ride.from?.name?.let { "$it " }.orEmpty()}${clock(departure)}",
                    ride.from?.platform?.let(::platformLabel),
                    untilDeparture(now, departure).takeIf { !rideGone }
                ).joinToString(DOT)
                DepartureRow(ride, text, transit.times.getOrNull(rideLeg)?.departureDelay, why.takeIf { rideGone })
            } else {
                GuidanceRow(Modifier.testTag("thenManeuver").semantics(mergeDescendants = true) {}) {
                    val departure = ride?.let {
                        val platform = it.from?.platform?.let { p -> " · ${platformLabel(p)}" }.orEmpty()
                        "${lineOf(it)}$platform · ${clock(stage.departure ?: it.departure)}"
                    }
                    val text = stage.then { departure.orEmpty() }
                    // Only the ride is struck through; leaving the bicycle stays to do.
                    Text(
                        if (rideGone && departure != null) struckPart(text, departure, Quervia.colors.muted) else AnnotatedString(text),
                        style = Quervia.type.body,
                        fontWeight = FontWeight.Medium,
                        modifier = if (rideGone) Modifier.semantics { contentDescription = "$text. ${why.orEmpty()}" } else Modifier
                    )
                }
            }
        }
        is TransitStage.Wait -> DepartureRow(
            null,
            "Abfahrt ${clock(
                stage.departure
            )}",
            transit.times.getOrNull(stage.leg)?.departureDelay,
            why.takeIf {
                stage.leg == gone
            }
        )
        is TransitStage.Ride -> {
            if (stage.getOffNext) {
                (stage.leg + 1 until legs.size).firstOrNull { !legs[it].onStreet }?.let { next ->
                    TransferRow(
                        stage,
                        legs[next],
                        transit.times.getOrNull(stage.leg)?.arrival ?: stage.arrival,
                        transit.times.getOrNull(next)?.departure ?: legs[next].departure,
                        why.takeIf { next == gone }
                    )
                }
            }
            if (vertical) {
                StopColumn(stage, stopsRoom, stopsHeight)
            } else if (!stage.getOffNext) {
                NextStops(stage)
            }
        }
        TransitStage.Arrived -> Unit
    }
}

/** A no-break space before each dot, so a wrapped line never starts with one. */
private const val DOT = "\u00A0· "

/** [text] with [part] in it struck through and in [color]; the rest as it is. */
internal fun struckPart(text: String, part: String, color: Color): AnnotatedString = buildAnnotatedString {
    val start = text.indexOf(part).takeIf { it >= 0 } ?: return AnnotatedString(text)
    append(text)
    addStyle(SpanStyle(textDecoration = TextDecoration.LineThrough, color = color), start, start + part.length)
}

/**
 * A departure with the line's number before it and, once anything live is known, how punctual it runs on the right. With [gone],
 * why the ride is gone for sure, it is struck through and muted as a cancelled ride in the list, without punctuality.
 */
@Composable
private fun DepartureRow(ride: TransitLeg?, text: String, delay: Long?, gone: String? = null) {
    val colors = Quervia.colors
    GuidanceRow(Modifier.testTag("thenManeuver").semantics(mergeDescendants = true) {}) {
        ride?.let { RidePill(it, if (gone != null) it.goneState() else it.ownState()) }
        if (gone != null) {
            Text(
                struckPart(text, text, colors.muted),
                style = Quervia.type.body,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f)
                    .semantics { contentDescription = "$text. $gone" }
            )
            return@GuidanceRow
        }
        Text(text, style = Quervia.type.body, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
        delay?.let {
            val late = delayText(it)
            Text(
                late ?: "pünktlich",
                style = Quervia.type.bodySmall,
                fontWeight = FontWeight.Bold,
                color = if (late != null) colors.warn else colors.live,
                maxLines = 1,
                modifier = Modifier.testTag("departurePunctuality")
            )
        }
    }
}

/**
 * In the vehicle: a short band of the stops to come up to the one to get off at, after the one passed last. Passed is filled
 * and dimmed, the stop to get off at bold; more stops between than fit are left out, the stretch over them dotted. Names wrap onto
 * two lines; the stop to get off at is never cut short, and where room runs out the passed stop goes first.
 */
@Composable
private fun NextStops(stage: TransitStage.Ride) {
    val colors = Quervia.colors
    val ride = stage.ride
    val k = stage.nextStop.coerceIn(0, ride.stops.size)
    val passed = if (k == 0) ride.from?.name else ride.stops[k - 1].name
    val ahead = ride.stops.drop(k).map { it.name ?: "Halt" }
    val exit = ride.to?.name ?: "Ausstieg"
    val shown = ahead.take(2)
    val skipped = ahead.size > shown.size
    val line = ride.lineColors()
    // A line colour that would vanish on the surface is drawn in ink, as the stops on the map.
    val rail = if (line.edged(colors.dark)) colors.text else line.background.asColor()
    val said = (if (ahead.isEmpty()) "" else "Nächste Halte: ${ahead.joinToString(", ")}. ") + "Aussteigen: $exit"
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    // Measured in the very style the names are drawn in.
    val plain = LocalTextStyle.current.merge(Quervia.type.label)
    val bold = plain.copy(fontWeight = FontWeight.Bold)
    // TalkBack hears the stops as one sentence; the names stay in the tree beneath it for tests to measure.
    GuidanceBlock(Modifier.testTag("nextStops").semantics(mergeDescendants = true) { contentDescription = said }) {
        BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            val total = constraints.maxWidth.toFloat()
            val gap = with(density) { (2 * STOP_NAME_SIDE).dp.toPx() }
            // A little room to spare: the measured line and the laid out paragraph differ by a few pixels.
            val spare = with(density) { 4.dp.toPx() }
            fun need(name: String, exit: Boolean) = twoLineWidth(name) {
                measurer.measure(it, if (exit) bold else plain, maxLines = 1, softWrap = false).size.width.toFloat()
            } + gap + spare
            val stops = listOfNotNull(
                passed?.let { BandStop(it, need(it, false), passed = true) }
            ) + shown.map { BandStop(it, need(it, false)) } +
                BandStop(exit, need(exit, true), exit = true)
            val columns = bandColumns(stops, total, least = with(density) { STOP_LEAST_WIDTH.dp.toPx() })
            // Without gaps between the stops, so their rail runs through.
            Row(Modifier.fillMaxWidth()) {
                columns.forEachIndexed { i, (node, width) ->
                    Column(
                        Modifier.width(
                            with(density) {
                                width.toDp()
                            }
                        ).alpha(if (node.passed) .55f else 1f),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Canvas(Modifier.fillMaxWidth().height(12.dp)) {
                            val y = size.height / 2
                            val bar = 4.dp.toPx()
                            val dotted = PathEffect.dashPathEffect(floatArrayOf(bar, bar))
                            if (i > 0) {
                                drawLine(
                                    rail,
                                    Offset(0f, y),
                                    Offset(size.width / 2, y),
                                    bar,
                                    pathEffect = dotted.takeIf { skipped && node.exit }
                                )
                            }
                            if (i < columns.lastIndex) {
                                drawLine(
                                    rail,
                                    Offset(size.width / 2, y),
                                    Offset(size.width, y),
                                    bar,
                                    pathEffect = dotted.takeIf { skipped && columns[i + 1].first.exit }
                                )
                            }
                            val r = 5.dp.toPx()
                            val c = Offset(size.width / 2, y)
                            if (node.passed) {
                                drawCircle(rail, r, c)
                            } else {
                                drawCircle(colors.surface, r, c)
                                drawCircle(rail, r - 1.2.dp.toPx(), c, style = Stroke(2.4.dp.toPx()))
                            }
                        }
                        Text(
                            node.name,
                            style = if (node.exit) bold else plain,
                            color = if (node.exit) colors.text else colors.muted,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(top = 2.dp, start = STOP_NAME_SIDE.dp, end = STOP_NAME_SIDE.dp)
                                .testTag(
                                    when {
                                        node.exit -> "nextStopsExit"
                                        node.passed -> "nextStopsPassed"
                                        else -> "nextStopsStop"
                                    }
                                )
                        )
                    }
                }
            }
        }
    }
}

/**
 * Across, in the vehicle: the stops up to the one to get off at, one below the other on the line's rail, with their times.
 * The one passed last filled and dimmed, the stop to get off at bold. Where they do not all fit in [room] pixels, the passed stop
 * goes first and then the stops before the exit fold into one row, so the next stop and the exit stay in view ([foldStops]). With
 * room for only two rows, e.g. at a large font, the stops between give way without a row, the rail to the exit dotted.
 * Each row stands whole or not at all: the column is measured as laid out, a name over two lines included; where it does
 * not fit in [room] it first gives up its margin above and below the rows, then a row; where not even the exit fits, no stop
 * shows and the head names the exit alone.
 */
@Composable
private fun StopColumn(stage: TransitStage.Ride, room: Int, height: (Int) -> Unit) {
    val colors = Quervia.colors
    val density = LocalDensity.current
    val ride = stage.ride
    val k = stage.nextStop.coerceIn(0, ride.stops.size)
    data class Row(val name: String, val at: Instant?, val passed: Boolean = false, val exit: Boolean = false, val folded: Int = 0)
    val passed = if (k == 0) {
        ride.from?.let { Row(it.name ?: "Einstieg", ride.departure, passed = true) }
    } else {
        ride.stops[k - 1].let { Row(it.name ?: "Halt", it.arrival, passed = true) }
    }
    val ahead = ride.stops.drop(k).map { Row(it.name ?: "Halt", it.arrival) }
    val exit = Row(ride.to?.name ?: "Ausstieg", stage.arrival, exit = true)
    // A row is at least as high as a line of its text with its padding, and never lower than 40 dp: at most this many fit.
    val textStyle = LocalTextStyle.current.merge(Quervia.type.body)
    val line = rememberTextMeasurer().measure("Hg", textStyle).size.height
    val rowHeight = maxOf(with(density) { 40.dp.roundToPx() }, line + with(density) { 12.dp.roundToPx() })
    val most = (room / rowHeight).coerceAtLeast(0)
    val lineColors = ride.lineColors()
    val rail = if (lineColors.edged(colors.dark)) colors.text else lineColors.background.asColor()
    val said = (if (ahead.isEmpty()) "" else "Nächste Halte: ${ahead.joinToString(", ") { it.name }}. ") + "Aussteigen: ${exit.name}"

    // Where the other rows leave too little room for even the folded column, they scroll so that the exit is in view; just before
    // getting off the head names it, and the transfer above comes first.
    fun rowsOf(fold: StopFold) = listOfNotNull(passed?.takeIf { fold.passed }) + ahead.take(fold.kept) +
        listOfNotNull(
            Row("${fold.folded} weitere Halte", null, folded = fold.folded).takeIf {
                fold.row
            }
        ) + listOfNotNull(exit.takeIf { fold.exit })
    val column: @Composable (StopFold, Boolean) -> Unit = { fold, compact ->
        val rows = rowsOf(fold)
        val exitInView = if (stage.getOffNext) Modifier else Modifier.inViewWhenPlaced(k to rows.size)
        // Stops left out without a row of their own: the rail into the exit dotted, as in the short band upright.
        val skipped = fold.folded > 0 && !fold.row
        if (rows.isNotEmpty()) {
            GuidanceBlock(Modifier.testTag("stopColumn").semantics(mergeDescendants = true) { contentDescription = said }) {
                Column(Modifier.fillMaxWidth().padding(vertical = if (compact) 0.dp else 8.dp)) {
                    rows.forEachIndexed { i, row ->
                        androidx.compose.foundation.layout.Row(
                            Modifier.fillMaxWidth().heightIn(min = 40.dp).height(IntrinsicSize.Min)
                                .then(if (row.exit) exitInView else Modifier)
                                .alpha(if (row.passed) .55f else 1f).padding(start = 16.dp, end = 16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            // The rail runs through from stop to stop; the dot sits in the middle of the row, none where stops are folded.
                            Canvas(Modifier.width(12.dp).fillMaxHeight()) {
                                val x = size.width / 2
                                val y = size.height / 2
                                val bar = 4.dp.toPx()
                                val dotted = PathEffect.dashPathEffect(floatArrayOf(bar, bar))
                                if (i > 0) {
                                    drawLine(
                                        rail,
                                        Offset(x, 0f),
                                        Offset(x, y),
                                        bar,
                                        pathEffect = dotted.takeIf { skipped && row.exit }
                                    )
                                }
                                if (i < rows.lastIndex) {
                                    drawLine(
                                        rail,
                                        Offset(x, y),
                                        Offset(x, size.height),
                                        bar,
                                        pathEffect = dotted.takeIf { skipped && rows[i + 1].exit }
                                    )
                                }
                                val r = 5.dp.toPx()
                                if (row.folded > 0) {
                                    Unit
                                } else if (row.passed) {
                                    drawCircle(rail, r, Offset(x, y))
                                } else {
                                    drawCircle(colors.surface, r, Offset(x, y))
                                    drawCircle(rail, r - 1.2.dp.toPx(), Offset(x, y), style = Stroke(2.4.dp.toPx()))
                                }
                            }
                            val weight = if (row.exit) FontWeight.Bold else FontWeight.Normal
                            val color = if (row.exit || (!row.passed && row.folded == 0)) colors.text else colors.muted
                            Text(
                                row.name,
                                style = textStyle,
                                fontWeight = weight,
                                color = color,
                                modifier = Modifier.weight(1f).padding(vertical = 6.dp)
                                    .testTag(
                                        when {
                                            row.exit -> "stopColumnExit"
                                            row.passed -> "stopColumnPassed"
                                            row.folded > 0 -> "stopColumnFolded"
                                            else -> "stopColumnStop"
                                        }
                                    )
                            )
                            row.at?.let { Text(clock(it), style = textStyle, fontWeight = weight, color = color) }
                        }
                    }
                }
            }
        }
    }
    // From the most rows that could fit down to none, the first column that is no higher than the room as laid out: first with its
    // margin above and below the rows, then without it, before a row gives way. Each try of a fold has a row less than the one
    // before. The tries are worked out with the text measurer in the width the rows get, as the rows lay out (a name over two lines
    // included), and not composed: only the column shown stands in the tree, for TalkBack and the tests.
    val measurer = rememberTextMeasurer()
    SubcomposeLayout(Modifier.fillMaxWidth().onSizeChanged { height(it.height) }) { constraints ->
        val loose = constraints.copy(minHeight = 0)
        val gap = 12.dp.roundToPx()
        fun rowHeight(row: Row): Int {
            val style = textStyle.copy(fontWeight = if (row.exit) FontWeight.Bold else FontWeight.Normal)
            val time = row.at?.let { measurer.measure(clock(it), style).size }
            val nameWidth = constraints.maxWidth - 32.dp.roundToPx() - 12.dp.roundToPx() - gap - (time?.let { it.width + gap } ?: 0)
            val name = measurer.measure(row.name, style, constraints = Constraints(maxWidth = nameWidth.coerceAtLeast(1))).size.height
            return maxOf(40.dp.roundToPx(), name + 12.dp.roundToPx(), time?.height ?: 0)
        }
        fun columnHeight(rows: List<Row>, compact: Boolean) =
            if (rows.isEmpty()) 0 else rows.sumOf(::rowHeight) + (if (compact) 0 else 16.dp.roundToPx()) + 1.dp.roundToPx()
        var fit = most
        var chosen = StopFold(false, 0, ahead.size, row = false, exit = false) to false
        search@ while (true) {
            val fold = foldStops(ahead.size, passed != null, fit)
            val rows = rowsOf(fold)
            for (compact in listOf(false, true)) {
                if (rows.isEmpty() || columnHeight(rows, compact) <= room) {
                    chosen = fold to compact
                    break@search
                }
            }
            fit = rows.size - 1
        }
        val placeables = subcompose(Unit) { column(chosen.first, chosen.second) }.map { it.measure(loose) }
        layout(constraints.maxWidth, placeables.sumOf { it.height }) {
            var y = 0
            placeables.forEach {
                it.placeRelative(0, y)
                y += it.height
            }
        }
    }
}

/**
 * Scrolls this into view in the scrolling rows across once it is laid out and placed, and again when [key] changes: asked
 * before that, e.g. from an effect as it comes up, the request finds no bounds yet and nothing scrolls.
 */
@Composable
internal fun Modifier.inViewWhenPlaced(key: Any?): Modifier {
    val requester = remember { BringIntoViewRequester() }
    val scope = rememberCoroutineScope()
    val asked = remember(key) { booleanArrayOf(false) }
    return bringIntoViewRequester(requester).onPlaced {
        if (!asked[0]) {
            asked[0] = true
            scope.launch { requester.bringIntoView() }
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
private const val STOP_NAME_SIDE = 2

/** The least width a stop between keeps in the short band, cut short, before it would read as nothing at all. */
private const val STOP_LEAST_WIDTH = 56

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
 * Before getting off with a transfer ahead: the transfer capsule in the transfer colours with the minutes between arriving
 * and the next ride's departure, its number, platform and departure, and its stop when it is not the one got off at.
 */
@Composable
private fun TransferRow(stage: TransitStage.Ride, next: TransitLeg, arrival: Instant, departure: Instant, gone: String? = null) {
    val colors = Quervia.colors
    val minutes = Duration.between(arrival, departure).toMinutes().coerceAtLeast(0)
    val where =
        listOfNotNull(next.from?.name?.takeIf { it != stage.ride.to?.name }, next.from?.platform?.let(::platformLabel), clock(departure))
    // A connecting ride gone for sure is no transfer to make: on the surface, struck through and muted, without its minutes.
    if (gone != null) {
        val text = "ab ${where.joinToString(", ")}"
        GuidanceRow(Modifier.testTag("transferNext").inViewWhenPlaced(Unit).semantics(mergeDescendants = true) {}) {
            Text("Umstieg", style = Quervia.type.body, fontWeight = FontWeight.Medium, color = colors.muted)
            RidePill(next, next.goneState())
            Text(
                struckPart(text, text, colors.muted),
                style = Quervia.type.body,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f)
                    .semantics { contentDescription = "$text. $gone" }
            )
        }
        return
    }
    // Across, where the column is short, it is scrolled into view as it comes up before getting off.
    GuidanceRow(
        Modifier.testTag("transferNext").inViewWhenPlaced(Unit).semantics(mergeDescendants = true) {
        },
        background = colors.transferSurface
    ) {
        Text("Umstieg $minutes${NBSP}Min.", style = Quervia.type.body, fontWeight = FontWeight.Bold, color = colors.transfer)
        RidePill(next, next.ownState())
        Text(
            "ab ${where.joinToString(", ")}",
            style = Quervia.type.body,
            fontWeight = FontWeight.SemiBold,
            color = colors.transfer,
            modifier = Modifier.weight(1f)
        )
    }
}

/** The delay at the destination as a warning with "Neu berechnen" beside it. */
@Composable
internal fun DelayRow(seconds: Long, searching: Boolean, replan: () -> Unit) {
    val colors = Quervia.colors
    // Across, where the column is short, it is scrolled into view when it comes up.
    GuidanceRow(Modifier.inViewWhenPlaced(Unit)) {
        // Only foreseen: on the surface, a step below a problem that is certain.
        Text(
            "${delayText(seconds) ?: ""}$NBSP· Ankunft später",
            style = Quervia.type.body,
            fontWeight = FontWeight.SemiBold,
            color = colors.warn,
            modifier = Modifier.weight(1f).testTag("transitDelay")
        )
        EdgeButton("Neu berechnen", "replanDelay", enabled = !searching, onClick = replan)
    }
}

/** The pill in the head of its own line colour, read out as the vehicle and its line. */
@Composable
internal fun HeadPill(ride: TransitLeg) = RidePill(ride, ride.ownState(), PillGround.LINE)

/** A ride's pill in the guidance, read out as the vehicle and its line, and its state where the pill shows one. */
@Composable
private fun RidePill(ride: TransitLeg, state: LineState, ground: PillGround = PillGround.SURFACE) {
    val spoken = listOfNotNull(lineOf(ride), state.spoken).joinToString(", ")
    Box(Modifier.clearAndSetSemantics { contentDescription = spoken }) { LinePill(ride, state = state, ground = ground) }
}
