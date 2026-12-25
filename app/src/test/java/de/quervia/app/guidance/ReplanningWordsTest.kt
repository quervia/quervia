package de.quervia.app.guidance

import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.LocationOutcome
import de.quervia.app.data.MapPoint
import de.quervia.app.data.preciseSource
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** What is heard when the rider leaves the route: whole sentences, however long the service takes for a new one. */
@OptIn(ExperimentalCoroutinesApi::class)
class ReplanningWordsTest {
    private val start = MapPoint(50.9413, 6.9583)
    private val route = BicycleRoute(listOf(start, start.moved(0.0, 3_000.0)), 3_000.0, 600.0)

    private class Said(val text: String, val at: Long) {
        var cut = false
        override fun toString() = "$at: $text${if (cut) " (cut off)" else ""}"
    }

    /** Takes as long for its words as a voice, and new words cut off the ones before. */
    private class Voice(private val clock: () -> Long) : Guidance {
        val said = mutableListOf<Said>()
        private var until = 0L
        override val speaking get() = clock() < until
        override fun announce(announcement: Announcement, speak: Boolean) {
            if (!speak) return
            if (speaking) said.last().cut = true
            said += Said(announcement.text, clock())
            until = clock() + (speechSeconds(announcement.text) * 1_000).toLong()
        }
    }

    private val Pace.metersPerSecond get() = if (this == Pace.CAR) 10.0 else speeds.default

    /** Straight on eastwards from [from], or where [turnAfter] some metres are ridden, right there. */
    private fun eastwards(from: MapPoint, turnAfter: Double? = null, meters: Double = 3_000.0): BicycleRoute {
        val corner = turnAfter?.let { from.moved(it, 0.0) } ?: return BicycleRoute(listOf(from, from.moved(meters, 0.0)), meters, 600.0)
        val steps = listOf(RouteStep(Turn.DEPART, null, from, turnAfter), RouteStep(Turn.RIGHT, "Domstraße", corner, meters))
        return BicycleRoute(listOf(from, corner, corner.moved(0.0, -meters)), turnAfter + meters, 600.0, steps)
    }

    /**
     * Twenty seconds along the route, then eastwards off it, with a position a second; [plan] answers the asks for a new route,
     * counted from 1. Returns what is said from leaving the route on.
     */
    private fun heard(
        pace: Pace,
        seconds: Int = 150,
        at: (Double) -> MapPoint = { start.moved(it, 20 * pace.metersPerSecond) },
        plan: suspend (Int, MapPoint) -> BicycleRoute
    ): List<Said> {
        lateinit var voice: Voice
        runTest {
            voice = Voice { currentTime }
            val fixes = MutableSharedFlow<LocationOutcome>()
            var asked = 0
            val session = NavigationSession(backgroundScope, guidance = { voice }, clock = { currentTime })
            session.start(route, "Kölner Dom", preciseSource(fixes), pace) { plan(++asked, it) }
            runCurrent()
            for (second in 0..seconds) {
                val meters = second * pace.metersPerSecond
                val off = meters - 20 * pace.metersPerSecond
                fixes.emit(LocationOutcome.Fix(if (off <= 0) start.moved(0.0, meters) else at(off), 5f, false))
                advanceTimeBy(1_000)
            }
            session.stop()
        }
        return voice.said.filter { it.at > 0 }
    }

    private fun assertWhole(where: String, said: List<Said>) = assertTrue("$where: $said", said.none { it.cut })

    private fun List<Said>.texts() = map { it.text }

    @Test fun oneWholeSentenceIsHeardHoweverLongTheNewRouteTakes() {
        for (pace in Pace.entries) {
            for (takes in listOf(0L, 700L, 1_900L, 2_100L, 3_000L, 5_000L, 12_000L, 40_000L)) {
                val said = heard(pace) { _, from ->
                    delay(takes)
                    eastwards(from)
                }
                assertWhole("$pace after $takes ms", said)
                assertEquals("$pace after $takes ms", listOfNotNull(AWAY.takeIf { takes > 2_000 }, NEW), said.texts())
            }
        }
    }

    @Test fun aServiceThatFailsIsToldOfInWholeSentences() {
        for (pace in Pace.entries) {
            for (takes in listOf(0L, 1_000L, 3_000L, 10_000L)) {
                val said = heard(pace) { asked, from ->
                    delay(takes)
                    if (asked < 3) error("offline")
                    eastwards(from)
                }
                assertWhole("$pace after $takes ms", said)
                val third = listOfNotNull(AWAY.takeIf { takes > 2_000 }, NEW)
                assertEquals("$pace after $takes ms", listOf(AWAY, AWAY) + third, said.texts())
            }
        }
    }

    @Test fun leavingTheNewRouteAtOnceIsToldInWholeSentencesToo() {
        for (pace in Pace.entries) {
            for (takes in listOf(0L, 1_500L, 2_500L, 6_000L, 14_000L)) {
                val said = heard(pace) { asked, from ->
                    delay(takes)
                    if (asked == 1) BicycleRoute(listOf(from, from.moved(0.0, 900.0)), 900.0, 200.0) else eastwards(from)
                }
                assertWhole("$pace after $takes ms", said)
                assertEquals("$pace after $takes ms: $said", NEW, said.last().text)
                // Left again before its words can be said, the first new route is not told any more.
                if (takes < 2_000) assertEquals("$pace after $takes ms: $said", listOf(NEW, NEW), said.texts())
            }
        }
    }

    @Test fun aTurnRightBehindTheBeginOfTheNewRouteDoesNotCutOffItsFirstWords() {
        for (pace in listOf(Pace.BICYCLE, Pace.CAR)) {
            for (takes in listOf(0L, 2_500L)) {
                val said = heard(pace, seconds = 45) { _, from ->
                    delay(takes)
                    eastwards(from, turnAfter = pace.metersPerSecond * (takes / 1_000 + 9))
                }
                assertWhole("$pace after $takes ms", said)
                assertTrue(
                    "$said",
                    said.any { it.text.startsWith("Neue Route. In ") && it.text.endsWith("rechts abbiegen auf Domstraße.") }
                )
            }
        }
    }

    @Test fun whoIsAtTheDestinationMeanwhileHearsItAfterTheWordsBefore() {
        for (pace in Pace.entries) {
            for (takes in listOf(0L, 2_200L, 4_000L)) {
                val said = heard(pace) { _, from ->
                    delay(takes)
                    eastwards(from, meters = 5 * pace.metersPerSecond)
                }
                assertWhole("$pace after $takes ms", said)
                assertEquals("$pace after $takes ms: $said", 1, said.count { it.text == "Ziel erreicht." })
                assertEquals("Ziel erreicht.", said.last().text)
            }
        }
    }

    @Test fun whoComesBackToTheRouteBeforeTheAnswerIsNotToldToBeAway() {
        for (pace in Pace.entries) {
            var away = 0
            // Away for just as long as it takes until a new route is asked for.
            val said = heard(pace, at = { meters ->
                if (meters >= 60 && ++away <= 7) {
                    start.moved(
                        60.0,
                        20 * pace.metersPerSecond
                    )
                } else {
                    start.moved(0.0, 20 * pace.metersPerSecond)
                }
            }) { _, from ->
                delay(1_800)
                error("offline from $from")
            }
            assertEquals("$pace", emptyList<String>(), said.texts())
        }
    }

    private companion object {
        const val AWAY = "Abseits der Route. Neue Route wird berechnet."
        const val NEW = "Neue Route. Dem Weg zum Ziel folgen."
    }
}
