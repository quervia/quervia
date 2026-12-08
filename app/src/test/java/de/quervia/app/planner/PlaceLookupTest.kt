package de.quervia.app.planner

import de.quervia.app.data.MapPoint
import de.quervia.app.data.Place
import de.quervia.app.data.PlanningException
import de.quervia.app.transit.Departure
import de.quervia.app.transit.StopDepartures
import de.quervia.app.transit.StopLine
import de.quervia.app.transit.StopRef
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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

    private val line = StopLine("16", "TRAM", null, null, null)
    private val board = StopDepartures(
        "Barbarossaplatz",
        "stop-1",
        live = true,
        departures = listOf(Departure(line, "Bonn", at(8, 10), at(8, 12), true, "2", false, "t1", "stop-1")),
        lines = listOf(line)
    )

    private inner class BoardService(var fail: Boolean = false) : FakeService() {
        val asked = mutableListOf<StopRef>()

        // The search finds the square the stop is named after.
        override suspend fun place(name: String, point: MapPoint): Place? = Place(name, "Köln", "Platz", point)

        override suspend fun departures(stop: StopRef, limit: Int, time: java.time.ZonedDateTime?): StopDepartures {
            asked += stop
            if (fail) throw PlanningException("weg")
            return board
        }
    }

    @Test fun `a stop tapped on the map asks for its departures by name and point, and stays a stop`() = runTest(dispatcher) {
        val state = MutableStateFlow(PlannerState())
        val service = BoardService()
        val search = PlaceSearch(state, { service }, this, {}) {}
        val helper = PlaceLookup(state, { service }, this, search) { _, _ -> }
        helper.showMapPlace("Barbarossaplatz", end, stop = true)
        assertEquals("Haltestelle", state.value.placeView?.place?.kind)
        assertEquals(StopBoard.Loading, state.value.placeView?.board)
        helper.loadDepartures()
        advanceUntilIdle()
        assertEquals(listOf(StopRef.Named("Barbarossaplatz", end)), service.asked)
        assertEquals(StopBoard.Shown(board), state.value.placeView?.board)
        assertEquals("Haltestelle", state.value.placeView?.place?.kind)
        assertEquals("Köln", state.value.placeView?.place?.locality)
    }

    @Test fun `a failed reload keeps the stop's lines, and other places never ask for departures`() = runTest(dispatcher) {
        val state = MutableStateFlow(PlannerState())
        val service = BoardService()
        val search = PlaceSearch(state, { service }, this, {}) {}
        val helper = PlaceLookup(state, { service }, this, search) { _, _ -> }
        helper.showMapPlace("Barbarossaplatz", end, stop = true)
        helper.loadDepartures()
        advanceUntilIdle()
        service.fail = true
        helper.loadDepartures()
        advanceUntilIdle()
        assertEquals(StopBoard.Failed(listOf(line)), state.value.placeView?.board)
        helper.showMapPlace("Dom", station.point)
        helper.loadDepartures()
        advanceUntilIdle()
        assertNull(state.value.placeView?.board)
        assertEquals(2, service.asked.size)
    }

    @Test fun `a stop keeps the point it was tapped at, where the search knows it a platform away`() = runTest(dispatcher) {
        val state = MutableStateFlow(PlannerState())
        val shifted = MapPoint(end.latitude + 0.0004, end.longitude)
        val service = object : FakeService() {
            override suspend fun place(name: String, point: MapPoint) = Place(name, null, "Straßenbahnhaltestelle", shifted)
        }
        val search = PlaceSearch(state, { service }, this, {}) {}
        val helper = PlaceLookup(state, { service }, this, search) { _, _ -> }
        helper.showMapPlace("Barbarossaplatz", end, stop = true)
        advanceUntilIdle()
        assertEquals(end, state.value.placeView?.place?.point)
        assertEquals("Haltestelle", state.value.placeView?.place?.kind)
    }

    @Test fun `the departures of a stop tapped first do not land on the stop tapped after it`() = runTest(dispatcher) {
        val state = MutableStateFlow(PlannerState())
        val other = MapPoint(50.95, 6.97)
        val service = object : FakeService() {
            override suspend fun place(name: String, point: MapPoint): Place? = null

            override suspend fun departures(stop: StopRef, limit: Int, time: java.time.ZonedDateTime?): StopDepartures {
                if ((stop as StopRef.Named).name == "Barbarossaplatz") delay(1_000)
                return board.copy(name = stop.name)
            }
        }
        val search = PlaceSearch(state, { service }, this, {}) {}
        val helper = PlaceLookup(state, { service }, this, search) { _, _ -> }
        helper.showMapPlace("Barbarossaplatz", end, stop = true)
        helper.loadDepartures()
        helper.showMapPlace("Ebertplatz", other, stop = true)
        helper.loadDepartures()
        advanceUntilIdle()
        assertEquals("Ebertplatz", state.value.placeView?.place?.name)
        assertEquals("Ebertplatz", (state.value.placeView?.board as StopBoard.Shown).departures.name)
    }

    @Test fun `an answer for a stop closed meanwhile is dropped`() = runTest(dispatcher) {
        val state = MutableStateFlow(PlannerState())
        val service = BoardService()
        val search = PlaceSearch(state, { service }, this, {}) {}
        val helper = PlaceLookup(state, { service }, this, search) { _, _ -> }
        helper.showMapPlace("Barbarossaplatz", end, stop = true)
        helper.loadDepartures()
        helper.close()
        advanceUntilIdle()
        assertNull(state.value.placeView)
        assertTrue(service.asked.size <= 1)
    }
}
