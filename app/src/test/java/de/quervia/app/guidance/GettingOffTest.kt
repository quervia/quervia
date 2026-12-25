package de.quervia.app.guidance

import de.quervia.app.data.MapPoint
import de.quervia.app.guidance.EbertplatzTransfer.a
import de.quervia.app.guidance.EbertplatzTransfer.at
import de.quervia.app.guidance.EbertplatzTransfer.b
import de.quervia.app.guidance.EbertplatzTransfer.connection
import de.quervia.app.guidance.EbertplatzTransfer.tram12
import de.quervia.app.transit.LiveRides
import de.quervia.app.transit.PassedStop
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.TripRef
import de.quervia.app.transit.TripStatus
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When the rider is told to get off, by live data that are steady, gone, wrong by now or back again. */
class GettingOffTest {
    /** The point of the tram's line this [share] of the way along it. */
    private fun on(share: Double) =
        MapPoint(a.latitude + (b.latitude - a.latitude) * share, a.longitude + (b.longitude - a.longitude) * share)

    /** The 12 as in the other tests, 17:03 to 17:22, with its stops apart from each other and the last one two minutes before the exit. */
    private val tram = tram12.copy(
        stops = listOf(
            PassedStop("Gottesweg", on(.2), at(17, 6)),
            PassedStop("Rudolfplatz", on(.45), at(17, 10)),
            PassedStop("Friesenplatz", on(.85), at(17, 20))
        )
    )
    private val trip = connection.copy(legs = connection.legs.map { if (it == tram12) tram else it })

    /** An hour on a train instead. */
    private val longWay = tram.copy(
        line = "RE5",
        departure = at(17, 10),
        arrival = at(18, 10),
        stops = listOf(PassedStop("Brühl", on(.4), at(17, 40)), PassedStop("Köln Süd", on(.8), at(18, 5)))
    ).let { TransitConnection(at(16, 58), at(18, 10), listOf(connection.legs[0], it)) }

    private fun tram12(status: TripStatus): (TripRef) -> TripStatus = { if (it.trip == tram.trip) status else late(0) }

    private val once: (Instant) -> Boolean = { it.isBefore(at(16, 58, 30)) }

    private fun GuidedRide.ready() = whenSaid("Nächste Haltestelle aussteigen: Ebertplatz")
    private fun GuidedRide.now() = whenSaid("Jetzt aussteigen: Ebertplatz")

    @Test fun withSteadyLiveDataTheRiderIsToldInTimeHoweverEarlyOrLateTheTramIs() {
        for (delay in listOf(-180L, -60L, 0L, 300L, 900L)) {
            val ride = guide(at(17, 45), followed = trip, status = tram12(late(delay)))
            // Once the last stop before lies behind, and half a minute before the arrival.
            assertEquals("$delay s", listOf(at(17, 20, 30).plusSeconds(delay)), ride.ready())
            assertEquals("$delay s", listOf(at(17, 21, 30).plusSeconds(delay)), ride.now())
        }
    }

    @Test fun aTramThatLeftLateAndCaughtUpIsAnnouncedByItsArrival() {
        val ride = guide(at(17, 30), followed = trip, status = tram12(late(600, 60)))
        assertEquals(listOf(at(17, 21, 30)), ride.ready())
        assertEquals(listOf(at(17, 22, 30)), ride.now())
        // Only just left, it has not passed the stops it is due at by its arrival.
        assertTrue(ride.minutes.single { it.at == at(17, 13) }.stage, ride.minutes.single { it.at == at(17, 13) }.stage == "ride 1, 4")
    }

    @Test fun aPositionThatShowsTheTramCaughtUpBeatsADelayToldLongAgo() {
        val seen = mapOf(at(17, 0) to a, at(17, 6) to on(.2), at(17, 10) to on(.45), at(17, 15) to on(.65))
        // From 17:15 on it runs in a tunnel.
        val ride = guide(at(17, 30), seen, trip, once, status = tram12(late(900)))
        // The transfer foreseen to be lost while the delay was fresh is safe once the tram is seen on time.
        assertEquals(setOf<String?>(null), ride.minutes.filter { it.at >= at(17, 6) }.map { it.problem }.toSet())
        assertEquals(listOf(at(17, 20, 30)), ride.ready())
        assertEquals(listOf(at(17, 21, 30)), ride.now())
        assertEquals("walk 2", ride.minutes.single { it.at == at(17, 23) }.stage)
    }

