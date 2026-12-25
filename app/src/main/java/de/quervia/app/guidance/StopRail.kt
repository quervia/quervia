package de.quervia.app.guidance

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import de.quervia.app.transit.clock
import de.quervia.app.transit.delayLabel
import de.quervia.app.transit.delayWords
import de.quervia.app.ui.Quervia
import java.time.Instant

/** The stops of a ride as the rail shows them: the one passed last (if any), those ahead, and the one to get off at. */
private class RideStops(val passed: RailStop?, val ahead: List<RailStop>, val exit: RailStop) {
    val said get() = (if (ahead.isEmpty()) "" else "Nächste Halte: ${ahead.joinToString(", ") { it.name }}. ") +
        "Aussteigen: ${exit.name}, ${exit.runs}"
}

/** The stops at their times as now known; [times] are the ride's. */
private fun TransitStage.Ride.railStops(times: LegTimes?): RideStops {
    val k = nextStop.coerceIn(0, ride.stops.size)
    val stops = ride.stops.mapIndexed { i, stop -> RailStop(stop.name ?: "Halt", times?.stops?.getOrNull(i) ?: stop.arrival) }
    val passed = if (k == 0) {
        ride.from?.let { RailStop(it.name, times?.departure ?: ride.departure) }
    } else {
        stops[k - 1]
    }
    return RideStops(
        passed?.copy(passed = true),
        stops.drop(k),
        RailStop(
            ride.to?.name ?: "Ausstieg",
            arrival,
            exit = true,
            runs = delayWords(times?.arrivalDelay),
            late = times?.arrivalDelay?.let(::delayLabel) != null
        )
    )
}

/**
 * In the vehicle: a short band of the stops to come up to the one to get off at, after the one passed last. Passed is grey,
 * the rail up to the vehicle too, the stop to get off at bold; more stops between than fit are left out, the stretch over them
 * dotted. Names wrap onto two lines; the stop to get off at is never cut short, and where room runs out the passed stop goes first.
 */
@Composable
internal fun NextStops(stage: TransitStage.Ride, times: LegTimes?, now: Instant) {
    val stops = stage.railStops(times)
    val shown = stops.ahead.take(2)
    val paint = railPaint(stage, now)
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    // Measured in the very style the names are drawn in.
    val plain = LocalTextStyle.current.merge(Quervia.type.label)
    val bold = plain.copy(fontWeight = FontWeight.Bold)
    // TalkBack hears the stops as one sentence; the names stay in the tree beneath it for tests to measure.
    GuidanceBlock(Modifier.testTag("nextStops").semantics(mergeDescendants = true) { contentDescription = stops.said }) {
        BoxWithConstraints(Modifier.fillMaxWidth().padding(start = 16.dp, top = 8.dp, end = 16.dp)) {
            val need = nameNeed(measurer, density, plain, bold)
            val band = listOfNotNull(stops.passed?.let { BandStop(it.name, need(it.name, false), passed = true) }) +
                shown.map { BandStop(it.name, need(it.name, false)) } + BandStop(stops.exit.name, need(stops.exit.name, true), exit = true)
            val columns = bandColumns(band, constraints.maxWidth.toFloat(), least = with(density) { STOP_LEAST_WIDTH.dp.toPx() })
            val nodes = railNodes(
                columns.map { (stop, _) -> RailStop(stop.name, null, stop.passed, stop.exit) },
                passedFirst = columns.firstOrNull()?.first?.passed == true,
                dotted = stops.ahead.size > shown.size
            )
            // Without gaps between the stops, so their rail runs through.
            Row(Modifier.fillMaxWidth()) {
                nodes.forEachIndexed { i, node ->
                    // The vehicle may reach over the edge of the column it stands in: that one is drawn over its neighbours.
                    Column(
                        Modifier.width(with(density) { columns[i].second.toDp() }).zIndex(if (node.holdsVehicle(paint.share)) 1f else 0f),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Canvas(Modifier.fillMaxWidth().height(12.dp)) { drawRailNode(node, paint, vertical = false) }
                        BandStopName(node.stop, if (node.stop.exit) bold else plain)
                    }
                }
            }
        }
        // Below the stop it is about, the last of the band.
        Text(
            stops.exit.runs.orEmpty(),
            style = Quervia.type.label,
            fontWeight = stops.exit.runsStyle.fontWeight,
            color = if (stops.exit.late) Quervia.colors.text else Quervia.colors.muted,
            textAlign = TextAlign.End,
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 8.dp).testTag("exitRuns")
        )
    }
}

