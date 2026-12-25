package de.quervia.app.guidance

import androidx.compose.ui.unit.IntSize
import de.quervia.app.data.MapPoint
import de.quervia.app.guidance.EbertplatzTransfer.at
import de.quervia.app.guidance.EbertplatzTransfer.connection
import de.quervia.app.guidance.EbertplatzTransfer.tram12
import de.quervia.app.guidance.EbertplatzTransfer.tram18
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.TransitLeg
import de.quervia.app.transit.TransitStop
import de.quervia.app.ui.SEP
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The offer after a break: its words, when it leaves, what stays as planned, and the chip at the map's edge. */
class OfferTest {

    private val trips = setOf("nv:t1", "nv:t2")
    private val base = OfferBase(trips, arrival = at(17, 49), departure = at(17, 34))

    @Test fun comparisonsAreInWords() {
        assertEquals("11${NBSP}Min. später", compareText(660))
        assertEquals("1${NBSP}Std. später", compareText(3_600))
        assertEquals("1${NBSP}Std. 5${NBSP}Min. später", compareText(3_900))
        assertEquals("2${NBSP}Min. früher", compareText(-120))
        // Never "gleich" alone: the guidance says that for "soon" ("Gleich aussteigen").
        assertEquals("gleiche Ankunft", compareText(20))
        assertEquals("Linie 3", takeName(tram12.copy(line = "3")))
        assertEquals("RE5", takeName(tram12.copy(line = "RE5")))
    }

    @Test fun aReplacementLaterAlongTheTripSaysWhatStaysAsPlanned() {
        // The tram 12 as planned, then on foot, then a new tram 16 instead of the 18.
        val sixteen = tram18.copy(line = "16", trip = "nv:t9", departure = at(17, 35), arrival = at(17, 50))
        val replacement = TransitConnection(at(16, 58), at(17, 58), connection.legs.take(3) + sixteen + connection.legs[4])
        val offer = offerView(replacement, base, OfferRider(at(17, 0)), emptyList(), keepOld = false)
        assertEquals("Stattdessen", offer.label)
        assertEquals(sixteen, offer.ride)
        assertEquals("um 17:35", offer.countdown)
        assertNull(offer.tight)
        assertEquals("Erst wie geplant: 12 bis Ebertplatz, 1${NBSP}Min. zu Fuß.", offer.keep)
        // Walked to only after the tram: no time to set off from here.
        assertNull(offer.leaveBy)
        assertEquals("an 17:58${SEP}9${NBSP}Min. später", offer.cost)
        assertEquals("Linie 16 nehmen", offer.take)
        // Short of room "Linie" goes, never the verb.
        assertEquals("16 nehmen", offer.takeShort)
        assertEquals("mit der 12", offer.chip!!.how)
        assertEquals("ab Ebertplatz", offer.chip!!.stop)
    }

    @Test fun aReplacementLeavingLateSaysWhenToSetOffAndThatNothingIsSooner() {
        val late = tram18.copy(line = "RE5", trip = "nv:t9", departure = at(18, 20), arrival = at(18, 40))
        val walk = connection.legs[0].copy(departure = at(18, 5), arrival = at(18, 15))
        val replacement = TransitConnection(at(18, 5), at(18, 40), listOf(walk, late))
        val offer = offerView(replacement, base, OfferRider(at(17, 20)), emptyList(), keepOld = false)
        assertEquals("Stattdessen${SEP}nichts fährt früher", offer.label)
        assertEquals("um 18:20", offer.countdown)
        assertEquals("Losgehen spätestens 18:10${SEP}10${NBSP}Min. Fußweg", offer.leaveBy)
        // The clock time stands in the line above; below it only where.
        assertEquals("ab Ebertplatz, Gleis${NBSP}2${SEP}ohne Live-Daten", offer.where)
        assertEquals("an 18:40${SEP}51${NBSP}Min. später", offer.cost)
        assertEquals("RE5 nehmen", offer.take)
        assertEquals("RE5 nehmen", offer.takeShort)
        assertEquals("10${NBSP}Min. zu Fuß", offer.chip!!.how)
        assertEquals("Stattdessen RE5 um 18:20 ab Gleis 2, ohne Live-Daten.", offerSpoken(replacement, trips, at(17, 20)))
    }

