package de.quervia.app.planner

import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.LocationOutcome
import de.quervia.app.data.MapPoint
import de.quervia.app.data.PlanningService
import de.quervia.app.data.SharedRoute
import de.quervia.app.guidance.NavigationSession
import de.quervia.app.guidance.Pace
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.TravelMode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** While something is guided, the map draws that and not what the planning behind it has chosen. */
@OptIn(ExperimentalCoroutinesApi::class)
internal class GuidedMapTest : PlannerTestBase() {
    private val drive = BicycleRoute(listOf(MapPoint(50.90, 6.95), MapPoint(50.92, 6.97)), 2_600.0, 240.0)

    /** The planner beside its guidance; [check] runs before both end. */
    private fun guided(connections: List<TransitConnection>, check: TestScope.(PlannerViewModel, NavigationSession) -> Unit) =
        guided(TransitService(connections), check)

    private fun guided(service: PlanningService, check: TestScope.(PlannerViewModel, NavigationSession) -> Unit) = runTest(dispatcher) {
        val session = NavigationSession(CoroutineScope(dispatcher), clock = { at(8, 0).toEpochMilli() })
        val model = PlannerViewModel(service, navigation = session, location = FakeLocation(NO_FIX)) { morning }
        model.selectMode(TravelMode.TRANSIT)
        // Also after a failed check: a guided connection's timer would keep the test's clock running for ever.
        try {
            check(model, session)
        } finally {
            session.stop()
        }
    }

    @Test fun `a drive started on the car display is drawn while the phone has no connection`() = guided(emptyList()) { model, session ->
        session.start(drive, "Kölner Dom", FakeLocation(NO_FIX), Pace.CAR)
        runCurrent()
        assertEquals(TravelMode.TRANSIT, model.state.value.mode)
        assertEquals(listOf(MapLeg(drive.points, street = false, look = RouteLook.CAR)), model.state.value.mapLegs)
        assertEquals(emptyList<MapStop>(), model.state.value.mapStops)
    }

    @Test fun `a drive started on the car display is drawn instead of the connection planned on the phone`() =
        guided(listOf(withTransfer)) { model, session ->
            model.place(end)
            model.place(start)
            runCurrent()
            assertTrue("the connection is planned", model.state.value.mapStops.isNotEmpty())
            session.start(drive, "Kölner Dom", FakeLocation(NO_FIX), Pace.CAR)
            runCurrent()
            assertEquals(listOf(MapLeg(drive.points, street = false, look = RouteLook.CAR)), model.state.value.mapLegs)
            assertEquals(emptyList<MapStop>(), model.state.value.mapStops)
        }

    @Test fun `a guided connection stays drawn with its stops when a bicycle or car link is opened`() = guided(
        listOf(withTransfer)
    ) { model, _ ->
        model.place(end)
        model.place(start)
        runCurrent()
        model.request(LocationAction.Guide(0))
        runCurrent()
        val drawn = model.state.value.mapRoute
        val stops = model.state.value.mapStops
        assertTrue("the guided connection has rides and stops", drawn.legs.any { it.look == RouteLook.SCHEMATIC } && stops.isNotEmpty())
        for (mode in listOf(TravelMode.BICYCLE, TravelMode.CAR)) {
            model.openShared(SharedRoute(null, Endpoint(MapPoint(50.95, 6.99)), mode))
            runCurrent()
            assertEquals(mode, model.state.value.mode)
            assertEquals("$mode", drawn, model.state.value.mapRoute)
            assertEquals("$mode", stops, model.state.value.mapStops)
        }
    }

    /** The dot for the destination on the map of the guidance. */
    private fun PlannerViewModel.guidedEnd() =
        state.value.navigation!!.mapState().let { it.mapRoute.destinationMark(it.destination?.point) }

    @Test fun `a drive started on the car display ends at its own destination, planned on the phone or not`() =
        guided(emptyList()) { model, session ->
            session.start(drive, "Kölner Dom", FakeLocation(NO_FIX), Pace.CAR)
            runCurrent()
            assertEquals(drive.points.last(), model.guidedEnd())
            model.place(end)
            runCurrent()
            assertEquals(drive.points.last(), model.guidedEnd())
        }

    @Test fun `a guided connection keeps its end when a link to another place is opened, and is searched again to it`() = guided(
        listOf(withTransfer)
    ) { model, _ ->
        model.place(end)
        model.place(start)
        runCurrent()
        model.request(LocationAction.Guide(0))
        runCurrent()
        assertEquals(end, model.guidedEnd())
        model.openShared(SharedRoute(null, Endpoint(MapPoint(50.95, 6.99)), TravelMode.CAR))
        runCurrent()
        assertEquals(end, model.guidedEnd())
        val shown = model.state.value.navigation!!.mapState()
        assertEquals(PlannerState(navigation = shown.navigation, destination = Endpoint(end)), shown)
        model.searchAgainFromHere()
        runCurrent()
        assertEquals(end, model.state.value.destination?.point)
    }

    @Test fun `a ride planned on the phone ends at the chosen place, not where its street ends`() = guided(
        object : FakeService() {
            override suspend fun bicycleRoute(start: MapPoint, destination: MapPoint) = route
        }
    ) { model, _ ->
        val house = MapPoint(50.9372, 6.9743)
        model.selectMode(TravelMode.BICYCLE)
        model.place(house)
        model.place(start)
        runCurrent()
        assertEquals(end, model.state.value.route!!.points.last())
        model.request(LocationAction.Guide())
        runCurrent()
        assertEquals(house, model.guidedEnd())
    }

    @Test fun `an answer still under way to a link's destination does not come after searching again to the guided one`() {
        val late = CompletableDeferred<BicycleRoute>()
        val elsewhere = MapPoint(50.95, 6.99)
        val service = object : TransitService(listOf(withTransfer)) {
            override suspend fun bicycleRoute(start: MapPoint, destination: MapPoint) =
                if (destination == elsewhere) late.await() else super.bicycleRoute(start, destination)
        }
        guided(service) { model, _ ->
            model.place(end)
            model.place(start)
            runCurrent()
            model.request(LocationAction.Guide(0))
            runCurrent()
            model.openShared(SharedRoute(Endpoint(start), Endpoint(elsewhere), TravelMode.BICYCLE))
            runCurrent()
            model.searchAgainFromHere()
            late.complete(drive)
            runCurrent()
            assertEquals(end, model.state.value.destination?.point)
            assertNull(model.state.value.bicycle.route)
            assertFalse(model.state.value.bicycle.loading)
        }
    }

    @Test fun `after the guidance the map draws the planning again`() = guided(listOf(withTransfer)) { model, session ->
        model.place(end)
        model.place(start)
        runCurrent()
        val planned = model.state.value.mapRoute
        val stops = model.state.value.mapStops
        session.start(drive, "Kölner Dom", FakeLocation(NO_FIX), Pace.CAR)
        runCurrent()
        assertTrue("the drive is drawn", model.state.value.mapRoute != planned)
        model.stopNavigation()
        runCurrent()
        assertEquals(planned, model.state.value.mapRoute)
        assertEquals(stops, model.state.value.mapStops)
        assertEquals(end, model.state.value.destination?.point)
    }

    private companion object {
        val NO_FIX = LocationOutcome.NoFix
    }
}
