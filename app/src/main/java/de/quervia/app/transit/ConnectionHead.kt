package de.quervia.app.transit

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import de.quervia.app.planner.LARGE_TYPE
import de.quervia.app.ui.Glyphs
import de.quervia.app.ui.Quervia
import java.time.Instant

/**
 * The first line of a connection row: the times, when to set off and "⚠ knapp" for a tight transfer, and the duration at the
 * right. With large type, or wherever that does not fit in one line, when to set off takes its own line below the times; nothing
 * is cut.
 */
@Composable
internal fun ConnectionHead(connection: TransitConnection, day: Instant?, now: Instant) {
    val struck = if (connection.cancelled) TextDecoration.LineThrough else null
    // Marks relate to the requested day, so a planned date and a change of day stay visible.
    val times = "${clock(connection.departure, day)} – ${clock(connection.arrival, day ?: connection.departure)}"
    val leave = leaveLabel(connection.departure, now).takeIf { !connection.cancelled }
    val tight = connection.tightTransfer() && !connection.cancelled
    val stacked = LocalDensity.current.fontScale > LARGE_TYPE
    Layout(
        content = {
            Text(
                times,
                fontWeight = FontWeight.Bold,
                style = Quervia.type.time,
                textDecoration = struck,
                modifier = if (connection.cancelled) Modifier.semantics { contentDescription = "laut Fahrplan $times" } else Modifier
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                leave?.let {
                    Text(
                        it,
                        style = Quervia.type.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        modifier = Modifier.testTag("connectionLeave")
                    )
                }
                if (tight) TightMark()
            }
            Text(
                listOfNotNull(minutes(connection.seconds), connection.wayNote()).joinToString(" · "),
                fontWeight = FontWeight.Bold,
                style = Quervia.type.title,
                textDecoration = struck,
                modifier = Modifier.testTag("connectionDuration")
            )
        }
    ) { measurables, constraints ->
        val width = constraints.maxWidth
        val gap = 10.dp.roundToPx()
        val loose = Constraints(maxWidth = width)
        val (timesPart, leavePart, durationPart) = measurables
        val timesShown = timesPart.measure(loose)
        val duration = durationPart.measure(Constraints(maxWidth = (width - timesShown.width - gap).coerceAtLeast(0)))
        val leaveWidth = leavePart.maxIntrinsicWidth(Constraints.Infinity)
        val oneLine = !stacked && timesShown.width + gap + leaveWidth + gap + duration.width <= width
        val leaveShown = leavePart.measure(loose)
        val firstHeight = maxOf(timesShown.height, duration.height, if (oneLine) leaveShown.height else 0)
        val below = if (oneLine || leaveShown.height == 0) 0 else leaveShown.height + 1.dp.roundToPx()
        layout(width, firstHeight + below) {
            // Aligned on the lower edge, as text on a common baseline would be.
            timesShown.place(0, firstHeight - timesShown.height)
            duration.place(width - duration.width, firstHeight - duration.height)
            if (oneLine) {
                leaveShown.place(timesShown.width + gap, firstHeight - leaveShown.height)
            } else {
                leaveShown.place(0, firstHeight + 1.dp.roundToPx())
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
