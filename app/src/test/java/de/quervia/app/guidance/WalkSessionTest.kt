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
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WalkSessionTest {
    private val start = MapPoint(50.9300, 6.9300)

    @Test fun aTurnJustSaidWithTheOneBeforeIsOnlyFeltOnFoot() {
        val dispatcher = StandardTestDispatcher()
        runTest(dispatcher) {
            val fixes = MutableSharedFlow<LocationOutcome>()
            var now = 0L
            val told = mutableListOf<Pair<Announcement, Boolean>>()
            val recorder = object : Guidance {
                override fun announce(announcement: Announcement, speak: Boolean) {
                    told += announcement to speak
                }
            }
            // Right after 100 metres, eight metres on left again.
            val first = MapPoint(50.9300 + 100 / 111_195.0, 6.9300)
            val second = MapPoint(first.latitude, 6.9300 + 8 / 70_080.0)
            val end = MapPoint(first.latitude + 200 / 111_195.0, second.longitude)
            val way = BicycleRoute(
                listOf(start, first, second, end),
                308.0,
                257.0,
                listOf(
                    RouteStep(Turn.DEPART, null, start, 100.0),
                    RouteStep(Turn.RIGHT, null, first, 8.0),
                    RouteStep(Turn.LEFT, null, second, 200.0)
                )
            )
            val session = NavigationSession(TestScope(dispatcher), guidance = { recorder }, clock = { now })
            session.start(way, "Venloer Straße", preciseSource(fixes), Pace.WALK)
            advanceUntilIdle()
            for (along in listOf(0.0, 90.0, 97.0, 104.0)) {
                val point = if (along <= 100) {
                    MapPoint(50.9300 + along / 111_195.0, 6.9300)
                } else {
                    MapPoint(first.latitude, 6.9300 + (along - 100) / 70_080.0)
                }
                fixes.emit(LocationOutcome.Fix(point, 5f, false))
                advanceUntilIdle()
                now += 10_000
            }
            assertEquals(
                listOf(
                    Announcement("Navigation gestartet. In 100 Metern rechts abbiegen.", null) to true,
                    Announcement("Jetzt rechts abbiegen, dann links abbiegen.", Haptic.RIGHT) to true,
                    Announcement("Jetzt links abbiegen.", Haptic.LEFT, quiet = true) to false
                ),
                told
            )
            session.stop()
        }
    }
}
