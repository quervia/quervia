package de.quervia.app.guidance

import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.LocationOutcome
import de.quervia.app.data.MapPoint
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.random.Random

/**
 * A ride along streets that come back past themselves, each turn onto a street of its own name. Every other rider crosses straight
 * over to a later stretch of the way somewhere; all of them stand at the destination for five minutes at the end.
 */
internal class RandomRide(seed: Int) {
    private val random = Random(seed)
    private val places = buildList {
        var east = 0.0
        var north = 0.0
        add(east to north)
        var up = true
        repeat(random.nextInt(1, 4)) {
            north += (if (up) 1 else -1) * random.nextDouble(40.0, 350.0)
            add(east to north)
            east += random.nextDouble(12.0, 60.0)
            add(east to north)
            up = !up
        }
        if (random.nextBoolean()) add(east to north + (if (up) 1 else -1) * random.nextDouble(20.0, 300.0))
    }
    val pace = if (random.nextBoolean()) Pace.BICYCLE else Pace.CAR
    val speed = random.nextDouble(2.0, 14.0)
    val accuracy = if (random.nextBoolean()) 5.0 else random.nextDouble(5.0, 35.0)
    private val lengths = places.zipWithNext { a, b -> hypot(b.first - a.first, b.second - a.second) }.runningFold(0.0, Double::plus)
    private val length = lengths.last()

    /** Where each turn lies on the way, by its street. */
    val turns = (1 until places.size - 1).associate { "Straße $it" to lengths[it] }
    val route: BicycleRoute = places.map { (east, north) -> START.moved(east, north) }.let { points ->
        val steps = points.dropLast(1).mapIndexed { i, at ->
            RouteStep(if (i == 0) Turn.DEPART else Turn.RIGHT, "Straße $i", at, lengths[i + 1] - lengths[i])
        }
        BicycleRoute(points, length, length / 5.0, steps)
    }

    /** Where the rider leaves the way and where they are back on it, or null. */
    val crossing: Pair<Double, Double>? = random.nextBoolean().let { crosses ->
        val tries = List(200) { random.nextDouble(length) to random.nextDouble(length) }
        tries.firstOrNull { (off, on) -> crosses && on - off > 60 && straight(off, on) < 60 }
    }

    private fun flat(meters: Double): Pair<Double, Double> {
        val i = lengths.indexOfLast { it <= meters }.coerceIn(0, places.size - 2)
        val share = ((meters - lengths[i]) / (lengths[i + 1] - lengths[i])).coerceIn(0.0, 1.0)
        val (a, b) = places[i] to places[i + 1]
        return a.first + (b.first - a.first) * share to a.second + (b.second - a.second) * share
    }

    private fun straight(a: Double, b: Double) = hypot(flat(b).first - flat(a).first, flat(b).second - flat(a).second)

    /** Second by second how far along the way the rider is, null while crossing, and where. */
    private val ridden: List<Pair<Double?, Pair<Double, Double>>> = buildList {
        val (off, on) = crossing ?: (length to length)
        generateSequence(0.0) { it + speed }.takeWhile { it < off }.forEach { add(it to flat(it)) }
        val over = straight(off, on)
        val (from, to) = flat(off) to flat(on)
        generateSequence(speed) { it + speed }.takeWhile { it < over }.forEach {
            val share = it / over
            add(null to (from.first + (to.first - from.first) * share to from.second + (to.second - from.second) * share))
        }
        generateSequence(on) { it + speed }.takeWhile { it < length }.forEach { add(it to flat(it)) }
        repeat(300) { add(length to flat(length)) }
    }

    /** The outcome: when it was over after getting there (null never) with how much left, and the turns ahead that nobody named. */
    class Outcome(val after: Int?, val left: Double, val unnamed: List<String>)

    fun ride(): Outcome {
        var now = 0L
        val navigator = Navigator(route, pace)
        val announcer = turnAnnouncer(pace) { now }
        val named = mutableMapOf<String, Int>()
        val seen = positions()
        val end = seen.indices.firstOrNull { second ->
            now = second * 1_000L
            val progress = navigator.update(LocationOutcome.Fix(seen[second], accuracy.toFloat(), false), now)
            val said = progress?.let { announcer.next(it) }?.text.orEmpty()
            turns.keys.filter { it in said }.forEach { named.putIfAbsent(it, second) }
            progress?.arrived == true
        }
        val there = ridden.indexOfFirst { it.first == length }
        // The way as ridden, so over the crossing.
        val left = end?.let { (there - it).coerceAtLeast(0) * speed } ?: 0.0
        return Outcome(end?.let { it - there }, left, unnamed(named, end ?: seen.size))
    }

    /** What the device tells of where the rider is: off by the same way for a while, and a little to all sides. */
    private fun positions(): List<MapPoint> {
        val angle = random.nextDouble(2 * PI)
        val strays = random.nextDouble(1.0) * accuracy
        fun noise() = random.nextDouble(-1.5, 1.5)
        return ridden.mapIndexed { second, (_, at) ->
            val turned = angle + second / 90.0
            START.moved(at.first + strays * cos(turned) + noise(), at.second + strays * sin(turned) + noise())
        }
    }

    /** The turns the rider came to before [end] without having heard of them, if they were on the way to them for four seconds. */
    private fun unnamed(named: Map<String, Int>, end: Int): List<String> {
        val (off, on) = crossing ?: (length to length)
        val met = turns.filterValues { (it < off && it > 4 * speed) || it > on + 4 * speed }
        return met.mapValues { (_, turn) -> ridden.indexOfFirst { (along, _) -> along != null && along >= turn } }
            .filter { (name, passed) -> passed <= end && (named[name] ?: Int.MAX_VALUE) > passed }.keys.toList()
    }

    private companion object {
        val START = MapPoint(50.9413, 6.9583)
    }
}
