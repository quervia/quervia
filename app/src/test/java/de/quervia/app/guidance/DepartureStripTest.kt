package de.quervia.app.guidance

import de.quervia.app.guidance.EbertplatzTransfer.at
import de.quervia.app.guidance.EbertplatzTransfer.connection
import de.quervia.app.guidance.EbertplatzTransfer.stopC
import de.quervia.app.guidance.EbertplatzTransfer.tram12
import de.quervia.app.guidance.EbertplatzTransfer.tram18
import de.quervia.app.transit.Rental
import de.quervia.app.transit.TransitLeg
import de.quervia.app.transit.TransitStop
import de.quervia.app.ui.SEP
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The departure strip, the notice for a transfer that holds, "Danach" across and the vehicle on the stop rail. */
class DepartureStripTest {

    private fun times(leg: Int, departureDelay: Long? = null, arrivalDelay: Long? = null): LegTimes {
        val l = connection.legs[leg]
        return LegTimes(
            l.departure.plusSeconds(departureDelay ?: 0),
            departureDelay,
            l.arrival.plusSeconds(arrivalDelay ?: 0),
            arrivalDelay
        )
    }

    @Test fun onTimeTheStripCountsDownAndNamesTheWalkLeft() {
        val strip = departureStrip(tram12, times(1, departureDelay = 0), at(16, 59), at(16, 59), 180)
        assertEquals("in${NBSP}4${NBSP}Min.", strip.countdown)
        assertNull(strip.later)
        assertEquals("17:03 ab Zollstockgürtel, Gleis${NBSP}1$SEP" + "noch 3${NBSP}Min. Fußweg", strip.detail)
        assertEquals("17:03${SEP}Gleis${NBSP}1", strip.brief)
        // Four minutes to go, three of them walking: one minute to spare is less than the transfer rule's three.
        assertTrue(strip.tight)
        assertFalse(departureStrip(tram12, times(1), at(16, 59), at(16, 59), 60).tight)
    }

    @Test fun aDelayReadsAsMinutesLaterAndInsteadOf() {
        val strip = departureStrip(tram12, times(1, departureDelay = 300), at(16, 59), at(16, 59), 180)
        assertEquals("in${NBSP}9${NBSP}Min.", strip.countdown)
        assertEquals("5${NBSP}Min. später", strip.later)
        assertEquals("17:08 statt 17:03 ab Zollstockgürtel, Gleis${NBSP}1", strip.detail)
        // Said once, and never in the first line: with the second line below it nothing stands beside the countdown; without
        // it the clock time does, and the footer says how much later the rider arrives.
        assertNull(strip.besideCountdown(detailShown = true))
        assertEquals("17:08", strip.besideCountdown(detailShown = false))
        assertFalse(strip.tight)
        assertEquals("jetzt", departureStrip(tram12, times(1), at(17, 2, 30), at(17, 2, 30), 0).countdown)
    }

    @Test fun theNoticeAppearsOnlyWhenALaterRideIsTouchedAndStillReached() {
        val live = MutableList(connection.legs.size) { times(it) }
        // Nothing late: no notice.
        assertNull(holdNotice(connection, live, 1))
        // Tram 12 ten minutes late, tram 18 eight: arriving 17:32, a minute across, 17:42 leaves 9 minutes.
        live[1] = times(1, arrivalDelay = 600)
        live[3] = times(3, departureDelay = 480)
        val notice = holdNotice(connection, live, 1)!!
        assertEquals("18", notice.line)
        assertEquals("18 fährt selbst später: 17:42 statt 17:34. Am Gleis bleiben dir 9${NBSP}Min.", notice.why)
        assertFalse(notice.tight)
        assertEquals("Anschluss 18 bleibt erreichbar.", notice.headline)
        // Late enough itself to be reached, but with less than the transfer rule's margin: "knapp", never a check mark.
        live[3] = times(3, departureDelay = 60)
        val tight = holdNotice(connection, live, 1)!!
        assertTrue(tight.tight)
        assertEquals("Anschluss 18 wird knapp.", tight.headline)
        assertEquals("18 fährt selbst später: 17:35 statt 17:34. 3${NBSP}Min. für 1${NBSP}Min. Fußweg.", tight.why)
        live[3] = times(3, departureDelay = 480)
        // A small delay that leaves the transfer as planned touches nothing.
        live[1] = times(1, arrivalDelay = 60)
        assertNull(holdNotice(connection, live, 1))
        // Late without the next ride waiting: the transfer is lost, no notice that it holds.
        live[1] = times(1, arrivalDelay = 900)
        live[3] = times(3, departureDelay = 60)
        assertNull(holdNotice(connection, live, 1))
    }

