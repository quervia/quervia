package de.quervia.app.guidance

import de.quervia.app.data.LocationOutcome
import de.quervia.app.data.MapPoint
import de.quervia.app.transit.BandSpot
import de.quervia.app.transit.PassedStop
import de.quervia.app.transit.PlanningZone
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.TransitLeg
import de.quervia.app.transit.TransitStop
import de.quervia.app.transit.TripStatus
import de.quervia.app.transit.bandPieceOfLegs
import de.quervia.app.transit.bandPieces
import de.quervia.app.transit.bandSpot
import java.time.Instant
import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The head, the row below it and the rider's dot on the line band while a connection is accompanied. */
class TransitGuidanceHeadTest {
    private fun at(hour: Int, minute: Int, second: Int = 0): Instant =
        LocalDateTime.of(2026, 11, 24, hour, minute, second).atZone(PlanningZone).toInstant()
    private val home = MapPoint(50.9060, 6.9440)
    private val a = MapPoint(50.9050, 6.9440)
    private val b = MapPoint(50.9510, 6.9594)
    private val c = MapPoint(50.9517, 6.9604)
    private val d = MapPoint(50.9661, 6.9878)
    private val goal = MapPoint(50.9620, 6.9900)
    private val stopA = TransitStop("Zollstockgürtel", "1", "nv:a")
    private val stopB = TransitStop("Ebertplatz", null, "nv:b")
    private val stopC = TransitStop("Ebertplatz", "2", "nv:c")
    private val stopD = TransitStop("Slabystr.", null, "nv:d")
    private val tram12 = TransitLeg(
        "TRAM", "12", null, null, "Merkenich", stopA, stopB, at(17, 3), at(17, 22), 6_000.0, listOf(a, b),
        stops = listOf(
            PassedStop("Gottesweg", a, at(17, 6)),
            PassedStop("Rudolfplatz", a, at(17, 10)),
            PassedStop("Friesenplatz", b, at(17, 15))
        ),
        trip = "nv:t1", serviceDate = "2026-11-24"
    )
    private val tram18 = TransitLeg(
        "TRAM", "18", null, null, "Thielenbruch", stopC, stopD, at(17, 34), at(17, 41), 2_500.0, listOf(c, d),
        stops = listOf(PassedStop("Zoo/Flora", c, at(17, 37))), trip = "nv:t2", serviceDate = "2026-11-24"
    )
    private val connection = TransitConnection(
        at(16, 58),
        at(17, 49),
        listOf(
            TransitLeg(
                "WALK", null, null, null, null, null, stopA, at(16, 58), at(17, 3), 111.0, listOf(home, a),
                steps = listOf(RouteStep(Turn.DEPART, "Alfterstraße", home, 111.0))
            ),
            tram12,
            TransitLeg("WALK", null, null, null, null, stopB, stopC, at(17, 22), at(17, 23), 30.0, listOf(b, c)),
            tram18,
            TransitLeg("WALK", null, null, null, null, stopD, null, at(17, 41), at(17, 49), 450.0, listOf(d, goal))
        )
    )

    private fun fix(point: MapPoint) = LocationOutcome.Fix(point, 8f, false)

    @Test fun walksShareThePieceUpToTheNextRide() {
        assertEquals(listOf(0, 1, 2, 3, 4), connection.bandPieceOfLegs())
        assertEquals(5, connection.bandPieces().size)
        // A walk and a bicycle ride in a row: the bicycle has its own pill, the walk before it its own piece.
        val bikeAndRide = TransitConnection(
            at(16, 58),
            at(17, 22),
            listOf(
                connection.legs[0].copy(arrival = at(17, 0)),
                TransitLeg("BICYCLE", null, null, null, null, null, stopA, at(17, 0), at(17, 3), 900.0, listOf(home, a)),
                tram12
            )
        )
        assertEquals(listOf(0, 1, 2), bikeAndRide.bandPieceOfLegs())
        assertEquals(listOf(null, "BICYCLE", "TRAM"), bikeAndRide.bandPieces().map { it.leg?.mode })
    }

