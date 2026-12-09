package de.quervia.app.planner

import de.quervia.app.data.MapPoint
import de.quervia.app.data.Place
import de.quervia.app.data.PlanningException
import de.quervia.app.transit.Departure
import de.quervia.app.transit.NearStop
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

    @Test fun `a hit's place view asks once for its nearest stop, which opens as a stop and returns to the place`() = runTest(dispatcher) {
        val near = NearStop("Bonn Hbf", station.point, 120, listOf(line))
        val asked = mutableListOf<String>()
        val service = object : FakeService() {
            override suspend fun place(name: String, point: MapPoint): Place {
                asked += name
                return building.copy(details = null, nearStop = near)
            }
        }
        val state = MutableStateFlow(PlannerState(destination = building.endpoint()))
        val search = PlaceSearch(state, { service }, this, {}) {}
        val helper = PlaceLookup(state, { service }, this, search) { _, _ -> }
        helper.chosen = building
        helper.showDestinationPlace()
        assertFalse("what the hit brought shows at once", state.value.placeView!!.loading)
        advanceUntilIdle()
        val shown = state.value.placeView!!.place
        assertEquals(near, shown.nearStop)
        assertEquals("the rest stays as the hit brought it", building.kind, shown.kind)
        helper.close()
        helper.showDestinationPlace()
        advanceUntilIdle()
        assertEquals("asked once", listOf(building.name), asked)
        assertEquals(near, state.value.placeView!!.place.nearStop)

        helper.showNearStop(near)
        assertEquals("Bonn Hbf", state.value.placeView!!.place.name)
        assertTrue(state.value.placeView!!.board != null)
        helper.close()
        assertEquals(building.name, state.value.placeView!!.place.name)
    }

    @Test fun `a tapped place is asked again for its nearest stop only when its search failed`() = runTest(dispatcher) {
        var fails = true
        val asked = mutableListOf<String>()
        val service = object : FakeService() {
            override suspend fun place(name: String, point: MapPoint): Place {
                asked += name
                if (fails) throw PlanningException("offline")
                return building
            }
        }
        val state = MutableStateFlow(PlannerState())
        val search = PlaceSearch(state, { service }, this, {}) {}
        val helper = PlaceLookup(state, { service }, this, search) { _, endpoint ->
            state.value = state.value.copy(placeView = null, destination = endpoint)
        }
        // A stop stays one without an answer, so its planning still offers "Ort ansehen".
        helper.showMapPlace(building.name, building.point, stop = true)
        advanceUntilIdle()
        helper.usePlace()
        fails = false
        helper.showDestinationPlace()
        advanceUntilIdle()
        assertEquals("the failed tap's place is asked again", listOf(building.name, building.name), asked)

        helper.close()
        helper.showMapPlace(building.name, building.point)
        advanceUntilIdle()
        helper.usePlace()
        helper.showDestinationPlace()
        advanceUntilIdle()
        assertEquals("an answered tap is not asked again", 3, asked.size)
    }

    @Test fun `a failed quiet lookup is tried again on the next opening`() = runTest(dispatcher) {
        val near = NearStop("Bonn Hbf", station.point, 120, listOf(line))
        var fails = true
        val asked = mutableListOf<String>()
        val service = object : FakeService() {
            override suspend fun place(name: String, point: MapPoint): Place {
                asked += name
                if (fails) throw PlanningException("offline")
                return building.copy(nearStop = near)
            }
        }
        val state = MutableStateFlow(PlannerState(destination = building.endpoint()))
        val search = PlaceSearch(state, { service }, this, {}) {}
        val helper = PlaceLookup(state, { service }, this, search) { _, _ -> }
        helper.chosen = building
        helper.showDestinationPlace()
        advanceUntilIdle()
        assertNull(state.value.placeView!!.place.nearStop)
        helper.close()
        fails = false
        helper.showDestinationPlace()
        advanceUntilIdle()
        assertEquals(listOf(building.name, building.name), asked)
        assertEquals(near, state.value.placeView!!.place.nearStop)
    }
}
