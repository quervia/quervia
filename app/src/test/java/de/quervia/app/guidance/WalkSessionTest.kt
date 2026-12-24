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

    // Right after 100 metres, eight metres on left again.
    private val first = MapPoint(50.9300 + 100 / 111_195.0, 6.9300)
    private val second = MapPoint(first.latitude, 6.9300 + 8 / 70_080.0)
    private val way = MapPoint(first.latitude + 200 / 111_195.0, second.longitude).let { end ->
        BicycleRoute(
            listOf(start, first, second, end),
            308.0,
            257.0,
            listOf(
                RouteStep(Turn.DEPART, null, start, 100.0),
                RouteStep(Turn.RIGHT, null, first, 8.0),
                RouteStep(Turn.LEFT, null, second, 200.0)
            )
        )
    }

    /** What is told, and whether aloud, with a fix every [every] milliseconds at [alongs]; [before] each fix. */
    private fun told(
        alongs: List<Double>,
        every: Long,
        before: NavigationSession.(Double) -> Unit = {}
    ): List<Pair<Announcement, Boolean>> {
        val dispatcher = StandardTestDispatcher()
        val told = mutableListOf<Pair<Announcement, Boolean>>()
        runTest(dispatcher) {
            val fixes = MutableSharedFlow<LocationOutcome>()
            var now = 0L
            val recorder = object : Guidance {
                override fun announce(announcement: Announcement, speak: Boolean) {
                    told += announcement to speak
                }
            }
            val session = NavigationSession(TestScope(dispatcher), guidance = { recorder }, clock = { now })
            try {
                session.start(way, "Venloer Straße", preciseSource(fixes), Pace.WALK)
                advanceUntilIdle()
                for (along in alongs) {
                    session.before(along)
                    fixes.emit(LocationOutcome.Fix(WalkLine(way).at(along), 5f, false))
                    advanceUntilIdle()
                    now += every
                }
            } finally {
                session.stop()
            }
        }
        return told
    }

    @Test fun aTurnJustSaidWithTheOneBeforeIsOnlyFeltOnFoot() = assertEquals(
        listOf(
            Announcement("Navigation gestartet. In 100 Metern rechts abbiegen.", null) to true,
            Announcement("Jetzt rechts abbiegen, dann links abbiegen.", Haptic.RIGHT) to true,
            Announcement("Jetzt links abbiegen.", Haptic.LEFT, quiet = true) to false
        ),
        told(listOf(0.0, 90.0, 97.0, 104.0), every = 10_000)
    )

    @Test fun aTurnNamedWhileTheSoundWasOffIsSaidOnceItIsOnAgain() {
        val told = told(WAITING + listOf(88.0, 89.0, 98.0, 101.0, 104.0, 105.0), every = 1_000) { along ->
            if (along == 88.0 || along == 101.0) toggleMute()
        }
        assertEquals(listOf("Navigation gestartet. In 100 Metern rechts abbiegen.", "Jetzt links abbiegen."), told.aloud())
        assertEquals("each turn is felt once", listOf(Haptic.RIGHT, Haptic.LEFT), told.mapNotNull { (said, _) -> said.haptic })
    }

    @Test fun aTurnStillAheadIsSaidWhenTheSoundComesBack() {
        val told = told(WAITING + listOf(88.0, 89.0, 91.0, 92.0, 104.0), every = 1_000) { along ->
            if (along == 88.0 || along == 91.0) toggleMute()
        }
        assertEquals(
            listOf("Navigation gestartet. In 100 Metern rechts abbiegen.", "Jetzt rechts abbiegen, dann links abbiegen."),
            told.aloud()
        )
        assertEquals("each turn is felt once", listOf(Haptic.RIGHT, Haptic.LEFT), told.mapNotNull { (said, _) -> said.haptic })
    }

    private companion object {
        /** The walker sets off when the first words are over. */
        val WAITING = List(6) { 0.0 }
    }

    private fun List<Pair<Announcement, Boolean>>.aloud() = filter { (_, speak) -> speak }.map { (said, _) -> said.text }
}
