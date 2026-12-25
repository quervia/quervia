package de.quervia.app.guidance

import de.quervia.app.data.MILLIS_PER_SECOND
import kotlin.math.hypot
import kotlin.math.max

/** A place on the flat map, in metres. */
internal typealias Flat = Pair<Double, Double>

private fun Flat.towards(at: Flat, share: Double) = first + (at.first - first) * share to second + (at.second - second) * share

private fun distance(a: Flat, b: Flat) = hypot(a.first - b.first, a.second - b.second)

/** Where a position lies on the way: how far [along] it, and how far [off] it. */
internal data class OnWay(val along: Double, val off: Double)

/**
 * What is believed about someone beyond the next metres of the way. Ways come back past themselves, on foot often around a building
 * or on stairs, by bicycle and car around a block, over a bridge or on the other carriageway, so one position there may fit two
 * places. Two things settle it, both by the position averaged over some seconds:
 * - The way goes on from where they were. A place much farther along is believed once it has fitted better for [HOLDS] seconds and
 *   either clearly so or while they went on there.
 * - Who stays at the destination for [Leaps.staysSeconds] has arrived, whatever way is left; on foot only after having moved away
 *   from where they began.
 *
 * They are at the destination [within] so many metres of it, and get on by [fastest] metres a second at most.
 */
internal class RoutePlace(private val destination: Flat, private val within: Double, private val leaps: Leaps, fastest: Double) {
    private var last: Long? = null

    /** An average over a longer time. A walker leaves it behind; a position that only strays slowly keeps close to it. */
    private var slowly: Flat = destination

    /** Whether they have moved away from where they began. */
    private var moved = false

    /** The position averaged over the last seconds. */
    var average: Flat = destination
        private set
    private val farther = Farther(STRAYS_AT_ONCE + fastest)

    /** Since when the walker is at the destination, and how far along the way they were then. */
    private var stay: Pair<Long, Double>? = null

    /** When a rider was how far along the way since they are at the destination, for the time that counts as staying. */
    private val stops = ArrayDeque<Pair<Long, Double>>()

    /**
     * How many metres farther along the way the walker may be at once: a few by the straying of the position, and those they can have
     * walked since. Without the limit a position that strays steadily towards the way back would creep there.
     */
    var reach = STRAYS
        private set

    /** The same after a time without positions, however long; before the first one the walker may be anywhere. */
    var reachAfterGap = Double.MAX_VALUE
        private set

    private var newest: Flat? = null
    private var clearSince: Long? = null
    private var leapsSince: Long? = null

    /** How many metres farther along the way a vehicle may be than at the position before: about as far as it is from there. */
    var driven = STRAYS
        private set

    /** The walker is [meters] farther along the way. */
    fun goOn(meters: Double) {
        reach -= meters.coerceIn(0.0, reach)
    }

    /** The next position. */
    fun move(at: Flat, now: Long) {
        val seconds = last?.let { (now - it) / MILLIS_PER_SECOND.toDouble() } ?: 0.0
        if (last != null) reachAfterGap = STRAYS + seconds * WALKED_A_SECOND
        reach = minOf(STRAYS, reach + seconds * RUN_A_SECOND)
        driven = STRAYS + (newest?.let { distance(it, at) } ?: 0.0) * BENDS
        newest = at
        slowly = if (last == null) at else slowly.towards(at, NEWEST_SLOWLY)
        average = if (last == null || seconds > FORGOTTEN) at else average.towards(at, NEWEST)
        last = now
        moved = moved || distance(average, slowly) >= SET_OFF
    }

    /** Whether the walker is at [there] and not at [here], where the way goes on; [there] is null where nothing farther along fits. */
    fun isFarther(here: OnWay, there: OnWay?, accuracy: Double) = farther.believed(here, there, accuracy, last ?: 0)

    /**
     * Whether a position fits the place [there] so much better than the way on [here] that it cannot be the straying of a position
     * with this [accuracy], for [SURE] seconds on end.
     */
    fun isClearly(here: OnWay, there: OnWay, accuracy: Double): Boolean {
        val now = last ?: 0
        val since = (clearSince ?: now).takeIf { here.off - there.off >= max(accuracy * leaps.strays, CLEARLY) }
        clearSince = since
        return since != null && now - since >= SURE * MILLIS_PER_SECOND
    }

