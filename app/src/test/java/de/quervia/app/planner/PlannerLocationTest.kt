package de.quervia.app.planner

import de.quervia.app.data.LocationAccess
import de.quervia.app.data.LocationOutcome
import de.quervia.app.data.MapPoint
import de.quervia.app.data.Place
import de.quervia.app.data.label
import de.quervia.app.data.locationAccess
import de.quervia.app.guidance.NavigationSession
import de.quervia.app.transit.TravelMode
import de.quervia.app.transit.clock
import de.quervia.app.transit.label
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
internal class PlannerLocationTest : PlannerTestBase() {
    @Test fun `the own position is shown, centered on request and only asked for once nothing is known`() = runTest(dispatcher) {
        val here = LocationOutcome.Fix(MapPoint(50.9359, 6.9476), 12f, false)
        val location = FakeLocation(here)
        val model = PlannerViewModel(FakeService(), location = location)
        model.positionChanged(here)
        assertEquals(here, model.state.value.position)
        model.request(LocationAction.Center)
        advanceUntilIdle()
        assertEquals(Recenter(here.point, 1, walk = true), model.state.value.recenter)
        assertEquals(0, location.fixes)
        model.request(LocationAction.Center)
        advanceUntilIdle()
        assertEquals(2, model.state.value.recenter!!.id)

        model.positionChanged(LocationOutcome.Disabled)
        assertNull(model.state.value.position)
        model.request(LocationAction.Center)
        advanceUntilIdle()
        assertEquals(1, location.fixes)
        assertEquals(here, model.state.value.position)
        assertEquals(Recenter(here.point, 3, walk = true), model.state.value.recenter)
        // Once carried out the request is gone, so a recreated map does not jump back; a new one still counts on.
        model.recentered(2)
        assertEquals(Recenter(here.point, 3, walk = true), model.state.value.recenter)
        model.recentered(3)
        assertNull(model.state.value.recenter)
        model.request(LocationAction.Center)
        advanceUntilIdle()
        assertEquals(Recenter(here.point, 4, walk = true), model.state.value.recenter)

        val asked = mutableListOf<MapPoint?>()
        val searching = PlannerViewModel(object : FakeService() {
            override suspend fun search(query: String, near: MapPoint?): List<Place> {
                asked += near
                return emptyList()
            }
        })
        searching.mapMoved(MapPoint(50.73, 7.10))
        searching.positionChanged(here)
        searching.search(PointSelection.DESTINATION, "Neumarkt")
        advanceUntilIdle()
        assertEquals(listOf<MapPoint?>(here.point), asked)
    }

    @Test fun `without a grant or a fix centering says why and draws no position`() = runTest(dispatcher) {
        val location = FakeLocation(LocationOutcome.Disabled)
        val model = PlannerViewModel(FakeService(), location = location)
        model.request(LocationAction.Center)
        advanceUntilIdle()
        assertNull(model.state.value.position)
        assertNull(model.state.value.recenter)
        assertTrue(model.state.value.locationNotice!!.startsWith("Standort ist auf dem Gerät ausgeschaltet"))
        // Without a grant the dialog is asked for; refused, the map says why and nothing is read.
        location.access = LocationAccess.NONE
        assertEquals(setOf(Grant.LOCATION), model.request(LocationAction.Center))
        model.answered()
        advanceUntilIdle()
        assertEquals(1, location.fixes)
        assertTrue(model.state.value.locationNotice!!.startsWith("Standort nicht freigegeben"))
        assertEquals(PointSelection.DESTINATION, model.state.value.selection)
    }

