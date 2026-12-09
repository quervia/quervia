package de.quervia.app.planner

import de.quervia.app.data.MapPoint
import de.quervia.app.data.MemoryDestinationStore
import de.quervia.app.data.Place
import de.quervia.app.data.PlaceDetails
import de.quervia.app.data.PlanningException
import de.quervia.app.data.PlanningProblem
import de.quervia.app.data.Recovery
import de.quervia.app.place.placeLike
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
internal class PlannerSearchTest : PlannerTestBase() {
    @Test fun `ambiguous hits stay a choice and only the chosen destination is planned`() = runTest(dispatcher) {
        val service = FakeService()
        val model = PlannerViewModel(service)
        model.select(PointSelection.START)
        model.place(start)
        model.search(PointSelection.DESTINATION, "  Bonn Hauptbahnhof ")
        assertTrue(model.state.value.search!!.loading)
        advanceUntilIdle()
        assertEquals(listOf("Bonn Hauptbahnhof"), service.searches)
        assertEquals(listOf(station, platform, building), model.state.value.search!!.places)
        assertNull(model.state.value.destination)
        assertTrue(service.routes.isEmpty())
        model.choose(platform)
        assertNull(model.state.value.search)
        assertEquals(Endpoint(platform.point, "Gleis 1", detail = "Bahnsteig · Zentrum, Bonn"), model.state.value.destination)
        advanceUntilIdle()
        assertEquals(listOf(start to platform.point), service.routes)
        assertNotNull(model.state.value.route)
    }

    @Test fun `a destination hit is planned at once and its place view opens from the planning and returns to it`() = runTest(dispatcher) {
        val service = FakeService()
        val model = PlannerViewModel(service)
        model.select(PointSelection.START)
        model.place(start)
        advanceUntilIdle()
        model.search(PointSelection.DESTINATION, "Bonn Hbf")
        advanceUntilIdle()
        model.choose(platform)
        assertNull(model.state.value.placeView)
        assertNull(model.state.value.search)
        assertEquals(Endpoint(platform.point, "Gleis 1", detail = "Bahnsteig · Zentrum, Bonn"), model.state.value.destination)
        advanceUntilIdle()
        assertEquals(listOf(start to platform.point), service.routes)
        // "Ort ansehen" shows the hit as it was chosen, without asking again; back and the button return to the planning.
        model.showDestinationPlace()
        assertEquals(PlaceView(platform, PointSelection.DESTINATION, tapped = true, planned = true), model.state.value.placeView)
        model.closePlace()
        assertNull(model.state.value.placeView)
        model.showDestinationPlace()
        model.usePlace()
        advanceUntilIdle()
        assertNull(model.state.value.placeView)
        assertEquals(platform.point, model.state.value.destination!!.point)
        assertEquals(listOf(start to platform.point), service.routes)
        // A new search closes nothing it should not; a tap on the bare map replaces the destination.
        model.search(PointSelection.DESTINATION, "Am Hof")
        advanceUntilIdle()
        assertNull(model.state.value.placeView)
        model.place(end)
        advanceUntilIdle()
        assertNull(model.state.value.placeView)
        assertEquals(Endpoint(end), model.state.value.destination)
        // A point on the map has no place view.
        model.showDestinationPlace()
        assertNull(model.state.value.placeView)
    }

    @Test fun `the place view of a saved destination starts with what was saved and asks the search for the rest`() = runTest(dispatcher) {
        val bakery =
            Place(
                "Bäckerei",
                "Ehrenfeld, Köln",
                "Bäckerei",
                end,
                details = PlaceDetails(openingHours = "Mo-Sa 06:00-18:00", phone = "+49 221 1")
            )
        val asked = mutableListOf<String>()
        val model = PlannerViewModel(object : FakeService() {
            override suspend fun place(name: String, point: MapPoint): Place? {
                asked += name
                delay(10)
                return bakery
            }
        })
        val saved = Endpoint(end, "Bäckerei", hours = "Mo-Sa 06:00-18:00", detail = "Bäckerei · Ehrenfeld, Köln")
        model.select(PointSelection.START)
        model.place(start)
        model.chooseSaved(saved)
        advanceUntilIdle()
        model.showDestinationPlace()
        assertEquals(
            PlaceView(
                Place("Bäckerei", null, "Bäckerei · Ehrenfeld, Köln", end, details = PlaceDetails(openingHours = "Mo-Sa 06:00-18:00")),
                PointSelection.DESTINATION,
                loading = true,
                tapped = true,
                planned = true
            ),
            model.state.value.placeView
        )
        advanceUntilIdle()
        assertEquals(PlaceView(bakery, PointSelection.DESTINATION, tapped = true, planned = true), model.state.value.placeView)
        assertEquals(listOf("Bäckerei"), asked)
        // Found once, it is not asked again.
        model.closePlace()
        model.showDestinationPlace()
        advanceUntilIdle()
        assertEquals(listOf("Bäckerei"), asked)
        assertEquals(bakery, model.state.value.placeView!!.place)
    }

