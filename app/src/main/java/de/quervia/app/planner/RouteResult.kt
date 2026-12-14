package de.quervia.app.planner

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.Climb
import de.quervia.app.guidance.LARGE_FONT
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
 * far it climbs. Nothing here gives way: where the panel is low, as across at large fonts, what follows distance and arrival
 * scrolls under the button's fade and stays reachable. In the [column] above font scale 1.3 the duration takes a smaller step,
 * so distance and arrival still stand whole above the fade.
 */
@Composable
internal fun RouteResult(state: PlannerState, route: BicycleRoute, now: ZonedDateTime, arrivalInLine: Boolean, column: Boolean) {
    val arrival = routeArrival(now, route.travelSeconds).withZoneSameInstant(PlanningZone)
    val tight = column && LocalDensity.current.fontScale > LARGE_FONT
    Text(
        durationLabel(route.travelSeconds),
        style = if (tight) Quervia.type.headline else Quervia.type.display,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.testTag("routeDuration")
    )
    RouteFacts(state, route, now, arrival)
    RouteWarnings(state, route, arrival, arrivalInLine)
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
