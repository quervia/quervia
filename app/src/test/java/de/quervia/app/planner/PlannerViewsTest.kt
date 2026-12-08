package de.quervia.app.planner

import de.quervia.app.data.LocationAccess
import de.quervia.app.data.LocationOutcome
import de.quervia.app.data.MapPoint
import de.quervia.app.data.MemoryDestinationStore
import de.quervia.app.data.Place
import de.quervia.app.data.SavedDestinations
import de.quervia.app.data.SharedRoute
import de.quervia.app.data.isOwnPosition
import de.quervia.app.transit.TravelMode
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
internal class PlannerViewsTest : PlannerTestBase() {
    private val domPlace = Place("Kölner Dom", "Altstadt-Nord, Köln", "Kirche", MapPoint(50.9413, 6.9583))

    private val domService = object : FakeService() {
        override suspend fun search(query: String) = listOf(domPlace)
        override suspend fun place(name: String, point: MapPoint): Place? = null
    }

    private fun modelWithFavorite() = PlannerViewModel(
        domService,
        PlannerStores(MemoryDestinationStore(SavedDestinations(favorites = listOf(Endpoint(end, "Bonn Hbf", station = true)))))
    )

    @Test fun `the page about Quervia closes first and a route from a link closes it`() = runTest(dispatcher) {
        val model = modelWithFavorite()
        model.openSearch(PointSelection.DESTINATION)
        model.openAbout()
        assertEquals(PlannerBack.CLOSE_ABOUT, model.state.value.back)
        assertTrue(model.back())
        assertFalse(model.state.value.aboutOpen)
        assertEquals("the search it was opened from is still there", PlannerView.SEARCH, model.state.value.view)

        model.openAbout()
        model.openShared(SharedRoute(null, Endpoint(end, "Bonn Hbf"), TravelMode.BICYCLE))
        assertFalse("the planned route is not hidden behind the page", model.state.value.aboutOpen)
    }

    @Test fun `back closes hits, saved destinations and a place in turn and leaves the app only from the start screen`() = runTest(
        dispatcher
    ) {
        val model = modelWithFavorite()
        fun view() = model.state.value.view
        assertEquals(PlannerView.START, view())
        assertEquals(PlannerBar.SEARCH, model.state.value.bar)
        assertTrue(model.state.value.savedRowShown)
        assertFalse(model.state.value.modeSwitchShown)
        assertNull(model.state.value.back)
        assertFalse("back leaves the app from the bare start screen", model.back())

        // Typed, the suggestions are open: back closes them, never the app.
        model.openSearch(PointSelection.DESTINATION)
        model.suggest(PointSelection.DESTINATION, "Dom")
        advanceUntilIdle()
        assertEquals(PlannerView.SEARCH, view())
        assertEquals(PlannerBar.SEARCH, model.state.value.bar)
        assertFalse(model.state.value.savedRowShown)
        assertTrue(model.back())
        assertEquals(PlannerView.START, view())
        assertNull(model.state.value.search)

        // The field opens the search with the saved destinations; back returns to the map.
        model.openSearch(PointSelection.DESTINATION)
        assertEquals(PlannerView.SEARCH, view())
        assertNull(model.state.value.search)
        assertTrue(model.back())
        assertEquals(PlannerView.START, view())

        // A place tapped on the map after the hits were closed: back returns to the hits, back once more to the map.
        model.showMapPlace("Kölner Dom", domPlace.point)
        advanceUntilIdle()
        assertEquals(PlannerView.PLACE, view())
        assertFalse(model.state.value.modeSwitchShown)
        assertEquals(PlannerBack.CLOSE_PLACE, model.state.value.back)
        assertTrue(model.back())
        assertEquals(PlannerView.SEARCH, view())
        assertEquals(listOf(domPlace), model.state.value.search!!.places)
        assertTrue(model.back())
        assertEquals(PlannerView.START, view())
        assertFalse(model.back())
    }

