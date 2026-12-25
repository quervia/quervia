package de.quervia.app.planner

import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.DataStatus
import de.quervia.app.data.LocationOutcome
import de.quervia.app.data.MAINTENANCE
import de.quervia.app.data.MapPoint
import de.quervia.app.data.NO_WALK_SERVICE
import de.quervia.app.data.PlanningException
import de.quervia.app.data.Recovery
import de.quervia.app.data.SharedRoute
import de.quervia.app.data.preciseSource
import de.quervia.app.guidance.Announcement
import de.quervia.app.guidance.Guidance
import de.quervia.app.guidance.NavigationSession
import de.quervia.app.guidance.Pace
import de.quervia.app.guidance.RouteStep
import de.quervia.app.guidance.Turn
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.TravelMode
import java.time.ZonedDateTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The way on foot in the planner: asked for beside the other modes where the service plans it, guided and replanned as a walk. */
@OptIn(ExperimentalCoroutinesApi::class)
internal class WalkPlanningTest : PlannerTestBase() {
    private val south = MapPoint(50.9300, 6.9300)
    private val north = MapPoint(50.9345, 6.9300)
    private val way = BicycleRoute(listOf(south, north), 500.0, 420.0, listOf(RouteStep(Turn.DEPART, null, south, 500.0)))

    private fun status(walk: Boolean) = DataStatus(false, "r", null, null, null, null, walk = walk)

    private inner class WalkService : FakeService() {
        val walks = mutableListOf<MapPoint>()
        var status: DataStatus? = status(walk = true)
        override suspend fun dataStatus() = status
        override suspend fun walkRoute(start: MapPoint, destination: MapPoint): BicycleRoute {
            walks += start
            return if (start == south) way else BicycleRoute(listOf(start, destination), 400.0, 330.0, way.steps)
        }
    }

    /** Four modes that take [delays] to answer, in the order of [TravelMode]: 5, 14, 9 and 19 minutes. */
    private inner class FourModes(private val delays: List<Long>) : FakeService() {
        val asked = mutableListOf<TravelMode>()
        private suspend fun answer(mode: TravelMode, minutes: Int): BicycleRoute {
            asked += mode
            delay(delays[mode.ordinal])
            return BicycleRoute(listOf(south, north), 1000.0, minutes * 60.0)
        }
        override suspend fun dataStatus() = status(walk = true)
        override suspend fun bicycleRoute(start: MapPoint, destination: MapPoint) = answer(TravelMode.BICYCLE, 5)
        override suspend fun carRoute(start: MapPoint, destination: MapPoint) = answer(TravelMode.CAR, 9)
        override suspend fun walkRoute(start: MapPoint, destination: MapPoint) = answer(TravelMode.WALK, 19)
        override suspend fun transitConnections(
            start: MapPoint,
            destination: MapPoint,
            time: ZonedDateTime,
            arriveBy: Boolean
        ): List<TransitConnection> {
            answer(TravelMode.TRANSIT, 0)
            return listOf(ride(at(8, 0), at(8, 14), "18", "t"))
        }
    }

    @Test fun `four answers in any order each reach their own field`() = runTest(dispatcher) {
        val minutes = mapOf(TravelMode.BICYCLE to 5, TravelMode.TRANSIT to 14, TravelMode.CAR to 9, TravelMode.WALK to 19)
        for (order in permutations(TravelMode.entries)) {
            val service = FourModes(TravelMode.entries.map { 1_000L * (order.indexOf(it) + 1) })
            val model = PlannerViewModel(service) { morning }
            advanceUntilIdle()
            model.place(north)
            model.place(south)
            runCurrent()
            assertEquals("the shown mode first, each once", TravelMode.BICYCLE, service.asked.first())
            assertEquals(TravelMode.entries.toSet(), service.asked.toSet())
            for (answered in 0..order.size) {
                val shown = model.state.value.modes.associateWith { model.state.value.seconds(it)?.let { s -> (s / 60).toInt() } }
                assertEquals(
                    "$order after $answered answers",
                    minutes.mapValues { (mode, m) -> m.takeIf { mode in order.take(answered) } },
                    shown
                )
                assertEquals(order.drop(answered).toSet(), model.state.value.modes.filter(model.state.value::loading).toSet())
                advanceTimeBy(1_000)
                runCurrent()
            }
            for (mode in order) model.selectMode(mode)
            advanceUntilIdle()
            assertEquals("switching asks nothing again", 4, service.asked.size)
        }
    }