    @Test fun standingAtTheStopShowsNothingAboutALateTram() {
        val waiting = listOf(at(17, 0), at(17, 5), at(17, 9), at(17, 14)).associateWith { a }
        val ride = guide(at(17, 17), waiting, trip, once, status = tram12(late(900)))
        assertEquals("wait 1", ride.minutes.last().stage)
        val lost = ride.minutes.map { it.problem }.toSet()
        assertEquals("the transfer is as lost as it was told: $lost", 1, lost.size)
    }

    @Test fun withoutAPositionADelayToldOnceAndNeverAgainHoldsNoAnnouncementBack() {
        val ride = guide(at(17, 45), followed = trip, live = once, status = tram12(late(900)))
        assertTrue("${ride.heard}", ride.ready().single() <= at(17, 20, 30))
        assertEquals(listOf(at(17, 21, 30)), ride.now())
    }

    @Test fun onALongRideTheRiderIsReadyByTheTimetableOnceTheDelayIsOld() {
        val ride = guide(at(18, 20), followed = longWay, live = once, status = tram12(late(900)))
        assertEquals(listOf(at(18, 7)), ride.ready())
        assertEquals(listOf(at(18, 9, 30)), ride.now())
        // What stands on the screen beside it is the timetable's arrival.
        assertEquals(at(18, 10), (ride.at(at(18, 8)).stage as TransitStage.Ride).arrival)
    }

    @Test fun whenTheDelayIsConfirmedAgainOnlyTheMomentToGetOffIsSaidOnceMore() {
        val ride = guide(at(17, 45), followed = trip, live = { once(it) || !it.isBefore(at(17, 25)) }, status = tram12(late(900)))
        assertEquals("${ride.heard}", 1, ride.ready().size)
        assertEquals("early for want of data, then when it arrives", listOf(at(17, 21, 30), at(17, 36, 30)), ride.now())
        val others = ride.said.filterNot { "Jetzt" in it }
        assertEquals(others.distinct(), others)
    }

    @Test fun aPositionOlderThanTheLastDelayToldDoesNotHoldTheCallBack() {
        // Seen leaving late at 17:20; a minute later the service says so too, then neither tells anything any more.
        val seen = mapOf(at(17, 9) to a, at(17, 20) to on(.02))
        val ride = guide(at(18, 25), seen, longWay, { it.isBefore(at(17, 21, 30)) }, status = tram12(late(600)))
        assertEquals("${ride.heard}", listOf(at(18, 9, 30)), ride.now())
        assertEquals(listOf(at(18, 7)), ride.ready())
    }

    @Test fun freshLiveDataTakeACallMadeTooEarlyOutOfTheHeadUntilTheRideArrives() {
        val answers = setOf(at(16, 58), at(17, 15), at(17, 22), at(17, 28), at(17, 34))
        val ride = guide(at(17, 45), followed = trip, live = { it in answers }, status = tram12(late(900)))
        assertEquals("${ride.heard}", listOf(at(17, 21, 30), at(17, 36, 30)), ride.now())
        assertEquals(1, ride.ready().size)
        // Told at 17:22 to arrive at 17:37, the ride has its stops ahead of it again, also while that is old at 17:27 and 17:33.
        assertEquals("ride 1, 3", ride.minutes.single { it.at == at(17, 22) }.stage)
        val heads = ride.minutes.filter { it.at >= at(17, 22) && it.stage.startsWith("ride 1") }.map { it.stage }
        assertEquals(listOf("ride 1, 3", "ride 1, 2", "ride 1, 1, off"), heads.distinct())
    }

    @Test fun anAnswerThatNeverComesAgainLeavesTheRiderCalledAtTheArrivalItTold() {
        val answers = setOf(at(16, 58), at(17, 23))
        val ride = guide(at(17, 45), followed = trip, live = { it in answers }, status = tram12(late(900)))
        assertEquals("${ride.heard}", listOf(at(17, 21, 30), at(17, 36, 30)), ride.now())
        assertTrue(ride.minutes.filter { it.at in at(17, 23)..at(17, 36) }.none { "now" in it.stage })
    }