    @Test fun theNoticeBelongsToTheRideWalkedToWaitedForOrSatIn() {
        val live = MutableList(connection.legs.size) { times(it) }
        live[1] = times(1, arrivalDelay = 600)
        live[3] = times(3, departureDelay = 480)
        fun notice(stage: TransitStage, offered: Int? = null, problem: TransitProblem? = null) =
            stageHoldNotice(connection, TransitProgress(stage, null, at(17, 49), problem, live), offered)?.line
        val walk = TransitStage.Walk(0, null, tram12, null)
        assertEquals("18", notice(walk))
        assertEquals("18", notice(TransitStage.Wait(1, tram12, at(17, 3))))
        assertEquals("18", notice(TransitStage.Ride(1, tram12, 4, at(17, 22))))
        // An offered replacement, a bicycle ride, fetching a rental bicycle and a ride gone for sure show no notice.
        assertNull(notice(walk, offered = 1))
        assertNull(notice(TransitStage.Wait(1, tram12, at(17, 3)), offered = 1))
        assertNull(notice(walk.copy(cycling = true)))
        assertNull(notice(walk.copy(pickUp = Rental("KVB Rad", null, null))))
        assertNull(notice(walk, problem = TransitProblem("fällt aus", certain = true, leg = 1, cancelled = true)))
        assertNull(notice(TransitStage.Arrived))
    }

    @Test fun aRowOfFactsNeverBreaksAfterItsDot() {
        val strip = departureStrip(tram12, times(1, departureDelay = 300), at(16, 59), at(16, 59), 180)
        val rows = listOf(strip.detail, strip.brief, departureStrip(tram12, times(1), at(16, 59), at(16, 59), 180).detail) +
            laterSteps(connection, emptyList(), 1).map { it.text } +
            listOf(
                TransitProgress(
                    TransitStage.Ride(1, tram12, 4, at(17, 22)),
                    null,
                    at(17, 49)
                ).head(null, at(17, 4), "Ziel", connection)!!.line,
                TransitProgress(
                    TransitStage.Ride(3, tram18, 2, at(17, 41)),
                    null,
                    at(17, 49)
                ).head(null, at(17, 35), "Ziel", connection)!!.line
            )
        rows.forEach { row ->
            // A dot is followed by a no-break space: a line may break before "·", never after it.
            assertFalse("Umbruch nach „·“ möglich: $row", Regex("·[ \\t]").containsMatchIn(row))
            assertFalse("Endet auf „·“: $row", row.trimEnd().endsWith("·"))
        }
    }

    @Test fun laterStepsNameRidesWalksAndTheDestinationLast() {
        val steps = laterSteps(connection, emptyList(), 1)
        assertEquals(
            listOf(
                LaterStep("17:03", tram12, "Richtung Merkenich${SEP}4${NBSP}Halte bis Ebertplatz${SEP}an 17:22${SEP}ohne Live-Daten"),
                LaterStep("17:22", null, "Umsteigen${SEP}1${NBSP}Min. zu Gleis${NBSP}2"),
                LaterStep("17:34", tram18, "Richtung Thielenbruch${SEP}2${NBSP}Halte bis Slabystr.${SEP}an 17:41${SEP}ohne Live-Daten"),
                LaterStep("17:49", null, "dein Ziel")
            ),
            steps
        )
        // The strip of the ride walked to says how it runs already.
        assertEquals(
            "Richtung Merkenich${SEP}4${NBSP}Halte bis Ebertplatz${SEP}an 17:22",
            laterSteps(connection, emptyList(), 1, inStrip = 1).first().text
        )
        // Waiting, "Danach" begins after the ride waited for, which the head and its row name.
        assertEquals(2, TransitStage.Wait(1, tram12, at(17, 3)).laterFrom(connection))
        assertEquals(1, TransitStage.Walk(0, null, tram12, null).laterFrom(connection))
        assertEquals(4, TransitStage.Ride(1, tram12, 1, at(17, 22)).laterFrom(connection))
        assertEquals(2, TransitStage.Ride(1, tram12, 3, at(17, 22)).laterFrom(connection))
    }

