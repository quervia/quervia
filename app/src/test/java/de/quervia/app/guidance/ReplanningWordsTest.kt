package de.quervia.app.guidance

import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.LocationOutcome
import de.quervia.app.data.MapPoint
import de.quervia.app.data.preciseSource
import kotlin.math.cos
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** What is said about being away from the route while the service plans a new one. */
@OptIn(ExperimentalCoroutinesApi::class)
class ReplanningWordsTest {
    private fun MapPoint.moved(east: Double, north: Double) =
        MapPoint(latitude + north / 111_195, longitude + east / (111_195 * cos(Math.toRadians(latitude))))

    private val start = MapPoint(50.9413, 6.9583)
    private val route = BicycleRoute(listOf(start, start.moved(0.0, 3_000.0)), 3_000.0, 600.0)

    /**
     * Stands beside the route, [back] on it again from that second on; [plan] answers the ask for a new route, which comes after six
     * seconds. Returns what is said within 14 seconds, each with how long after the ask, without the words of the start.
     */
    private fun heard(pace: Pace, back: Int = Int.MAX_VALUE, plan: suspend (MapPoint) -> BicycleRoute): List<Pair<Long, String>> {
        val said = mutableListOf<Pair<Long, String>>()
        runTest {
            val voice = object : Guidance {
                override fun announce(announcement: Announcement, speak: Boolean) {
                    if (speak) said += currentTime - ASKED to announcement.text
                }
            }
            val fixes = MutableSharedFlow<LocationOutcome>()
            val session = NavigationSession(backgroundScope, guidance = { voice }, clock = { currentTime })
            session.start(route, "Kölner Dom", preciseSource(fixes), pace) { plan(it) }
            runCurrent()
            for (second in 0..14) {
                fixes.emit(LocationOutcome.Fix(start.moved(if (second < back) 60.0 else 0.0, 100.0), 5f, false))
                advanceTimeBy(1_000)
            }
            session.stop()
        }
        return said.filter { !it.second.startsWith("Navigation gestartet.") }
    }

    private fun onwards(from: MapPoint) = BicycleRoute(listOf(from, from.moved(3_000.0, 0.0)), 3_000.0, 600.0)

    @Test fun aRouteThatComesWithinTwoSecondsSaysEnoughItself() {
        for (pace in Pace.entries) {
            for (takes in listOf(0L, 500L, 1_900L)) {
                val said = heard(pace) {
                    delay(takes)
                    onwards(it)
                }
                assertEquals("$pace after $takes ms", listOf(takes to NEW), said)
            }
        }
    }

    @Test fun whoWaitsLongerIsToldAfterTwoSecondsAndHearsTheNewRouteAsSoonAsItComes() {
        for (pace in Pace.entries) {
            for (takes in listOf(2_500L, 4_000L, 7_000L)) {
                val said = heard(pace) {
                    delay(takes)
                    onwards(it)
                }
                assertEquals("$pace after $takes ms", listOf(2_000L to AWAY, takes to NEW), said)
            }
        }
    }

    @Test fun whoGetsNoRouteIsToldOnceToo() {
        for (takes in listOf(500L, 4_000L)) {
            val said = heard(Pace.BICYCLE) {
                delay(takes)
                error("no answer from there: $it")
            }
            assertEquals("after $takes ms", listOf(2_000L to AWAY), said)
        }
    }

    @Test fun whoIsBackOnTheRouteBeforeIsNotToldToBeAway() {
        val said = heard(Pace.BICYCLE, back = 7) {
            delay(4_000)
            error("no answer from there: $it")
        }
        assertEquals(emptyList<String>(), said.map { it.second }.filter { "Abseits" in it })
    }

    private companion object {
        /** When the new route is asked for, in milliseconds. */
        const val ASKED = 6_000L
        const val AWAY = "Abseits der Route. Neue Route wird berechnet."
        const val NEW = "Neue Route. Dem Weg zum Ziel folgen."
    }
}