    /**
     * The lost transfer of the jury trip: the guidance walks from Köln Dom/Hbf to the IC at Köln Hbf in 3 minutes (the timetable's
     * walk between two feeds); the search again from Köln Dom/Hbf walks the same 217 m to the RE5 in 5 (a footpath inside one
     * feed). Offered, the walk keeps the 3 minutes the rider was shown, and the guidance on it walks them too.
     */
    @Test fun aWalkTheGuidanceAlreadyShowedKeepsItsMinutesInTheOffer() = with(DomTransfer) {
        val found = TransitConnection(at(10, 27), at(10, 55), listOf(fromStop, re5)).walkedAs(followed)
        val walk = found.legs.first()
        assertEquals(Duration.between(across.departure, across.arrival), Duration.between(walk.departure, walk.arrival))
        assertEquals("the ride is reached as found", at(10, 32), walk.arrival)
        assertEquals(walk.departure, found.departure)
        val offer = offerView(
            found,
            OfferBase(setOf(eighteen.trip!!, "fv:ic"), at(10, 36), at(10, 17)),
            OfferRider(at(10, 23)),
            emptyList(),
            keepOld = false
        )
        assertEquals("10:32 ab Köln Hbf${SEP}ohne Live-Daten${SEP}3${NBSP}Min. Fußweg", offer.where)
    }

    @Test fun aWalkOfAnotherWayOrWithoutRoomKeepsItsOwnMinutes() = with(DomTransfer) {
        // To a stop of another name far off.
        val elsewhere = fromStop.copy(
            to = TransitStop("Köln Breslauer Platz", null, "nv:bp"),
            points = listOf(domStop, EbertplatzTransfer.d)
        )
        val other = TransitConnection(at(10, 27), at(10, 55), listOf(elsewhere, re5))
        assertEquals(other, other.walkedAs(followed))
        // The same names without platforms at other spots: a station's name stands for platforms far apart.
        val unnamed = TransitStop("Köln Hbf", null, null)
        val far =
            TransitConnection(
                at(10, 27),
                at(10, 55),
                listOf(fromStop.copy(to = unnamed, points = listOf(domStop, EbertplatzTransfer.d)), re5)
            )
        assertEquals(far, far.walkedAs(followed.copy(legs = listOf(eighteen, across.copy(to = unnamed), intercity))))
        // Timed as a longer followed walk, a walk would begin before the ride ahead of it ends, or before the connection leaves.
        val longer = followed.copy(legs = listOf(eighteen, across.copy(arrival = at(10, 18)), intercity))
        val tight =
            TransitConnection(
                at(10, 3),
                at(10, 55),
                listOf(eighteen.copy(arrival = at(10, 30)), fromStop.copy(departure = at(10, 30)), re5)
            )
        assertEquals(tight, tight.walkedAs(longer))
        val fromHere = TransitConnection(at(10, 27), at(10, 55), listOf(fromStop, re5))
        assertEquals(fromHere, fromHere.walkedAs(longer))
    }

    @Test fun aKeptRideThatRunsLateJudgesTheTransferByItsLiveArrival() {
        // The kept tram is planned in at 17:20 but runs 15 minutes late. The offered ride leaves 17:41, 6 minutes after
        // that live arrival, with a 5 minute walk between.
        val kept = tram12.copy(trip = "nv:t1", departure = at(17, 5), arrival = at(17, 20))
        val walk = connection.legs[0].copy(departure = at(17, 20), arrival = at(17, 25))
        val ride = tram18.copy(line = "RE5", trip = "nv:t9", departure = at(17, 41), arrival = at(17, 55))
        val offered = TransitConnection(at(17, 5), at(17, 55), listOf(kept, walk, ride))
        val planned = offerView(offered, base, OfferRider(at(17, 22), walkLeft = 300), emptyList(), keepOld = true)
        val live = OfferRider(at(17, 22), walkLeft = 300, liveArrivals = mapOf("nv:t1" to at(17, 35)))
        assertEquals(false, planned.tight)
        assertEquals(true, offerView(offered, base, live, emptyList(), keepOld = true).tight)
    }

    @Test fun aSoonReplacementCountsDownWithItsState() {
        val three = tram18.copy(line = "3", trip = "nv:t9", departure = at(17, 10), arrival = at(17, 40))
        val walk = connection.legs[0].copy(departure = at(17, 0), arrival = at(17, 2))
        val offer =
            offerView(
                TransitConnection(at(17, 0), at(17, 45), listOf(walk, three)),
                base,
                OfferRider(at(17, 0)),
                emptyList(),
                keepOld = true
            )
        assertEquals("in${NBSP}10${NBSP}Min.", offer.countdown)
        assertEquals(false, offer.tight)
        assertEquals("17:10 ab Ebertplatz, Gleis${NBSP}2${SEP}ohne Live-Daten${SEP}2${NBSP}Min. Fußweg", offer.where)
        assertTrue(offer.keepOld)
        assertNull(offer.keep)
        assertEquals(
            "Stattdessen Linie 3 in 10 Minuten ab Gleis 2, ohne Live-Daten.",
            offerSpoken(TransitConnection(at(17, 0), at(17, 45), listOf(walk, three)), trips, at(17, 0))
        )
    }

