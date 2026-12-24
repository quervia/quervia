package de.quervia.app.planner

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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
import de.quervia.app.guidance.shownMinutes
import de.quervia.app.guidance.spokenDuration
import de.quervia.app.place.ArrivalNote
import de.quervia.app.transit.PlanningZone
import de.quervia.app.transit.TravelMode
import de.quervia.app.transit.clock
import de.quervia.app.ui.CutRows
import de.quervia.app.ui.Glyphs
import de.quervia.app.ui.Quervia
import de.quervia.app.ui.SEP
import de.quervia.app.ui.cutRowKey
import java.time.ZonedDateTime

/**
 * The route by bicycle, by car or on foot: the duration, below it distance and arrival, by car that the time knows no traffic, by
 * bicycle how far it climbs. Nothing here gives way: where the panel is low, as across at large fonts, what follows distance and arrival
 * scrolls under the button's fade and stays reachable.
 */
@Composable
internal fun RouteResult(state: PlannerState, route: BicycleRoute, now: ZonedDateTime) {
    val arrival = routeArrival(now, route.travelSeconds).withZoneSameInstant(PlanningZone)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val (glyph, name) = when (state.mode) {
            TravelMode.CAR -> Glyphs.Car to "Mit dem Auto"
            TravelMode.WALK -> Glyphs.Walk to "Zu Fuß"
            TravelMode.BICYCLE, TravelMode.TRANSIT -> Glyphs.Bicycle to "Mit dem Rad"
        }
        Icon(glyph, name, Modifier.size(32.dp))
        Text(
            durationLabel(route.travelSeconds),
            style = Quervia.type.display,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.testTag("routeDuration").semantics {
                contentDescription = spokenDuration(shownMinutes(route.travelSeconds))
            }
        )
    }
    RouteFacts(state, route, now, arrival)
    RouteWarnings(state, route, arrival)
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
private fun RouteWarnings(state: PlannerState, route: BicycleRoute, arrival: ZonedDateTime) {
    RouteTrafficLines(route)
    if (!state.placeInHeader) ArrivalNote(state.destination, arrival.toInstant())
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

/**
 * What the time of a walk leaves out: the service takes a hill as fast as the level way beside it. Higher than "Hinweise" beside
 * it where it wraps at large type, so it keeps out of the fade by itself.
 */
@Composable
internal fun LevelTimeNote(cut: CutRows, modifier: Modifier) {
    val key = cutRowKey(cut)
    Text(
        "Zeit ohne Steigungen",
        with(cut) { Modifier.cutControl(key) }.then(modifier).padding(end = 8.dp).testTag("routeTimeLevel"),
        color = Quervia.colors.muted,
        style = Quervia.type.note
    )
}
