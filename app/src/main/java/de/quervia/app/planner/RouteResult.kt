package de.quervia.app.planner

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import de.quervia.app.data.BicycleRoute
import de.quervia.app.guidance.distanceLabel
import de.quervia.app.guidance.durationLabel
import de.quervia.app.guidance.routeArrival
import de.quervia.app.guidance.routeClosuresLabel
import de.quervia.app.guidance.routeJamsLabel
import de.quervia.app.place.ArrivalNote
import de.quervia.app.transit.PlanningZone
import de.quervia.app.transit.TravelMode
import de.quervia.app.transit.clock
import de.quervia.app.ui.Quervia
import java.time.ZonedDateTime

/**
 * The bicycle or car route: the duration, below it distance and arrival, by car that the time knows no traffic. With a [room]
 * in pixels, as in the column where the button leaves the scrolling facts little height, the lines below the duration stand
 * whole in it or give way whole instead of running under the button's edge.
 */
@Composable
internal fun RouteResult(state: PlannerState, route: BicycleRoute, now: ZonedDateTime, arrivalInLine: Boolean, room: Int?) {
    val arrival = routeArrival(now, route.travelSeconds).withZoneSameInstant(PlanningZone)
    Layout({
        Column {
            Text(
                durationLabel(route.travelSeconds),
                style = Quervia.type.display,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.testTag("routeDuration")
            )
        }
        Column { RouteLines(state, route, now, arrival, arrivalInLine) }
    }) { measurables, constraints ->
        val loose = constraints.copy(minHeight = 0)
        val head = measurables[0].measure(loose)
        val lines = measurables[1].measure(loose)
        val fits = room == null || head.height + lines.height <= room
        layout(head.width.coerceAtLeast(lines.width), head.height + if (fits) lines.height else 0) {
            head.placeRelative(0, 0)
            if (fits) lines.placeRelative(0, head.height)
        }
    }
}

@Composable
private fun RouteLines(state: PlannerState, route: BicycleRoute, now: ZonedDateTime, arrival: ZonedDateTime, arrivalInLine: Boolean) {
    val colors = Quervia.colors
    Row(Modifier.padding(top = 2.dp)) {
        Text(
            distanceLabel(route.meters),
            style = MaterialTheme.typography.bodyLarge,
            color = colors.muted,
            modifier = Modifier.testTag("routeDistance")
        )
        // Long car routes can end the next day.
        Text(
            " ·\u00A0an ${clock(arrival.toInstant(), now.toInstant())}",
            style = MaterialTheme.typography.bodyLarge,
            color = colors.muted,
            modifier = Modifier.testTag("routeArrival")
        )
        // Said until the time of a car route takes in the traffic; with jams known, their line says what it does take in.
        if (state.mode == TravelMode.CAR && route.jams == null) {
            Text(
                " ·\u00A0ohne Verkehrslage",
                style = MaterialTheme.typography.bodyLarge,
                color = colors.muted,
                modifier = Modifier.testTag("routeTraffic")
            )
        }
    }
    for ((label, tag) in listOf(routeJamsLabel(route.jams) to "routeJams", routeClosuresLabel(route.incidents) to "routeClosures")) {
        label?.let {
            Text(it, style = MaterialTheme.typography.bodyLarge, color = colors.warn, modifier = Modifier.padding(top = 2.dp).testTag(tag))
        }
    }
    // The line to the place says it instead, where it is shown.
    if (!arrivalInLine) ArrivalNote(state.destination, arrival.toInstant())
}

/** The height the facts may take in the scrolling panel, null where no room is known or the panel grows with them. */
internal fun factsRoom(column: Boolean, panelHeight: Int, topPadding: Int): Int? =
    if (column && panelHeight > 0) panelHeight - topPadding else null