    @Test fun theWalkUnderWayGivesTheOfferItsOneWalkingTime() {
        val three = tram18.copy(line = "3", trip = "nv:t9", departure = at(17, 10), arrival = at(17, 40))
        val walk = connection.legs[0].copy(departure = at(17, 0), arrival = at(17, 2))
        val replacement = TransitConnection(at(17, 0), at(17, 45), listOf(walk, three))
        // The plan says 2 minutes; the rider's way on foot knows 3 are left, as the strip would have said.
        val offer = offerView(replacement, base, OfferRider(at(17, 0), walkLeft = 180), emptyList(), keepOld = false)
        assertEquals("17:10 ab Ebertplatz, Gleis${NBSP}2${SEP}ohne Live-Daten${SEP}3${NBSP}Min. Fußweg", offer.where)
        assertEquals("3${NBSP}Min. zu Fuß", offer.chip!!.how)
    }

    @Test fun anOfferGoingOnInTheRideTheRiderSitsInNamesTheRideToCatch() {
        // In the tram 12, which now goes on to Slabystr.; there the RE5 is the ride to catch.
        val twelve = tram12.copy(to = EbertplatzTransfer.stopD, arrival = at(17, 30))
        val re5 = tram18.copy(line = "RE5", mode = "RAIL", trip = "nv:t9", departure = at(17, 36), arrival = at(17, 50))
        val connection = TransitConnection(at(17, 3), at(17, 55), listOf(twelve, re5, EbertplatzTransfer.connection.legs.last()))
        val offer = offerView(connection, base, OfferRider(at(17, 20), riding = "nv:t1"), emptyList(), keepOld = false)
        assertEquals(re5, offer.ride)
        assertEquals("Bleib in der 12 bis Slabystr.", offer.keep)
        assertEquals("RE5 nehmen", offer.take)
        assertEquals("mit der 12", offer.chip!!.how)
        assertEquals(
            "Bleib in der 12 bis Slabystr., dann RE5 in 16 Minuten ab Gleis 2, ohne Live-Daten.",
            offerSpoken(connection, trips, at(17, 20), riding = "nv:t1")
        )
        // Not sitting in it: what stays reads as planned.
        assertEquals(
            "Erst wie geplant: 12 bis Slabystr.",
            offerView(connection, base, OfferRider(at(17, 0)), emptyList(), keepOld = false).keep
        )
    }

    @Test fun anotherVehicleOfTheSameLineIsNamedOnceOnTheChip() {
        val sixteen = tram18.copy(line = "16", trip = "nv:t9", departure = at(17, 35), arrival = at(17, 50))
        val twelve = tram12.copy(line = "16")
        val legs = connection.legs
        val offer =
            offerView(
                TransitConnection(at(16, 58), at(17, 58), listOf(twelve, legs[2], sixteen, legs[4])),
                base,
                OfferRider(at(17, 20), riding = "nv:t1"),
                emptyList(),
                keepOld = false
            )
        assertEquals("Linie 16 nehmen", offer.take)
        assertEquals("ab Ebertplatz", offer.chip!!.stop)
        assertNull(offer.chip!!.how)
    }

    @Test fun theChipStandsAtTheEdgeTowardsAStopOutOfView() {
        val half = IntSize(50, 20)
        val area = EdgeArea(400f, 800f, 100f, 100f, 12f)
        // In view: no chip.
        assertNull(edgeSpot(200f, 400f, area, half))
        // Straight above the free map: at its top edge, the arrow up.
        val above = edgeSpot(200f, -300f, area, half)!!
        assertEquals(200f, above.x, .5f)
        assertEquals(100f + 12f + 20f, above.y, .5f)
        assertEquals(0f, above.angle, .5f)
        // To the right: at the right edge, the arrow pointing right.
        val right = edgeSpot(900f, 400f, area, half)!!
        assertEquals(400f - 12f - 50f, right.x, .5f)
        assertEquals(90f, right.angle, .5f)
        assertFalse(right.y < 100f)
    }

    @Test fun stayingInNamesTheVehicleWithItsArticle() {
        val to = tram12.to?.name
        assertEquals("Bleib in der 12 bis $to", stayIn(tram12))
        assertEquals("Bleib in der S6 bis $to", stayIn(tram12.copy(mode = "SUBURBAN", line = "S6")))
        assertEquals("Bleib in der U18 bis $to", stayIn(tram12.copy(mode = "SUBWAY", line = "U18")))
        assertEquals("Bleib im RE5 bis $to", stayIn(tram12.copy(mode = "REGIONAL_RAIL", line = "RE5")))
    }

