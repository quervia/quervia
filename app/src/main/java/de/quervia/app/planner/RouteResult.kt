package de.quervia.app.planner

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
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
import de.quervia.app.ui.SEP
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
    // Long car routes can end the next day.
    val facts = mutableListOf(
        Fact(distanceLabel(route.meters), "routeDistance"),
        Fact("an ${clock(arrival.toInstant(), now.toInstant())}", "routeArrival")
    )
    // Said until the time of a car route takes in the traffic; with jams known, their line says what it does take in.
    if (state.mode == TravelMode.CAR && route.jams == null) facts += Fact("ohne Verkehrslage", "routeTraffic")
    val style = MaterialTheme.typography.bodyLarge
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(Modifier.padding(top = 2.dp)) {
        val lines = factLines(facts) { measurer.measure(it, style).size.width <= constraints.maxWidth }
        Column {
            lines.forEach { line ->
                Row {
                    line.forEach { Text(it.text, style = style, color = Quervia.colors.muted, modifier = Modifier.testTag(it.tag)) }
                }
            }
        }
    }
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

internal data class Fact(val text: String, val tag: String)

/** The facts in as few lines as they need, joined with „·“; a fact that opens a line goes without, so no line starts with it. */
internal fun factLines(facts: List<Fact>, fits: (String) -> Boolean): List<List<Fact>> {
    val lines = mutableListOf<List<Fact>>()
    for (fact in facts) {
        val line = lines.lastOrNull()
        val longer = line?.plus(fact.copy(text = SEP + fact.text))
        if (longer != null && fits(longer.joinToString("") { it.text })) {
            lines[lines.lastIndex] = longer
        } else {
            lines += listOf(fact)
        }
    }
    return lines
}

@Composable
private fun RouteWarnings(state: PlannerState, route: BicycleRoute, arrival: ZonedDateTime, arrivalInLine: Boolean) {
    RouteTrafficLines(route)
    // The line to the place says it instead, where it is shown.
    if (!arrivalInLine) ArrivalNote(state.destination, arrival.toInstant())
}

/**
 * The lines under a car route about jams and closures. Red only where the route cannot be driven as shown; a jam is already in the
 * duration and a detour around a closure is information.
 */
@Composable
internal fun RouteTrafficLines(route: BicycleRoute) {
    val colors = Quervia.colors
    val throughClosure = route.incidents?.onRoute.orEmpty().any { it.closed }
    for ((label, tag, color) in listOf(
        Triple(routeJamsLabel(route.jams), "routeJams", colors.text),
        Triple(routeClosuresLabel(route.incidents), "routeClosures", if (throughClosure) colors.warn else colors.text)
    )) {
        label?.let {
            Text(it, style = MaterialTheme.typography.bodyLarge, color = color, modifier = Modifier.padding(top = 2.dp).testTag(tag))
        }
    }
}

/** How far a bicycle route climbs and descends, as „230 m bergauf, 180 m bergab“. */
internal fun climbLabel(climb: Climb): String = "${climb.upMeters}${NBSP}m bergauf, ${climb.downMeters}${NBSP}m bergab"

/** The height the facts may take in the scrolling panel, null where no room is known or the panel grows with them. */
internal fun factsRoom(column: Boolean, panelHeight: Int, topPadding: Int): Int? =
    if (column && panelHeight > 0) panelHeight - topPadding else null