    @Test fun `only a destination with something to see is a place`() {
        assertTrue(Endpoint(end, "Bäckerei", detail = "Bäckerei · Köln").placeLike)
        assertTrue(Endpoint(end, "Kiosk", hours = "24/7").placeLike)
        assertTrue(Endpoint(end, "Bonn Hbf", station = true, detail = "Bahnhof · Bonn").placeLike)
        assertFalse(Endpoint(end, "Am Hof 1", detail = "Adresse · Porz, Köln").placeLike)
        assertFalse(Endpoint(end, "Ringstraße", detail = "Straße · Köln").placeLike)
        assertFalse(Endpoint(end, "Köln", detail = "Stadt").placeLike)
        assertFalse(Endpoint(end).placeLike)
        assertFalse(Endpoint(end, "Mein Standort").placeLike)
        assertFalse(Endpoint(end, "Neumarkt").placeLike)
    }

    @Test fun `opening hours of a chosen place go with the destination into the recents`() = runTest(dispatcher) {
        val bakery =
            Place(
                "Bäckerei",
                "Ehrenfeld, Köln",
                "Bäckerei",
                end,
                details = PlaceDetails(openingHours = "Mo-Sa 06:00-18:00", phone = "+49 221 1")
            )
        val store = MemoryDestinationStore()
        val model = PlannerViewModel(
            object : FakeService() {
                override suspend fun search(query: String) = listOf(bakery)
            },
            stores = PlannerStores(destinations = store)
        )
        model.search(PointSelection.DESTINATION, "Bäckerei")
        advanceUntilIdle()
        model.choose(bakery)
        advanceUntilIdle()
        assertEquals(
            Endpoint(end, "Bäckerei", hours = "Mo-Sa 06:00-18:00", detail = "Bäckerei · Ehrenfeld, Köln"),
            model.state.value.destination
        )
        assertEquals(
            listOf(Endpoint(end, "Bäckerei", hours = "Mo-Sa 06:00-18:00", detail = "Bäckerei · Ehrenfeld, Köln")),
            store.load().recents
        )
    }

    @Test fun `back from a place tapped on the map returns to the hits shown or closed before, but not to a search cleared or used`() =
        runTest(dispatcher) {
            val dom = Place("Kölner Dom", "Altstadt-Nord, Köln", "Kirche", MapPoint(50.9413, 6.9583))
            val model = PlannerViewModel(object : FakeService() {
                override suspend fun search(query: String) = listOf(dom)
                override suspend fun place(name: String, point: MapPoint): Place? = null
            })
            // Hits closed by back, then a tap on the map: back from the place shows the hits again.
            model.search(PointSelection.DESTINATION, "Dom")
            advanceUntilIdle()
            val hits = model.state.value.search!!
            model.dismissSearch()
            assertNull(model.state.value.search)
            model.showMapPlace("Kölner Dom", dom.point)
            advanceUntilIdle()
            assertNull(model.state.value.search)
            model.closePlace()
            assertNull(model.state.value.placeView)
            assertEquals(hits, model.state.value.search)
            // Closed by back, then closed once more while only the saved destinations show (field still "Dom"): the hits stay.
            model.dismissSearch()
            model.select(PointSelection.DESTINATION)
            model.dismissSearch()
            model.showMapPlace("Kölner Dom", dom.point)
            advanceUntilIdle()
            model.closePlace()
            assertEquals(hits, model.state.value.search)
            // Hits still shown when the map is tapped: the same.
            model.showMapPlace("Kölner Dom", dom.point)
            advanceUntilIdle()
            model.closePlace()
            assertEquals(hits, model.state.value.search)
            // The field emptied below two letters: nothing to return to.
            model.suggest(PointSelection.DESTINATION, "D")
            assertNull(model.state.value.search)
            model.showMapPlace("Kölner Dom", dom.point)
            advanceUntilIdle()
            model.closePlace()
            assertNull(model.state.value.search)
            // A hit chosen: the search is used, back from a later place leads to the map.
            model.search(PointSelection.DESTINATION, "Dom")
            advanceUntilIdle()
            model.choose(dom)
            advanceUntilIdle()
            model.showMapPlace("Kölner Dom", dom.point)
            advanceUntilIdle()
            model.closePlace()
            assertNull(model.state.value.search)
        }