    @Test fun `a service that does not offer walks is asked for none and shows three fields`() = runTest(dispatcher) {
        val service = WalkService().apply { status = status(walk = false) }
        val model = PlannerViewModel(service)
        model.place(end)
        model.place(start)
        advanceUntilIdle()
        assertEquals(listOf(TravelMode.TRANSIT, TravelMode.BICYCLE, TravelMode.CAR), model.state.value.modes)
        assertEquals(1, service.routes.size)
        assertEquals(emptyList<MapPoint>(), service.walks)
    }

    @Test fun `the offer that arrives after the planning brings the field with its answer`() = runTest(dispatcher) {
        val service = object : FakeService() {
            var walks = 0
            override suspend fun dataStatus() = status(walk = true).also { delay(3_000) }
            override suspend fun walkRoute(start: MapPoint, destination: MapPoint) = way.also { walks++ }
        }
        val model = PlannerViewModel(service)
        model.place(end)
        model.place(start)
        runCurrent()
        assertFalse(TravelMode.WALK in model.state.value.modes)
        advanceUntilIdle()
        assertEquals(listOf(TravelMode.TRANSIT, TravelMode.BICYCLE, TravelMode.WALK, TravelMode.CAR), model.state.value.modes)
        assertEquals(way, model.state.value.walk.route)
        assertEquals(1, service.walks)
        assertEquals("the others are not asked again", 1, service.routes.size)
    }

    @Test fun `an app started without a network asks for the offer again with the planning, and keeps it when a later question fails`() =
        runTest(dispatcher) {
            val service = WalkService().apply { status = null }
            val model = PlannerViewModel(service)
            advanceUntilIdle()
            service.status = status(walk = true)
            model.place(north)
            model.place(south)
            advanceUntilIdle()
            assertEquals(way, model.state.value.walk.route)
            service.status = null
            model.selectMode(TravelMode.WALK)
            model.configure(service)
            advanceUntilIdle()
            assertFalse("another service has to say so itself", TravelMode.WALK in model.state.value.modes)
            assertEquals(TravelMode.BICYCLE, model.state.value.mode)
        }

    @Test fun `a failed status keeps the walk on the screen, a service that took walks back loses the field`() = runTest(dispatcher) {
        var refusal = PlanningException(MAINTENANCE, Recovery.RETRY)
        val service = object : FakeService() {
            var status: DataStatus? = status(walk = true)
            override suspend fun dataStatus() = status
            override suspend fun walkRoute(start: MapPoint, destination: MapPoint): BicycleRoute = throw refusal
        }
        val model = PlannerViewModel(service)
        advanceUntilIdle()
        model.selectMode(TravelMode.WALK)
        service.status = null
        model.place(north)
        model.place(south)
        advanceUntilIdle()
        assertEquals(TravelMode.WALK, model.state.value.mode)
        assertEquals(MAINTENANCE, model.state.value.error?.message)
        refusal = PlanningException(NO_WALK_SERVICE, Recovery.CHANGE_MODE)
        service.status = status(walk = false)
        model.retry()
        advanceUntilIdle()
        assertFalse(TravelMode.WALK in model.state.value.modes)
        assertEquals(TravelMode.BICYCLE, model.state.value.mode)
        assertEquals(300.0, model.state.value.route!!.seconds, 0.0)
    }

    /** A service that answers with its [status] after [statusDelay], and knows walks or refuses them as the gateway before them does. */
    private inner class LinkService(var status: DataStatus?, val statusDelay: Long = 0, var knowsWalks: Boolean = true) : FakeService() {
        var walks = 0
        override suspend fun dataStatus(): DataStatus? {
            delay(statusDelay)
            return status
        }
        override suspend fun walkRoute(start: MapPoint, destination: MapPoint): BicycleRoute {
            walks++
            delay(500)
            return if (knowsWalks) way else throw PlanningException(NO_WALK_SERVICE, Recovery.CHANGE_MODE)
        }
    }

