package de.quervia.app.transit

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import de.quervia.app.planner.LARGE_TYPE
import de.quervia.app.ui.Glyphs
import de.quervia.app.ui.JoinedText
import de.quervia.app.ui.Quervia
import de.quervia.app.ui.SEP
import java.time.Instant

/**
 * The first line of a connection row: the times, when to set off and "⚠ knapp" for a tight transfer, and the duration at the
 * right. With large type, or wherever that does not fit in one line, when to set off takes its own line below the times; nothing
 * is cut. [timesPlaced] learns where the times, the start of the first line, are placed.
 */
@Composable
internal fun ConnectionHead(connection: TransitConnection, day: Instant?, now: Instant, timesPlaced: (LayoutCoordinates) -> Unit = {}) {
    val struck = if (connection.cancelled) TextDecoration.LineThrough else null
    // Marks relate to the requested day, so a planned date and a change of day stay visible.
    val times = connection.timesLabel(day)
    val leave = leaveLabel(connection.departure, now).takeIf { !connection.cancelled }
    val tight = connection.tightTransfer() && !connection.cancelled
    HeadLayout(
        times = {
            TimesText(
                times,
                decoration = struck,
                modifier = Modifier.onPlaced(timesPlaced).testTag("connectionTimes").then(
                    if (connection.cancelled) Modifier.semantics { contentDescription = "laut Fahrplan $times" } else Modifier
                )
            )
        },
        leave = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                leave?.let { LeaveText(it, Modifier.testTag("connectionLeave")) }
                if (tight) TightMark()
            }
        },
        duration = {
            val note = connection.wayNote()
            DurationText(
                durationText(connection.seconds, note),
                Modifier.testTag("connectionDuration").semantics {
                    contentDescription = listOfNotNull(spokenMinutes(connection.seconds), note).joinToString(SEP)
                },
                struck
            )
        }
    )
}

/**
 * Where a connection head stands while its row is still asked for: laid out with stand-ins of the same kind, invisible and
 * silent, so it takes the height the arriving head will take. [leave] is the "Los in …" to expect, [seconds] the duration and
 * [wayNote] what follows it; near the width where a head breaks into two lines, a real one that differs from them may still
 * break otherwise. Takes what [shown] covers on top, at the start of the first line.
 */
@Composable
internal fun PendingHead(leave: String?, seconds: Long, wayNote: String, shown: @Composable () -> Unit) {
    Box {
        Box(Modifier.alpha(0f).clearAndSetSemantics {}) {
            HeadLayout(
                times = { TimesText("00:00 – 00:00") },
                leave = { Row { leave?.let { LeaveText(it) } } },
                duration = { DurationText(durationText(seconds, wayNote)) }
            )
        }
        shown()
    }
}

private fun durationText(seconds: Long, wayNote: String?) = listOfNotNull(minutes(seconds), wayNote).joinToString(SEP)

// The parts of a head, shared with its stand-in so both measure alike.
@Composable
private fun TimesText(text: String, modifier: Modifier = Modifier, decoration: TextDecoration? = null) {
    Text(text, fontWeight = FontWeight.Bold, style = Quervia.type.time, textDecoration = decoration, modifier = modifier)
}

@Composable
private fun DurationText(text: String, modifier: Modifier = Modifier, decoration: TextDecoration? = null) {
    JoinedText(text, fontWeight = FontWeight.Bold, style = Quervia.type.title, textDecoration = decoration, modifier = modifier)
}

@Composable
internal fun LeaveText(text: String, modifier: Modifier = Modifier) {
    Text(text, style = Quervia.type.bodySmall, fontWeight = FontWeight.SemiBold, maxLines = 1, modifier = modifier)
}

/**
 * Times at the start and the duration at the end of one line; when to set off between them, or below the times where it does not
 * fit. Where the duration does not fit beside the times (large type) it drops to the line below, at the end, and when to set off
 * shares that line or takes the next one.
 */
