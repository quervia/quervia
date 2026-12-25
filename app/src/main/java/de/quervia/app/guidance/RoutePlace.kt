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
 * - Who has moved away from where they began and then stays at the destination for [Reached.staysSeconds] has arrived, whatever way
 *   is left.
 */
internal class RoutePlace(private val destination: Flat, private val pace: Pace) {
    private val within = pace.reached.destination
    private val onFoot = pace == Pace.WALK
    private var last: Long? = null

    /** An average over a longer time. A walker leaves it behind; a position that only strays slowly keeps close to it. */
    private var slowly: Flat = destination

    /** Whether they have moved away from where they began. */
    var moved = false
        private set

    /** The position averaged over the last seconds. */
    var average: Flat = destination
        private set
    private val farther = Farther(STRAYS_AT_ONCE + pace.speeds.max)

    /** Since when the walker is at the destination, and how far along the way they were then. */
    private var stay: Pair<Long, Double>? = null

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
        moved = moved || distance(average, slowly) > if (onFoot) MOVED else DRIVEN_OFF
    }

    /** Whether the walker is at [there] and not at [here], where the way goes on; [there] is null where nothing farther along fits. */
    fun isFarther(here: OnWay, there: OnWay?, accuracy: Double) = farther.believed(here, there, accuracy, last ?: 0)

    /** Whether a walker [here] on the way has arrived by staying at the destination. */
    fun hasStayed(here: OnWay, accuracy: Double): Boolean {
        // One position in three is worse than its accuracy; a vehicle waits long enough to believe that too.
        val strays = if (onFoot) accuracy else accuracy * MOST_STRAY
        val off = distance(average, destination)
        val now = last ?: 0
        // A position that is sure to a few metres tells the destination from the way on the other side of a wall.
        val there = moved && off < max(within, strays) && (off <= strays || off < here.off)
        val goesOn = if (onFoot) GOES_ON else max(GOES_ON, strays)
        val since = stay?.takeIf { (_, along) -> here.along - along <= goesOn } ?: (now to here.along)
        stay = since.takeIf { there }
        return there && now - since.first >= pace.reached.staysSeconds * MILLIS_PER_SECOND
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

        /** The share of the newest position in the averages, and after how many seconds without one the average begins anew. */
        private const val NEWEST = .25
        private const val NEWEST_SLOWLY = .04
        private const val FORGOTTEN = 10.0

        private const val STRAYS = 20.0

        /** Between two positions a road is hardly longer than this many times the straight line. */
        private const val BENDS = 1.5
        private const val WALKED_A_SECOND = 2.0
        private val RUN_A_SECOND = Pace.WALK.speeds.max

        /** The averages are this many metres apart after about ten metres of walking, but not by a straying position. */
        private const val MOVED = 6.0
        private const val DRIVEN_OFF = 20.0

        /** Nine positions in ten stray no farther than this many times their accuracy. */
        const val MOST_STRAY = 1.5

        /** More metres than this along the way are getting on, not staying. */
        private const val GOES_ON = 10.0
        private const val CLEARLY = 8.0
        private const val ONWARD = 8.0
        private const val BACKWARDS = 3.0

        /** From one position to the next a place farther along moves no more than this and a second's way; else it is another one. */
        private const val STRAYS_AT_ONCE = 6.0
    }
}