    @Test fun `without a grant the map opens on the city the own service finds for the IP address, once`() = runTest(dispatcher) {
        val bonn = MapPoint(50.73, 7.1)
        val service = RoughService(bonn)
        val location = StartLocation(LocationAccess.NONE, MapPoint(1.0, 1.0))
        val model = PlannerViewModel(service, location = location)
        model.showWhereTheUserIs()
        advanceUntilIdle()
        assertEquals(Recenter(bonn, 1, 11.0, start = true), model.state.value.recenter)
        // DB-IP's data is used, so its source is named (CC BY 4.0).
        assertTrue(model.state.value.roughStart)
        // Without a grant the device is never asked, not even for its last position.
        assertTrue(location.asked.isEmpty())
        model.recentered(1)
        // A rotation calls it again; the first view is only shown once.
        model.showWhereTheUserIs()
        advanceUntilIdle()
        assertEquals(1, service.asked)
        assertNull(model.state.value.recenter)
        // Nothing known: the map stays where it is.
        val unknown = PlannerViewModel(RoughService(null), location = location)
        unknown.showWhereTheUserIs()
        advanceUntilIdle()
        assertNull(unknown.state.value.recenter)
    }

    @Test fun `with a grant the last known position comes at once and the first fix replaces it, the IP address is not asked`() =
        runTest(dispatcher) {
            val last = MapPoint(50.94, 6.96)
            val service = RoughService(MapPoint(50.73, 7.1))
            val location = StartLocation(LocationAccess.PRECISE, last)
            val model = PlannerViewModel(service, location = location)
            model.showWhereTheUserIs()
            advanceUntilIdle()
            assertEquals(Recenter(last, 1, 15.0, start = true, walk = true), model.state.value.recenter)
            assertEquals(listOf(24 * 60 * 60_000L), location.asked)
            assertEquals(0, service.asked)
            assertFalse(model.state.value.roughStart)
            val here = LocationOutcome.Fix(MapPoint(50.9359, 6.9476), 12f, false)
            model.positionChanged(here)
            assertEquals(Recenter(here.point, 2, 15.0, start = true, walk = true), model.state.value.recenter)
            // Only the first fix moves the map; later ones only move the dot.
            model.positionChanged(LocationOutcome.Fix(MapPoint(50.95, 6.95), 12f, false))
            assertEquals(2, model.state.value.recenter!!.id)
            // An approximate grant opens on the part of town, not on streets.
            val approximate = PlannerViewModel(RoughService(null), location = StartLocation(LocationAccess.APPROXIMATE, last))
            approximate.showWhereTheUserIs()
            assertEquals(13.0, approximate.state.value.recenter!!.zoom!!, 0.0)
            // Without a precise position there are no five minutes on foot to fit.
            assertFalse(approximate.state.value.recenter!!.walk)
        }

    @Test fun `with a grant but no position yet the city stands in until the first fix, which a late city answer never overrides`() =
        runTest(dispatcher) {
            val service = RoughService(MapPoint(50.73, 7.1), delayMs = 1_000)
            val model = PlannerViewModel(service, location = StartLocation(LocationAccess.PRECISE, null))
            model.showWhereTheUserIs()
            runCurrent()
            val here = LocationOutcome.Fix(MapPoint(50.9359, 6.9476), 2_000f, false)
            model.positionChanged(here)
            advanceUntilIdle()
            // A fix with a radius of kilometres is an area: the map shows the part of town.
            assertEquals(Recenter(here.point, 1, 13.0, start = true), model.state.value.recenter)

            val early = PlannerViewModel(RoughService(MapPoint(50.73, 7.1)), location = StartLocation(LocationAccess.PRECISE, null))
            early.showWhereTheUserIs()
            advanceUntilIdle()
            assertEquals(Recenter(MapPoint(50.73, 7.1), 1, 11.0, start = true), early.state.value.recenter)
            early.positionChanged(here)
            assertEquals(Recenter(here.point, 2, 13.0, start = true), early.state.value.recenter)
        }