    private val walkLink = SharedRoute(Endpoint(south), Endpoint(north), TravelMode.WALK)

    private fun PlannerViewModel.assertOnFoot() = state.value.run {
        assertEquals(TravelMode.WALK, mode)
        assertTrue(TravelMode.WALK in modes)
        assertEquals(way, route)
        assertNull(walkNotice)
    }

    private fun PlannerViewModel.assertByBicycleInstead() = state.value.run {
        assertEquals(TravelMode.BICYCLE, mode)
        assertEquals(listOf(TravelMode.TRANSIT, TravelMode.BICYCLE, TravelMode.CAR), modes)
        assertEquals(300.0, route!!.seconds, 0.0)
        assertNull(error)
        assertEquals(WALK_REFUSED, walkNotice)
    }

    @Test fun `a link on foot opens the walk whenever the status arrives, and also without one`() = runTest(dispatcher) {
        val offered = status(walk = true)
        for (service in listOf(LinkService(offered), LinkService(offered, 200), LinkService(offered, 9_000), LinkService(null))) {
            val model = PlannerViewModel(service)
            model.openShared(walkLink)
            runCurrent()
            assertTrue("its field stands from the start", TravelMode.WALK in model.state.value.modes)
            advanceUntilIdle()
            model.assertOnFoot()
            assertEquals("asked once", 1, service.walks)
            model.selectMode(TravelMode.CAR)
            assertTrue("the answer shows the offer", TravelMode.WALK in model.state.value.modes)
        }
    }

    @Test fun `a link on foot to a service without walks shows the bicycle and says why`() = runTest(dispatcher) {
        val none = status(walk = false)
        for (service in listOf(LinkService(none), LinkService(none, 200), LinkService(none, 9_000), LinkService(null))) {
            service.knowsWalks = false
            val model = PlannerViewModel(service)
            model.openShared(walkLink)
            advanceUntilIdle()
            model.assertByBicycleInstead()
            model.dismissWalkNotice()
            assertNull(model.state.value.walkNotice)
        }
    }

    @Test fun `the notice belongs to the refused walk and goes with it`() = runTest(dispatcher) {
        val model = PlannerViewModel(LinkService(status(walk = false), knowsWalks = false))
        model.openShared(walkLink)
        advanceUntilIdle()
        model.selectMode(TravelMode.TRANSIT)
        assertNull("not beside another mode", model.state.value.walkNotice)
        model.selectMode(TravelMode.BICYCLE)
        assertNull("nor back by bicycle, now chosen by hand", model.state.value.walkNotice)
        model.openShared(walkLink.copy(mode = TravelMode.BICYCLE))
        advanceUntilIdle()
        assertNull("not at a route by bicycle that was asked for", model.state.value.walkNotice)
    }

    @Test fun `another planning after a refused walk has no notice`() = runTest(dispatcher) {
        val changes = mapOf<String, (PlannerViewModel) -> Unit>(
            "another destination" to {
                it.select(PointSelection.DESTINATION)
                it.place(end)
            },
            "a saved destination" to { it.chooseSaved(Endpoint(end)) },
            "another start" to {
                it.select(PointSelection.START)
                it.place(end)
            },
            "swapped" to { it.swapEndpoints() },
            "swapped and back" to {
                it.swapEndpoints()
                it.swapEndpoints()
            }
        )
        for ((name, change) in changes) {
            val model = PlannerViewModel(LinkService(status(walk = false), knowsWalks = false))
            model.openShared(walkLink)
            advanceUntilIdle()
            model.assertByBicycleInstead()
            change(model)
            advanceUntilIdle()
            assertEquals(name, 300.0, model.state.value.route!!.seconds, 0.0)
            assertNull(name, model.state.value.walkNotice)
        }
    }