    /**
     * Each further connection under "Andere" has the first offer's whole form: the clock time once, the way to its stop, and
     * within half an hour whether that way is enough.
     */
    @Test fun aFurtherReplacementHasTheOffersWholeForm() {
        val now = at(17, 0)
        val walk = connection.legs[0].copy(departure = at(17, 0), arrival = at(17, 5))
        val soon = tram18.copy(line = "3", trip = "nv:t9", departure = at(17, 10), arrival = at(17, 40))
        val near = choice(TransitConnection(now, at(17, 45), listOf(walk, soon)), base, OfferRider(now))
        assertEquals("in${NBSP}10${NBSP}Min.", near.offer.countdown)
        assertEquals(false, near.offer.tight)
        assertEquals("17:10 ab Ebertplatz, Gleis${NBSP}2${SEP}ohne Live-Daten${SEP}5${NBSP}Min. Fußweg", near.offer.where)
        assertNull(near.offer.leaveBy)

        val tight = choice(TransitConnection(now, at(17, 40), listOf(walk, soon.copy(departure = at(17, 5)))), base, OfferRider(now))
        assertEquals(true, tight.offer.tight)

        // Far off, 25 minutes on foot: no countdown, so no verdict; the walk is named in when to set off.
        val farWalk = walk.copy(arrival = at(17, 25))
        val re5 = soon.copy(line = "RE5", departure = at(17, 39), arrival = at(17, 55))
        val far = choice(TransitConnection(now, at(17, 55), listOf(farWalk, re5)), base, OfferRider(now))
        assertEquals("um 17:39", far.offer.countdown)
        assertNull(far.offer.tight)
        assertEquals("ab Ebertplatz, Gleis${NBSP}2${SEP}ohne Live-Daten", far.offer.where)
        assertEquals("Losgehen spätestens 17:14${SEP}25${NBSP}Min. Fußweg", far.offer.leaveBy)
        assertEquals("an 17:55${SEP}6${NBSP}Min. später", far.cost)
        assertEquals("RE5 nehmen", far.offer.take)

        for (option in listOf(near, tight, far)) {
            val lines = listOfNotNull(option.offer.countdown, option.offer.where, option.cost, option.offer.keep, option.offer.leaveBy)
            lines.zipWithNext().forEach { (above, below) ->
                val times = Regex("""\d{1,2}:\d{2}""").findAll(above).map { it.value }.toSet()
                assertTrue("$above / $below", times.none { it in below })
            }
        }
    }

    @Test fun anArrivalAtThePlannedMinuteIsTheSameArrivalNeverGleichAlone() {
        val nine = tram18.copy(line = "9", trip = "nv:t9", departure = at(17, 30), arrival = at(17, 45))
        val walk = connection.legs[0].copy(departure = at(17, 20), arrival = at(17, 25))
        val offer =
            offerView(TransitConnection(at(17, 20), at(17, 49), listOf(walk, nine)), base, OfferRider(at(17, 20)), emptyList(), false)
        assertEquals("an 17:49${SEP}gleiche Ankunft", offer.cost)
    }
}

/** The jury trip's transfer at Köln Dom/Hbf: the 18 in, 3 minutes on foot to the IC at Köln Hbf; found again, 5 to the RE5. */
private object DomTransfer {
    val domStop = MapPoint(50.94180, 6.95761)
    private val hbf = MapPoint(50.94303, 6.95874)
    private val dom = TransitStop("Köln Dom/Hbf", "1", "rv:dom")
    val eighteen = tram12.copy(line = "18", to = dom, arrival = at(10, 11), points = listOf(EbertplatzTransfer.a, domStop))
    val across = TransitLeg(
        "WALK", null, null, null, null, dom, TransitStop("Köln Hbf", null, "fv:hbf"), at(10, 11), at(10, 14), 216.0, listOf(domStop, hbf)
    )
    val intercity = tram18.copy(
        mode = "RAIL",
        line = "IC 35",
        from = across.to,
        departure = at(10, 17),
        arrival = at(10, 36),
        points = listOf(hbf),
        trip = "fv:ic"
    )
    val followed = TransitConnection(at(10, 3), at(10, 36), listOf(eighteen, across, intercity))
    val fromStop = across.copy(
        from = dom.copy(platform = null),
        to = TransitStop("Köln Hbf", null, "rv:hbf"),
        departure = at(10, 27),
        arrival = at(10, 32),
        meters = 217.0
    )
    val re5 = intercity.copy(line = "RE5", departure = at(10, 32), arrival = at(10, 55), trip = "rv:re5")
}