/** The width a stop's name needs in the band, over at most two lines, with its margins and a little to spare. */
private fun nameNeed(measurer: TextMeasurer, density: Density, plain: TextStyle, bold: TextStyle): (String, Boolean) -> Float {
    val gap = with(density) { (2 * STOP_NAME_SIDE).dp.toPx() }
    // A little room to spare: the measured line and the laid out paragraph differ by a few pixels.
    val spare = with(density) { 4.dp.toPx() }
    return { name, exit ->
        twoLineWidth(name) { measurer.measure(it, if (exit) bold else plain, maxLines = 1, softWrap = false).size.width.toFloat() } +
            gap + spare
    }
}

@Composable
private fun BandStopName(stop: RailStop, style: TextStyle) {
    Text(
        stop.name,
        style = style,
        color = if (stop.exit) Quervia.colors.text else Quervia.colors.muted,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        textAlign = TextAlign.Center,
        modifier = Modifier.padding(top = 2.dp, start = STOP_NAME_SIDE.dp, end = STOP_NAME_SIDE.dp).testTag(
            when {
                stop.exit -> "nextStopsExit"
                stop.passed -> "nextStopsPassed"
                else -> "nextStopsStop"
            }
        )
    )
}

/** How the ride runs where it is left: quiet beside the stop, below its name above [LARGE_FONT], where the name needs the width. */
private val RailStop.runsStyle get() = Quervia.type.note.let { if (late) it.copy(fontWeight = FontWeight.Bold) else it }

/** The rows of the column across for [fold]. */
private fun RideStops.rowsOf(fold: StopFold) = listOfNotNull(passed?.takeIf { fold.passed }) + ahead.take(fold.kept) +
    listOfNotNull(RailStop("${fold.folded} weitere Halte", null, folded = fold.folded).takeIf { fold.row }) +
    listOfNotNull(exit.takeIf { fold.exit })

/**
 * Across, in the vehicle: the stops up to the one to get off at, one below the other on the line's rail, with their times.
 * The one passed last grey, the rail down to the vehicle too, the stop to get off at bold. Where they do not all fit in [room]
 * pixels, the passed stop goes first and then the stops before the exit fold into one row, so the next stop and the exit stay in
 * view ([foldStops]). With room for only two rows, e.g. at a large font, the stops between give way without a row, the rail to the
 * exit dotted. Each row stands whole or not at all: the column is measured as laid out, a name over two lines included; where it
 * does not fit in [room] it first gives up its margin above and below the rows, then a row; where not even the exit fits, no stop
 * shows and the head names the exit alone.
 */
@Composable
internal fun StopColumn(stage: TransitStage.Ride, times: LegTimes?, now: Instant, room: Int, height: (Int) -> Unit) {
    val stops = stage.railStops(times)
    val paint = railPaint(stage, now)
    val textStyle = LocalTextStyle.current.merge(Quervia.type.body)
    val measurer = rememberTextMeasurer()
    // A row is at least as high as a line of its text with its padding, and never lower than 40 dp: at most this many fit.
    val line = measurer.measure("Hg", textStyle).size.height
    val most = (room / maxOf(with(LocalDensity.current) { 40.dp.roundToPx() }, line + with(LocalDensity.current) { 12.dp.roundToPx() }))
        .coerceAtLeast(0)
    // From the most rows that could fit down to none, the first column that is no higher than the room as laid out: first with its
    // margin above and below the rows, then without it, before a row gives way. Each try of a fold has a row less than the one
    // before. The tries are worked out with the text measurer in the width the rows get, as the rows lay out (a name over two lines
    // included), and not composed: only the column shown stands in the tree, for TalkBack and the tests.
    SubcomposeLayout(Modifier.fillMaxWidth().onSizeChanged { height(it.height) }) { constraints ->
        val heightOf = RowHeights(measurer, textStyle, constraints.maxWidth, this)
        val (fold, compact) = fitFold(stops, most) { rows, compact -> rows.isEmpty() || heightOf.column(rows, compact) <= room }
        val placeables = subcompose(Unit) { StopColumnBlock(stage, stops, fold, compact, paint, textStyle) }
            .map { it.measure(constraints.copy(minHeight = 0)) }
        layout(constraints.maxWidth, placeables.sumOf { it.height }) {
            var y = 0
            placeables.forEach {
                it.placeRelative(0, y)
                y += it.height
            }
        }
    }
}

/** The first fold from [most] rows down that [fits], with its margins or else [compact]ly. */
private fun fitFold(stops: RideStops, most: Int, fits: (List<RailStop>, Boolean) -> Boolean): Pair<StopFold, Boolean> {
    var fit = most
    while (true) {
        val fold = foldStops(stops.ahead.size, stops.passed != null, fit)
        val rows = stops.rowsOf(fold)
        listOf(false, true).firstOrNull { fits(rows, it) }?.let { return fold to it }
        fit = rows.size - 1
    }
}

