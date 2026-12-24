package de.quervia.app.guidance

import android.app.Application
import de.quervia.app.data.LocationOutcome
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What is said on foot, heard along walks the gateway really plans, from a slow walker to a hurried one. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class WalkAnnouncerTest {
    private val speeds = listOf(.8, 1.0, 1.2, 1.4, 1.6, 1.9)

    private fun everyWalk(check: (where: String, walk: RecordedWalk, speed: Double, told: List<Told>) -> Unit) {
        for (walk in RecordedWalk.entries) {
            for (speed in speeds) check("$walk at $speed m/s", walk, speed, walk(walk.route, { speed }))
        }
    }

    /** Only the arrival, which ends the guidance, and a manoeuvre less than five metres ahead do not wait for the words before. */
    private fun assertNothingCutOff(where: String, told: List<Told>) {
        told.filter { it.spoken && !it.progress.arrived }.zipWithNext { said, next ->
            assertTrue("$where: „${next.text}“ cuts off „${said.text}“", next.seconds >= said.until || next.ahead <= 5.0)
        }
    }

    @Test fun aWalkToTheCastleIsHeardLikeThis() {
        assertEquals(
            listOf(
                0 to "Navigation gestartet. In 150 Metern rechts abbiegen auf Zwingerstraße.",
                103 to "In 30 Metern rechts abbiegen auf Zwingerstraße.",
                123 to "Jetzt rechts abbiegen auf Zwingerstraße, dann in 20 Metern leicht links auf Burgweg.",
                140 to "Jetzt leicht links auf Burgweg.",
                344 to "In 40 Metern weiter auf die Treppe.",
                364 to "Jetzt weiter auf die Treppe, dann in 30 Metern rechts abbiegen auf die Treppe.",
                391 to "Jetzt rechts abbiegen auf die Treppe.",
                413 to "In 40 Metern links abbiegen auf Altan.",
                433 to "Jetzt links abbiegen auf Altan.",
                497 to "Ziel erreicht."
            ),
            walk(RecordedWalk.HEIDELBERG.route, { 1.2 }).map { it.seconds.toInt() to it.text }
        )
    }

    @Test fun atASteadyPaceNoAnnouncementCutsOffTheOneBefore() = everyWalk { where, _, _, told ->
        told.filter { it.spoken && !it.progress.arrived }.zipWithNext { said, next ->
            assertTrue("$where: „${next.text}“ cuts off „${said.text}“", next.seconds >= said.until)
        }
    }

    @Test fun everyManoeuvreIsSaidInItsTurnAndInTime() = everyWalk { where, walk, speed, told ->
        val now = told.filter { "Jetzt " in it.text }
        val todo = manoeuvres(walk.route)
        assertTrue("$where: ${now.size} of ${todo.size}", now.size >= todo.count { (_, at) -> at < told.last().along })
        now.forEachIndexed { index, said ->
            val (step, at) = todo[index]
            val words = "Jetzt ${step.toDo()}"
            // Of three and more in one sentence only the last is said in full.
            assertTrue("$where: „${said.text}“ instead of „${spoken(step)}“", step.toDo() in said.text.substringBefore(", dann "))
            val before = todo.getOrNull(index - 1)?.second ?: 0.0
            assertTrue(
                "$where: „${said.text}“ ${at - said.along} m ahead",
                said.along >= before && at - said.along <= Pace.WALK.announcing.now.endInclusive + ROUNDING
            )
            if (said.spoken) {
                // What to do has to be heard by then; the street's name may follow.
                val heard = said.along + speechSeconds(words) * speed
                assertTrue("$where: „${said.text}“ is heard ${heard - at} m past it", heard <= at + 1)
            } else {
                val named = now.take(index).last { it.spoken }
                assertTrue("$where: „${said.text}“ was not said before", step.toDo() in named.text.substringAfter(", dann "))
            }
        }
    }

    @Test fun stairsAreNeverPassedInSilence() = everyWalk { where, walk, _, told ->
        val aloud = told.filter { it.spoken }
        for ((stairs, at) in manoeuvres(walk.route).filter { (step, _) -> step.way == Way.STAIRS }) {
            assertTrue(
                "$where: stairs at ${at.toInt()} m",
                aloud.any { it.along in at - 60..at && stairs.toDo() in it.text }
            )
        }
    }

    @Test fun aWalkerWhoStopsAndAPositionThatWandersHearNothingTwiceOrCutOff() {
        for (walk in RecordedWalk.entries) {
            for (seed in 1..20) {
                val where = "$walk, walker $seed"
                val random = Random(seed)
                val steps = List(7_200) { random.nextDouble(.4, 2.0) }
                val aside = List(7_200) { random.nextDouble(-4.0, 4.0) }
                // Every five minutes the walker looks at a shop window for one.
                val told = walk(walk.route, { if (it % 300 >= 240) 0.0 else steps[it] }, { aside[it] })
                assertNothingCutOff(where, told)
                val now = told.filter { it.spoken && "Jetzt " in it.text }.map { it.text }
                val todo = manoeuvres(walk.route)
                assertTrue("$where: $now", now.size <= todo.size)
                // Each one is named by the time the walker is there, however the position wanders.
                for ((step, at) in todo) {
                    val named = told.any { it.spoken && it.along in at - 70..at + WANDERS && step.toDo() in it.text }
                    assertTrue("$where: ${spoken(step)} at $at m is missing in ${told.map { it.along.toInt() to it.text }}", named)
                }
                assertTrue("$where: ${told.last().text}", told.last().text.endsWith("Ziel erreicht."))
            }
        }
    }

    @Test fun standingBeforeATurnItIsSaidOnce() {
        val route = RecordedWalk.HEIDELBERG.route
        val navigator = Navigator(route, Pace.WALK)
        var time = 0L
        val announcer = turnAnnouncer(Pace.WALK) { time }
        fun stand() =
            navigator.update(LocationOutcome.Fix(WalkLine(route).at(150.0), 5f, false))!!.let(announcer::next).also { time += 1_000 }
        assertEquals(
            "Navigation gestartet. Jetzt rechts abbiegen auf Zwingerstraße, dann in 20 Metern leicht links auf Burgweg.",
            stand()?.text
        )
        repeat(120) { assertNull(stand()) }
    }

    @Test fun aNewRouteGoesOnAtTheWalkersSpeed() {
        var time = 0L
        val announcer = turnAnnouncer(Pace.WALK, "Neue Route.", initialSpeed = 1.7) { time }
        val progress = Navigator(RecordedWalk.HEIDELBERG.route, Pace.WALK)
            .update(LocationOutcome.Fix(RecordedWalk.HEIDELBERG.route.points.first(), 5f, false))!!
        assertEquals("Neue Route. In 150 Metern rechts abbiegen auf Zwingerstraße.", announcer.next(progress)?.text)
        assertEquals(1.7, announcer.speed, 0.0)
    }

    /** The least that is said of a step. */
    private fun RouteStep.toDo() = when (turn) {
        Turn.LEFT -> "links"
        Turn.RIGHT -> "rechts"
        Turn.CONTINUE -> "reppe"
        else -> instruction().lowercase().substringBefore(" auf ")
    }

    private companion object {
        /** A position this far beside the way may be this far ahead on it at a corner. */
        const val WANDERS = 8.0

        /** The test measures the route on a flat map, the guidance on the sphere. */
        const val ROUNDING = .1
    }
}
