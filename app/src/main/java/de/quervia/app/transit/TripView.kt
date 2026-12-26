package de.quervia.app.transit

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.quervia.app.guidance.NBSP
import de.quervia.app.planner.crowdedColumn
import de.quervia.app.ui.Glyphs
import de.quervia.app.ui.Quervia
import java.time.Instant

/**
 * The bar over the chosen trip: only the way back to the list, with where the trip goes and from where, in the place and
 * height of the route's header.
 */
@Composable
internal fun TripBar(destination: String, start: String, back: () -> Unit) {
    val colors = Quervia.colors
    Surface(Modifier.fillMaxWidth().testTag("tripBar"), color = colors.surface, contentColor = colors.text) {
        Column {
            Row(
                Modifier.statusBarsPadding().heightIn(min = 64.dp).padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = back, modifier = Modifier.testTag("closeConnection")) {
                    Icon(Glyphs.Back, contentDescription = "Zurück zu den Verbindungen", tint = colors.text)
                }
                Column(Modifier.weight(1f).padding(horizontal = 4.dp, vertical = 8.dp)) {
                    Text(
                        destination,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("tripTitle").semantics { heading() }
                    )
                    Text(
                        "von $start",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            HorizontalDivider(color = colors.line)
        }
    }
}

/** The rows of the course that stand whole under the head at every font scale. */
internal const val COURSE_ROWS_WHOLE = 2

/**
 * The chosen trip below the map: a neutral head with the times, the duration, the trip's line band, when to set off and a tight
 * transfer, then the vertical line band of all its legs scrolling under "Begleiten", fixed at the bottom edge as in the panel for
 * bicycle and car. A full surface in a line's colour means riding it, so the head stays on the surface. A cancelled trip says so
 * and cannot be accompanied. In the [column] at large fonts the head and "Begleiten" alone would leave the legs hardly a row, so
 * there the head scrolls with them.
 */
@Composable
internal fun TripSheet(
    connection: TransitConnection,
    day: Instant?,
    now: Instant,
    guide: () -> Unit,
    modifier: Modifier = Modifier,
    scroll: ScrollState = rememberScrollState(),
    onSpare: (Float) -> Unit = {},
    column: Boolean = false
) {
    val colors = Quervia.colors
    val headScrolls = crowdedColumn(column)
    val head: @Composable () -> Unit = {
        TripHead(connection, day, now, column)
        HorizontalDivider(color = colors.line)
    }
    Surface(modifier.fillMaxWidth().testTag("tripView"), color = colors.surface, contentColor = colors.text) {
        Column {
            if (!headScrolls) head()
            val latestSpare by rememberUpdatedState(onSpare)
            val ends = remember { WholeRowEnds() }
            ends.onLayout = { ends.spareAfter(COURSE_ROWS_WHOLE, scroll.value)?.let { latestSpare(it) } }
            Column(with(ends) { Modifier.weight(1f).fadeBelowWholeRows(scroll, colors.surface) }.verticalScroll(scroll, enabled = !headScrolls)) {
                if (headScrolls) head()
                if (!headScrolls && androidx.compose.ui.platform.LocalDensity.current.fontScale < 2f) Spacer(Modifier.height(900.dp))
                Column(Modifier.padding(horizontal = 16.dp)) { ConnectionWarnings(connection, day) }
                // The times line up with the head's text.
                Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 8.dp).testTag("legDetails")) {
                    CompositionLocalProvider(LocalCourseRows provides ends) { ConnectionTimeline(connection) }
                }
            }
            if (!connection.cancelled) {
                Column {
                    HorizontalDivider(color = colors.line)
                    Button(
                        onClick = guide,
                        shape = RoundedCornerShape(26.dp),
                        modifier = Modifier.fillMaxWidth().navigationBarsPadding()
                            .padding(horizontal = 16.dp, vertical = 12.dp).heightIn(min = 52.dp).testTag("guideConnection")
                    ) {
                        Icon(Glyphs.Go, contentDescription = null, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(10.dp))
                        Text("Begleiten", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    }
                }
            } else {
                Spacer(Modifier.navigationBarsPadding())
            }
        }
    }
}

/**
 * The head of the trip on the surface: "10:20 – 10:54" and the duration, the line band as in the list, then "Los in 20 Min.",
 * a tight transfer ("⚠ 1 Umstieg, knapp") and how late it runs. Without a ride, a walk only, how the way is made. In the
 * [column] across, where the course has little height, "Los in 20 Min." stands in the times' line where that line has room.
 */
@Composable
private fun TripHead(connection: TransitConnection, day: Instant?, now: Instant, column: Boolean) {
    val struck = if (connection.cancelled) TextDecoration.LineThrough else null
    val times = connection.timesLabel(day)
    val duration = minutes(connection.seconds)
    val leave = leaveLabel(connection.departure, now).takeIf { !connection.cancelled }
    val regularTimes = Quervia.type.headlineSmall.copy(fontWeight = FontWeight.Bold)
    val regularDuration = Quervia.type.time.copy(fontWeight = FontWeight.Bold)
    val leaveStyle = Quervia.type.bodySmall.copy(fontWeight = FontWeight.SemiBold)
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 12.dp, bottom = 12.dp).testTag("tripHead")
            .semantics(mergeDescendants = true) { heading() }
    ) {
        val gap = with(LocalDensity.current) { TIMES_GAP.roundToPx() }
        fun width(text: String, style: TextStyle) = measurer.measure(text, style, maxLines = 1).size.width
        fun lineWidth(clock: TextStyle, length: TextStyle) = width(times, clock) + gap + width(duration, length)
        // Keep the clock range together, reserving room for the departure in the short landscape column.
        val leaveWidth = leave?.takeIf { column }?.let { width(it, leaveStyle) + gap } ?: 0
        val room = constraints.maxWidth - leaveWidth
        val compact = compactTripHead(
            lineWidth(regularTimes, regularDuration),
            lineWidth(regularDuration, leaveStyle),
            constraints.maxWidth,
            room
        )
        val timesStyle = if (compact) regularDuration else regularTimes
        val durationStyle = if (compact) leaveStyle else regularDuration
        val leaveInTimes = leaveWidth > 0 && lineWidth(timesStyle, durationStyle) <= room
        Column {
            // On one baseline, after the times as in the list, the duration at the end.
            Row(horizontalArrangement = Arrangement.spacedBy(TIMES_GAP)) {
                // Marks relate to the requested day, as in the list.
                // Where "Los in …" stands here everything was measured to fit; otherwise the times take what the duration leaves.
                Text(
                    times,
                    style = timesStyle,
                    textDecoration = struck,
                    modifier = Modifier.alignByBaseline().then(if (leaveInTimes) Modifier else Modifier.weight(1f)).testTag("tripTimes")
                )
                if (leaveInTimes && leave != null) LeaveText(leave, Modifier.weight(1f).alignByBaseline().testTag("tripLeave"))
                Text(
                    duration,
                    style = durationStyle,
                    textDecoration = struck,
                    modifier = Modifier.alignByBaseline().testTag(
                        "tripDuration"
                    ).semantics { contentDescription = spokenMinutes(connection.seconds) }
                )
            }
            LineBand(connection, Modifier.fillMaxWidth().padding(vertical = 8.dp))
            TripFacts(connection, leave.takeIf { !leaveInTimes })
        }
    }
}

