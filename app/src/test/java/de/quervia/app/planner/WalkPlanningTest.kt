package de.quervia.app.planner

import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.DataStatus
import de.quervia.app.data.LocationOutcome
import de.quervia.app.data.MAINTENANCE
import de.quervia.app.data.MapPoint
import de.quervia.app.data.NO_WALK_SERVICE
import de.quervia.app.data.PlanningException
import de.quervia.app.data.Recovery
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
