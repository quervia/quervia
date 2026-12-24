package de.quervia.app.guidance

import android.app.Application
import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.LocationOutcome
import de.quervia.app.data.MapPoint
import kotlin.math.cos
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * What holds on foot for any sequence of steps at any speed [Pace.WALK] allows: each manoeuvre is named aloud before it is reached,
 * what is named is what comes next, in its order, and no words are cut off without need.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class WalkSequencesTest {
    private val speeds = listOf(.7, 1.0, 1.2, 1.4, 1.9, 2.5, 3.0, 4.0)

    @Test fun aThirdTurnRightBehindTheSecondIsNamedBeforeItIsReached() {
        val route = steps(100.0 to null, 5.0 to Turn.RIGHT, 3.0 to Turn.LEFT, 100.0 to Turn.RIGHT)
        for (speed in speeds) assertGuided("three turns at $speed m/s", route, speed)
    }

    @Test fun stairsAtTheStartAreNamed() {
        for (speed in speeds) {
            val told = assertGuided("at $speed m/s", steps(20.0 to Turn.DEPART, 80.0 to Turn.RIGHT), speed)
            assertTrue("$speed m/s: ${told.first().text}", "Treppe" in told.first().text)
        }
    }

    @Test fun stairsOrATurnInTheLastMetresAreNamed() {
        for (last in listOf(Turn.CONTINUE, Turn.RIGHT)) {
            for (meters in listOf(3.0, 4.0, 8.0, 14.0, 16.0, 20.0)) {
                for (speed in speeds) {
                    assertGuided("$last $meters m before the end at $speed m/s", steps(96.0 to null, meters to last), speed)
                }
            }
        }
    }

    @Test fun anySequenceOfStepsIsNamedInTimeAndInOrder() {
        for (seed in 1..SEQUENCES) {
            val random = Random(seed)
            val route = steps(*sequence(random))
            for (speed in speeds + random.nextDouble(.7, 4.0)) assertGuided("sequence $seed at $speed m/s", route, speed)
        }
    }

    @Test fun theRecordedWalksAreNamedInTimeAndInOrder() {
        for (walk in RecordedWalk.entries) {
            for (speed in speeds) assertGuided("$walk at $speed m/s", walk.route, speed)
        }
    }

    /** Mostly short steps, as at crossings with islands, passages and stairs with landings, now and then a longer one. */
    private fun sequence(random: Random): Array<Pair<Double, Turn?>> {
        val first = random.nextDouble(3.0, 60.0) to (if (random.nextInt(4) == 0) Turn.DEPART else null)
        val rest = List(random.nextInt(2, 11)) {
            val meters = if (random.nextInt(4) > 0) random.nextDouble(3.0, 16.0) else random.nextDouble(16.0, 90.0)
            meters to if (random.nextInt(3) == 0) Turn.CONTINUE else Turn.RIGHT
        }
        return arrayOf(first, *rest.toTypedArray())
    }

    /**
     * A way of steps, each with its metres: [Turn.DEPART] and [Turn.CONTINUE] lead onto stairs, null starts on a street, and any
     * other turn is right and left in turn, so that the way never comes back to itself.
     */
    private fun steps(vararg steps: Pair<Double, Turn?>): BicycleRoute {
        var at = MapPoint(50.9413, 6.9583)
        var north = true
        val points = mutableListOf(at)
        val made = steps.mapIndexed { index, (meters, turn) ->
            val stairs = turn == Turn.CONTINUE || turn == Turn.DEPART
            if (turn != null && !stairs) north = !north
            val step = RouteStep(
                turn = when {
                    turn == null -> Turn.DEPART
                    stairs -> turn
                    north -> Turn.LEFT
                    else -> Turn.RIGHT
                },
                street = "Straße Nummer $index".takeIf { !stairs && index % 2 == 0 },
                point = at,
                meters = meters,
                way = Way.STAIRS.takeIf { stairs }
            )
            at = if (north) {
                MapPoint(at.latitude + meters / PER_DEGREE, at.longitude)
            } else {
                MapPoint(at.latitude, at.longitude + meters / (PER_DEGREE * cos(Math.toRadians(at.latitude))))
            }
            points += at
            step
        }
        return BicycleRoute(points, steps.sumOf { it.first }, steps.sumOf { it.first } / 1.2, made)
    }

    /** What there is to do from the start, stairs at the very start included, and where. */
    private fun toDo(route: BicycleRoute): List<Pair<RouteStep, Double>> {
        val start = route.steps.first()
        return listOfNotNull((start to 0.0).takeIf { !start.goesOn }) + manoeuvres(route).filter { (step, _) -> step !== start }
    }

    private fun assertGuided(where: String, route: BicycleRoute, speed: Double): List<Told> {
        val told = walk(route, { speed })
        val heard = "$where: ${told.map { it.along.toInt() to it.text }}"
        val todo = toDo(route)
        val hearing = Hearing(heard, todo, speed)
        told.forEach(hearing::hear)
        for ((step, at) in todo) {
            val until = hearing.named[step] ?: throw AssertionError("$step at $at m is never named, $heard")
            // The first words also say that the guidance has started, which a manoeuvre in the first metres cannot wait for.
            assertTrue("$step at $at m is heard at $until m, $heard", speed > HURRIED || at <= FIRST_METERS || until <= at + 1)
            // A heads-up alone is not enough at a walker's speed: when it is time, "Jetzt …" says it, or it is felt.
            assertTrue("only a heads-up for $step at $at m, $heard", speed > HURRIED || step in hearing.acted)
        }
        assertEquals(heard, listOf(told.last()), told.filter { it.progress.arrived })
        return told
    }

    /** Listens to a walk with [todo] at [speed]: up to where the words for each manoeuvre [named] it, and which came in time. */
    private inner class Hearing(private val where: String, private val todo: List<Pair<RouteStep, Double>>, private val speed: Double) {
        val named = mutableMapOf<RouteStep, Double>()
        val acted = mutableSetOf<RouteStep>()
        private var before: Told? = null

        fun hear(said: Told) = if (said.spoken) aloud(said) else felt(said)

        /** Only felt: allowed for what was named already. */
        private fun felt(said: Told) {
            val step = said.progress.ahead.first { (step, _) -> !step.goesOn }.first
            assertTrue("„${said.text}“ was never aloud, $where", step in named || step.turn == Turn.ARRIVE)
            acted += step
        }

        private fun aloud(said: Told) {
            val ahead = said.progress.ahead.mapNotNull { (step, meters) ->
                todo.firstOrNull { it.first === step }?.also { (_, at) ->
                    assertEquals("$step, $where", at, maxOf(at, said.along + meters), .5)
                }
            }
            val news = said.names().mapIndexed { index, name -> names(said, name, ahead.getOrNull(index)) }.any { it }
            // The next thing to do is that close, and something in the sentence was not named before.
            val close = news && ahead.first().second - said.along <= maxOf(LATEST, speed * LATEST_SECONDS)
            val cutOff = before?.takeIf { said.seconds < it.until }
            assertTrue("„${said.text}“ cuts off „${cutOff?.text}“, $where", cutOff == null || close || said.progress.arrived)
            before = said
        }

        /** Whether [name] in the words [said] is new; it has to mean [next]. */
        private fun names(said: Told, name: String, next: Pair<RouteStep, Double>?): Boolean {
            val (step, at) = next ?: throw AssertionError("„${said.text}“ names more than there is, $where")
            assertTrue("„${said.text}“ at ${said.along} m, but next is $step at $at m, $where", name.means(step))
            if (!said.text.removePrefix(STARTED).startsWith("In ") || at - said.along <= NEAR) acted += step
            val until = said.along + speechSeconds(said.text.substringBefore(name) + name.substringBefore(" auf ")) * speed
            return named.putIfAbsent(step, until) == null
        }
    }

    /** The manoeuvres an announcement names, in order, without how far ahead they are. */
    private fun Told.names(): List<String> = text.removePrefix(STARTED).removeSuffix(".").split(", dann ")
        .filter { it !in NOT_TO_DO }.map { it.removePrefix("Jetzt ").replace(DISTANCE, "") }

    private fun String.means(step: RouteStep): Boolean {
        val way = when (step.turn) {
            Turn.LEFT, Turn.SLIGHT_LEFT, Turn.SHARP_LEFT -> "links" in this
            Turn.RIGHT, Turn.SLIGHT_RIGHT, Turn.SHARP_RIGHT -> "rechts" in this
            else -> "links" !in this && "rechts" !in this
        }
        return way && (step.way != Way.STAIRS || "reppe" in this)
    }

    private companion object {
        const val SEQUENCES = 2_000
        const val STARTED = "Navigation gestartet. "
        const val PER_DEGREE = 111_195.0

        /** Faster than this nobody walks: there only the beginning of the words has to come before the manoeuvre. */
        const val HURRIED = 1.9
        const val FIRST_METERS = 12.0

        /** "In 20 Metern …" says when to act as well as "Jetzt …" does. */
        const val NEAR = 20.0

        /** Only words that name something new do not wait for those before, and only this close to what they begin with. */
        const val LATEST = 5.0
        const val LATEST_SECONDS = 2.5
        val NOT_TO_DO = setOf("Ziel erreicht", "ist das Ziel erreicht", "Dem Weg zum Ziel folgen")
        val DISTANCE = Regex("^[Ii]n \\S+ (Metern|Kilometern|Kilometer) ")
    }
}

