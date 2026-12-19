package de.quervia.app.transit

import de.quervia.app.guidance.NBSP
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectionHeadTest {
    private val now = Instant.parse("2026-11-18T07:00:00Z")

    private fun ride(line: String, from: Long, to: Long, trip: String) = TransitLeg(
        "TRAM", line, null, null, null, null, null, now.plusSeconds(from * 60), now.plusSeconds(to * 60), 1_000.0, emptyList(), trip = trip
    )

    private fun walk(from: Long, to: Long) =
        TransitLeg("WALK", null, null, null, null, null, null, now.plusSeconds(from * 60), now.plusSeconds(to * 60), 80.0, emptyList())

    @Test fun `when to set off counts the minutes within the hour and says nothing once gone or further away`() {
        assertEquals("Los in 20 Min.", leaveLabel(now.plusSeconds(20 * 60), now))
        assertEquals("Los jetzt", leaveLabel(now.plusSeconds(30), now))
        assertEquals("Los in 1\u00A0Std.", leaveLabel(now.plusSeconds(60 * 60), now))
        assertNull(leaveLabel(now.plusSeconds(61 * 60), now))
        assertNull(leaveLabel(now.minusSeconds(60), now))
    }

    @Test fun `a transfer is tight in the row by the same rule as in the trip`() {
        // Two minutes between the rides, one of them walked: one left, less than the three of the rule.
        val tight = TransitConnection(
            now,
            now.plusSeconds(40 * 60),
            listOf(ride("16", 0, 20, "a"), walk(20, 21), ride("RE5", 22, 40, "b"))
        )
        assertTrue(tight.tightTransfer())
        assertTrue(tight.transferAfter(tight.legs[0])!!.tight())
        val enough = tight.copy(legs = listOf(ride("16", 0, 20, "a"), walk(20, 21), ride("RE5", 25, 40, "b")))
        assertFalse(enough.tightTransfer())
        assertFalse(TransitConnection(now, now.plusSeconds(20 * 60), listOf(ride("16", 0, 20, "a"))).tightTransfer())
    }

    @Test fun `the trip's head names how many transfers there are and how many of them are tight`() {
        val one = TransitConnection(now, now.plusSeconds(40 * 60), listOf(ride("16", 0, 20, "a"), walk(20, 21), ride("RE5", 22, 40, "b")))
        assertEquals("1\u00A0Umstieg, knapp", tightTransfers(one))
        val two = TransitConnection(
            now,
            now.plusSeconds(60 * 60),
            listOf(ride("16", 0, 20, "a"), walk(20, 21), ride("RE5", 22, 40, "b"), ride("3", 50, 60, "c"))
        )
        assertEquals("2\u00A0Umstiege, einer knapp", tightTransfers(two))
        val both = two.copy(legs = listOf(ride("16", 0, 20, "a"), walk(20, 21), ride("RE5", 22, 40, "b"), ride("3", 41, 60, "c")))
        assertEquals("2\u00A0Umstiege, 2 knapp", tightTransfers(both))
        assertNull(tightTransfers(two.copy(legs = listOf(ride("16", 0, 20, "a"), ride("RE5", 30, 40, "b")))))
    }

    @Test fun `a tight transfer says why and a ride counts its stops up to the exit`() {
        assertEquals("Umstieg 9${NBSP}Min.", transferText(9 * 60, 5 * 60, tight = false))
        assertEquals("Umstieg knapp: 11${NBSP}Min. für 10${NBSP}Min. Fußweg", transferText(11 * 60, 10 * 60, tight = true))
        assertEquals("Umstieg knapp: 2${NBSP}Min.", transferText(2 * 60, 0, tight = true))
        val stop = PassedStop("Poststr.", de.quervia.app.data.MapPoint(50.93, 6.94), now)
        assertEquals("1 Halt", stopsLabel(ride("16", 0, 5, "a")))
        assertEquals("3 Halte", stopsLabel(ride("16", 0, 5, "a").copy(stops = listOf(stop, stop))))
    }
}