    @Test fun theDotMovesOnWithEveryStage() {
        val guide = TransitGuide(connection)
        fun spot(time: Instant, point: MapPoint? = null) = guide.update(point?.let(::fix), time).let { connection.bandSpot(it, time)!! }
        val walking = spot(at(16, 58), home)
        assertEquals(0, walking.piece)
        // Half the walk done: halfway through the walk itself, which is five of the walk's piece's five minutes.
        val halfway = spot(at(17, 0), MapPoint((home.latitude + a.latitude) / 2, home.longitude))
        assertEquals(0, halfway.piece)
        assertTrue("$walking vor $halfway", halfway.fraction > walking.fraction)
        assertEquals(BandSpot(1, 0f), spot(at(17, 1), a))
        val riding = spot(at(17, 4))
        assertEquals(1, riding.piece)
        assertTrue("$riding", riding.fraction > 0f && riding.fraction < .25f)
        // The clock says three stops are passed at 17:16; the dot stands between Friesenplatz and Ebertplatz, in the last quarter.
        val getOff = spot(at(17, 16))
        assertEquals(1, getOff.piece)
        assertTrue("$getOff", getOff.fraction >= .75f)
        assertEquals(2, spot(at(17, 22), b).piece)
        assertEquals(BandSpot(4, 1f), spot(at(17, 49), goal))
    }

    @Test fun inATunnelTheClockMovesTheDotOnlyUpToTheNextStop() {
        val guide = TransitGuide(connection)
        guide.update(fix(a), at(17, 1))
        val progress = guide.update(null, at(17, 4))
        val stage = progress.stage as TransitStage.Ride
        assertEquals(4, stage.stopsLeft)
        // Later by the clock than the next stop, but no stop passed: the dot waits before Gottesweg (a quarter of the ride).
        assertEquals(.25f, connection.bandSpot(progress, at(17, 20))!!.fraction, .001f)
    }

    @Test fun theHeadSaysTheOneThingThatCountsNow() {
        val guide = TransitGuide(connection)
        val walking = guide.update(fix(home), at(17, 0))
        val walk = walking.head((walking.stage as TransitStage.Walk).progress, at(17, 0), "Slabystr.")!!
        assertEquals(GuidanceHead("100 m", "Zur Haltestelle Zollstockgürtel"), walk)

        val waiting = guide.update(fix(a), at(17, 1))
        assertEquals(
            GuidanceHead("in\u00A02\u00A0Min.", "Richtung Merkenich · Gleis\u00A01", tram12),
            waiting.head(null, at(17, 1), "Slabystr.")
        )
        assertEquals(GuidanceHead("jetzt", "Richtung Merkenich · Gleis\u00A01", tram12), waiting.head(null, at(17, 2, 30), "Slabystr."))

        val riding = guide.update(null, at(17, 4))
        assertEquals(GuidanceHead("Noch 4 Halte", "Aussteigen: Ebertplatz · 17:22", tram12), riding.head(null, at(17, 4), "Slabystr."))
        assertEquals(
            GuidanceHead(
                "Gleich aussteigen",
                "Nächster Halt: Ebertplatz · 17:22",
                tram12,
                spoken = "Nächster Halt Ebertplatz, dort aussteigen"
            ),
            guide.update(null, at(17, 16)).head(null, at(17, 16), "Slabystr.")
        )
        assertEquals(
            GuidanceHead("Jetzt aussteigen", "Ebertplatz · 17:22", tram12),
            guide.update(null, at(17, 21, 30)).head(null, at(17, 21, 30), "Slabystr.")
        )

        guide.update(fix(b), at(17, 22))
        guide.update(fix(c), at(17, 23))
        guide.update(null, at(17, 35))
        guide.update(null, at(17, 41))
        val arrived = guide.update(fix(goal), at(17, 49))
        assertEquals(GuidanceHead("Ziel erreicht", "Slabystr."), arrived.head(null, at(17, 49), "Slabystr."))
    }

    @Test fun aDelayOfThreeMinutesAtTheDestinationGetsItsOwnRow() {
        val guide = TransitGuide(connection)
        guide.live(mapOf(3 to TripStatus(false, 120, 120)))
        assertNull(guide.update(fix(home), at(17, 0)).lateAtDestination(connection))
        guide.live(mapOf(3 to TripStatus(false, 480, 480)))
        assertEquals(480L, guide.update(fix(home), at(17, 0)).lateAtDestination(connection))
    }