@Composable
private fun HeadLayout(times: @Composable () -> Unit, leave: @Composable () -> Unit, duration: @Composable () -> Unit) {
    val stacked = LocalDensity.current.fontScale > LARGE_TYPE
    Layout(contents = listOf(times, leave, duration)) { (timesPart, leavePart, durationPart), constraints ->
        val width = constraints.maxWidth
        val gap = HEAD_GAP.roundToPx()
        val loose = Constraints(maxWidth = width)
        val timesShown = timesPart.single().measure(loose)
        val leaveShown = leavePart.single().measure(loose)
        val besideTimes = timesShown.width + gap + durationPart.single().maxIntrinsicWidth(Constraints.Infinity) <= width
        val durationShown = durationPart.single().measure(
            if (besideTimes) Constraints(maxWidth = width - timesShown.width - gap) else loose
        )
        val leaveWidth = leavePart.single().maxIntrinsicWidth(Constraints.Infinity)
        val shape = when {
            besideTimes && !stacked && timesShown.width + gap + leaveWidth + gap + durationShown.width <= width -> HeadShape.ONE_LINE
            besideTimes -> HeadShape.LEAVE_BELOW
            leaveShown.height > 0 && leaveWidth + gap + durationShown.width <= width -> HeadShape.DURATION_BELOW_BESIDE_LEAVE
            else -> HeadShape.DURATION_BELOW_THEN_LEAVE
        }
        placeHead(shape, width, timesShown, leaveShown, durationShown)
    }
}

private val HEAD_GAP = 10.dp

private enum class HeadShape { ONE_LINE, LEAVE_BELOW, DURATION_BELOW_BESIDE_LEAVE, DURATION_BELOW_THEN_LEAVE }

private fun MeasureScope.placeHead(shape: HeadShape, width: Int, times: Placeable, leave: Placeable, duration: Placeable): MeasureResult {
    val line = 1.dp.roundToPx()
    val gap = HEAD_GAP.roundToPx()
    val first = when (shape) {
        HeadShape.ONE_LINE -> maxOf(times.height, duration.height, leave.height)
        HeadShape.LEAVE_BELOW -> maxOf(times.height, duration.height)
        else -> times.height
    }
    val second = when (shape) {
        HeadShape.ONE_LINE -> 0
        HeadShape.LEAVE_BELOW -> leave.height
        HeadShape.DURATION_BELOW_BESIDE_LEAVE -> maxOf(duration.height, leave.height)
        HeadShape.DURATION_BELOW_THEN_LEAVE -> duration.height + if (leave.height > 0) line + leave.height else 0
    }
    val secondTop = first + line
    return layout(width, first + if (second > 0) line + second else 0) {
        // Aligned on the lower edge, as text on a common baseline would be.
        times.place(0, first - times.height)
        when (shape) {
            HeadShape.ONE_LINE -> {
                duration.place(width - duration.width, first - duration.height)
                leave.place(times.width + gap, first - leave.height)
            }
            HeadShape.LEAVE_BELOW -> {
                duration.place(width - duration.width, first - duration.height)
                leave.place(0, secondTop)
            }
            HeadShape.DURATION_BELOW_BESIDE_LEAVE -> {
                duration.place(width - duration.width, secondTop + second - duration.height)
                leave.place(0, secondTop + second - leave.height)
            }
            HeadShape.DURATION_BELOW_THEN_LEAVE -> {
                duration.place(width - duration.width, secondTop)
                leave.place(0, secondTop + duration.height + line)
            }
        }
    }
}

/** "⚠ knapp" in the transfer colour: never the colour alone. */
@Composable
private fun TightMark() {
    val color = Quervia.colors.transfer
    Row(
        Modifier.testTag("connectionTight"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Icon(Glyphs.Alert, contentDescription = null, tint = color, modifier = Modifier.size(16.dp))
        Text("knapp", style = Quervia.type.bodySmall, fontWeight = FontWeight.SemiBold, color = color, maxLines = 1)
    }
}