    @Test fun `with a destination, back from the hits for the start keeps it and the next back closes the planning`() = runTest(
        dispatcher
    ) {
        val model = modelWithFavorite()
        fun view() = model.state.value.view
        // Starts where the first half ends: hits closed by back, reopened from a tapped place and closed again.
        model.search(PointSelection.DESTINATION, "Dom")
        advanceUntilIdle()
        assertTrue(model.back())
        model.showMapPlace("Kölner Dom", domPlace.point)
        advanceUntilIdle()
        assertTrue(model.back())
        assertTrue(model.back())
        assertEquals(PlannerView.START, view())

        model.search(PointSelection.DESTINATION, "Dom")
        advanceUntilIdle()
        model.choose(domPlace)
        assertEquals(PlannerView.CHOOSING, view())
        assertEquals(PlannerBar.FIELDS, model.state.value.bar)
        assertTrue(model.state.value.chipsShown)
        assertTrue(model.state.value.modeSwitchShown)
        model.openSearch(PointSelection.START)
        model.search(PointSelection.START, "Dom")
        advanceUntilIdle()
        assertEquals(PlannerView.SEARCH, view())
        assertEquals(PlannerBar.FIELDS, model.state.value.bar)
        assertFalse(model.state.value.chipsShown)
        assertFalse("the search covers the switch, also with a destination", model.state.value.modeSwitchShown)
        assertTrue(model.back())
        assertEquals(PlannerView.CHOOSING, view())
        assertEquals(domPlace.point, model.state.value.destination!!.point)
        assertNull(model.state.value.start)
        assertTrue(domService.routes.isEmpty())
        assertEquals(PlannerBack.CLOSE_ROUTE, model.state.value.back)
        assertTrue(model.back())
        assertEquals(PlannerView.START, view())
        assertNull(model.state.value.destination)
        assertFalse(model.back())
    }

    @Test fun `the header opens start and destination as fields, back returns to it and a new start or a swap closes them`() =
        runTest(dispatcher) {
            val service = FakeService()
            val model = PlannerViewModel(service)
            model.select(PointSelection.START)
            model.place(start)
            model.place(end)
            advanceUntilIdle()
            assertEquals(PlannerView.ROUTE, model.state.value.view)
            assertTrue(model.state.value.modeSwitchShown)
            assertEquals(PlannerBar.HEADER, model.state.value.bar)
            assertFalse(model.state.value.chipsShown)
            val asked = service.routes.size

            // The route stays below the fields while they are open.
            model.edit()
            assertEquals(PlannerView.ROUTE, model.state.value.view)
            assertEquals(PlannerBar.FIELDS, model.state.value.bar)
            assertEquals(PlannerBack.STOP_EDITING, model.state.value.back)
            assertTrue(model.back())
            assertEquals(PlannerBar.HEADER, model.state.value.bar)
            assertEquals(Endpoint(start), model.state.value.start)
            assertEquals(Endpoint(end), model.state.value.destination)
            assertNotNull(model.state.value.route)

            // From the fields, back first closes the search, then returns to the header.
            model.edit()
            model.openSearch(PointSelection.START)
            assertEquals(PlannerView.SEARCH, model.state.value.view)
            assertTrue(model.back())
            assertEquals(PlannerView.ROUTE, model.state.value.view)
            assertEquals(PlannerBar.FIELDS, model.state.value.bar)
            assertTrue(model.back())
            assertEquals(PlannerView.ROUTE, model.state.value.view)
            assertEquals(PlannerBar.HEADER, model.state.value.bar)
            assertEquals(asked, service.routes.size)

            // A new start closes the fields: the planning answers at once below the header.
            model.edit()
            model.openSearch(PointSelection.START)
            model.search(PointSelection.START, "Am Hof")
            advanceUntilIdle()
            model.choose(amHofNorth)
            assertEquals(PlannerView.ROUTE, model.state.value.view)
            assertEquals(amHofNorth.point, model.state.value.start!!.point)
            advanceUntilIdle()
            assertEquals(amHofNorth.point to end, service.routes.last())

            model.edit()
            model.swapEndpoints()
            assertEquals(PlannerBar.HEADER, model.state.value.bar)
            assertEquals(end, model.state.value.start!!.point)

            // Without both points there is no header to return to.
            model.reset()
            model.edit()
            assertFalse(model.state.value.editing)
        }

