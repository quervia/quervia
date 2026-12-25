package de.quervia.app.planner

import de.quervia.app.data.PlanningException
import de.quervia.app.transit.LiveRides
import de.quervia.app.transit.TravelMode
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
internal class SuggestionsTest : PlannerTestBase() {
    private fun shown(mode: TravelMode) = PlannerState(
        start = Endpoint(start),
        destination = Endpoint(end),
        mode = mode,
        connections = listOf(direct),
        requestedAt = morning
    )

    @Test fun `bike and ride is asked once for the shown connections, and only while they are the shown mode`() = runTest(dispatcher) {
        val service = BikeAndRideService(listOf(quickBikeAndRide))
        val state = MutableStateFlow(shown(TravelMode.BICYCLE))
        val suggestions = Suggestions(state, { service }, LiveRides(), this)
        suggestions.ask()
        advanceUntilIdle()
        assertEquals(emptyList<String>(), service.asked)
        state.value = state.value.copy(mode = TravelMode.TRANSIT)
        suggestions.ask()
        suggestions.ask()
        advanceUntilIdle()
        assertEquals(listOf("bikeAndRide"), service.asked)
        assertEquals(quickBikeAndRide, state.value.bikeAndRide)
        suggestions.cancel()
        suggestions.ask()
        advanceUntilIdle()
        assertEquals(listOf("bikeAndRide", "bikeAndRide"), service.asked)
    }

    @Test fun `pending empty and filtered bike answers leave the ordinary departures alone`() = runTest(dispatcher) {
        for (answer in listOf(emptyList(), listOf(bikeAndRide))) {
            val state = MutableStateFlow(shown(TravelMode.TRANSIT))
            val service = BikeAndRideService(answer)
            Suggestions(state, { service }, LiveRides(), this).ask()
            assertEquals(true, state.value.bikeAndRideLoading)
            assertEquals(listOf(direct), state.value.departureRows().map { it.value })
            advanceUntilIdle()
            assertEquals(false, state.value.bikeAndRideLoading)
            assertEquals(listOf(direct), state.value.departureRows().map { it.value })
        }
    }

    @Test fun `a later bike answer can follow the last departure or sit between two departures`() {
        val early = shown(TravelMode.TRANSIT).copy(connections = listOf(withTransfer), bikeAndRide = quickBikeAndRide)
        assertEquals(listOf(withTransfer, quickBikeAndRide), early.departureRows().map { it.value })
        val both = early.copy(connections = listOf(withTransfer, direct), rental = quickRental)
        assertEquals(listOf(withTransfer, quickRental, quickBikeAndRide, direct), both.departureRows().map { it.value })
    }

    @Test fun `a refusal leaves the suggestion out`() = runTest(dispatcher) {
        val service = BikeAndRideService(listOf(quickBikeAndRide)).apply {
            refusal = PlanningException("Mit dem Rad direkt bist du schneller am Ziel")
        }
        val state = MutableStateFlow(shown(TravelMode.TRANSIT))
        Suggestions(state, { service }, LiveRides(), this).ask()
        advanceUntilIdle()
        assertEquals(listOf(direct), state.value.departureRows().map { it.value })
        assertNull(state.value.bikeAndRide)
        assertEquals(false, state.value.bikeAndRideLoading)
    }
}