/** How many metres of the way the walker really has left when it is said to be over; null if it never is. */
private fun leftAtArrival(route: BicycleRoute, fixes: List<LocationOutcome.Fix>): Double? {
    val navigator = Navigator(route, Pace.WALK)
    val arrived = fixes.indexOfFirst { navigator.update(it)!!.arrived }
    return (WalkLine(route).length - arrived * STEP).coerceAtLeast(0.0).takeIf { arrived >= 0 }
}

/** Metres between two positions. */
private const val STEP = 1.2

/** When a walk is over: by the way that is left, not by the straight line through a building. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class WalkArrivalTest {
    /** 60 metres north, 12 east around a building and 60 back south. */
    private val around = MapPoint(50.9413, 6.9583).let { from ->
        val north = from.latitude + 60 / 111_195.0
        val east = from.longitude + 12 / (111_195.0 * cos(Math.toRadians(from.latitude)))
        BicycleRoute(listOf(from, MapPoint(north, from.longitude), MapPoint(north, east), MapPoint(from.latitude, east)), 132.0, 110.0)
    }

    private fun fixes(route: BicycleRoute, accuracy: Float, aside: (Int) -> Double): List<LocationOutcome.Fix> {
        val line = WalkLine(route)
        val on = (0..(line.length / STEP).toInt()).map { line.at(it * STEP, aside(it)) }
        // Then the walker stands at the destination for a minute.
        val there = List(60) { line.at(line.length, aside(it)) }
        return (on + there).map { LocationOutcome.Fix(it, accuracy, false) }
    }

    @Test fun aWalkAroundABuildingIsNotOverOnItsOtherSide() {
        val left = checkNotNull(leftAtArrival(around, fixes(around, 5f) { 0.0 }))
        assertTrue("$left m left", left <= 30)
    }

    @Test fun aPositionThatStraysTowardsTheOtherSideDoesNotEndItEither() {
        // To the right of the way lies the building, and beyond it the way back.
        val left = checkNotNull(leftAtArrival(around, fixes(around, 10f) { 7.0 }))
        assertTrue("$left m left", left <= 30)
    }

    @Test fun withAPoorPositionTheWalkStillEnds() {
        for (walk in RecordedWalk.entries) {
            for (seed in 1..20) {
                val random = Random(seed)
                val route = walk.route
                val left = leftAtArrival(route, fixes(route, 20f) { random.nextDouble(-14.0, 14.0) })
                assertTrue("$walk $seed: $left m left", left != null && left <= 45)
            }
        }
    }

    @Test fun whoCutsThroughTheBuildingArrivesThere() {
        val fixes = listOf(around.points.first(), around.points.last()).map { LocationOutcome.Fix(it, 5f, false) }
        assertTrue(leftAtArrival(around, fixes) != null)
    }
}
