package de.quervia.app.planner

import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.LocationOutcome
import de.quervia.app.data.MapPoint
import de.quervia.app.data.preciseSource
import de.quervia.app.guidance.Announcement
import de.quervia.app.guidance.Guidance
import de.quervia.app.guidance.NavigationSession
import de.quervia.app.guidance.Pace
import de.quervia.app.guidance.RouteStep
import de.quervia.app.guidance.Turn
import de.quervia.app.transit.TravelMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The way on foot in the planner: guided and replanned as a walk, and not asked for as long as no field offers it. */
@OptIn(ExperimentalCoroutinesApi::class)
internal class WalkPlanningTest : PlannerTestBase() {
    private val south = MapPoint(50.9300, 6.9300)
    private val north = MapPoint(50.9345, 6.9300)
    private val way = BicycleRoute(listOf(south, north), 500.0, 420.0, listOf(RouteStep(Turn.DEPART, null, south, 500.0)))

    private inner class WalkService : FakeService() {
        val walks = mutableListOf<MapPoint>()
        override suspend fun walkRoute(start: MapPoint, destination: MapPoint): BicycleRoute {
            walks += start
            return if (start == south) way else BicycleRoute(listOf(start, destination), 400.0, 330.0, way.steps)
        }
    }

    @Test fun `planning asks for no walk as long as no field shows it`() = runTest(dispatcher) {
        val service = WalkService()
        val model = PlannerViewModel(service)
        model.place(end)
        model.place(start)
        advanceUntilIdle()
        assertEquals(1, service.routes.size)
        assertEquals(emptyList<MapPoint>(), service.walks)
        assertNull(model.state.value.walk.route)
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
