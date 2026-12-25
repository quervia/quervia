package de.quervia.app.guidance

import java.time.Instant

/**
 * When the rider of one ride is told to get off: the one place that decides it, and that remembers what was told, so that live data
 * coming and going do not repeat a call. A call too early is a nuisance, one too late a missed stop.
 */
internal class GettingOff {
    /** „Gleich aussteigen“ holds: it stays so, though the arrival moves back, unless „Jetzt aussteigen“ was told too early. */
    var ready = false
        private set

    /** „Jetzt aussteigen“ holds: once told it stays, unless a position or a fresh answer shows the ride still well on its way. */
    var now = false
        private set

    /** „Jetzt aussteigen“ was told too early and is told again, for the last time. */
    var again = false
        private set
    private var called = false

    /** Since the call the service or a position has shown that the ride arrives later. */
    private var tooEarly = false

    /** The ride cannot run by its timetable any more: only the arrival last told or seen is left to go by. */
    private var offTimetable = false

    /** With a delay no longer confirmed the timetable's arrival counts, not the one last told. */
    private val byTimetable get() = !tooEarly && !offTimetable

    /**
     * Whether the call to get ready is due by [arrival] as far as it is sure, though the ride is still expected to leave: never while its
     * delay is confirmed, nor once the timetable no longer counts.
     */
    fun due(time: Instant, arrival: Arrival, lastStopPassed: (Instant) -> Boolean) = byTimetable &&
        !arrival.confirmed &&
        lastStopPassed(arrival.sure) &&
        near(null, arrival.sure.epochSecond - time.epochSecond)

    /** The rider is not on board yet, so what was told was too early. [late]: too late for the ride to run by its timetable. */
    fun notOnBoard(late: Boolean) {
        if (called) tooEarly = true
        if (late) offTimetable = true
        now = false
        ready = false
    }

    /**
     * The state at [time]. [meters] to the stop where a position on the line shows them; they decide then. Else the clock does, by
     * [arrival]. [lastStopPassed] tells whether, with the ride arriving then, the stop before lies behind.
     */
    fun update(time: Instant, meters: Double?, arrival: Arrival, lastStopPassed: (Instant) -> Boolean) {
        val at = if (byTimetable) arrival.sure else arrival.expected
        val next = lastStopPassed(at)
        val seconds = at.epochSecond - time.epochSecond
        val there = next && if (meters != null) meters <= SOON_METERS else seconds <= SOON_SECONDS
        if (next && near(meters, seconds)) ready = true
        if (there && tooEarly) again = true
        now = there || now && meters == null
        if (called && farOff(meters, seconds, arrival.confirmed)) {
            // From here on the arrival last told or seen counts, however old, so the timetable does not bring the call back.
            tooEarly = true
            now = false
            ready = next && near(meters, seconds)
        }
        called = called || there
    }

    private fun near(meters: Double?, seconds: Long) = seconds <= GET_OFF_SECONDS || meters != null && meters <= GET_OFF_METERS

    /** The ride is known to be too far from the stop for a call just made to do. */
    private fun farOff(meters: Double?, seconds: Long, confirmed: Boolean) =
        if (meters != null) meters > GET_OFF_METERS else confirmed && seconds > TOO_EARLY_SECONDS

    /**
     * When the ride arrives: [expected] by the last delay told or seen, however old, [sure] as far as that is still [confirmed], else the
     * earliest it may be.
     */
    class Arrival(val expected: Instant, val sure: Instant, val confirmed: Boolean)

    companion object {
        /** „Jetzt aussteigen“ this close to the stop on the line, or by the clock this long before the arrival without a position. */
        const val SOON_METERS = 200.0
        private const val SOON_SECONDS = 30L

        /** A call longer than this before the arrival was too early and is taken back; nearer to it the rider is at the door. */
        private const val TOO_EARLY_SECONDS = 120L

        /**
         * „Gleich aussteigen“ this long before the live arrival at the stop to get off at, once it is the next stop; a ride with
         * no stop between can take far longer, and until then it is „Nächster Halt“.
         */
        private const val GET_OFF_SECONDS = 3 * 60L

        /** Or this close on the line, which a tram covers in about three minutes, should it run ahead of the clock. */
        private const val GET_OFF_METERS = 1_000.0
    }
}