    @Test fun `the first view never moves a map the user moved or something is planned or opened on`() = runTest(dispatcher) {
        val touched =
            PlannerViewModel(RoughService(MapPoint(50.73, 7.1), delayMs = 1_000), location = StartLocation(LocationAccess.PRECISE, null))
        touched.showWhereTheUserIs()
        runCurrent()
        touched.mapTouched()
        advanceUntilIdle()
        touched.positionChanged(LocationOutcome.Fix(MapPoint(50.9359, 6.9476), 12f, false))
        assertNull(touched.state.value.recenter)

        // A route from a link came first: its route is framed instead.
        val shared = PlannerViewModel(RoughService(MapPoint(50.73, 7.1)), location = StartLocation(LocationAccess.PRECISE, start))
        shared.place(end)
        shared.showWhereTheUserIs()
        advanceUntilIdle()
        assertNull(shared.state.value.recenter)

        val opened =
            PlannerViewModel(RoughService(MapPoint(50.73, 7.1), delayMs = 1_000), location = StartLocation(LocationAccess.NONE, null))
        opened.showWhereTheUserIs()
        runCurrent()
        opened.showMapPlace("Café Reichard", MapPoint(50.94, 6.96))
        advanceUntilIdle()
        assertNull(opened.state.value.recenter)
    }

    @Test fun `with location granted a destination takes the own position as start by itself, and it keeps the destination`() =
        runTest(dispatcher) {
            val service = FakeService()
            val location = FakeLocation(LocationOutcome.Fix(start, 14f, approximate = false))
            val model = PlannerViewModel(service, location = location)
            model.search(PointSelection.DESTINATION, "Bonn Hbf")
            advanceUntilIdle()
            assertEquals(0, location.fixes)
            model.choose(station)
            assertTrue(model.state.value.locating)
            advanceUntilIdle()
            assertEquals(Endpoint(start, "Mein Standort · Genauigkeit ca. 10\u00A0m"), model.state.value.start)
            assertEquals(Endpoint(station.point, "Bonn Hauptbahnhof", detail = "Bahnhof · Zentrum, Bonn"), model.state.value.destination)
            assertEquals(start to station.point, service.routes.last())
            assertFalse(model.state.value.locating)
            assertEquals(1, location.fixes)
            // A location start can always be replaced manually.
            model.select(PointSelection.START)
            model.place(end)
            advanceUntilIdle()
            assertEquals(Endpoint(end), model.state.value.start)
            assertEquals(end to station.point, service.routes.last())
            assertEquals(1, location.fixes)
        }

    // Location requests: what the permission dialog asks for and what happens after its answer, formerly three flags and three
    // copies of the same decision in MainActivity, each with its own test hook.

