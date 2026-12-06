package de.quervia.app.planner

import de.quervia.app.data.LocationAccess
import de.quervia.app.data.LocationOutcome
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
internal class MapStartTest : PlannerTestBase() {
    @Test fun `the map opens once at the last position, the first fix replaces it, and a touched map stays`() = runTest(dispatcher) {
        val state = MutableStateFlow(PlannerState())
        val map = MapStart(state, StartLocation(LocationAccess.PRECISE, end), { FakeService() }, this)
        map.showWhereTheUserIs()
        assertEquals(Recenter(end, 1, 15.0, start = true, ring = true), state.value.recenter)
        map.recentered(1)
        assertNull(state.value.recenter)
        map.fixed(LocationOutcome.Fix(start, 500f, approximate = false))
        assertEquals(Recenter(start, 2, 15.0, start = true, ring = true), state.value.recenter)
        map.recentered(2)
        map.fixed(LocationOutcome.Fix(end, 5f, approximate = false))
        map.showWhereTheUserIs()
        advanceUntilIdle()
        assertNull(state.value.recenter)
    }

    @Test fun `without a grant the city of the IP address stands in, unless the map was touched`() = runTest(dispatcher) {
        val state = MutableStateFlow(PlannerState())
        val touched = MapStart(state, StartLocation(LocationAccess.NONE, null), { RoughService(end, delayMs = 1_000) }, this)
        touched.showWhereTheUserIs()
        touched.touched()
        advanceUntilIdle()
        assertNull(state.value.recenter)
        val open = MapStart(state, StartLocation(LocationAccess.NONE, null), { RoughService(end) }, this)
        open.showWhereTheUserIs()
        advanceUntilIdle()
        assertEquals(Recenter(end, 1, 11.0, start = true), state.value.recenter)
        assertEquals(true, state.value.roughStart)
    }
}