    @Test fun `a search on foot that is given up leaves no notice, whenever the refusal comes`() = runTest(dispatcher) {
        for (statusDelay in listOf(0L, 9_000L)) {
            val model = PlannerViewModel(LinkService(status(walk = false), statusDelay, knowsWalks = false))
            model.openRequest(NavigationRequest.Search("Kölner Dom", mode = TravelMode.WALK))
            advanceTimeBy(1_000)
            assertTrue(model.back())
            advanceUntilIdle()
            assertEquals(PlannerView.START, model.state.value.view)
            model.chooseSaved(Endpoint(north))
            model.place(south)
            advanceUntilIdle()
            assertEquals(TravelMode.BICYCLE, model.state.value.mode)
            assertNull("refusal after $statusDelay ms", model.state.value.walkNotice)
        }
    }

    @Test fun `a place looked at from a search on foot and left again leaves no notice`() = runTest(dispatcher) {
        val model = PlannerViewModel(LinkService(status(walk = false), knowsWalks = false))
        model.openRequest(NavigationRequest.Search("K", mode = TravelMode.WALK))
        advanceUntilIdle()
        model.showMapPlace("Kölner Dom", north)
        model.closePlace()
        advanceUntilIdle()
        assertEquals(PlannerView.START, model.state.value.view)
        model.chooseSaved(Endpoint(north))
        assertNull(model.state.value.walkNotice)
    }

    @Test fun `a place picked in a search on foot still says why it is by bicycle`() = runTest(dispatcher) {
        val model = PlannerViewModel(LinkService(status(walk = false), knowsWalks = false))
        model.openRequest(NavigationRequest.Search("Bonn Hauptbahnhof", mode = TravelMode.WALK))
        advanceUntilIdle()
        model.choose(station)
        model.place(south)
        advanceUntilIdle()
        model.assertByBicycleInstead()
    }

    @Test fun `once the service offers walks the notice goes and the field comes`() = runTest(dispatcher) {
        val service = object : FakeService() {
            var walks = false
            override suspend fun dataStatus() = status(walk = walks)
            override suspend fun walkRoute(start: MapPoint, destination: MapPoint) =
                if (walks) way else throw PlanningException(NO_WALK_SERVICE, Recovery.CHANGE_MODE)

            // Maintenance asks for the status again.
            override suspend fun carRoute(start: MapPoint, destination: MapPoint): BicycleRoute {
                delay(5_000)
                throw PlanningException(MAINTENANCE, Recovery.RETRY)
            }
        }
        val model = PlannerViewModel(service)
        model.openShared(walkLink)
        advanceTimeBy(1_000)
        model.assertByBicycleInstead()
        service.walks = true
        advanceUntilIdle()
        assertNull(model.state.value.walkNotice)
        assertEquals("the choice stays", TravelMode.BICYCLE, model.state.value.mode)
        assertEquals(way, model.state.value.walk.route)
    }

    @Test fun `a walk left before its refusal is asked again once the service offers walks`() = runTest(dispatcher) {
        val service = LinkService(status(walk = true), statusDelay = 2_000, knowsWalks = false)
        val model = PlannerViewModel(service)
        model.openShared(walkLink)
        runCurrent()
        model.selectMode(TravelMode.BICYCLE)
        advanceTimeBy(1_000)
        assertNull("left by hand, nothing was replaced", model.state.value.walkNotice)
        service.knowsWalks = true
        advanceUntilIdle()
        assertEquals(way, model.state.value.walk.route)
        assertNull(model.state.value.walk.error)
        assertEquals(2, service.walks)
    }

    @Test fun `a service that learned to walk since its last status is asked again by a link`() = runTest(dispatcher) {
        val service = LinkService(status(walk = false))
        val model = PlannerViewModel(service)
        advanceUntilIdle()
        service.status = status(walk = true)
        model.openShared(walkLink)
        advanceUntilIdle()
        model.assertOnFoot()
        assertEquals(true, model.state.value.dataStatus?.walk)
    }

    @Test fun `a status that promises walks the service refuses is not asked in circles`() = runTest(dispatcher) {
        val service = LinkService(status(walk = true), knowsWalks = false)
        val model = PlannerViewModel(service)
        model.openShared(walkLink)
        advanceUntilIdle()
        model.assertByBicycleInstead()
        assertEquals(1, service.walks)
    }