    /**
     * A ride gone for sure no longer stands as if it ran; a foreseen problem changes nothing. Gone means cancelled, or a
     * transfer to it missed, and only while it is not behind the rider.
     */
    @Test fun onlyARideGoneForSureIsShownAsGone() {
        val guide = TransitGuide(connection)
        assertNull(guide.update(fix(home), at(17, 0)).goneRide())
        // A transfer foreseen to fail: the ride may still wait.
        guide.live(mapOf(1 to TripStatus(false, 120, 700)))
        val foreseen = guide.update(null, at(17, 8))
        assertEquals(false, foreseen.problem?.certain)
        assertNull(foreseen.goneRide())
        // On foot to the first ride when it is cancelled: that ride.
        val cancelled = TransitGuide(connection)
        cancelled.live(mapOf(1 to TripStatus(true, null, null)))
        val walking = cancelled.update(fix(home), at(16, 59))
        assertTrue(walking.stage is TransitStage.Walk)
        assertEquals(1, walking.goneRide())
        // In the tram 12 when the 18 is cancelled: the 18, also before getting off.
        val connecting = TransitGuide(connection)
        connecting.update(fix(a), at(17, 1))
        connecting.live(mapOf(3 to TripStatus(true, null, null)))
        val riding = connecting.update(null, at(17, 16))
        assertTrue(riding.stage is TransitStage.Ride)
        assertEquals(3, riding.goneRide())
        // A missed transfer, once its departure is over: the connecting ride.
        val missed = TransitGuide(connection)
        missed.live(mapOf(1 to TripStatus(false, 0, 700)))
        assertEquals(3, missed.update(null, at(17, 35)).goneRide())
        // A problem about a leg already behind is not shown as gone, nor anything at the destination.
        val behind =
            TransitProgress(
                TransitStage.Ride(3, tram18, 1, at(17, 41)),
                null,
                at(17, 49),
                TransitProblem("Stadtbahn 12 fällt aus.", certain = true, leg = 1)
            )
        assertNull(behind.goneRide())
        assertNull(behind.copy(stage = TransitStage.Arrived).goneRide())
    }

    /** A name wraps after a space or a hyphen onto two lines; the narrower of one line and the best break counts. */
    @Test fun aStopNameNeedsTheWiderLineOfItsBestBreak() {
        val width = { text: String -> text.length * 10f }
        assertEquals(100f, twoLineWidth("Ebertplatz", width))
        // "Köln-" over "Ehrenfeld Bf" is narrower than "Köln-Ehrenfeld" over "Bf" and than one line.
        assertEquals(120f, twoLineWidth("Köln-Ehrenfeld Bf", width))
        assertEquals(90f, twoLineWidth("Am Zollstock", width))
    }

    /** Where every name fits an even share, the stops share the band evenly, as before. */
    @Test fun shortNamesShareTheBandEvenly() {
        val stops =
            listOf(
                BandStop("Zollstock", 60f, passed = true),
                BandStop("Gottesweg", 60f),
                BandStop("Friesenplatz", 70f),
                BandStop("Ebertplatz", 70f, exit = true)
            )
        assertEquals(List(4) { 80f }, bandColumns(stops, 320f, least = 56f).map { it.second })
    }

    /** The stop to get off at is never cut short; first the passed stop goes, then the stops between give way. */
    @Test fun theExitKeepsItsWholeNameAndThePassedStopGoesFirst() {
        val passed = BandStop("Zollstockgürtel", 110f, passed = true)
        val next = BandStop("Gottesweg", 70f)
        val between = BandStop("Friesenplatz", 80f)
        val exit = BandStop("Hansaring/Ebertplatz", 140f, exit = true)
        // Everything fits at its need, but not evenly: all stay, the exit gets its width.
        val roomy = bandColumns(listOf(passed, next, between, exit), 420f, least = 56f)
        assertEquals(listOf(passed, next, between, exit), roomy.map { it.first })
        assertEquals(140f, roomy.last().second)
        assertEquals(420f, roomy.sumOf { it.second.toDouble() }.toFloat(), .01f)
        assertTrue(roomy.all { (stop, width) -> width >= stop.need })
        // Not all fit: the passed stop goes, the rest is shown whole.
        val tight = bandColumns(listOf(passed, next, between, exit), 320f, least = 56f)
        assertEquals(listOf(next, between, exit), tight.map { it.first })
        assertEquals(140f, tight.last().second)
        assertTrue(tight.all { (stop, width) -> width >= stop.need })
        // Even without it too little room: the exit stays whole, the next stop keeps its name, the stop between is cut short.
        val narrow = bandColumns(listOf(passed, next, between, exit), 270f, least = 56f)
        assertEquals(listOf(next, between, exit), narrow.map { it.first })
        assertEquals(140f, narrow.last().second)
        assertEquals(70f, narrow.first().second)
        assertEquals(60f, narrow[1].second, .01f)
    }

