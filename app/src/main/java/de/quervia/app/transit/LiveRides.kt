package de.quervia.app.transit

import de.quervia.app.data.PlanningException
import de.quervia.app.data.planningResult
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.CancellationException

/** What a ride falls back to: the timetable, with nothing known about today. */
internal val NOT_KNOWN = TripStatus(cancelled = false, departureDelay = null, arrivalDelay = null)

/**
 * Seconds behind the timetable a ride is expected to leave and arrive, 0 where no delay was ever told. Only to decide by: a type of its
 * own, so that it is not shown in place of a [TripStatus], which knows its age and tells "not known" from on time. Each time delays are
 * told it is another one, by its identity, however alike they are.
 */
internal class Expected(val laterDeparture: Long, val laterArrival: Long)

private val ON_TIMETABLE = Expected(0, 0)

/** Asks the service for the live state of rides, as [de.quervia.app.data.PlanningService.tripStatus]. */
internal typealias AskRides = suspend (List<TripRef>) -> List<TripStatus?>?

/**
 * What the service last told of each ride: the one record that the list, the open trip and the guidance are shown by. A delay counts
 * for [MAX_AGE_MS] from the last answer that told it; then the ride is back on its timetable, with nothing known. A cancellation stays
 * as the last known state until a fresh answer takes it back or the ride would be over. Kept across searches, because a service
 * without fresh data plans a cancelled ride as if it ran; only in memory.
 *
 * Ages are measured on [elapsed], milliseconds that run on in sleep and cannot be set back; [clock] is the time of day. Used from the
 * main thread only.
 */
internal class LiveRides(
    private val clock: () -> Long = System::currentTimeMillis,
    private val elapsed: () -> Long = { System.nanoTime() / NANOS_PER_MS }
) {
    /** The same ride between the same stops, in whatever connection it comes and however late it is. */
    private data class Ride(val trip: Any, val serviceDate: String?, val from: String?, val to: String?)

    /**
     * [status] as told [at], [since] on the clock for ages; [until] is the planned arrival. [expected]: the last delays told, also where
     * a later answer had none.
     */
    private class Told(val status: TripStatus, val expected: Expected, val since: Long, val at: Instant, val until: Instant)

    private val told = mutableMapOf<Ride, Told>()

    /** When the service was last asked about a ride, with or without an answer. */
    private val asked = mutableMapOf<Ride, Long>()

    private val TransitLeg.ride get() =
        Ride(trip ?: listOf(lineLabel, plannedDeparture), serviceDate, from?.let { it.id ?: it.name }, to?.let { it.id ?: it.name })

    private val Told.left get() = since + MAX_AGE_MS - elapsed()

    /** The service just told [status] of the ride [leg], null where it said nothing. */
    private fun tell(leg: TransitLeg, status: TripStatus?) {
        if (leg.onStreet || status == null) return
        val expected = if (status.delayKnown) Expected(status.departureDelay ?: 0, status.arrivalDelay ?: 0) else expected(leg)
        told[leg.ride] = Told(status, expected, elapsed(), Instant.ofEpochMilli(clock()), leg.plannedArrival)
    }

    /**
     * The service answered with [found]: with live data it just told the state of every ride in it. Gives the connections as they are
     * to be shown.
     */
    fun hear(found: List<TransitConnection>): List<TransitConnection> {
        val old = Instant.ofEpochMilli(clock()).minus(KEPT)
        told.values.removeAll { it.left <= 0 && it.until.isBefore(old) }
        asked.keys.retainAll { it in told || elapsed() - asked.getValue(it) < ASK_EVERY_MS }
        for (connection in found) {
            for (leg in connection.rides) if (connection.live || leg.status.known) tell(leg, leg.status)
            if (connection.live) connection.rides.forEach { asked[it.ride] = elapsed() }
        }
        return found.map(::shown)
    }

    /** How the ride [leg] is shown now; whether it is cancelled is also decided by this. */
    fun shown(leg: TransitLeg): TripStatus {
        val last = told[leg.ride]
        return when {
            last == null -> NOT_KNOWN
            last.left > 0 -> last.status
            last.status.cancelled && clock() < last.until.toEpochMilli() -> NOT_KNOWN.copy(cancelled = true, lastKnown = last.at)
            else -> NOT_KNOWN
        }
    }

    /**
     * The delays the ride [leg] is expected to have: the last ones told, however long ago. The guidance decides by them, so it does not
     * jump when the live data go and come back; they are never shown.
     */
    fun expected(leg: TransitLeg): Expected = told[leg.ride]?.expected ?: ON_TIMETABLE

    /** [connection] by what is known of its rides now; live only where that is anything, not where the service merely has live data. */
    fun shown(connection: TransitConnection): TransitConnection {
        val running = connection.running(::shown)
        val live = running.rides.any { ride -> told[ride.ride]?.let { it.left > 0 && it.status.known } == true }
        return if (live == running.live) running else running.copy(live = live, answered = connection.planned)
    }

    /** Another service answers from now on: what the one before told holds no longer. */
    fun forget() {
        told.clear()
        asked.clear()
    }

    /** [to] is the ride [from] on to another stop: what is known of the one holds for the other. */
    fun carry(from: TransitLeg, to: TransitLeg) {
        val known = told[from.ride] ?: return
        told[to.ride] = Told(known.status, known.expected, known.since, known.at, to.plannedArrival)
    }

    /** Milliseconds until something shown on [connections] is too old, or a ride last known as cancelled would be over; null if never. */
    fun nextChange(connections: List<TransitConnection>): Long? = connections.flatMap { it.rides }.mapNotNull { ride ->
        val last = told[ride.ride]
        when {
            last == null -> null
            last.left > 0 -> last.left
            else -> (last.until.toEpochMilli() - clock()).takeIf { last.status.cancelled && it > 0 }
        }
    }.minOrNull()

    /** Milliseconds until the service may be asked about [rides] again, once a minute; null where it cannot tell of any. */
    fun dueIn(rides: List<TransitLeg>): Long? = rides.filter { it.tripRef != null }.minOfOrNull { ride ->
        asked[ride.ride]?.let { (it + ASK_EVERY_MS - elapsed()).coerceAtLeast(0) } ?: 0
    }

    /**
     * Asks about [rides], the most urgent first, in groups of the size the service answers for, one after the other. A group that
     * fails leaves the others alone; where the service is out of reach, overrun, in maintenance or without fresh data, the rest is not
     * asked before the next minute. [onTold] after each group that told something. Cancelled before the answer came, the rides without
     * one may be asked about at once again.
     */
    suspend fun refresh(rides: List<TransitLeg>, ask: AskRides, onTold: () -> Unit) {
        val askable = rides.filter { it.tripRef != null }.distinctBy { it.ride }
        val open = askable.associate { it.ride to asked[it.ride] }.toMutableMap()
        askable.forEach { asked[it.ride] = elapsed() }
        try {
            for (group in askable.chunked(GROUP)) {
                val states = statesOf(group, ask)
                group.forEach { open -= it.ride }
                if (states == null) break
                group.zip(states).forEach { (leg, status) -> tell(leg, status) }
                if (states.isNotEmpty()) onTold()
            }
        } catch (stopped: CancellationException) {
            open.forEach { (ride, before) -> if (before == null) asked -= ride else asked[ride] = before }
            throw stopped
        }
    }

    companion object {
        /** A live state counts for this long after the service last told it: the age at which it drops its own live data. */
        const val MAX_AGE_MS = 5 * 60_000L
        const val ASK_EVERY_MS = 60_000L

        /** The service answers for at most this many rides at once and refuses a longer request as a whole. */
        const val GROUP = 6
        private const val NANOS_PER_MS = 1_000_000L

        /** A very late ride is still guided long after its planned arrival. */
        private val KEPT = Duration.ofDays(1)
    }
}

