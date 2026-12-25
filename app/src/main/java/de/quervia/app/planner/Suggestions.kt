package de.quervia.app.planner

import de.quervia.app.data.PlanningService
import de.quervia.app.transit.LiveRides
import de.quervia.app.transit.TransitTime
import de.quervia.app.transit.TravelMode
import de.quervia.app.transit.quickestBikeAndRide
import de.quervia.app.transit.quickestRental
import java.time.ZonedDateTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Bike & Ride and the rental bicycle, suggested beside the shown connections. Both are asked once for them, and only while
 * the transit list is shown: the answers for the other modes never trigger them. Asked only after the connections arrived,
 * so a suggestion never takes the gateway's last transit token from them; any refusal, also "cycling is faster" or a rate
 * limit, just leaves it out.
 */
internal class Suggestions(
    private val state: MutableStateFlow<PlannerState>,
    private val service: () -> PlanningService,
    private val rides: LiveRides,
    scope: CoroutineScope
) {
    private val bikeAndRideRequest = LatestRequest(scope)
    private val rentalRequest = LatestRequest(scope)

    /** Whether they were asked for the shown connections. */
    private var asked = false

    fun cancel() {
        bikeAndRideRequest.cancel()
        rentalRequest.cancel()
        asked = false
    }

    fun ask() {
        if (asked) return
        val current = state.value
        val (from, to, at) = current.shownSearch() ?: return
        asked = true
        val arriveBy = current.time is TransitTime.ArriveBy
        val regionalOnly = current.regionalOnly
        if (current.bicycleAtHand) {
            state.value = state.value.copy(bikeAndRideLoading = true)
            bikeAndRideRequest.launch({ service().bikeAndRideConnections(from, to, at, arriveBy, regionalOnly) }) { result ->
                val found = result.getOrNull()?.let(rides::hear)
                state.value = state.value.copy(bikeAndRide = found?.quickestBikeAndRide(), bikeAndRideLoading = false).withLive(rides)
            }
        }
        if (current.dataStatus?.rental == true) {
            state.value = state.value.copy(rentalLoading = true)
            rentalRequest.launch({ service().rentalConnections(from, to, at, arriveBy, regionalOnly) }) { result ->
                val found = result.getOrNull()?.let(rides::hear)
                state.value = state.value.copy(rental = found?.quickestRental(), rentalLoading = false).withLive(rides)
            }
        }
    }
}

/** Start, destination and time of the shown connections, while they are the shown mode. */
private fun PlannerState.shownSearch(): Triple<Endpoint, Endpoint, ZonedDateTime>? {
    val at = requestedAt.takeIf { mode == TravelMode.TRANSIT && connections != null }
    return if (start == null || destination == null || at == null) null else Triple(start, destination, at)
}

/** Keep the original indices for opening trips and paging, including the two suggestion indices. */
internal fun PlannerState.departureRows() = buildList {
    addAll(connections.orEmpty().withIndex())
    suggestion?.let { add(IndexedValue(SUGGESTION, it)) }
    rentalSuggestion?.let { add(IndexedValue(RENTAL_SUGGESTION, it)) }
}.sortedWith(compareBy({ it.value.departure }, { it.value.arrival }))