    @Test fun `the dialog asks only for what is missing, and its answer carries out what was asked`() = runTest(dispatcher) {
        val area = LocationOutcome.Fix(start, 1_200f, approximate = true)
        val location = FakeLocation(area, access = LocationAccess.NONE)
        var notifications = false
        val navigation = NavigationSession(CoroutineScope(dispatcher), clock = { 0L })
        val model =
            PlannerViewModel(
                FakeService(),
                navigation = navigation,
                location = location,
                permissions = Permissions(notificationsAllowed = {
                    notifications
                })
            )
        assertFalse(model.state.value.locationGranted)
        model.chooseSaved(Endpoint(end, "Bäckerei"))
        // No grant: a new destination does not ask by itself, and nothing is read.
        assertFalse(model.state.value.locating)

        // "Mein Standort als Start": only the location; granted approximately, the area becomes the start.
        assertEquals(setOf(Grant.LOCATION), model.request(LocationAction.Start))
        assertEquals(0, location.fixes)
        location.access = LocationAccess.APPROXIMATE
        model.answered()
        advanceUntilIdle()
        assertEquals(1, location.fixes)
        assertEquals(Endpoint(start, area.label()), model.state.value.start)
        assertTrue(model.state.value.locationGranted)
        assertNotNull(model.state.value.route)

        // "Begleiten" with the location granted but notifications off: only those are asked; refused, the guidance starts anyway.
        assertEquals(setOf(Grant.NOTIFICATIONS), model.request(LocationAction.Guide()))
        assertNull(model.state.value.navigation)
        model.answered()
        advanceUntilIdle()
        assertNotNull(model.state.value.navigation)
        model.stopNavigation()

        // Neither granted: both asked; the location refused, the planning says so and nothing starts.
        location.access = LocationAccess.NONE
        assertEquals(setOf(Grant.LOCATION, Grant.NOTIFICATIONS), model.request(LocationAction.Guide()))
        model.answered()
        advanceUntilIdle()
        assertNull(model.state.value.navigation)
        assertTrue(model.state.value.locationNotice!!.startsWith("Standort nicht freigegeben. Start suchen"))
        assertFalse(model.state.value.locationGranted)

        // The button that centers the map: refused, the map says why in its own words.
        assertEquals(setOf(Grant.LOCATION), model.request(LocationAction.Center))
        model.answered()
        assertTrue(model.state.value.locationNotice!!.startsWith("Standort nicht freigegeben. Die Karte zeigt ihn"))
        assertNull(model.state.value.recenter)

        // Everything granted: nothing to ask, carried out at once.
        location.access = LocationAccess.PRECISE
        notifications = true
        assertEquals(emptySet<Grant>(), model.request(LocationAction.Center))
        advanceUntilIdle()
        assertEquals(start, model.state.value.recenter!!.point)
        assertEquals(emptySet<Grant>(), model.request(LocationAction.Guide()))
        advanceUntilIdle()
        assertNotNull(model.state.value.navigation)
        model.stopNavigation()
    }

    @Test fun `a request waiting for the dialog outlives the process, and an answer without one takes the own position as start`() =
        runTest(dispatcher) {
            val here = LocationOutcome.Fix(start, 10f, approximate = false)
            val saved = androidx.lifecycle.SavedStateHandle()
            val location = FakeLocation(here, access = LocationAccess.NONE)
            val before = PlannerViewModel(FakeService(), location = location, permissions = Permissions(saved = saved))
            assertEquals(setOf(Grant.LOCATION), before.request(LocationAction.Center))
            // The process dies while the dialog is open; the new screen gets the answer.
            location.access = LocationAccess.PRECISE
            val after = PlannerViewModel(FakeService(), location = location, permissions = Permissions(saved = saved))
            after.answered()
            advanceUntilIdle()
            assertEquals(Recenter(start, 1, walk = true), after.state.value.recenter)
            assertNull(after.state.value.start)
            // Once answered it is gone: another answer is the most common ask, the own position as start.
            after.answered()
            advanceUntilIdle()
            assertEquals(Endpoint(start, here.label()), after.state.value.start)
        }

    @Test fun `the grant is read again when the app returns, and with it the own position is followed`() = runTest(dispatcher) {
        val here = LocationOutcome.Fix(start, 10f, approximate = false)
        val location = FakeLocation(here, access = LocationAccess.NONE)
        val model = PlannerViewModel(FakeService(), location = location)
        model.refreshAccess()
        assertFalse(model.state.value.locationGranted)
        // Granted in the system settings while the app was in the background.
        location.access = LocationAccess.PRECISE
        model.refreshAccess()
        assertTrue(model.state.value.locationGranted)
        model.followPosition()
        assertEquals(here, model.state.value.position)
        // Now a new destination takes the own position as start by itself.
        model.chooseSaved(Endpoint(end, "Bäckerei"))
        assertTrue(model.state.value.locating)
        advanceUntilIdle()
        assertEquals(start, model.state.value.start!!.point)
    }