/** What the service says of one [group]: empty where that failed for it alone, null where asking for the next is no use either. */
private suspend fun statesOf(group: List<TransitLeg>, ask: AskRides): List<TripStatus?>? {
    val answer = planningResult { ask(group.mapNotNull { it.tripRef }) }
    val states = answer.getOrElse { failure -> if ((failure as? PlanningException)?.outage == true) null else emptyList() }
    return if (states == null || states.size == group.size) states else emptyList()
}

internal val TransitLeg.plannedDeparture: Instant get() = departure.minusSeconds(departureDelay ?: 0)
internal val TransitLeg.plannedArrival: Instant get() = arrival.minusSeconds(arrivalDelay ?: 0)

/**
 * The connection with its rides in the [state] given for each: times move by the change in delay, and the walk or ride by bicycle after
 * a ride starts when it arrives. The way to the first ride starts earlier where that ride now leaves before its end. Always laid on the
 * connection as it was planned, so nothing is lost when the live data go and come back.
 */
internal fun TransitConnection.running(state: (TransitLeg) -> TripStatus): TransitConnection {
    val base = planned
    if (base.rides.all { it.status == state(it) }) return base
    var carried = 0L
    val legs = base.legs.map { leg ->
        if (leg.onStreet) {
            leg.moved(carried)
        } else {
            leg.running(state(leg)).also { carried = Duration.between(leg.arrival, it.arrival).seconds }
        }
    }
    val first = legs.indexOfFirst { !it.onStreet }
    val missed = if (first > 0) Duration.between(legs[first].departure, legs[first - 1].arrival).seconds.coerceAtLeast(0) else 0
    val inTime = legs.mapIndexed { i, leg -> if (i < first) leg.moved(-missed) else leg }
    return base.copy(
        departure = base.departure.plus(Duration.between(base.legs.first().departure, inTime.first().departure)),
        arrival = base.arrival.plus(Duration.between(base.legs.last().arrival, inTime.last().arrival)),
        legs = inTime,
        answered = base
    )
}

/** When the connection is expected to arrive, by the last delays told of its [rides]; only to decide by. */
internal fun TransitConnection.expectedArrival(rides: LiveRides): Instant = running { ride ->
    rides.expected(ride).let { TripStatus(cancelled = false, departureDelay = it.laterDeparture, arrivalDelay = it.laterArrival) }
}.arrival

private fun TransitLeg.moved(seconds: Long) =
    if (seconds == 0L) this else copy(departure = departure.plusSeconds(seconds), arrival = arrival.plusSeconds(seconds))

/** The ride in [state]. The service tells only the delays at both ends: the stops between move with the departure, within the ride. */
private fun TransitLeg.running(state: TripStatus): TransitLeg {
    if (state == status) return this
    val leaves = plannedDeparture.plusSeconds(state.departureDelay ?: 0)
    val arrives = plannedArrival.plusSeconds(state.arrivalDelay ?: 0)
    val moved = Duration.between(departure, leaves)
    return copy(
        departure = leaves,
        arrival = arrives,
        departureDelay = state.departureDelay,
        arrivalDelay = state.arrivalDelay,
        cancelled = state.cancelled,
        lastKnown = state.lastKnown,
        stops = stops.map { it.copy(arrival = it.arrival.plus(moved).coerceIn(leaves, maxOf(leaves, arrives))) }
    )
}
