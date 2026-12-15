package de.quervia.app.guidance

import de.quervia.app.data.LocationOutcome
import de.quervia.app.guidance.EbertplatzTransfer.a
import de.quervia.app.guidance.EbertplatzTransfer.at
import de.quervia.app.guidance.EbertplatzTransfer.b
import de.quervia.app.guidance.EbertplatzTransfer.connection
import de.quervia.app.guidance.EbertplatzTransfer.tram12
import de.quervia.app.transit.PassedStop
import de.quervia.app.transit.TransitLeg
import de.quervia.app.ui.SEP
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When the guidance on board says „Gleich aussteigen“: with the exit next and its live arrival near, not as soon as it is next. */
class TransitGuideGetOffTest {

    private fun fix(point: de.quervia.app.data.MapPoint) = LocationOutcome.Fix(point, 8f, false)

    private fun guideWith(ride: TransitLeg) = TransitGuide(connection.copy(legs = connection.legs.toMutableList().also { it[1] = ride }))

    /** A ride with no stop between boarding and the exit says „Noch 1 Halt“ until three minutes before the arrival. */
    @Test fun oneStopLeftIsGleichAussteigenOnlyFromThreeMinutesBeforeTheArrival() {
        val express = guideWith(tram12.copy(stops = emptyList()))
        express.update(fix(a), at(17, 1))
        val boarded = express.update(null, at(17, 13))
        val nine = boarded.stage as TransitStage.Ride
        assertEquals(1, nine.stopsLeft)
        assertFalse("nine minutes before the arrival", nine.getOffNext)
        assertEquals(
            GuidanceHead("Noch 1 Halt", "Aussteigen: Ebertplatz${SEP}17:22", tram12.copy(stops = emptyList())),
            boarded.head(null, at(17, 13), "Slabystr.")
        )
        assertTrue("three minutes before", (express.update(null, at(17, 19)).stage as TransitStage.Ride).getOffNext)

        // The last stretch takes two minutes: from leaving the stop before, at once.
        val short = guideWith(tram12.copy(stops = tram12.stops.dropLast(1) + PassedStop("Friesenplatz", b, at(17, 20))))
        short.update(fix(a), at(17, 1))
        assertFalse((short.update(null, at(17, 19)).stage as TransitStage.Ride).getOffNext)
        val left = short.update(null, at(17, 20, 45)).stage as TransitStage.Ride
        assertEquals(1, left.stopsLeft)
        assertTrue(left.getOffNext)
    }
}
