package de.quervia.app.guidance

import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.LocationOutcome
import de.quervia.app.data.MapPoint
import de.quervia.app.data.preciseSource
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Every guidance that ends at the destination says so. */
@OptIn(ExperimentalCoroutinesApi::class)
class ArrivalWordsTest {
    private val start = MapPoint(50.9300, 6.9300)
    private val corner = MapPoint(50.9345, 6.9300)
    private val route = BicycleRoute(listOf(start, corner), 500.0, 125.0, listOf(RouteStep(Turn.DEPART, "Gottesweg", start, 500.0)))

    @Test fun whoComesBackToTheWayAtTheDestinationWithAPoorPositionHearsOfTheArrival() {
        for (pace in Pace.entries) {
            val dispatcher = StandardTestDispatcher()
            runTest(dispatcher) {
                val fixes = MutableSharedFlow<LocationOutcome>()
                var now = 0L
                val said = mutableListOf<Announcement>()
                val recorder = object : Guidance {
                    override fun announce(announcement: Announcement, speak: Boolean) {
                        if (speak) said += announcement
                    }
                }
                val session = NavigationSession(TestScope(dispatcher), guidance = { recorder }, clock = { now })
                session.start(route, "Venloer Straße", preciseSource(fixes), pace)
                advanceUntilIdle()
                suspend fun at(place: MapPoint, accuracy: Float) {
                    now += 1_000
                    fixes.emit(LocationOutcome.Fix(place, accuracy, false))
                    advanceUntilIdle()
                }
                // Along the way, round a site beside its last part, and back on it only at the destination.
                for (north in 0..400 step 20) at(start.moved(0.0, north.toDouble()), 5f)
                for (north in 400..500 step 20) at(start.moved(60.0, north.toDouble()), 5f)
                repeat(90) { if (!session.state.value!!.arrived) at(corner, 35f) }
                assertTrue("$pace: not over", session.state.value!!.arrived)
                assertEquals("$pace: $said", "Ziel erreicht." to Haptic.ARRIVE, said.last().let { it.text to it.haptic })
                assertNull("$pace", session.state.value!!.routeNotice)
            }
        }
    }
}
