package de.quervia.app.transit

import de.quervia.app.guidance.NBSP
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlin.math.abs

/** What a stop or connection with live data and no delay says. */
internal const val ON_TIME = "pünktlich"

/** The words for a ride or connection whose live state is not known; "pünktlich" is said only where it is. */
internal const val NO_LIVE = "ohne Live-Daten"
private const val PARTLY = " (nicht für alle Fahrten)"

/** The right column of a connection row: "pünktlich" or the largest live delay such as "2 Min. später"; [late] marks a delay. */
internal data class Punctuality(val text: String, val late: Boolean)

/** The largest live delay of the rides; null where none is known, also for a cancelled connection, which says so instead. */
private val TransitConnection.worstDelay: Long?
    get() = if (cancelled) null else rides.flatMap { listOfNotNull(it.departureDelay, it.arrivalDelay) }.maxByOrNull { abs(it) }

/** Null without live data for any of its rides, and for a cancelled connection, which says so below its band. */
internal fun TransitConnection.punctuality(): Punctuality? = worstDelay?.let { worst ->
    val late = delayLabel(worst)
    Punctuality(late ?: ON_TIME, late = late != null)
}

/** " (nicht für alle Fahrten)" after how the connection runs, where that is not known of every ride. */
internal val TransitConnection.partly get() = if (rides.all { it.live }) "" else PARTLY

/** Nothing is known about how the rides run today, neither on time nor late nor cancelled. */
internal val TransitConnection.notKnown get() = rides.isNotEmpty() && !cancelled && rides.none { it.live }

/**
 * One line on how the connection runs: a cancellation first, else the largest live delay of its rides, or null without live data.
 * The time of a last known cancellation is marked against [day], as the times beside it.
 */
internal fun TransitConnection.liveSummary(day: Instant = departure): String? {
    val gone = rides.filter { it.cancelled }
    return when {
        gone.isEmpty() -> punctuality()?.let { "Live: ${if (it.late) "bis " else ""}${it.text}$partly" }
        gone.size == rides.size -> "Fällt aus"
        else -> "Fällt aus: ${gone.joinToString(", ") { it.lineLabel }}"
    }?.plus(lastKnownNote(gone.mapNotNull { it.lastKnown }.minOrNull(), day))
}

/** " (Stand 14:05)" after a cancellation that is only the last known state, told [at]; [day] as for the times beside it. */
internal fun lastKnownNote(at: Instant?, day: Instant?) = at?.let { " (Stand$NBSP${clock(it, day)})" }.orEmpty()

/** How a ride runs at a stop, said or written after its time: late, on time or not known; [delay] is null where it is not. */
internal fun delayWords(delay: Long?) = if (delay == null) NO_LIVE else delayLabel(delay) ?: ON_TIME

/**
 * The first ride the live times leave too little time to reach: the ride before it arrives, plus the walk between them, after
 * it leaves. The same test as during guidance; with planned times it never holds, and where a ride is cancelled the transfer no
 * longer matters.
 */
internal fun TransitConnection.endangeredConnection(): TransitLeg? {
    if (cancelled) return null
    return legs.indices.filter { !legs[it].onStreet }.zipWithNext().firstOrNull { (a, b) ->
        val walk = (a + 1 until b).sumOf { ChronoUnit.SECONDS.between(legs[it].departure, legs[it].arrival) }
        legs[a].arrival.plusSeconds(walk).isAfter(legs[b].departure)
    }?.let { (_, b) -> legs[b] }
}
