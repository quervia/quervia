package de.quervia.app.guidance

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import de.quervia.app.transit.ConnectionTimeline
import de.quervia.app.transit.here
import de.quervia.app.ui.Glyphs
import de.quervia.app.ui.Quervia
import de.quervia.app.ui.windowSize

/**
 * What "Schritte" opens above the bar at the bottom: on a connection its course with live times, what lies behind dimmed and
 * where the rider is, with "Andere Verbindungen" above it to search the rest of the way by hand while under way; on a street
 * route the turns still to come. At most a bit over half the screen high and, through [modifier], never over the current step,
 * so the map and the step stay in view; dragging its handle down or the close button shuts it. Not [bounded], where it scrolls with
 * the head, the course takes its whole height and scrolls with the column.
 */
@Composable
internal fun StepsSheet(guidance: GuidanceScreen, modifier: Modifier, bounded: Boolean = true) {
    val colors = Quervia.colors
    val navigation = guidance.navigation
    val connection = navigation.connection
    val foot = guidance.guide.foot
    val close = { guidance.layout.timelineOpen = false }
    val height = windowSize().height * 0.55f
    Surface(
        modifier.fillMaxWidth(),
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        color = colors.surface,
        border = BorderStroke(1.dp, colors.edge)
    ) {
        Column(Modifier.testTag("timelineSheet")) {
            // Measured at its whole height, also where the column cuts it, so the column knows to let it scroll with the head.
            Column(Modifier.wrapContentHeight(Alignment.Top, unbounded = true).onSizeChanged { guidance.layout.sheetTop = it.height }) {
                StepsSheetHead(close)
                if (connection != null && foot.replan) {
                    Box(Modifier.padding(horizontal = 20.dp).padding(bottom = 4.dp)) {
                        // The search shows its result where a new connection is offered, so the steps make way for it.
                        EdgeButton(REPLAN, "replanTransit", enabled = foot.replanEnabled) {
                            close()
                            guidance.actions.replan()
                        }
                    }
                }
            }
            // Scrolling with the head the sheet has no height to share out: a weight there would leave the course none, and a
            // scroll of its own inside the column's would stop where the column is cut by the foot, not where the rider sees it.
            val scroll = rememberScrollState()
            val room = if (bounded) Modifier.weight(1f, fill = false).heightIn(max = height).verticalScroll(scroll) else Modifier
            Column(
                room.padding(horizontal = 20.dp).padding(top = 4.dp).testTag("timeline")
            ) {
                if (connection != null) {
                    val transit = navigation.transit
                    ConnectionTimeline(
                        connection,
                        transit?.times?.takeIf { it.size == connection.legs.size },
                        transit?.here(),
                        navigation.arrived
                    )
                } else {
                    RouteSteps(navigation)
                }
            }
            HorizontalDivider(color = colors.line)
        }
    }
}

/** The top of the steps: a handle to drag them away, their title and a button that closes them. */
@Composable
private fun StepsSheetHead(close: () -> Unit) {
    val colors = Quervia.colors
    val density = LocalDensity.current
    var dragged by remember { mutableFloatStateOf(0f) }
    Box(
        Modifier.fillMaxWidth().height(20.dp).draggable(
            rememberDraggableState { dragged += it },
            Orientation.Vertical,
            onDragStopped = {
                if (dragged > with(density) { 48.dp.toPx() }) close()
                dragged = 0f
            }
        ),
        contentAlignment = Alignment.Center
    ) {
        Box(Modifier.size(width = 36.dp, height = 4.dp).background(colors.line, RoundedCornerShape(2.dp)))
    }
    Row(Modifier.padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            "Schritte",
            style = Quervia.type.time,
            fontWeight = FontWeight.Bold,
            color = colors.text,
            modifier = Modifier.weight(
                1f
            ).semantics {
                heading()
            }
        )
        IconButton(onClick = close, modifier = Modifier.testTag("closeTimeline")) {
            Icon(Glyphs.Close, contentDescription = "Schritte schließen", tint = colors.text)
        }
    }
}

/** The turns of a street route still to come: the next one and those after it, each with its distance and instruction. */
@Composable
private fun RouteSteps(navigation: Navigation) {
    val progress = navigation.progress
    val steps = progress?.let { listOf(it.next to it.metersToNext) + it.upcoming.map { (step, after) -> step to it.metersToNext + after } }
        ?: navigation.route.steps.map { it to it.meters }
    steps.forEach { (step, meters) ->
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics(mergeDescendants = true) {},
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(Glyphs.turn(step.turn), contentDescription = null, modifier = Modifier.size(20.dp))
            Text(distanceLabel(meters), style = Quervia.type.body, fontWeight = FontWeight.Bold, modifier = Modifier.width(72.dp))
            Text(
                if (step.turn == Turn.ARRIVE) navigation.destination ?: "Ziel" else step.instruction(),
                style = Quervia.type.body,
                modifier = Modifier.weight(1f)
            )
        }
    }
}
