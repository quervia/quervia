package de.quervia.app.guidance

import android.app.Application
import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.LocationOutcome
import de.quervia.app.data.MapPoint
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * When a walk is over: once, not before the walker is near the destination on foot, and soon after they are there, also when the
 * position strays or is missing for a while and when they leave the way for a shortcut.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class WalkArrivalTest {
    private val from = MapPoint(50.9413, 6.9583)

    /** [from] moved by metres to the [east] and [north]. */
    private fun MapPoint.moved(east: Double, north: Double) =
        MapPoint(latitude + north / PER_DEGREE, longitude + east / (PER_DEGREE * cos(Math.toRadians(latitude))))

    /** A way through places given in metres east and north of its start. */
    private fun way(vararg places: Pair<Double, Double>): BicycleRoute {
        val meters = places.toList().zipWithNext { a, b -> hypot(b.first - a.first, b.second - a.second) }.sum()
        return BicycleRoute(places.map { (east, north) -> from.moved(east, north) }, meters, meters / STEP)
    }

    /** North, [across] to the east around a building and back south. */
    private fun around(across: Double, deep: Double = 60.0) = way(0.0 to 0.0, 0.0 to deep, across to deep, across to 0.0)

    /** A second of a walk: where the walker is, how much of the way is left from there, and the position the device gives, if any. */
    private class Second(val at: MapPoint, val left: Double, val fix: MapPoint?)

    /** The second the arrival is said, once in all the walk; null if it never is. */
    private fun end(where: String, route: BicycleRoute, walk: List<Second>, accuracy: Float): Int? {
        val navigator = Navigator(route, Pace.WALK)
        var second = 0
        val announcer = turnAnnouncer(Pace.WALK) { second * 1_000L }
        val ends = walk.indices.filter {
            second = it
            val fix = walk[it].fix?.let { at -> LocationOutcome.Fix(at, accuracy, false) }
            val progress = fix?.let { navigator.update(it, second * 1_000L) }
            progress != null && announcer.next(progress) != null && progress.arrived
        }
        assertTrue("$where: over at $ends", ends.size <= 1)
        return ends.firstOrNull()
    }

    private fun assertEndsInTime(where: String, route: BicycleRoute, walk: List<Second>, accuracy: Float) {
        val there = walk.indexOfFirst { it.left == 0.0 && it.fix != null }
        val end = end(where, route, walk, accuracy) ?: throw AssertionError("$where: never over")
        assertTrue("$where: over after $end s with ${walk[end].left} m left, there after $there s", walk[end].left <= NEAR + 2 * accuracy)
        val waited = (there..end).count { walk[it].fix != null }
        assertTrue("$where: over after $end s, there after $there s, $waited of them with a position", waited <= SOON)
    }

    /** Along the way a step a second, [drift] metres east and north beside it, then two minutes at the destination. */
    private fun along(route: BicycleRoute, drift: Pair<Double, Double>, step: Double = STEP): List<Second> {
        val line = WalkLine(route)
        return List((line.length / step).toInt() + 1 + WAITS) {
            val at = minOf(it * step, line.length)
            Second(line.at(at), line.length - at, line.at(at).moved(drift.first, drift.second))
        }
    }

    @Test fun whoCutsThroughToTheDestinationOrGetsThePositionBackThereArrives() {
        for (across in listOf(12.0, 20.0)) {
            val route = around(across)
            for (accuracy in listOf(5f, 15f, 25f, 35f)) {
                val walk = List(WAITS) { if (it == 0) Second(route.points.first(), 1.0, route.points.first()) else null }
                    .map { it ?: Second(route.points.last(), 0.0, route.points.last()) }
                assertEndsInTime("$across m across, $accuracy m", route, walk, accuracy)
            }
        }
    }

    @Test fun aWalkAroundABuildingOrAFenceIsNotOverOnItsOtherSide() {
        val fence = way(0.0 to 0.0, 114.5 to 0.0, 114.5 to 6.0, 100.0 to 6.0)
        for (step in listOf(.7, 1.2, 1.9)) {
            assertEndsInTime("fence at $step m/s", fence, along(fence, 0.0 to 4.0, step), 10f)
            for (drift in listOf(-7.0, 0.0, 4.0, 7.0)) {
                assertEndsInTime("building, $drift m at $step m/s", around(12.0), along(around(12.0), drift to 0.0, step), 10f)
            }
        }
    }

    @Test fun aPauseOnTheOtherSideOfTheBuildingDoesNotEndTheWalk() {
        val route = around(12.0)
        val walk = along(route, 0.0 to 0.0)
        assertEndsInTime("a pause", route, walk.take(4) + List(300) { walk[4] } + walk.drop(4), 8f)
    }

    @Test fun whoStillStandsAtAStartBesideTheDestinationHasNotArrived() {
        val routes = mapOf(
            "a round walk" to way(0.0 to 0.0, 0.0 to 80.0, 80.0 to 80.0, 80.0 to 0.0, 0.0 to 0.0),
            "an entrance behind the wall" to around(12.0)
        )
        for ((where, route) in routes) {
            for (accuracy in listOf(5f, 15f, 25f)) {
                for (drift in listOf(0.0 to 0.0, 7.0 to 0.0, 0.0 to -7.0)) {
                    val walk = along(route, drift)
                    assertEndsInTime("$where, $drift, $accuracy m", route, List(300) { walk[0] } + walk, accuracy)
                }
            }
        }
    }

    @Test fun afterAGapInTheMiddleOfTheWayTheGuidanceGoesOnAtOnce() {
        val route = way(0.0 to 0.0, 0.0 to 400.0)
        val navigator = Navigator(route, Pace.WALK)
        val line = WalkLine(route)
        navigator.update(LocationOutcome.Fix(line.at(20.0), 10f, false), 0)
        val progress = navigator.update(LocationOutcome.Fix(line.at(140.0), 10f, false), 100_000)!!
        assertEquals(260.0, progress.remainingMeters, 1.0)
    }

    /**
     * A walk at a random speed with a straying position. Now and then it is missing for a while, the walker stands still, or they
     * leave the way and come back to it farther along; not in the first metres, where start and destination may lie closer together than
     * a poor position can tell apart: nothing then says whether the walker went over or still stands there.
     */
    private fun randomWalk(route: BicycleRoute, random: Random, accuracy: Double): List<Second> {
        val line = WalkLine(route)
        val step = random.nextDouble(.7, 1.9)
        val cut = random.nextDouble(SET_OFF, line.length).let { it to random.nextDouble(it, line.length) }.takeIf { random.nextBoolean() }
        val waits = if (random.nextInt(4) == 0) random.nextInt(120) else 0
        val setOff = waits + (SET_OFF / step).toInt() + 1
        val gap = random.nextInt(200).let { setOff + it..setOff + it + random.nextInt(120) }.takeIf { random.nextBoolean() }
        val pause = random.nextInt(200).let { it..it + random.nextInt(25) }
        val turn = random.nextDouble(6.3)
        val strays = random.nextDouble(.8) * accuracy
        val walk = mutableListOf<Second>()
        fun stand(at: MapPoint, left: Double) {
            val second = walk.size
            // The error of a position turns slowly, with a little noise on top.
            val angle = turn + second / 90.0
            val fix = at.moved(strays * cos(angle) + random.nextDouble(-2.0, 2.0), strays * sin(angle) + random.nextDouble(-2.0, 2.0))
            walk += Second(at, left, fix.takeIf { gap == null || second !in gap })
        }
        var along = 0.0
        repeat(waits) { stand(line.at(0.0), line.length) }
        while (along < line.length) {
            stand(line.at(along), line.length - along)
            if (walk.size in pause) continue
            along += step
            if (cut != null && along >= cut.first && along < cut.second) {
                val over = BicycleRoute(listOf(line.at(cut.first), line.at(cut.second)), 0.0, 0.0).let(::WalkLine)
                val seconds = (over.length / step).toInt()
                for (n in 1..seconds) {
                    val share = n / (seconds + 1.0)
                    val at = over.at(over.length * share)
                    // Off the way: as far to the destination as over the end of the shortcut.
                    stand(at, line.length - cut.second + (1 - share) * seconds * step)
                }
                along = cut.second
            }
        }
        repeat(WAITS + 120) { stand(line.at(line.length), 0.0) }
        return walk
    }

    @Test fun everyWalkEndsOnceNearTheDestinationAndSoonAfterItIsReached() {
        for (seed in 1..WALKS) {
            val random = Random(seed)
            val recorded = random.nextInt(8) == 0
            val route = if (recorded) {
                RecordedWalk.entries.random(
                    random
                ).route
            } else {
                around(random.nextDouble(11.0, 40.0), random.nextDouble(20.0, 90.0))
            }
            val accuracy = random.nextDouble(4.0, 25.0)
            assertEndsInTime("walk $seed, ${accuracy.toInt()} m", route, randomWalk(route, random, accuracy), accuracy.toFloat())
        }
    }

    private companion object {
        const val PER_DEGREE = 111_195.0
        const val SET_OFF = 15.0
        const val WALKS = 4_000

        /** Metres in a second. */
        const val STEP = 1.2

        /** Seconds at the destination. */
        const val WAITS = 120

        /** Metres of the way that may be left at the end; as much more as a straying position hides, on the way and on a shortcut. */
        const val NEAR = 30.0

        /** Seconds with a position at the destination. */
        const val SOON = 60
    }
}