    // What is open and what back does, formerly five BackHandlers in the screen and only testable on a device.

    @Test fun `a place tapped on the map is looked up, a late answer for an earlier tap is dropped and the button uses the selection`() =
        runTest(dispatcher) {
            val cafe =
                Place(
                    "Café Reichard",
                    "Altstadt-Nord, Köln",
                    "Café",
                    MapPoint(50.9381, 6.9593),
                    details = PlaceDetails(openingHours = "24/7")
                )
            val asked = mutableListOf<Pair<String, MapPoint>>()
            val service = object : FakeService() {
                override suspend fun place(name: String, point: MapPoint): Place? {
                    asked += name to point
                    delay(if (name == "Dom") 1_000 else 10)
                    return if (name == "Dom") station else cafe
                }
            }
            val model = PlannerViewModel(service)
            model.showMapPlace("Dom", MapPoint(50.9413, 6.9583))
            assertEquals(
                PlaceView(Place("Dom", null, null, MapPoint(50.9413, 6.9583)), PointSelection.DESTINATION, loading = true, tapped = true),
                model.state.value.placeView
            )
            runCurrent()
            model.showMapPlace("Café Reichard", MapPoint(50.93812, 6.95934))
            advanceUntilIdle()
            assertEquals(listOf("Dom", "Café Reichard"), asked.map { it.first })
            assertEquals(PlaceView(cafe, PointSelection.DESTINATION, tapped = true), model.state.value.placeView)
            // Not found or failed: the view keeps the name from the map.
            val quiet = PlannerViewModel(object : FakeService() {
                override suspend fun place(name: String, point: MapPoint): Place? = throw PlanningException("aus")
            })
            quiet.showMapPlace("Kiosk", end)
            advanceUntilIdle()
            assertEquals(PlaceView(Place("Kiosk", null, null, end), PointSelection.DESTINATION, tapped = true), quiet.state.value.placeView)
            // While the start is being chosen, the place becomes the start.
            model.closePlace()
            model.select(PointSelection.START)
            model.showMapPlace("Café Reichard", MapPoint(50.93812, 6.95934))
            advanceUntilIdle()
            assertEquals(PointSelection.START, model.state.value.placeView!!.target)
            model.usePlace()
            advanceUntilIdle()
            assertEquals(cafe.endpoint(), model.state.value.start)
            assertNull(model.state.value.destination)
            assertNull(model.state.value.placeView)
        }

    @Test fun `a chosen hit replaces only its own endpoint`() = runTest(dispatcher) {
        val service = FakeService()
        val model = PlannerViewModel(service)
        model.search(PointSelection.DESTINATION, "Bonn Hbf")
        advanceUntilIdle()
        model.choose(station)
        assertEquals(PointSelection.START, model.state.value.selection)
        model.search(PointSelection.START, "Am Hof 1")
        advanceUntilIdle()
        model.choose(amHofPorz)
        advanceUntilIdle()
        assertEquals(amHofPorz.point to station.point, service.routes.last())
        model.search(PointSelection.DESTINATION, "Bonn Hbf")
        advanceUntilIdle()
        model.choose(building)
        advanceUntilIdle()
        assertEquals(Endpoint(amHofPorz.point, "Am Hof 1", detail = "Adresse · Porz, Köln"), model.state.value.start)
        assertEquals(amHofPorz.point to building.point, service.routes.last())
    }

