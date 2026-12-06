package de.quervia.app.planner

import de.quervia.app.data.MapPoint
import de.quervia.app.data.Place
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
internal class PlaceSearchTest : PlannerTestBase() {
    @Test fun `a later search drops the answer of the one before, and dismissing keeps the hits for a place tapped later`() =
        runTest(dispatcher) {
            val state = MutableStateFlow(PlannerState())
            var located = 0
            var dismissed = 0
            val slow = object : FakeService() {
                override suspend fun search(query: String): List<Place> {
                    if (query == "Bahnhof") delay(1_000)
                    return super.search(query)
                }
            }
            val helper = PlaceSearch(state, { slow }, this, { located++ }) { dismissed++ }
            helper.search(PointSelection.DESTINATION, "Bahnhof")
            helper.search(PointSelection.START, "Am Hof")
            advanceUntilIdle()
            assertEquals(listOf(amHofNorth, amHofPorz), state.value.search?.places)
            assertEquals(PointSelection.START, state.value.search?.target)
            assertEquals(1, located)
            helper.dismiss()
            assertNull(state.value.search)
            assertEquals(listOf(amHofNorth, amHofPorz), helper.closed?.places)
            assertEquals(1, dismissed)
        }

    @Test fun `suggestions start at three letters and wait for a pause, near the map when nothing else is known`() = runTest(dispatcher) {
        val state = MutableStateFlow(PlannerState())
        val asked = mutableListOf<MapPoint?>()
        val service = object : FakeService() {
            override suspend fun search(query: String, near: MapPoint?): List<Place> {
                asked += near
                return search(query)
            }
        }
        val helper = PlaceSearch(state, { service }, this, {}) {}
        helper.mapCenter = end
        helper.suggest(PointSelection.DESTINATION, "Ba")
        assertNull(state.value.search)
        helper.suggest(PointSelection.DESTINATION, "Bah")
        helper.suggest(PointSelection.DESTINATION, "Bahn")
        assertTrue(state.value.search?.loading == true)
        advanceUntilIdle()
        assertEquals(listOf("Bahn"), service.searches)
        assertEquals(listOf<MapPoint?>(end), asked)
        assertEquals(3, state.value.search?.places?.size)
    }
}
