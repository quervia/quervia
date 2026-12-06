package de.quervia.app.planner

import de.quervia.app.data.MapPoint
import de.quervia.app.data.Place
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
internal class PlaceLookupTest : PlannerTestBase() {
    private val looked = Place("Bonn Hauptbahnhof", "Zentrum, Bonn", "Bahnhof", station.point, station = true)

    @Test fun `a place tapped on the map is completed by the search, a late answer for an earlier tap is dropped`() = runTest(dispatcher) {
        val state = MutableStateFlow(PlannerState())
        val service = object : FakeService() {
            override suspend fun place(name: String, point: MapPoint): Place? {
                if (name == "Dom") delay(1_000)
                return if (name == "Dom") station else looked
            }
        }
        val used = mutableListOf<Pair<PointSelection, Endpoint>>()
        val search = PlaceSearch(state, { service }, this, {}) {}
        val helper = PlaceLookup(state, { service }, this, search) { target, endpoint -> used += target to endpoint }
        helper.showMapPlace("Dom", end)
        helper.showMapPlace("Bonn Hbf", station.point)
        advanceUntilIdle()
        assertEquals(looked, state.value.placeView?.place)
        assertFalse(state.value.placeView!!.loading)
        helper.usePlace()
        assertEquals(listOf(PointSelection.DESTINATION to looked.endpoint()), used)
        assertEquals(looked, helper.chosen)
    }

    @Test fun `closing a place returns to the hits it was opened over`() = runTest(dispatcher) {
        val hits = SearchState(PointSelection.DESTINATION, "Bahnhof", places = listOf(station, platform))
        val state = MutableStateFlow(PlannerState(search = hits))
        val search = PlaceSearch(state, { FakeService() }, this, {}) {}
        val helper = PlaceLookup(state, { FakeService() }, this, search) { _, _ -> }
        helper.showMapPlace("X", end)
        assertNull(state.value.search)
        helper.close()
        assertEquals(hits, state.value.search)
        assertNull(state.value.placeView)
    }
}
