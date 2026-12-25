package de.quervia.app.guidance

import android.app.Application
import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.LocationOutcome
import de.quervia.app.data.MapPoint
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * When a ride by bicycle or car is over: not on the other side of a building, a canal or the carriageway, and yet soon after the
 * rider is at the destination, however poor the position is there.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RideArrivalTest {
    private fun way(vararg places: Pair<Double, Double>) = way(places.toList(), 5.0)

    /** Past the destination on the other side, [across] metres away, over a bridge and back to it. */
    private fun canal(across: Double, bridge: Double = 300.0) = way(0.0 to -200.0, 0.0 to bridge, across to bridge, across to 0.0)

    /** Through the destination, once around the block and to it again. */
    private val loop = way(0.0 to -200.0, 0.0 to 100.0, 80.0 to 100.0, 80.0 to -60.0, 0.0 to -60.0, 0.0 to 0.0)

    private fun stand(at: MapPoint, seconds: Int, left: Double = 0.0) = List(seconds) { Second(at, left) }

    /** Along the way with [speed] metres in a second, from [from] to [to] metres of it. */
    private fun along(route: BicycleRoute, speed: Double, from: Double = 0.0, to: Double = WalkLine(route).length): List<Second> {
        val line = WalkLine(route)
        return List(((to - from) / speed).toInt() + 1) { Second(line.at(from + it * speed), line.length - from - it * speed) }
    }

    /** With an error that is as large all the time, turns slowly and has a little noise on top. */
    private fun List<Second>.straying(meters: Double, angle: Double, random: Random = Random(1), turning: Double = 90.0) =
        mapIndexed { index, second ->
            val now = angle + index / turning
            fun noise() = random.nextDouble(-2.0, 2.0)
            Second(second.at, second.left, second.fix?.moved(meters * cos(now) + noise(), meters * sin(now) + noise()))
        }

    /** Without a position in the seconds that are [lost]. */
    private fun List<Second>.without(lost: (Int) -> Boolean) =
        mapIndexed { index, second -> if (lost(index)) Second(second.at, second.left, null) else second }

    /** The second in which "Ziel erreicht" is said, or null. */
    private fun end(route: BicycleRoute, pace: Pace, ride: List<Second>, accuracy: Double): Int? {
        val navigator = Navigator(route, pace)
        return ride.indices.firstOrNull { second ->
            val fix = ride[second].fix?.let { LocationOutcome.Fix(it, accuracy.toFloat(), false) }
            fix?.let { navigator.update(it, second * 1_000L) }?.arrived == true
        }
    }

    /** Over with at most [NEAR] metres left, more only as far as the position strays, and [SOON] seconds after getting there. */
    private fun assertEndsInTime(where: String, route: BicycleRoute, ride: List<Second>, accuracy: Double) = rides.forEach { pace ->
        ride.assertOverInTime("$where, $pace", end(route, pace, ride, accuracy), NEAR + 2 * accuracy, SOON)
    }

    private fun assertNotOver(where: String, route: BicycleRoute, ride: List<Second>, accuracy: Double) = rides.forEach { pace ->
        val end = end(route, pace, ride, accuracy)
        assertEquals("$where, $pace: over with ${end?.let { ride[it].left }} m left", null, end)
    }

    /** Each way at the speeds of a ride through the city, with errors in eight directions. */
    private fun ridden(route: BicycleRoute, errors: List<Double>, check: (String, List<Second>, Double) -> Unit) {
        for (speed in listOf(3.0, 5.0, 8.0, 14.0)) {
            for (error in errors) {
                for (eighth in 0..7) {
                    val ride = (along(route, speed) + stand(route.points.last(), 150)).straying(error, eighth * Math.PI / 4)
                    check("at $speed m/s, $error m off towards $eighth/8", ride, maxOf(5.0, error))
                }
            }
        }
    }

    @Test fun aRideIsNotOverOnTheOtherSideOfABuildingOrACanal() {
        for (across in listOf(12.0, 20.0, 24.0)) {
            for (route in listOf(canal(across), canal(across, bridge = 80.0))) {
                ridden(route, listOf(0.0, 6.0, 15.0, 25.0, 35.0)) { how, ride, accuracy ->
                    assertEndsInTime("$across m across, $how", route, ride, accuracy)
                }
            }
        }
    }

    @Test fun aLoopThatPassesTheDestinationEarlyIsDrivenToItsEnd() =
        ridden(loop, listOf(0.0, 6.0, 15.0, 25.0, 35.0)) { how, ride, accuracy -> assertEndsInTime("loop, $how", loop, ride, accuracy) }

    @Test fun aRideEndsAlsoWithAPoorPositionAtTheDestination() {
        val corner = way(0.0 to 0.0, 0.0 to 300.0, 20.0 to 300.0)
        for (route in listOf(way(0.0 to 0.0, 0.0 to 400.0), corner)) {
            ridden(route, listOf(0.0, 15.0, 25.0, 35.0)) { how, ride, accuracy -> assertEndsInTime(how, route, ride, accuracy) }
        }
    }

    @Test fun afterADropoutAtTheEndTheRideIsOver() {
        for (route in listOf(canal(20.0), loop, way(0.0 to 0.0, 0.0 to 400.0))) {
            ridden(route, listOf(0.0, 15.0, 35.0)) { how, ride, accuracy ->
                for (lost in listOf(60.0, 150.0, 250.0, 450.0)) {
                    val there = ride.indexOfFirst { it.left == 0.0 }
                    val gone = ride.without { ride[it].left <= lost && it <= there + 10 }
                    assertEndsInTime("$how, no position on the last $lost m", route, gone, accuracy)
                }
            }
        }
    }

    @Test fun whoCutsThroughToTheDestinationArrives() {
        for (across in listOf(12.0, 20.0, 40.0)) {
            val route = canal(across)
            for (accuracy in listOf(5.0, 15.0, 25.0, 35.0)) {
                // On the way until beside the destination, then straight over to it.
                val over = List(5) { Second(route.points.last().moved(-across * (1 - it / 5.0), 0.0), across) }
                val ride = along(route, 5.0, to = 200.0) + over + stand(route.points.last(), 150)
                assertEndsInTime("$across m across, $accuracy m", route, ride, accuracy)
            }
        }
    }

    @Test fun whoCrossesOverRightAtTheStartArrivesToo() {
        val block = way(0.0 to 0.0, 0.0 to 55.0, 30.0 to 55.0, 30.0 to 0.0)
        for (speed in listOf(2.0, 5.0, 10.0)) {
            val over = along(way(0.0 to 0.0, 30.0 to 0.0), speed, to = 30.0 - speed).map { Second(it.at, 30.0) }
            for (error in listOf(0.0, 5.0, 15.0, 35.0)) {
                for (eighth in 0..7) {
                    val ride = (over + stand(block.points.last(), 300)).straying(error, eighth * Math.PI / 4)
                    assertEndsInTime("at $speed m/s, $error m off towards $eighth/8", block, ride, maxOf(5.0, error))
                }
            }
        }
    }

    @Test fun waitingAtATrafficLightAcrossFromTheDestinationDoesNotEndTheRide() {
        val route = canal(20.0)
        val waiting = along(route, 8.0, to = 200.0) + stand(WalkLine(route).at(200.0), 45, left = WalkLine(route).length - 200.0)
        for (error in listOf(0.0, 8.0, 15.0, 25.0)) {
            for (eighth in 0..7) assertNotOver("$error m", route, waiting.straying(error, eighth * Math.PI / 4), maxOf(5.0, error))
        }
    }

    @Test fun whoSetsOffFromBesideTheDestinationWithinAMinuteHasNotArrived() {
        val round = way(0.0 to 0.0, 0.0 to 80.0, 80.0 to 80.0, 80.0 to 0.0, 0.0 to 0.0)
        val building = way(0.0 to 0.0, 0.0 to 90.0, 14.0 to 90.0, 14.0 to 0.0)
        for (route in listOf(round, building)) {
            for (error in listOf(0.0, 6.0)) {
                for (eighth in 0..7) {
                    val waiting = stand(
                        route.points.first(),
                        45,
                        WalkLine(route).length
                    ) + along(route, 5.0) + stand(route.points.last(), 90)
                    val seen = waiting.straying(error, eighth * Math.PI / 4)
                    assertEndsInTime("$error m towards $eighth/8", route, seen, maxOf(5.0, error))
                }
            }
        }
    }

    @Test fun whoParksFiftyMetresBeforeTheDestinationIsGuidedToItOnFoot() {
        val route = way(0.0 to 0.0, 0.0 to 400.0)
        for (error in listOf(0.0, 10.0, 20.0)) {
            val parked = along(route, 8.0, to = 350.0) + stand(WalkLine(route).at(350.0), 300, left = 50.0)
            assertNotOver("$error m", route, parked.straying(error, Math.PI, turning = 1e9), maxOf(5.0, error))
            val walked = parked + along(route, 1.2, from = 350.0) + stand(route.points.last(), 60)
            assertEndsInTime("$error m, walked", route, walked.straying(error, Math.PI, turning = 1e9), maxOf(5.0, error))
        }
    }

    @Test fun inACourtyardOrCarParkBesideTheEndOfTheWayTheRideIsOver() {
        val route = way(0.0 to 0.0, 0.0 to 400.0)
        // Off the road before its end, at the end and a little behind it, up to 35 metres deep.
        for ((east, north) in listOf(20.0 to 385.0, 35.0 to 400.0, -35.0 to 400.0, 30.0 to 415.0)) {
            for (accuracy in listOf(5.0, 15.0, 35.0)) {
                val inside = route.points.first().moved(east, north)
                val ride = along(route, 5.0, to = minOf(north, 400.0)) + stand(inside, 150)
                assertEndsInTime("$east/$north, $accuracy m", route, ride, accuracy)
            }
        }
    }

    @Test fun whoLeavesOutADetourArrivesAfterAMinuteThoughAPositionStraysAhead() {
        // Past the destination, on to a far place and back on the same street; the rider stops at the destination at once.
        val route = way(0.0 to 0.0, 0.0 to 400.0, 0.0 to 200.0)
        for ((before, ahead) in listOf(0.0 to 12.0, 10.0 to 28.0)) {
            val parked = route.points.last().moved(0.0, -before)
            val stay = List(150) { Second(parked, 0.0, if (it == 30) parked.moved(0.0, ahead) else parked) }
            assertEndsInTime("$before m before it, $ahead m ahead", route, along(route, 5.0, to = 195.0 - before) + stay, 5.0)
        }
    }

    /** Past the destination, twelve metres across from it, with six hundred metres to go over the bridge. */
    private fun passing(vararg moves: Pair<Double, Int>): List<Second> {
        val line = WalkLine(canal(12.0))
        var along = 120.0
        return moves.flatMap { (speed, seconds) -> List(seconds) { Second(line.at(along), line.length - along).also { along += speed } } }
    }

    @Test fun whoGetsOnPastTheDestinationHoweverSlowlyHasNotArrived() {
        val queue = List(12) { listOf(0.0 to 18, 1.5 to 10) }.flatten().toTypedArray()
        val slowly = mapOf(
            "at 0.5 m/s" to passing(.5 to 300),
            "at 0.7 m/s" to passing(.7 to 230),
            "red light 20 m before it" to passing(5.0 to 12, 0.0 to 45, 1.5 to 60),
            "pulling away faster" to passing(5.0 to 12, 0.0 to 45, 4.0 to 30),
            "stop and go" to passing(*queue),
            "looking for parking" to passing(3.0 to 23, 0.0 to 25, 1.5 to 12, 0.0 to 25, 1.5 to 12, 0.0 to 25, 3.0 to 30)
        )
        for ((how, ride) in slowly) {
            for (accuracy in listOf(5.0, 8.0)) assertNotOver("$how, $accuracy m", canal(12.0), ride, accuracy)
        }
    }

    @Test fun aSmallBlockAroundTheDestinationIsDrivenToItsEnd() {
        val block = way(-60.0 to 0.0, 35.0 to 0.0, 35.0 to 35.0, 0.0 to 35.0, 0.0 to 0.0, 17.0 to 0.0)
        assertEndsInTime("at 0.8 m/s", block, along(block, .8) + stand(block.points.last(), 90), 8.0)
    }

    @Test fun aStrayPositionRightAfterTheFirstOneOrAfterAShortCutPassesNoTurn() {
        val route = way(0.0 to 0.0, 0.0 to 400.0, 20.0 to 400.0, 20.0 to -300.0, 200.0 to -300.0)
        for (pace in rides) {
            for (begin in listOf(0.0, 15.0, 25.0, 100.0)) {
                val navigator = Navigator(route, pace)
                val line = WalkLine(route)
                val left = List(3) { second ->
                    val at = line.at(begin + second * 5.0)
                    val seen = if (second == 1) at.moved(20.0, 0.0) else at
                    navigator.update(LocationOutcome.Fix(seen, 12f, false), second * 1_000L)!!.remainingMeters
                }
                assertEquals("$pace from $begin m", line.length - begin - 10, left.last(), 15.0)
            }
        }
        // Three legs side by side: over from the first to the second, and a stray position on the third a second later.
        val legs = way(0.0 to 0.0, 0.0 to 300.0, 20.0 to 300.0, 20.0 to 0.0, 40.0 to 0.0, 40.0 to 300.0)
        for (pace in rides) {
            val navigator = Navigator(legs, pace)
            val places = List(20) { 0.0 to 5.0 * it } + listOf(20.0 to 100.0, 20.0 to 95.0, 40.0 to 90.0, 20.0 to 85.0)
            val left = places.mapIndexed { second, (east, north) ->
                val at = legs.points.first().moved(east, north)
                navigator.update(LocationOutcome.Fix(at, 12f, false), second * 1_000L)!!.remainingMeters
            }
            assertEquals("$pace: over on the second leg", 415.0, left[21], 15.0)
            assertEquals("$pace: still on it", 405.0, left.last(), 15.0)
        }
    }

    @Test fun aPositionBetweenTwoCarriagewaysPassesNoTurn() {
        // Out on one carriageway, round at its end, back on the other one and far on from there.
        val places = listOf(0.0 to 0.0, 0.0 to 400.0, 20.0 to 400.0, 20.0 to -300.0, 200.0 to -300.0)
        val route = way(*places.toTypedArray()).let {
            val streets = listOf("Hinweg", "Wendeplatz", "Rückweg", "Domstraße")
            it.copy(steps = streets.mapIndexed { i, name -> RouteStep(if (i == 0) Turn.DEPART else Turn.RIGHT, name, it.points[i], 0.0) })
        }
        for (pace in rides) {
            var now = 0L
            val navigator = Navigator(route, pace)
            val announcer = turnAnnouncer(pace) { now }
            val said = along(route, 5.0, to = 420.0).mapIndexedNotNull { second, ridden ->
                now = second * 1_000L
                val seen = if (second == 30) ridden.at.moved(12.0, 0.0) else ridden.at
                navigator.update(LocationOutcome.Fix(seen, 12f, false), now)?.let { announcer.next(it) }
            }
            for (street in listOf("Wendeplatz", "Rückweg")) {
                assertTrue("$pace, $street: $said", said.any { it.text.startsWith("Jetzt") && street in it.text })
            }
        }
    }

    @Test fun aTurnRightBehindACrossingToTheOtherCarriagewayIsNamed() {
        // Two hundred metres out, twenty across, back past the crossing to a turn, and seventy more to the destination.
        val places = listOf(0.0 to 0.0, 0.0 to 200.0, 20.0 to 200.0, 20.0 to 60.0, -50.0 to 60.0)
        val corner = way(*places.toTypedArray()).points[3]
        for (speed in listOf(3.0, 5.0, 10.0)) {
            for (pace in rides) {
                val route = way(*places.toTypedArray()).let {
                    it.copy(
                        steps = listOf(RouteStep(Turn.DEPART, null, it.points[0], 360.0), RouteStep(Turn.RIGHT, "Domstraße", corner, 70.0))
                    )
                }
                val out = along(route, speed, to = 100.0)
                val over = along(way(0.0 to 100.0, 20.0 to 100.0), speed)
                var now = 0L
                val navigator = Navigator(route, pace)
                val announcer = turnAnnouncer(pace) { now }
                val said = (out + over + along(route, speed, from = 320.0, to = 355.0)).mapNotNull { second ->
                    now += 1_000
                    navigator.update(LocationOutcome.Fix(second.at, 5f, false), now)?.let { announcer.next(it) }
                }
                assertTrue("$pace at $speed m/s: $said", said.any { it.haptic == Haptic.RIGHT && "Domstraße" in it.text })
            }
        }
    }

    /** Each turn the rider comes to with a good position is named; nobody is left without an arrival, however poor it is. */
    @Test fun ridesThroughStreetsThatComeBackPastThemselvesLoseNoTurnAndNoArrival() {
        val rides = (1..RIDES).map { it to RandomRide(it) }
        val unnamed = rides.count { (seed, ride) ->
            val outcome = ride.ride()
            val where = "ride $seed, ${ride.pace} at ${ride.speed} m/s, ${ride.accuracy} m, crossing ${ride.crossing}"
            assertTrue("$where: over after ${outcome.after}", outcome.after != null && outcome.after <= SOON)
            assertTrue("$where: ${outcome.left} m left", outcome.left <= NEAR + 2 * ride.accuracy + ride.speed)
            ride.accuracy <= 5.0 && outcome.unnamed.isNotEmpty()
        }
        // A turn so near to a crossing or the destination that the arrival comes first, as it always did.
        assertTrue("$unnamed rides with an unnamed turn", unnamed <= RIDES / 1_000)
    }

    /** Rides over canals, around blocks and to dead ends, with a straying position, stops on the way and gaps. */
    @Test fun everyRideEndsNearTheDestinationAndSoonAfterItIsReached() {
        for (seed in 1..RIDES) {
            val random = Random(seed)
            val across = random.nextDouble(11.0, 60.0)
            val corner = way(0.0 to 0.0, 0.0 to 300.0, across to 300.0)
            val route = listOf(canal(across, random.nextDouble(60.0, 400.0)), loop, corner).random(random)
            val length = WalkLine(route).length
            val accuracy = random.nextDouble(4.0, 35.0)
            val stop = random.nextDouble(length)
            val speed = random.nextDouble(2.0, 14.0)
            val ride = along(route, speed, to = stop) + stand(WalkLine(route).at(stop), random.nextInt(25), length - stop) +
                along(route, speed, from = stop) + stand(route.points.last(), 150)
            val gap = random.nextInt(ride.size).let { it..it + random.nextInt(40) }.takeIf { random.nextBoolean() }
            val seen = ride.without { gap != null && it in gap }
            val strays = random.nextDouble(.8) * accuracy
            assertEndsInTime("ride $seed, $accuracy m", route, seen.straying(strays, random.nextDouble(6.3), random), accuracy)
        }
    }

    private companion object {
        val rides = listOf(Pace.BICYCLE, Pace.CAR)
        const val RIDES = 4_000

        /** Metres of the way that may be left at the end; as much more as a straying position hides. */
        const val NEAR = 50.0

        /** Seconds with a position until someone at the destination is told so. */
        const val SOON = 75
    }
}
