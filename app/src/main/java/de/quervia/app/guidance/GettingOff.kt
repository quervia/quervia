package de.quervia.app.guidance

import java.time.Instant

/**
 * When the rider of one ride is told to get off: the one place that decides it, and that remembers what was told, so that live data
 * coming and going neither repeat a call nor take it back. A call too early is a nuisance, one too late a missed stop.
 */
internal class GettingOff {
    /** „Gleich aussteigen“ was told; it stays so, though the arrival moves back. */
    var ready = false
        private set

    /** „Jetzt aussteigen“ holds: once told it stays, unless a position shows the ride still on its way. */
    var now = false
        private set

    /** „Jetzt aussteigen“ was told too early and is told again, for the last time. */
    var again = false
        private set
    private var called = false

    /** Since the call the service or a position has shown that the ride arrives later. */
    private var tooEarly = false

    /**
     * The state at [time]. [meters] to the stop where a position on the line shows them; they decide then. Else the clock does, by
     * [arrival]. [lastStopPassed] tells whether, with the ride arriving then, the stop before lies behind.
     */
    fun update(time: Instant, meters: Double?, arrival: Arrival, lastStopPassed: (Instant) -> Boolean) {
        val at = if (tooEarly) arrival.expected else arrival.sure
        val next = lastStopPassed(at)
        val seconds = at.epochSecond - time.epochSecond
        val there = next && if (meters != null) meters <= SOON_METERS else seconds <= SOON_SECONDS
        if (next && near(meters, seconds)) ready = true
        if (there && tooEarly) again = true
        if (called && !there && farOff(meters, seconds, arrival.confirmed)) tooEarly = true
        called = called || there
        now = there || now && meters == null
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

        /** A call this long before the arrival was too early to do without another; nearer to it the rider is at the door. */
        private const val TOO_EARLY_SECONDS = 90L

        /**
         * „Gleich aussteigen“ this long before the live arrival at the stop to get off at, once it is the next stop; a ride with
         * no stop between can take far longer, and until then it is „Nächster Halt“.
         */
        private const val GET_OFF_SECONDS = 3 * 60L

        /** Or this close on the line, which a tram covers in about three minutes, should it run ahead of the clock. */
        private const val GET_OFF_METERS = 1_000.0
    }
}
