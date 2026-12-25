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

    private class Said(val text: String, val at: Long, val haptic: Haptic?) {
        var cut = false
        override fun toString() = "$at: ${text.ifEmpty { "(felt)" }}${if (cut) " (cut off)" else ""}"
    }

    /** Takes as long for its words as a voice, and new words cut off the ones before. */
    private class Voice(private val clock: () -> Long) : Guidance {
        val said = mutableListOf<Said>()
        val felt = mutableListOf<Said>()
        private var until = 0L
        override val speaking get() = clock() < until
        override fun announce(announcement: Announcement, speak: Boolean) {
            if (!speak) {
                felt += Said("", clock(), announcement.haptic)
                return
            }
            if (speaking) said.last().cut = true
            said += Said(announcement.text, clock(), announcement.haptic)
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
        speed: Double = pace.metersPerSecond,
        seconds: Int = 150,
        at: (Double) -> MapPoint = { start.moved(it, 20 * speed) },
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
                val meters = second * speed
                val off = meters - 20 * speed
                fixes.emit(LocationOutcome.Fix(if (off <= 0) start.moved(0.0, meters) else at(off), 5f, false))
                advanceTimeBy(1_000)
            }
            session.stop()
        }
        return (voice.said + voice.felt).sortedBy { it.at }.filter { it.at > 0 }
    }

    private fun assertWhole(where: String, said: List<Said>) = assertTrue("$where: $said", said.none { it.cut })

    /** What is heard; what is only felt has no words. */
    private fun List<Said>.texts() = map { it.text }.filter { it.isNotEmpty() }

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

    /** The first turn [after] seconds from where the new route is asked for, which the rider then takes, and all that is said. */
    private fun turning(pace: Pace, speed: Double, takes: Long, after: Double): Pair<Long, List<Said>> {
        var off = 0.0
        var corner = Double.MAX_VALUE
        val seen = { meters: Double ->
            off = meters
            start.moved(minOf(meters, corner), 20 * speed - maxOf(0.0, meters - corner))
        }
        val said = heard(pace, speed, seconds = 100, at = seen) { _, from ->
            corner = off + speed * after
            delay(takes)
            eastwards(from, turnAfter = speed * after)
        }
        return ((20 + corner / speed) * 1_000).toLong() to said
    }

    @Test fun wordsWaitingForOthersCostNoTurnAndNoVibration() {
        val rides = listOf(Pace.BICYCLE to 5.0, Pace.BICYCLE to 8.0, Pace.CAR to 9.0, Pace.CAR to 14.0, Pace.WALK to 2.0)
        for ((pace, speed) in rides) {
            for (takes in listOf(0L, 1_500L, 2_800L, 4_000L, 5_000L)) {
                // Only a turn still ahead by a second and a half when the answer comes.
                for (after in (4..14).filter { it * 1_000 >= takes + 1_500 }) {
                    val (turn, said) = turning(pace, speed, takes, after.toDouble())
                    val how = "$pace at $speed m/s after $takes ms, turn after $after s at $turn: $said"
                    assertTrue(how, said.any { it.at < turn && "rechts abbiegen auf Domstraße" in it.text })
                    assertEquals(how, 1, said.count { it.at < turn && it.haptic == Haptic.RIGHT })
                    // Only words about being away give way, and only to a turn that is near.
                    assertTrue(how, said.zipWithNext().all { (cut, next) -> !cut.cut || (cut.text == AWAY && turn - next.at <= 6_000) })
                }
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
            val aside = { meters: Double -> start.moved(if (meters >= 60 && ++away <= 7) 60.0 else 0.0, 20 * pace.metersPerSecond) }
            val said = heard(pace, at = aside) { _, from ->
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