    @Test fun anArrivalToldALittleLaterLeavesTheCallInTheHead() {
        // Called by the timetable for 17:22, then told to arrive at 17:24.
        val answers = setOf(at(16, 58), at(17, 22))
        val ride = guide(at(17, 45), followed = trip, live = { it in answers }, status = tram12(late(120)))
        assertEquals("${ride.heard}", listOf(at(17, 21, 30)), ride.now())
        assertEquals(listOf("ride 1, 1, off now"), listOf(22, 23).map { m -> ride.minutes.single { it.at == at(17, m) }.stage }.distinct())
    }

    @Test fun aPositionThatShowsTheRideStillOnItsWayTakesTheCallBackOnce() {
        val seen = mapOf(at(17, 24) to on(.6), at(17, 32) to on(1.0))
        val ride = guide(at(17, 40), seen, trip, once, status = tram12(late(900)))
        assertEquals("ride 1, 1, off now", ride.minutes.single { it.at == at(17, 23) }.stage)
        assertEquals("ride 1, 2", ride.minutes.single { it.at == at(17, 24) }.stage)
        assertEquals("${ride.heard}", at(17, 21, 30), ride.now().first())
        assertEquals("${ride.heard}", 2, ride.now().size)
    }

    @Test fun anOldDelayLongerThanTheWholeRideDoesNotKeepTheRiderWaitingPastTheTimetablesCall() {
        // Told 20 minutes late once, on a ride of 19; it caught up, and in the tunnel there is no position.
        for (seen in listOf(emptyMap(), mapOf(at(17, 1) to a))) {
            val ride = guide(at(17, 24), seen, trip, once, status = tram12(late(1_200)))
            assertEquals("${ride.heard}", listOf(at(17, 20, 30)), ride.ready())
            assertEquals("${ride.heard}", listOf(at(17, 21, 30)), ride.now())
            // Until then nothing shows that the tram has left.
            assertEquals(if (seen.isEmpty()) "walk 0" else "wait 1", ride.minutes.single { it.at == at(17, 19) }.stage)
            assertEquals("ride 1, 1, off now", ride.minutes.single { it.at == at(17, 22) }.stage)
        }
    }

    @Test fun aDelayLongerThanTheRideMovesTheCallWhileItIsConfirmed() {
        for (seen in listOf(emptyMap(), mapOf(at(17, 1) to a))) {
            val ride = guide(at(17, 50), seen, trip, status = tram12(late(1_200)))
            assertEquals("${ride.heard}", listOf(at(17, 40, 30)), ride.ready())
            assertEquals("${ride.heard}", listOf(at(17, 41, 30)), ride.now())
            assertTrue(ride.minutes.filter { it.at < at(17, 22) }.none { it.stage.startsWith("ride") })
        }
    }

    @Test fun aDelayConfirmedPastThePlannedArrivalIsNotFollowedByTheTimetablesCallOnceItIsOld() {
        // Last told at 17:20, so it counts until 17:25: the tram was still to come when the timetable had it arrive.
        val ride = guide(at(17, 50), mapOf(at(17, 1) to a), trip, { it <= at(17, 20) }, status = tram12(late(1_500)))
        assertEquals("wait 1", ride.minutes.single { it.at == at(17, 27) }.stage)
        assertEquals("${ride.heard}", listOf(at(17, 46, 30)), ride.now())
    }

    @Test fun aRiderSeenOnTheWayToTheStopOrAtItIsNotTakenToBeOnBoard() {
        // Two kilometres to the stop, of which the rider has not walked much.
        val far = MapPoint(a.latitude - .018, a.longitude)
        val walk = connection.legs[0].copy(points = listOf(far, a), meters = 2_000.0)
        val farther = trip.copy(legs = listOf(walk) + trip.legs.drop(1))
        val entrance = MapPoint(a.latitude, a.longitude - .0028)
        // On the way, on the platform, and once there at an entrance 200 m beside the line.
        for ((first, then) in listOf(MapPoint(a.latitude - .015, a.longitude).let { it to it }, a to a, a to entrance)) {
            val seen = (0..23).associate { at(17, 0).plusSeconds(it * 60L) to if (it == 0) first else then }
            val ride = guide(at(17, 24), seen, farther, once, status = tram12(late(1_500)))
            assertEquals("${ride.heard}", emptyList<Instant>(), ride.ready() + ride.now())
            assertTrue("${ride.minutes}", ride.minutes.none { it.stage.startsWith("ride") })
        }
    }