    @Test fun `late search answer cannot overwrite a newer search or a map choice`() = runTest(dispatcher) {
        val model = PlannerViewModel(object : FakeService() {
            override suspend fun search(query: String): List<Place> {
                withContext(NonCancellable) { delay(if (query == "Bonn") 1000 else 1) }
                return super.search(query)
            }
        })
        model.search(PointSelection.START, "Bonn")
        runCurrent()
        model.search(PointSelection.START, "Am Hof")
        advanceUntilIdle()
        assertEquals(listOf(amHofNorth, amHofPorz), model.state.value.search!!.places)
        model.search(PointSelection.START, "Bonn")
        runCurrent()
        model.select(PointSelection.START)
        model.place(start)
        advanceUntilIdle()
        assertNull(model.state.value.search)
        assertEquals(Endpoint(start), model.state.value.start)
    }

    @Test fun `search failure keeps the query and a retry shows the hits`() = runTest(dispatcher) {
        var failed = true
        val model = PlannerViewModel(object : FakeService() {
            override suspend fun search(query: String): List<Place> {
                if (failed) throw PlanningException("Suche nicht erreichbar", Recovery.RETRY)
                return super.search(query)
            }
        })
        model.search(PointSelection.DESTINATION, "Bonn Hauptbahnhof")
        advanceUntilIdle()
        assertEquals(
            SearchState(PointSelection.DESTINATION, "Bonn Hauptbahnhof", error = PlanningProblem("Suche nicht erreichbar", Recovery.RETRY)),
            model.state.value.search
        )
        failed = false
        model.retrySearch()
        advanceUntilIdle()
        assertEquals(listOf(station, platform, building), model.state.value.search!!.places)
        model.dismissSearch()
        assertNull(model.state.value.search)
    }

    @Test fun `typing asks once per pause, keeps the last hits meanwhile and prefers places near the start or the map`() = runTest(
        dispatcher
    ) {
        val asked = mutableListOf<Pair<String, MapPoint?>>()
        val model = PlannerViewModel(object : FakeService() {
            override suspend fun search(query: String, near: MapPoint?): List<Place> {
                asked += query to near
                return search(query)
            }
        })
        model.mapMoved(MapPoint(50.73, 7.10))
        model.suggest(PointSelection.DESTINATION, "Bo")
        assertNull(model.state.value.search)
        for (typed in listOf("Bon", "Bonn", "Bonn H")) {
            model.suggest(PointSelection.DESTINATION, typed)
            advanceTimeBy(100)
        }
        assertTrue(asked.isEmpty())
        advanceUntilIdle()
        assertEquals(listOf("Bonn H" to MapPoint(50.73, 7.10)), asked)
        assertEquals(listOf(station, platform, building), model.state.value.search!!.places)

        model.suggest(PointSelection.DESTINATION, "Bonn Hb")
        runCurrent()
        assertEquals(
            SearchState(PointSelection.DESTINATION, "Bonn Hb", loading = true, places = listOf(station, platform, building)),
            model.state.value.search
        )
        model.search(PointSelection.DESTINATION, "Bonn Hb")
        advanceUntilIdle()
        assertEquals(2, asked.size)

        model.suggest(PointSelection.DESTINATION, "Bo")
        assertNull(model.state.value.search)

        model.select(PointSelection.START)
        model.place(start)
        model.suggest(PointSelection.DESTINATION, "Am Hof")
        advanceUntilIdle()
        assertEquals("Am Hof" to start, asked.last())
    }

    @Test fun `a navigation request from another app plans its point or searches its place as the destination`() = runTest(dispatcher) {
        val service = FakeService()
        val model = PlannerViewModel(service)
        model.select(PointSelection.START)
        model.place(start)
        advanceUntilIdle()
        model.openRequest(NavigationRequest.Search("Bonn Hauptbahnhof"))
        assertTrue("the search opens over the screen", model.state.value.searchOpen)
        assertEquals(PointSelection.DESTINATION, model.state.value.search!!.target)
        assertEquals("Bonn Hauptbahnhof", model.state.value.search!!.query)
        advanceUntilIdle()
        assertEquals(listOf("Bonn Hauptbahnhof"), service.searches)
        assertEquals(listOf(station, platform, building), model.state.value.search!!.places)

        model.openRequest(NavigationRequest.Point(Endpoint(end, "Ziel")))
        assertNull(model.state.value.search)
        assertFalse(model.state.value.searchOpen)
        assertEquals(Endpoint(end, "Ziel"), model.state.value.destination)
    }
}