    @Test fun `without a start the status alone settles a link on foot`() = runTest(dispatcher) {
        val service = LinkService(status(walk = false), 200, knowsWalks = false)
        val model = PlannerViewModel(service)
        model.openShared(walkLink.copy(start = null))
        advanceUntilIdle()
        assertEquals(TravelMode.BICYCLE, model.state.value.mode)
        assertEquals(WALK_REFUSED, model.state.value.walkNotice)
        assertEquals(0, service.walks)
        model.place(south)
        advanceUntilIdle()
        model.assertByBicycleInstead()
    }

    @Test fun `a request from another app chooses its mode, for a place still to pick too`() = runTest(dispatcher) {
        val model = PlannerViewModel(LinkService(status(walk = true)))
        for (mode in TravelMode.entries) {
            model.openRequest(NavigationRequest.Point(Endpoint(north), mode))
            assertEquals(mode, model.state.value.mode)
            model.openRequest(NavigationRequest.Point(Endpoint(north)))
            assertEquals("without a mode the chosen one stays", mode, model.state.value.mode)
        }
        model.openRequest(NavigationRequest.Search("Bonn Hauptbahnhof", mode = TravelMode.WALK))
        advanceUntilIdle()
        model.choose(station)
        model.select(PointSelection.START)
        model.place(south)
        advanceUntilIdle()
        assertEquals(station.point, model.state.value.destination?.point)
        model.assertOnFoot()
    }

    @Test fun `a late walk to the destination before never reaches the new one`() = runTest(dispatcher) {
        val service = object : FakeService() {
            override suspend fun dataStatus() = status(walk = true)
            override suspend fun walkRoute(start: MapPoint, destination: MapPoint): BicycleRoute {
                withContext(NonCancellable) { delay(if (destination == north) 5_000 else 1_000) }
                return BicycleRoute(listOf(start, destination), 500.0, 420.0)
            }
        }
        val model = PlannerViewModel(service)
        advanceUntilIdle()
        model.place(north)
        model.place(south)
        runCurrent()
        model.select(PointSelection.DESTINATION)
        model.place(end)
        advanceUntilIdle()
        assertEquals(listOf(south, end), model.state.value.walk.route?.points)
    }

    @Test fun `a guided walk is drawn as dots and replanned on foot forty metres off`() = runTest(dispatcher) {
        val service = WalkService()
        var time = 0L
        val fixes = MutableSharedFlow<LocationOutcome>()
        val said = mutableListOf<String>()
        val recorder = object : Guidance {
            override fun announce(announcement: Announcement, speak: Boolean) {
                said += announcement.text
            }
        }
        val session = NavigationSession(CoroutineScope(dispatcher), guidance = { recorder }, clock = { time })
        val model = PlannerViewModel(service, navigation = session, location = preciseSource(fixes))
        model.selectMode(TravelMode.WALK)
        model.select(PointSelection.START)
        model.place(south)
        model.place(north)
        advanceUntilIdle()
        assertEquals(way, model.state.value.route)
        val bicycles = service.routes.size
        model.request(LocationAction.Guide())
        advanceUntilIdle()
        assertEquals(Pace.WALK, model.state.value.navigation?.pace)

        suspend fun fix(point: MapPoint) {
            fixes.emit(LocationOutcome.Fix(point, 5f, false))
            time += 5_000
            advanceUntilIdle()
        }
        fix(MapPoint(50.9320, 6.9300))
        assertEquals(listOf(RouteLook.WALKED, RouteLook.WALK), model.state.value.mapLegs.map { it.look })
        // 35 metres beside the route, then 50.
        repeat(3) { fix(MapPoint(50.9320, 6.9305)) }
        assertEquals(listOf(south), service.walks)
        val away = MapPoint(50.9320, 6.93072)
        repeat(3) { fix(away) }
        assertEquals(listOf(south, away), service.walks)
        assertEquals("only on foot", bicycles, service.routes.size)
        assertEquals("Neue Route. Dem Weg zum Ziel folgen.", said.last())
        model.stopNavigation()
    }
}

private fun <T> permutations(items: List<T>): List<List<T>> =
    if (items.isEmpty()) listOf(emptyList()) else items.flatMap { first -> permutations(items - first).map { listOf(first) + it } }