    @Test fun aRiderCalledWhileStillAtTheStopIsSentBackToWaitingAndCalledAgainAtTheArrival() {
        // The one answer after the call is old again before the tram leaves at 17:28.
        val answers = setOf(at(16, 58), at(17, 22))
        val ride = guide(at(17, 50), mapOf(at(17, 1) to a), trip, { it in answers }, status = tram12(late(1_500)))
        assertEquals("wait 1", ride.minutes.single { it.at == at(17, 23) }.stage)
        assertEquals("ride 1, 4", ride.minutes.single { it.at == at(17, 29) }.stage)
        assertEquals("${ride.heard}", listOf(at(17, 21, 30), at(17, 46, 30)), ride.now())
    }

    @Test fun aTransferReachedAfterTheNextRidesPlannedDepartureIsNotSkippedByItsTimetable() {
        // Both 40 minutes late: at the transfer from 18:02 on, the 18 has long arrived by its timetable.
        val ride = guide(at(18, 12), followed = trip, live = { it.isBefore(at(17, 10)) }) { late(2_400) }
        assertEquals("walk 2", ride.minutes.single { it.at == at(18, 5) }.stage)
        assertEquals(emptyList<Instant>(), ride.whenSaid("Jetzt aussteigen: Slabystr."))
    }

    @Test fun aSearchOnBoardByTheTimetableStartsWhereTheRideArrives() {
        var elapsed = 0L
        val rides = LiveRides({ at(16, 58).toEpochMilli() + elapsed }) { elapsed }
        val late = tram.copy(
            departure = tram.departure.plusSeconds(1_200),
            arrival = tram.arrival.plusSeconds(1_200),
            departureDelay = 1_200,
            arrivalDelay = 1_200
        )
        rides.hear(listOf(trip.copy(legs = trip.legs.map { if (it == tram) late else it })))
        val guide = TransitGuide(trip, rides)
        elapsed = 23 * 60_000L
        guide.update(null, at(17, 21))
        assertEquals(tram.to, guide.replanFrom(at(17, 21), a).stop)
    }

    @Test fun aRideTakenToLeaveOnlyJustBeforeItsPlannedArrivalIsCalledInOrder() {
        val ride = guide(at(17, 45), followed = trip, live = once, status = tram12(late(1_080)))
        assertEquals("${ride.heard}", listOf(at(17, 20, 30)), ride.ready())
        assertEquals("${ride.heard}", listOf(at(17, 21, 30)), ride.now())
    }

    @Test fun aRideWaitedForPastItsPlannedArrivalIsNotLeftAtOnce() {
        val waiting = (0..27).associate { at(17, 0).plusSeconds(it * 60L) to a }
        val ride = guide(at(17, 50), waiting, trip, once, status = tram12(late(1_500)))
        assertEquals("ride 1", ride.minutes.single { it.at == at(17, 29) }.stage.take(6))
        assertEquals("${ride.heard}", listOf(at(17, 46, 30)), ride.now())
    }

    @Test fun theStripBesideATransferThatCannotBeMadeNeverSaysItIsEnough() {
        // A quarter of an hour late the 18 is gone; ten minutes late two minutes are left for one on foot.
        for (delay in listOf(900L, 600L)) {
            val ride = guide(at(17, 40), followed = trip, live = { it.isBefore(at(17, 20)) }, status = tram12(late(delay)))
            val strips = ride.times.mapNotNull { transit ->
                (transit.stage as? TransitStage.Ride)?.takeIf { it.leg == 1 && it.getOffNext }
                    ?.let { transferStrip(trip, transit, it, 3, transit.at!!) }
            }
            assertTrue(strips.isNotEmpty())
            assertFalse("$delay s: ${strips.map { it.tight }}", strips.any { !it.tight })
        }
        val both = guide(at(17, 40), followed = trip, live = { it.isBefore(at(17, 20)) }) { late(900) }
        val getsOff = both.times.last { (it.stage as? TransitStage.Ride)?.getOffNext == true }
        val stage = getsOff.stage as TransitStage.Ride
        assertFalse("both are late: it holds", transferStrip(trip, getsOff, stage, 3, getsOff.at!!).tight)
    }
}
