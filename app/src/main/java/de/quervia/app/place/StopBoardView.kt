package de.quervia.app.place

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import de.quervia.app.QuerviaApplication
import de.quervia.app.data.MapPoint
import de.quervia.app.data.SECONDS_PER_MINUTE
import de.quervia.app.guidance.LARGE_FONT
import de.quervia.app.planner.StopBoard
import de.quervia.app.transit.Departure
import de.quervia.app.transit.LineState
import de.quervia.app.transit.clock
import de.quervia.app.ui.Quervia
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.delay

/**
 * Keeps [board] fresh while it is shown: asks [load] at once, then once a minute, and again on coming back to the foreground;
 * never while the app is in the background. Gives the time the minutes count from, read from [clock] at each turn.
 */
@Composable
internal fun departuresTicking(stop: MapPoint, load: () -> Unit, clock: () -> Instant): Instant {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val latestLoad by rememberUpdatedState(load)
    val latestClock by rememberUpdatedState(clock)
    var now by remember { mutableStateOf(clock()) }
    val every = (LocalContext.current.applicationContext as? QuerviaApplication)?.stopReloadMillis ?: STOP_RELOAD_MILLIS
    LaunchedEffect(stop, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                now = latestClock()
                latestLoad()
                delay(every)
            }
        }
    }
    return now
}

/**
 * The next departures: a note when none of them has live data, then up to eight rows of line, direction and the minutes until
 * it leaves; or why there are none, with a way to ask again.
 */
@Composable
internal fun StopDepartureRows(board: StopBoard, now: Instant, retry: () -> Unit) {
    val colors = Quervia.colors
    Column(Modifier.padding(top = 12.dp).testTag("stopDepartures")) {
        when (board) {
            StopBoard.Loading -> Text("Abfahrten werden geladen …", style = Quervia.type.note, color = colors.muted)
            is StopBoard.Failed -> {
                Text(
                    "Abfahrten lassen sich gerade nicht laden.",
                    style = Quervia.type.body,
                    modifier = Modifier.testTag("departuresFailed")
                )
                TextButton(onClick = retry, modifier = Modifier.testTag("departuresRetry")) { Text("Erneut versuchen") }
            }
            is StopBoard.Shown -> {
                val departures = board.departures.departures
                if (departures.isEmpty()) {
                    Text("Keine Abfahrten in den nächsten Stunden.", style = Quervia.type.body, modifier = Modifier.testTag("noDepartures"))
                } else {
                    // Nothing from the timetable passes for live.
                    if (departures.none { it.live }) {
                        Text(
                            "ohne Live-Daten",
                            style = Quervia.type.note,
                            color = colors.muted,
                            modifier = Modifier.padding(bottom = 4.dp).testTag("departuresNoLive")
                        )
                    }
                    DepartureRowsInColumn(departures, now)
                }
            }
        }
    }
}

/**
 * The departure rows, the pills in a column as wide as the widest of them, so every direction starts at the same place whatever
 * the line's number ("3", "18", "146").
 */
@Composable
private fun DepartureRowsInColumn(departures: List<Departure>, now: Instant) {
    SubcomposeLayout { constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        // Only measured, never placed or read out.
        val widest = subcompose(PILLS) {
            departures.forEach { Box(Modifier.clearAndSetSemantics {}) { DepartureLine(it) } }
        }.maxOfOrNull { it.measure(loose).width } ?: 0
        val pillWidth = widest.toDp()
        val rows = subcompose(ROWS) { departures.forEach { DepartureRow(it, now, pillWidth) } }.map { it.measure(loose) }
        layout(constraints.maxWidth, rows.sumOf { it.height }) {
            var y = 0
            rows.forEach {
                it.placeRelative(0, y)
                y += it.height
            }
        }
    }
}

private const val PILLS = "pills"
private const val ROWS = "rows"

@Composable
private fun DepartureRow(departure: Departure, now: Instant, pillWidth: Dp) {
    val row = Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(vertical = 10.dp).testTag("departureRow")
        .semantics(mergeDescendants = true) {}
    // A long direction wraps to a second line instead of being cut; line and minutes stay on the first. At large fonts pill and
    // minutes leave it too little width even for single words, so it takes the whole width below them.
    if (LocalDensity.current.fontScale > LARGE_FONT) {
        Column(row) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                DepartureLine(departure)
                DepartureIn(departure, now)
            }
            DepartureHeadsign(departure)
        }
        return
    }
    Row(row, verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.width(pillWidth)) { DepartureLine(departure) }
        DepartureHeadsign(departure, Modifier.weight(1f))
        DepartureIn(departure, now)
    }
}

@Composable
private fun DepartureLine(departure: Departure) {
    NeutralPill(departure.line, if (departure.cancelled) LineState.CANCELLED else LineState.NEUTRAL)
}

@Composable
private fun DepartureHeadsign(departure: Departure, modifier: Modifier = Modifier) {
    Text(
        departure.headsign.orEmpty(),
        style = Quervia.type.body,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier.testTag("departureHeadsign")
    )
}

@Composable
private fun DepartureIn(departure: Departure, now: Instant) {
    Text(
        if (departure.cancelled) "fällt aus" else untilLabel(departure.time, now),
        style = Quervia.type.body,
        fontWeight = FontWeight.Bold,
        color = Quervia.colors.text,
        maxLines = 1,
        modifier = Modifier.testTag("departureIn")
    )
}

/** "jetzt" in the last minute, "4 Min." up to 59, then the clock time. */
internal fun untilLabel(time: Instant, now: Instant): String {
    val minutes = Duration.between(now, time).seconds.coerceAtLeast(0) / SECONDS_PER_MINUTE
    return when {
        minutes < 1 -> "jetzt"
        minutes < MINUTES_SHOWN -> "$minutes Min."
        else -> clock(time, now)
    }
}

private const val MINUTES_SHOWN = 60
internal const val STOP_RELOAD_MILLIS = 60_000L