/** The height of the rows of the column as they lay out in [width] pixels. */
private class RowHeights(val measurer: TextMeasurer, val style: TextStyle, val width: Int, density: Density) : Density by density {
    fun row(row: RailStop): Int {
        val gap = 12.dp.roundToPx()
        val style = style.copy(fontWeight = if (row.exit) FontWeight.Bold else FontWeight.Normal)
        val time = row.at?.let { measurer.measure(clock(it), style).size }
        val runs = row.runs?.let { measurer.measure(it, row.runsStyle, maxLines = 1).size }
        val beside = listOfNotNull(time, runs.takeIf { fontScale <= LARGE_FONT })
        val nameWidth = width - 32.dp.roundToPx() - 12.dp.roundToPx() - gap - beside.sumOf { it.width + gap }
        val name = measurer.measure(row.name, style, constraints = Constraints(maxWidth = nameWidth.coerceAtLeast(1))).size.height
        val below = row.runs?.takeIf { fontScale > LARGE_FONT }?.let {
            measurer.measure(it, row.runsStyle, constraints = Constraints(maxWidth = nameWidth.coerceAtLeast(1))).size.height
        } ?: 0
        return maxOf(40.dp.roundToPx(), name + below + 12.dp.roundToPx(), time?.height ?: 0)
    }

    fun column(rows: List<RailStop>, compact: Boolean) =
        if (rows.isEmpty()) 0 else rows.sumOf(::row) + (if (compact) 0 else 16.dp.roundToPx()) + 1.dp.roundToPx()
}

/**
 * The column shown: where the other rows leave too little room for even the folded column, they scroll so that the exit is in
 * view; just before getting off the head names it, and the transfer above comes first.
 */
@Composable
private fun StopColumnBlock(
    stage: TransitStage.Ride,
    stops: RideStops,
    fold: StopFold,
    compact: Boolean,
    paint: RailPaint,
    style: TextStyle
) {
    val rows = stops.rowsOf(fold)
    if (rows.isEmpty()) return
    val exitInView = if (stage.getOffNext) Modifier else Modifier.inViewWhenPlaced(stage.nextStop to rows.size)
    // Stops left out without a row of their own: the rail into the exit dotted, as in the short band upright.
    val nodes = railNodes(rows, passedFirst = rows.first().passed, dotted = fold.folded > 0 && !fold.row)
    GuidanceBlock(Modifier.testTag("stopColumn").semantics(mergeDescendants = true) { contentDescription = stops.said }) {
        Column(Modifier.fillMaxWidth().padding(vertical = if (compact) 0.dp else 8.dp)) {
            nodes.forEach { node ->
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 40.dp).height(IntrinsicSize.Min)
                        .then(if (node.stop.exit) exitInView else Modifier)
                        .zIndex(if (node.holdsVehicle(paint.share)) 1f else 0f).padding(start = 16.dp, end = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    // The rail runs through from stop to stop; the dot sits in the middle of the row, none where stops are folded.
                    Canvas(Modifier.width(12.dp).fillMaxHeight()) { drawRailNode(node, paint, vertical = true) }
                    StopColumnText(node.stop, style)
                }
            }
        }
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.StopColumnText(stop: RailStop, style: TextStyle) {
    val colors = Quervia.colors
    val weight = if (stop.exit) FontWeight.Bold else FontWeight.Normal
    val color = if (stop.exit || (!stop.passed && stop.folded == 0)) colors.text else colors.muted
    val runsBelow = LocalDensity.current.fontScale > LARGE_FONT
    Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
        Text(
            stop.name,
            style = style,
            fontWeight = weight,
            color = color,
            modifier = Modifier.testTag(
                when {
                    stop.exit -> "stopColumnExit"
                    stop.passed -> "stopColumnPassed"
                    stop.folded > 0 -> "stopColumnFolded"
                    else -> "stopColumnStop"
                }
            )
        )
        if (runsBelow) ExitRuns(stop, wraps = true)
    }
    if (!runsBelow) ExitRuns(stop, wraps = false)
    stop.at?.let { Text(clock(it), style = style, fontWeight = weight, color = color) }
}

@Composable
private fun ExitRuns(stop: RailStop, wraps: Boolean) {
    val colors = Quervia.colors
    Text(
        stop.runs ?: return,
        style = stop.runsStyle,
        color = if (stop.late) colors.text else colors.muted,
        softWrap = wraps,
        modifier = Modifier.testTag("exitRuns")
    )
}
