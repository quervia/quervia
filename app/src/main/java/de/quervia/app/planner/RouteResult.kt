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
import de.quervia.app.data.Climb
import de.quervia.app.guidance.NBSP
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
 * The bicycle or car route: the duration, below it distance and arrival, by car that the time knows no traffic, by bicycle how
 * far it climbs. With a [room] in pixels, as in the column where the button leaves the scrolling facts little height, these
 * facts stand whole under the duration or give way whole instead of running under the button's edge. Warnings and notes below it
 * always stay: they are reached by scrolling.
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
        Column { RouteFacts(state, route, now, arrival) }
        Column { RouteWarnings(state, route, arrival, arrivalInLine) }
    }) { measurables, constraints ->
        val loose = constraints.copy(minHeight = 0)
        val (head, facts, warnings) = measurables.map { it.measure(loose) }
        val factsHeight = if (room == null || head.height + facts.height <= room) facts.height else 0
        layout(maxOf(head.width, facts.width, warnings.width), head.height + factsHeight + warnings.height) {
            head.placeRelative(0, 0)
            if (factsHeight > 0) facts.placeRelative(0, head.height)
            warnings.placeRelative(0, head.height + factsHeight)
        }
    }
}

@Composable
private fun RouteFacts(state: PlannerState, route: BicycleRoute, now: ZonedDateTime, arrival: ZonedDateTime) {
    FactsLine(state, route, now, arrival)
    // One text, so a large font wraps it instead of cutting the second half.
    route.climb?.let {
        Text(
            climbLabel(it),
            style = MaterialTheme.typography.bodyLarge,
            color = Quervia.colors.muted,
            modifier = Modifier.testTag("routeClimb")
        )
    }
}

@Composable
private fun FactsLine(state: PlannerState, route: BicycleRoute, now: ZonedDateTime, arrival: ZonedDateTime) {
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
}

@Composable
private fun RouteWarnings(state: PlannerState, route: BicycleRoute, arrival: ZonedDateTime, arrivalInLine: Boolean) {
    val colors = Quervia.colors
    for ((label, tag) in listOf(routeJamsLabel(route.jams) to "routeJams", routeClosuresLabel(route.incidents) to "routeClosures")) {
        label?.let {
            Text(it, style = MaterialTheme.typography.bodyLarge, color = colors.warn, modifier = Modifier.padding(top = 2.dp).testTag(tag))
        }
    }
    // The line to the place says it instead, where it is shown.
    if (!arrivalInLine) ArrivalNote(state.destination, arrival.toInstant())
}

/** How far a bicycle route climbs and descends, as „230 m bergauf, 180 m bergab“. */
internal fun climbLabel(climb: Climb): String = "${climb.upMeters}${NBSP}m bergauf, ${climb.downMeters}${NBSP}m bergab"

/** The height the facts may take in the scrolling panel, null where no room is known or the panel grows with them. */
internal fun factsRoom(column: Boolean, panelHeight: Int, topPadding: Int): Int? =
    if (column && panelHeight > 0) panelHeight - topPadding else null
