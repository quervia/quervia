package de.quervia.app.planner

import de.quervia.app.data.PlanningService
import de.quervia.app.transit.LiveRides
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.planned
import de.quervia.app.transit.running
import java.time.Instant
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * Keeps what the planning shows of its rides as old as it may be: the open trip is asked for once a minute until it has arrived, by the
 * latest arrival known, and a list goes back to its timetable once its live data are too old. A guidance asks for its own rides.
 */
internal class LiveTrips(
    private val state: MutableStateFlow<PlannerState>,
    private val rides: LiveRides,
    private val service: () -> PlanningService,
    private val now: () -> Instant
) {
    /** Brings everything shown up to what is known of its rides now. */
    fun update() {
        state.value = state.value.withLive(rides)
    }

    /** While the caller runs it, that is while the planning is in front. */
    suspend fun follow() = state.map { it.onScreen }.distinctUntilChanged().collectLatest {
        while (true) {
            update()
            val current = state.value
            val asksIn = asksIn(current)
            if (asksIn == 0L) {
                rides.refresh(current.openConnection!!.urgentFirst(now()), { service().tripStatus(it) }, ::update)
            } else {
                delay(listOfNotNull(asksIn, rides.nextChange(current.withRides)).minOrNull() ?: awaitCancellation())
            }
        }
    }

    /** Milliseconds until the open trip may be asked for again; null where it is not asked for. */
    private fun asksIn(current: PlannerState): Long? = current.openConnection
        ?.takeIf { current.navigation == null && !now().isAfter(it.running(rides::expected).arrival) }
        ?.let { rides.dueIn(it.rides) }
}

/** The current ride and those ahead first, then those already over. */
private fun TransitConnection.urgentFirst(now: Instant) = rides.sortedBy { it.arrival.isBefore(now) }

/** Every connection the planning holds, with suggestions that are not faster just now. */
private val PlannerState.withRides get() = connections.orEmpty() + listOfNotNull(bikeAndRide, rental)

/** Which connections are shown, whatever their live state is. */
private val PlannerState.onScreen: List<Any?> get() =
    listOf(navigation != null, expanded) + withRides.map { it.planned }

/**
 * The connections and suggestions by what is known of their rides now. A suggestion that is cancelled is withdrawn for good, and closed
 * where it was open; the transit field moves on to the quickest that still runs.
 */
internal fun PlannerState.withLive(rides: LiveRides): PlannerState {
    val listed = connections?.map(rides::shown)
    val field = listed?.getOrNull(connections.indexOf(fieldConnection))?.takeUnless { it.cancelled }
    val renewed = copy(
        connections = listed,
        fieldConnection = field ?: listed?.quickestRunning(),
        bikeAndRide = bikeAndRide?.let(rides::shown)?.takeUnless { it.cancelled },
        rental = rental?.let(rides::shown)?.takeUnless { it.cancelled }
    )
    return if (renewed.openConnection == null) renewed.copy(expanded = null) else renewed
}

internal fun List<TransitConnection>.quickestRunning() = filterNot { it.cancelled }.minByOrNull { it.seconds }