private fun compactTripHead(regular: Int, compact: Int, width: Int, room: Int) = regular > width || (regular > room && compact <= room)

private val TIMES_GAP = 12.dp

/**
 * [leave] ("Los in 20 Min."), a tight transfer and how late the trip runs or that this is not known, in one line that wraps between
 * them; a walk says how it goes.
 */
@Composable
private fun TripFacts(connection: TransitConnection, leave: String?) {
    val colors = Quervia.colors
    val tight = tightTransfers(connection).takeIf { !connection.cancelled }
    val punctuality = connection.punctuality()
    val way = connection.wayNote().takeIf { connection.rides.isEmpty() }
    if (listOfNotNull(leave, tight, punctuality, way).isEmpty() && !connection.notKnown) return
    FlowRow(
        Modifier.testTag("tripSummary"),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        itemVerticalAlignment = Alignment.CenterVertically
    ) {
        leave?.let { LeaveText(it, Modifier.testTag("tripLeave")) }
        tight?.let {
            Row(
                Modifier.testTag("tripTight"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Icon(Glyphs.Alert, contentDescription = null, tint = colors.transfer, modifier = Modifier.size(18.dp))
                Text(it, style = Quervia.type.bodySmall, fontWeight = FontWeight.SemiBold, color = colors.transfer, maxLines = 1)
            }
        }
        punctuality?.let {
            Text(
                it.text + connection.partly,
                style = Quervia.type.bodySmall,
                fontWeight = if (it.late) FontWeight.Bold else FontWeight.Normal,
                color = if (it.late) colors.text else colors.muted,
                modifier = Modifier.testTag("tripLive")
            )
        }
        if (connection.notKnown) Text(NO_LIVE, Modifier.testTag("tripLive"), style = Quervia.type.bodySmall, color = colors.muted)
        way?.let { Text(it, style = Quervia.type.bodySmall, color = colors.muted) }
    }
}

/** "1 Umstieg, knapp", "2 Umstiege, einer knapp" or "3 Umstiege, 2 knapp"; null without a tight transfer. */
internal fun tightTransfers(connection: TransitConnection): String? {
    val transfers = connection.rides.mapNotNull { connection.transferAfter(it) }
    val tight = transfers.count { it.tight() }
    return when {
        tight == 0 -> null
        transfers.size == 1 -> "1${NBSP}Umstieg, knapp"
        tight == 1 -> "${transfers.size}${NBSP}Umstiege, einer knapp"
        else -> "${transfers.size}${NBSP}Umstiege, $tight knapp"
    }
}