    @Test fun `a position known at once plans the route once, also where the main thread runs the request right away`() = runTest(
        dispatcher
    ) {
        // On the device the model's scope starts work at once (Dispatchers.Main.immediate): the fix arrives inside the choice of the
        // destination. Planning twice there showed a second set of connections before the guidance (device run).
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        val service = TransitService(listOf(direct))
        val model = PlannerViewModel(service, location = FakeLocation(LocationOutcome.Fix(start, 10f, approximate = false))) { morning }
        model.selectMode(TravelMode.TRANSIT)
        model.chooseSaved(Endpoint(end, "Bäckerei"))
        advanceUntilIdle()
        assertEquals(start, model.state.value.start!!.point)
        assertEquals(1, service.departures.size)
        assertEquals(listOf(direct), model.state.value.connections)
    }

    @Test fun `denied, disabled or missing location leaves a manual alternative`() = runTest(dispatcher) {
        val service = FakeService()
        val location = FakeLocation(LocationOutcome.Disabled, access = LocationAccess.NONE)
        val model = PlannerViewModel(service, location = location)
        assertEquals(setOf(Grant.LOCATION), model.request(LocationAction.Start))
        model.answered()
        assertTrue(model.state.value.locationNotice!!.contains("nicht freigegeben"))
        assertEquals(0, location.fixes)
        assertEquals(PointSelection.START, model.state.value.selection)
        assertNull(model.state.value.start)
        model.place(start)
        model.place(end)
        advanceUntilIdle()
        assertNull(model.state.value.locationNotice)
        assertEquals(start to end, service.routes.single())

        location.access = LocationAccess.PRECISE
        model.request(LocationAction.Start)
        advanceUntilIdle()
        assertTrue(model.state.value.locationNotice!!.contains("ausgeschaltet"))
        assertEquals(Endpoint(start), model.state.value.start)
        assertNotNull(model.state.value.route)
        location.outcome = LocationOutcome.NoFix
        model.request(LocationAction.Start)
        advanceUntilIdle()
        assertTrue(model.state.value.locationNotice!!.contains("nicht ermittelbar"))
        assertFalse(model.state.value.locating)
        // With a start already set, a failed location request does not redirect the next map tap.
        assertEquals(PointSelection.DESTINATION, model.state.value.selection)
        model.dismissLocationNotice()
        assertNull(model.state.value.locationNotice)
        assertEquals(1, service.routes.size)
    }

    @Test fun `late location fix cannot overwrite a manual start`() = runTest(dispatcher) {
        val service = FakeService()
        val model =
            PlannerViewModel(
                service,
                location = FakeLocation(LocationOutcome.Fix(MapPoint(50.0, 7.0), 30f, approximate = false), delayMs = 1000)
            )
        model.request(LocationAction.Start)
        runCurrent()
        model.select(PointSelection.START)
        model.place(start)
        advanceUntilIdle()
        assertEquals(Endpoint(start), model.state.value.start)
        assertFalse(model.state.value.locating)
        model.request(LocationAction.Start)
        runCurrent()
        model.search(PointSelection.START, "Am Hof")
        advanceUntilIdle()
        model.choose(amHofPorz)
        advanceUntilIdle()
        assertEquals(Endpoint(amHofPorz.point, "Am Hof 1", detail = "Adresse · Porz, Köln"), model.state.value.start)
    }

    @Test fun `approximate location is labelled with its real radius only`() {
        assertEquals("Ungefährer Standort · Genauigkeit ca. 1,6\u00A0km", LocationOutcome.Fix(start, 1_563f, approximate = true).label())
        assertEquals("Ungefährer Standort", LocationOutcome.Fix(start, null, approximate = true).label())
        assertEquals("Mein Standort · Genauigkeit ca. 40\u00A0m", LocationOutcome.Fix(start, 37f, approximate = false).label())
        assertEquals("Mein Standort", LocationOutcome.Fix(start, Float.NaN, approximate = false).label())
        assertEquals(LocationAccess.APPROXIMATE, locationAccess(fine = false, coarse = true))
        assertEquals(LocationAccess.PRECISE, locationAccess(fine = true, coarse = true))
        assertEquals(LocationAccess.NONE, locationAccess(fine = false, coarse = false))
    }
}
