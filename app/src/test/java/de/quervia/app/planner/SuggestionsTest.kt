package de.quervia.app.planner

import de.quervia.app.data.PlanningException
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
        val suggestions = Suggestions(state, { service }, this)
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

    @Test fun `a refusal leaves the suggestion out`() = runTest(dispatcher) {
        val service = BikeAndRideService(listOf(quickBikeAndRide)).apply {
            refusal = PlanningException("Mit dem Rad direkt bist du schneller am Ziel")
        }
        val state = MutableStateFlow(shown(TravelMode.TRANSIT))
        Suggestions(state, { service }, this).ask()
        advanceUntilIdle()
        assertNull(state.value.bikeAndRide)
        assertEquals(false, state.value.bikeAndRideLoading)
    }
}