    /**
     * A walk between two rides at stops of one name is a transfer, with the next ride's platform where known; a walk to a stop of
     * another name, or from the start, goes "zu" that stop.
     */
    @Test fun laterStepsCallAWalkInsideOneStopATransfer() {
        fun walkRow(legs: List<TransitLeg>) = laterSteps(connection.copy(legs = legs), emptyList(), 0)
            .single { it.ride == null && it.time == "17:22" }.text
        val legs = connection.legs
        val noPlatform = legs.toMutableList().apply { set(3, tram18.copy(from = stopC.copy(platform = null))) }
        assertEquals("Umsteigen${SEP}1${NBSP}Min. Fußweg", walkRow(noPlatform))
        val bus = legs.toMutableList().apply { set(3, tram18.copy(mode = "BUS")) }
        assertEquals("Umsteigen${SEP}1${NBSP}Min. zu Steig${NBSP}2", walkRow(bus))
        val elsewhere = TransitStop("Ebertplatz Nord", "2", "nv:e")
        val other = legs.toMutableList().apply {
            set(2, legs[2].copy(to = elsewhere))
            set(3, tram18.copy(from = elsewhere))
        }
        assertEquals("Zu Fuß zu Ebertplatz Nord${SEP}1${NBSP}Min.", walkRow(other))
        val first = laterSteps(connection, emptyList(), 0).first()
        assertEquals("Zu Fuß zu Zollstockgürtel${SEP}5${NBSP}Min.", first.text)
    }

    @Test fun waitingTheRowSaysHowFarTheRideTakesTheRider() {
        assertEquals(
            "Abfahrt 17:03$SEP" + "4${NBSP}Halte bis Ebertplatz",
            waitText(TransitStage.Wait(1, tram12, at(17, 3)), planned = null, far = true)
        )
        assertEquals(
            "Abfahrt 17:39 statt 17:34$SEP" + "2${NBSP}Halte bis Slabystr.",
            waitText(TransitStage.Wait(3, tram18, at(17, 39)), planned = at(17, 34), far = true)
        )
        // The exit next: one stop, as the head and "Danach" count it.
        assertEquals(
            "Abfahrt 17:39$SEP" + "1${NBSP}Halt bis Slabystr.",
            waitText(TransitStage.Wait(3, tram18.copy(stops = emptyList()), at(17, 39)), planned = null, far = true)
        )
    }

    @Test fun theVehicleStandsBetweenTwoStopsByTheClock() {
        // Past Gottesweg (17:06), Rudolfplatz next (17:10).
        val ride = TransitStage.Ride(1, tram12, 3, at(17, 22))
        assertEquals(0f, ride.vehicleShare(at(17, 6)), .001f)
        assertEquals(.5f, ride.vehicleShare(at(17, 8)), .001f)
        assertEquals(1f, ride.vehicleShare(at(17, 12)), .001f)
        // Before the first stop it counts from the departure (17:03 to Gottesweg at 17:06).
        assertEquals(.5f, TransitStage.Ride(1, tram12, 4, at(17, 22)).vehicleShare(at(17, 4, 30)), .001f)
        // Five minutes late at the exit: the stops between come five minutes late too.
        assertEquals(.5f, TransitStage.Ride(1, tram12, 3, at(17, 27)).vehicleShare(at(17, 13)), .001f)
    }

    @Test fun withoutThePassedStopTheRailComesInFromTheVehicle() {
        val stops = listOf(RailStop("Rudolfplatz", null, passed = false, exit = false), RailStop("Ebertplatz", null, false, true))
        val nodes = railNodes(stops, passedFirst = false, dotted = false)
        assertEquals(listOf(Behind.ALONE, Behind.NONE), nodes.map { it.behind })
        assertTrue(nodes.first().into)
        assertTrue(nodes.first().holdsVehicle(0f))
        assertFalse(nodes.last().holdsVehicle(1f))
    }

    @Test fun theLastRideNamesTheEndOfTheTrip() {
        val last = TransitProgress(TransitStage.Ride(3, tram18, 2, at(17, 41)), null, at(17, 49))
        assertEquals(
            GuidanceHead("Noch 2 Halte", "Slabystr.${SEP}17:41${SEP}dein Ziel", tram18),
            last.head(null, at(17, 35), "Ziel", connection)
        )
        val first = TransitProgress(TransitStage.Ride(1, tram12, 4, at(17, 22)), null, at(17, 49))
        assertEquals("Aussteigen: Ebertplatz${SEP}17:22", first.head(null, at(17, 4), "Ziel", connection)!!.line)
    }
}
