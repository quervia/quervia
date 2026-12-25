package de.quervia.app.transit

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.sp
import de.quervia.app.guidance.LegTimes
import de.quervia.app.ui.JoinedText
import de.quervia.app.ui.Quervia
import de.quervia.app.ui.SEP
import java.time.Instant

/** A ride as it runs now: [cancelled], since [lastKnown] only as last told; [live] where a missing delay is worth a word. */
internal class RideRuns(val cancelled: Boolean, val lastKnown: Instant?, val live: Boolean)

/** A ride at a stop where it is boarded or left: when, how late there, and how it [runs] as a whole. */
internal class StopCall(val time: Instant, delay: Long?, val runs: RideRuns) {
    private val seconds = delay.takeIf { !runs.cancelled }
    val late = seconds?.let(::delayLabel)
    val planned: Instant? = seconds?.takeIf { late != null }?.let(time::minusSeconds)

    /** Without live data that is a note below the stop, not a state beside it. */
    val unknown = seconds == null && !runs.cancelled && runs.live

    /** The state beside the stop: a word, never the red of a break. */
    fun state(day: Instant) = when {
        runs.cancelled -> "fällt aus${lastKnownNote(runs.lastKnown, day)}"
        seconds != null -> late ?: ON_TIME
        else -> null
    }
    val strong = runs.cancelled || late != null
}

/**
 * The ride [leg] where it is boarded and where it is left, during guidance as it runs [now]. The guidance says "ohne Live-Daten" there
 * also where nothing is live, as its head has no line on it; the open trip only with other [live] data.
 */
internal fun stopCalls(leg: TransitLeg, now: LegTimes?, live: Boolean): Pair<StopCall, StopCall> = if (now != null) {
    val runs = RideRuns(now.cancelled, now.lastKnown, live = true)
    StopCall(now.departure, now.departureDelay, runs) to StopCall(now.arrival, now.arrivalDelay, runs)
} else {
    val runs = RideRuns(leg.cancelled, leg.lastKnown, live)
    StopCall(leg.departure, leg.departureDelay, runs) to StopCall(leg.arrival, leg.arrivalDelay, runs)
}

/** What TalkBack hears for a stop [at]: a struck-through time would sound like a second departure. */
private fun StopCall.description(at: String, day: Instant) = when {
    runs.cancelled -> "$at, ${state(day)}, laut Fahrplan ${clock(time, day)}"
    planned != null -> "${clock(time, day)} $at, $late, laut Fahrplan ${clock(planned, day)}"
    else -> null
}

/**
 * A stop where a ride is boarded or left ([at]: "ab Neumarkt, Gleis 1", "an Neumarkt"): the live time on the left with the timetable
 * time struck through below it when they differ, the stop with its platform on the right, then how punctual the ride is there. Read
 * aloud as one line.
 */
@Composable
internal fun StopRow(rail: Rail, call: StopCall, day: Instant, at: String) {
    val colors = Quervia.colors
    val shown = clock(call.time, day)
    val planned = call.planned?.let { clock(it, day) }
    val state = call.state(day)
    val said = listOfNotNull(planned, shown, at).joinToString(" ") + (state ?: NO_LIVE.takeIf { call.unknown })?.let { SEP + it }.orEmpty()
    val struck = TextDecoration.LineThrough.takeIf { call.runs.cancelled }
    BandRow(
        rail,
        center = 11.sp,
        modifier = Modifier.testTag("stopTime").clearAndSetSemantics {
            text = AnnotatedString(said)
            call.description(at, day)?.let { contentDescription = it }
        },
        time = {
            Text(
                shown,
                style = StopTimeStyle,
                textAlign = TextAlign.End,
                color = if (struck != null) colors.muted else colors.text,
                textDecoration = struck
            )
            planned?.let {
                Text(
                    it,
                    style = SmallStyle,
                    textAlign = TextAlign.End,
                    color = colors.muted,
                    textDecoration = TextDecoration.LineThrough
                )
            }
        }
    ) {
        val stateStyle = if (call.strong) SpanStyle(color = colors.text, fontWeight = FontWeight.Bold) else SpanStyle(color = colors.muted)
        JoinedText(
            buildAnnotatedString {
                withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(at.substringAfter(' ')) }
                state?.let { withStyle(stateStyle) { append("$SEP$it") } }
            },
            style = StopStyle,
            color = colors.text
        )
        if (call.unknown) Text(NO_LIVE, style = Quervia.type.note, color = colors.muted)
    }
}