    /** Whether the positions before fitted a place much farther along best as well; [leaps]: whether this one does. */
    fun isRepeated(leaps: Boolean): Boolean {
        val now = last ?: 0
        val since = (leapsSince ?: now).takeIf { leaps }
        leapsSince = since
        return since != null && now - since >= REPEATED_MS
    }

    /** They are where the position lies: what spoke for a place farther along before says nothing about the next one. */
    fun settle() {
        leapsSince = null
        clearSince = null
    }

    /** Whether a walker [here] on the way has arrived by staying at the destination. */
    fun hasStayed(here: OnWay, accuracy: Double): Boolean {
        val off = distance(average, destination)
        val now = last ?: 0
        // A position that is sure to a few metres tells the destination from the way on the other side of a wall.
        val there = moved && off < max(within, accuracy) && (off <= accuracy || off < here.off)
        val since = stay?.takeIf { (_, along) -> here.along - along <= GOES_ON } ?: (now to here.along)
        stay = since.takeIf { there }
        return there && now - since.first >= leaps.staysSeconds * MILLIS_PER_SECOND
    }

    /**
     * Whether a rider has arrived by staying at the destination: there for [Leaps.staysSeconds], and now hardly farther [along] the
     * way than that long ago. Who creeps past it on the other side gets on. [along] is by the average, which a single position
     * straying ahead hardly moves.
     */
    fun hasStopped(along: Double, accuracy: Double): Boolean {
        val now = last ?: 0
        val stays = leaps.staysSeconds * MILLIS_PER_SECOND
        if (distance(average, destination) < max(within, accuracy * leaps.strays)) stops.addLast(now to along) else stops.clear()
        while (stops.size > 1 && now - stops[1].first >= stays) stops.removeFirst()
        val (since, from) = stops.firstOrNull() ?: return false
        return now - since >= stays && along - from <= max(GOES_ON, accuracy)
    }

    /** Holds a place farther along against the one the walker is thought to be at. */
    private class Farther(private val leap: Double) {
        private var since: Pair<Long, Double>? = null
        private var before = 0.0

        fun believed(here: OnWay, there: OnWay?, accuracy: Double, now: Long): Boolean {
            if (there == null || there.off >= here.off) {
                since = null
                return false
            }
            val (began, from) = since?.takeIf { (_, from) -> goesOn(there, from) || here.off > Navigator.OFF_ROUTE } ?: (now to there.along)
            since = began to from
            before = there.along
            val clear = here.off - there.off >= max(accuracy, CLEARLY)
            return now - began >= HOLDS * MILLIS_PER_SECOND && (clear || there.along - from >= ONWARD)
        }

        /** Whoever walks the way out beside the way back would go backwards there. */
        private fun goesOn(there: OnWay, from: Double) = there.along >= from - BACKWARDS && there.along - before in -leap..leap
    }

    companion object {
        /** Seconds a place farther along has to hold. */
        const val HOLDS = 8

        /** Seconds it has to hold where the position leaves no doubt. */
        private const val SURE = 2

        /** Milliseconds until the next position, which often comes a little sooner than a second later. */
        private const val REPEATED_MS = 900

        /** The share of the newest position in the averages, and after how many seconds without one the average begins anew. */
        private const val NEWEST = .25
        private const val NEWEST_SLOWLY = .04
        private const val FORGOTTEN = 10.0

        private const val STRAYS = 20.0

        /** Between two positions a road is hardly longer than this many times the straight line. */
        private const val BENDS = 1.5
        private const val WALKED_A_SECOND = 2.0
        private val RUN_A_SECOND = Pace.WALK.speeds.max

        /** More metres than this along the way are getting on, not staying. */
        private const val GOES_ON = 10.0

        /** The averages are so far apart after about ten metres of walking, but not by a straying position. */
        private const val SET_OFF = 6.0
        private const val CLEARLY = 8.0
        private const val ONWARD = 8.0
        private const val BACKWARDS = 3.0

        /** From one position to the next a place farther along moves no more than this and a second's way; else it is another one. */
        private const val STRAYS_AT_ONCE = 6.0
    }
}