    @Test fun `changing a whole route keeps its answer below the fields and offers the own position only where it is not the start`() =
        runTest(dispatcher) {
            // Bicycle from the own position: the fields open over the route, not over a hint to choose a destination.
            val location = FakeLocation(LocationOutcome.Fix(start, 5f, false), access = LocationAccess.NONE)
            val model = PlannerViewModel(TransitService(listOf(direct, withTransfer)), location = location) { morning }
            model.chooseSaved(Endpoint(end, "Bäckerei", detail = "Bäckerei · Köln"))
            assertTrue(model.state.value.locationChipShown)
            assertEquals(setOf(Grant.LOCATION), model.request(LocationAction.Start))
            location.access = LocationAccess.PRECISE
            model.answered()
            advanceUntilIdle()
            assertTrue(model.state.value.start!!.isOwnPosition)
            assertNotNull(model.state.value.route)
            model.edit()
            assertEquals(PlannerView.ROUTE, model.state.value.view)
            assertEquals(PlannerBar.FIELDS, model.state.value.bar)
            assertNotNull(model.state.value.route)
            assertFalse(model.state.value.locationChipShown)
            assertFalse(model.state.value.savedChipsShown)
            assertFalse(model.state.value.chipsShown)
            // The place of the destination belongs to the header, which the fields replace.
            assertFalse(model.state.value.placeLineShown)

            // Bus and train: the list stays, with the own position offered for a start that is not it.
            model.stopEditing()
            model.selectMode(TravelMode.TRANSIT)
            model.select(PointSelection.START)
            model.place(amHofNorth.point)
            advanceUntilIdle()
            assertEquals(PlannerView.CONNECTIONS, model.state.value.view)
            model.edit()
            assertEquals(PlannerView.CONNECTIONS, model.state.value.view)
            assertEquals(PlannerBar.FIELDS, model.state.value.bar)
            assertTrue(model.state.value.listShown)
            assertTrue(model.state.value.locationChipShown)
            assertTrue(model.state.value.chipsShown)
            assertTrue(model.state.value.modeSwitchShown)

            // A connection tapped below the fields opens the trip; back from it finds the header, not the fields.
            model.toggleConnection(0)
            assertEquals(PlannerView.TRIP, model.state.value.view)
            assertFalse(model.state.value.modeSwitchShown)
            assertTrue(model.back())
            assertEquals(PlannerView.CONNECTIONS, model.state.value.view)
            assertEquals(PlannerBar.HEADER, model.state.value.bar)

            // While a point is missing, the panel still asks for it.
            model.reset()
            model.chooseSaved(Endpoint(end, "Bäckerei"))
            assertEquals(PlannerView.CHOOSING, model.state.value.view)
            assertEquals(PlannerBar.FIELDS, model.state.value.bar)
        }

    @Test fun `a new start or destination closes the open search, also one from the own position`() = runTest(dispatcher) {
        val location = FakeLocation(LocationOutcome.Fix(start, 5f, false), access = LocationAccess.NONE)
        val model = PlannerViewModel(FakeService(), location = location)
        model.openSearch(PointSelection.DESTINATION)
        model.chooseSaved(Endpoint(end, "Bäckerei"))
        assertFalse(model.state.value.searchOpen)
        assertEquals(PlannerView.CHOOSING, model.state.value.view)

        // The own position arrives while the search for the destination is open again: it becomes the start and closes the search.
        model.openSearch(PointSelection.DESTINATION)
        assertEquals(PlannerView.SEARCH, model.state.value.view)
        model.request(LocationAction.Start)
        location.access = LocationAccess.PRECISE
        model.answered()
        advanceUntilIdle()
        assertEquals(start, model.state.value.start!!.point)
        assertEquals(PlannerView.ROUTE, model.state.value.view)

        // "Mein Standort" from the search for the start closes it at once, before the fix is there.
        location.access = LocationAccess.NONE
        model.reset()
        model.chooseSaved(Endpoint(end, "Bäckerei"))
        model.openSearch(PointSelection.START)
        model.closeSearch(keep = false)
        assertEquals(PlannerView.CHOOSING, model.state.value.view)
    }

    @Test fun `bus and train show the list, a tapped connection the trip, and back returns from the trip to the list`() = runTest(
        dispatcher
    ) {
        val model = PlannerViewModel(TransitService(listOf(direct, withTransfer))) { morning }
        model.selectMode(TravelMode.TRANSIT)
        model.select(PointSelection.START)
        model.place(start)
        model.chooseSaved(Endpoint(end, "Bonn Hbf", station = true, detail = "Bahnhof · Bonn"))
        advanceUntilIdle()
        assertEquals(PlannerView.CONNECTIONS, model.state.value.view)
        assertTrue(model.state.value.listShown)
        assertTrue(model.state.value.placeLineShown)
        assertNull(model.state.value.trip)
        model.toggleConnection(1)
        assertEquals(PlannerView.TRIP, model.state.value.view)
        assertEquals(PlannerBar.TRIP, model.state.value.bar)
        assertEquals(withTransfer, model.state.value.trip)
        assertFalse(model.state.value.placeLineShown)
        assertTrue(model.back())
        assertEquals(PlannerView.CONNECTIONS, model.state.value.view)
        // The place view opened from the planning returns to it; back from the list closes the planning.
        model.showDestinationPlace()
        assertEquals(PlannerView.PLACE, model.state.value.view)
        assertEquals(PlannerBar.SEARCH, model.state.value.bar)
        assertFalse(model.state.value.listShown)
        assertTrue(model.back())
        assertEquals(PlannerView.CONNECTIONS, model.state.value.view)
        assertTrue(model.back())
        assertEquals(PlannerView.START, model.state.value.view)
    }
}
