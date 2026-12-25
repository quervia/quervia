package de.quervia.app.guidance

import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.unit.dp
import de.quervia.app.transit.asColor
import de.quervia.app.transit.lineColors
import de.quervia.app.ui.Quervia
import java.time.Duration
import java.time.Instant

/**
 * A stop on the rail in the vehicle: passed last, ahead, the [exit] with how the ride [runs] there, or a row for [folded] stops
 * between.
 */
internal data class RailStop(
    val name: String,
    val at: Instant?,
    val passed: Boolean = false,
    val exit: Boolean = false,
    val folded: Int = 0,
    val runs: String? = null,
    /** [runs] is a delay, in bold ink, not a quiet state. */
    val late: Boolean = false
)

/**
 * How far the vehicle is from the stop passed last to the next one, by the clock: 0 at the stop passed, 1 at the next; the
 * timetable of the ride as now known, so a vehicle between two stops stands between them.
 */
internal fun TransitStage.Ride.vehicleShare(now: Instant): Float {
    val k = nextStop.coerceIn(0, ride.stops.size)
    // The stops keep their planned times; the ride runs as late as the live arrival at the exit says.
    val late = Duration.between(ride.arrival, arrival).seconds
    val left = (if (k == 0) ride.departure else ride.stops[k - 1].arrival).plusSeconds(late)
    val next = ride.stops.getOrNull(k)?.arrival?.plusSeconds(late) ?: arrival
    val span = Duration.between(left, next).seconds
    if (span <= 0) return 1f
    return (Duration.between(left, now).seconds.toFloat() / span).coerceIn(0f, 1f)
}

/** The colours of the rail: the line's, grey for what is ridden, the surface; [share] is where the vehicle is ([vehicleShare]). */
internal class RailPaint(val rail: Color, val ridden: Color, val surface: Color, val share: Float)

@Composable
internal fun railPaint(stage: TransitStage.Ride, now: Instant): RailPaint {
    val colors = Quervia.colors
    val line = stage.ride.lineColors()
    // A line colour that would vanish on the surface is drawn in ink, as the stops on the map.
    val rail = if (line.edged(colors.dark)) colors.text else line.background.asColor()
    return RailPaint(rail, colors.ridden, colors.surface, stage.vehicleShare(now))
}

/**
 * Where a stop stands towards the vehicle: the one passed last, the next after it, or neither; [ALONE] is the next stop where
 * the one passed was left out for room, so the whole way to it lies in its part.
 */
internal enum class Behind { NONE, PASSED, NEXT, ALONE }

/** One stop of the rail as drawn: the rail into it and onwards (dotted over stops left out), and its place towards the vehicle. */
internal class RailNode(
    val stop: RailStop,
    val into: Boolean,
    val onwards: Boolean,
    val dottedInto: Boolean = false,
    val dottedOnwards: Boolean = false,
    val behind: Behind = Behind.NONE
)

/** The vehicle stands in the half of the rail of the passed stop until halfway, then in that of the next. */
internal fun RailNode.holdsVehicle(share: Float) =
    behind == Behind.ALONE || behind == Behind.PASSED && share < HALF || behind == Behind.NEXT && share >= HALF

/** The nodes of [stops] in their order; the first is the passed stop where [passedFirst], the vehicle between it and the next. */
internal fun railNodes(stops: List<RailStop>, passedFirst: Boolean, dotted: Boolean): List<RailNode> = stops.mapIndexed { i, stop ->
    RailNode(
        stop,
        // Without the stop passed the rail still comes in from where the vehicle is.
        into = i > 0 || !passedFirst,
        onwards = i < stops.lastIndex,
        dottedInto = dotted && stop.exit,
        dottedOnwards = dotted && stops.getOrNull(i + 1)?.exit == true,
        behind = when {
            !passedFirst -> if (i == 0) Behind.ALONE else Behind.NONE
            i == 0 -> Behind.PASSED
            i == 1 -> Behind.NEXT
            else -> Behind.NONE
        }
    )
}

/**
 * The rail through one stop, across ([vertical] false) or down: line colour, grey from the passed stop up to the vehicle, the
 * stop's ring (filled grey when passed, none for folded stops) and the vehicle where it stands in this stop's part.
 */
internal fun DrawScope.drawRailNode(node: RailNode, paint: RailPaint, vertical: Boolean) {
    val length = if (vertical) size.height else size.width
    val cross = (if (vertical) size.width else size.height) / 2
    val mid = length / 2
    fun at(a: Float) = if (vertical) Offset(cross, a) else Offset(a, cross)
    val bar = RAIL_DP.dp.toPx()
    val dotted = PathEffect.dashPathEffect(floatArrayOf(bar, bar))
    if (node.into) drawLine(paint.rail, at(0f), at(mid), bar, pathEffect = dotted.takeIf { node.dottedInto })
    if (node.onwards) drawLine(paint.rail, at(mid), at(length), bar, pathEffect = dotted.takeIf { node.dottedOnwards })
    // Behind the vehicle the rail is grey: from the passed stop up to where the vehicle is by the clock.
    val (from, reach) = when (node.behind) {
        Behind.PASSED -> mid to mid + mid * minOf(1f, paint.share * 2)
        Behind.NEXT -> 0f to mid * maxOf(0f, paint.share * 2 - 1)
        Behind.ALONE -> 0f to mid * paint.share
        Behind.NONE -> 0f to 0f
    }
    if (reach > from) drawLine(paint.ridden, at(from), at(reach), bar)
    drawStopRing(node.stop, at(mid), paint)
    if (node.holdsVehicle(paint.share)) drawVehicle(at(reach), paint.rail, paint.surface, vertical)
}

/** The vehicle on the stop rail: a disc in the line's colour with a halo and a chevron in the direction of travel. */
private fun DrawScope.drawVehicle(at: Offset, line: Color, surface: Color, down: Boolean) {
    drawCircle(surface, VEHICLE_HALO_DP.dp.toPx(), at)
    drawCircle(line, VEHICLE_DP.dp.toPx(), at)
    val s = CHEVRON_DP.dp.toPx()
    val chevron = Path().apply {
        moveTo(-s * CHEVRON_BACK, -s)
        lineTo(s * CHEVRON_TIP, 0f)
        lineTo(-s * CHEVRON_BACK, s)
    }
    rotate(if (down) QUARTER_TURN else 0f, at) {
        translate(at.x, at.y) {
            drawPath(chevron, surface, style = Stroke(CHEVRON_STROKE_DP.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

/** A stop's ring: filled grey when passed, none for folded stops, else the line's ring on the surface. */
private fun DrawScope.drawStopRing(stop: RailStop, at: Offset, paint: RailPaint) {
    val r = RING_DP.dp.toPx()
    when {
        stop.folded > 0 -> Unit
        stop.passed -> drawCircle(paint.ridden, r, at)
        else -> {
            drawCircle(paint.surface, r, at)
            drawCircle(paint.rail, r - RING_INSET_DP.dp.toPx(), at, style = Stroke(RING_STROKE_DP.dp.toPx()))
        }
    }
}

private const val HALF = 0.5f
private const val QUARTER_TURN = 90f
private const val RAIL_DP = 4
private const val RING_DP = 5
private const val RING_INSET_DP = 1.2f
private const val RING_STROKE_DP = 2.4f
private const val VEHICLE_DP = 6
private const val VEHICLE_HALO_DP = 8.5f
private const val CHEVRON_DP = 3
private const val CHEVRON_BACK = 0.6f
private const val CHEVRON_TIP = 0.7f
private const val CHEVRON_STROKE_DP = 1.6f