    /** The column of stops across keeps the next stop and the exit in view; the passed stop goes first, then stops fold. */
    @Test fun theStopColumnFoldsStopsBeforeTheExitWhereTheyDoNotFit() {
        // All fit: the passed stop, the two ahead and the exit.
        assertEquals(StopFold(passed = true, kept = 2, folded = 0), foldStops(ahead = 2, passed = true, fit = 4))
        // One row short: the passed stop goes, nothing folds.
        assertEquals(StopFold(passed = false, kept = 2, folded = 0), foldStops(ahead = 2, passed = true, fit = 3))
        assertEquals(StopFold(passed = false, kept = 3, folded = 0), foldStops(ahead = 3, passed = true, fit = 4))
        // A long ride in four rows: the passed stop, the next one, seven folded, the exit.
        assertEquals(StopFold(passed = true, kept = 1, folded = 7), foldStops(ahead = 8, passed = true, fit = 4))
        // More room shows more of the stops ahead.
        assertEquals(StopFold(passed = true, kept = 3, folded = 5), foldStops(ahead = 8, passed = true, fit = 6))
        // A fold always takes at least two stops: one row for one stop would gain nothing.
        assertEquals(StopFold(passed = false, kept = 2, folded = 2), foldStops(ahead = 4, passed = false, fit = 4))
        // Room for two rows only, e.g. across at 1.3 times the font size: the next stop and the exit, the stops between left
        // out without a row. Before, the column took three rows and scrolled the next stop out of view to show the exit.
        assertEquals(StopFold(passed = false, kept = 1, folded = 1, row = false), foldStops(ahead = 2, passed = true, fit = 2))
        assertEquals(StopFold(passed = false, kept = 1, folded = 2, row = false), foldStops(ahead = 3, passed = false, fit = 2))
        assertEquals(StopFold(passed = false, kept = 1, folded = 7, row = false), foldStops(ahead = 8, passed = true, fit = 2))
        // A row stands whole or not at all. Room for one row: the exit alone; for none: no stop, the head names the exit.
        // Before, the column still took the next stop and the exit and showed a row cut through under the head.
        assertEquals(StopFold(passed = false, kept = 0, folded = 2, row = false), foldStops(ahead = 2, passed = true, fit = 1))
        assertEquals(StopFold(passed = false, kept = 0, folded = 0), foldStops(ahead = 0, passed = true, fit = 1))
        assertEquals(
            StopFold(passed = false, kept = 0, folded = 2, row = false, exit = false),
            foldStops(ahead = 2, passed = true, fit = 0)
        )
        assertEquals(
            StopFold(passed = false, kept = 0, folded = 0, row = false, exit = false),
            foldStops(ahead = 0, passed = true, fit = 0)
        )
        for (ahead in 0..12) {
            for (fit in 0..12) {
                for (passed in listOf(true, false)) {
                    val fold = foldStops(ahead, passed, fit)
                    assertEquals(ahead, fold.kept + fold.folded)
                    // The exit is shown wherever a row fits, the next stop wherever two do; a fold row always takes at least two stops.
                    assertEquals("$ahead/$fit/$passed", fit >= 1, fold.exit)
                    assertTrue("$ahead/$fit/$passed", ahead == 0 || fit < 2 || fold.kept >= 1)
                    assertTrue("$ahead/$fit/$passed", !fold.row || fold.folded >= 2)
                    // Never more rows than fit.
                    val rows = (if (fold.passed) 1 else 0) + fold.kept + (if (fold.row) 1 else 0) + (if (fold.exit) 1 else 0)
                    assertTrue("$ahead/$fit/$passed", rows <= fit)
                }
            }
        }
    }
}
