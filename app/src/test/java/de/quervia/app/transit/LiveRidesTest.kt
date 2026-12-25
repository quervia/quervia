package de.quervia.app.transit

import de.quervia.app.data.PlanningException
import de.quervia.app.data.Recovery
import de.quervia.app.guidance.EbertplatzTransfer.at
import de.quervia.app.guidance.EbertplatzTransfer.connection
import de.quervia.app.guidance.EbertplatzTransfer.tram12
import de.quervia.app.guidance.EbertplatzTransfer.tram18
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The one record of what the service last told of each ride, by a clock the test moves. */
class LiveRidesTest {
    private var now = at(17, 0)

    /** Runs on by itself; the time of day can be set back beside it. */
    private var elapsed = 0L
    private val rides = LiveRides({ now.toEpochMilli() }, { elapsed })

    private fun pass(seconds: Long) {
        now = now.plusSeconds(seconds)
        elapsed += seconds * 1_000
    }

    private suspend fun told(vararg states: Pair<TransitLeg, TripStatus?>) =
        rides.refresh(states.map { it.first }, { states.map { it.second } }) {}

    private fun late(departure: Long?, arrival: Long? = departure) = TripStatus(false, departure, arrival)

    private val cancelled = TripStatus(true, null, null)

    @Test fun aDelayCountsForFiveMinutesAndThenTheRideIsBackOnItsTimetable() = runTest {
        told(tram12 to late(120), tram18 to late(0))
        pass(299)
        val live = rides.shown(connection)
        assertEquals(at(17, 5), live.legs[1].departure)
        assertEquals("2\u00A0Min. später", live.punctuality()!!.text)
        assertTrue(live.live)

        pass(1)
        val aged = rides.shown(live)
        assertEquals(at(17, 3), aged.legs[1].departure)
        assertNull(aged.punctuality())
        assertTrue(aged.notKnown)
        assertFalse(aged.live)

        // Fresh data bring it back by themselves.
        told(tram12 to late(180))
        assertEquals(at(17, 6), rides.shown(aged).legs[1].departure)
        assertEquals(" (nicht für alle Fahrten)", rides.shown(aged).partly)
    }

    @Test fun aConnectionIsLiveOnlyWhereSomethingIsKnownOfItsRides() = runTest {
        // Planned with live data that say nothing about these rides.
        assertFalse(rides.hear(listOf(connection.copy(live = true))).single().live)
        told(tram12 to late(null))
        assertFalse(rides.shown(connection).live)
        told(tram12 to cancelled)
        assertTrue(rides.shown(connection).live)
        // Of a way on foot nothing live can be known.
        val walk = connection.copy(legs = connection.legs.take(1), live = true)
        assertFalse(rides.hear(listOf(walk)).single().live)
    }

    @Test fun settingTheDeviceClockBackKeepsNoDelayAlive() = runTest {
        told(tram12 to late(120))
        elapsed += LiveRides.MAX_AGE_MS
        now = now.minusSeconds(3_600)
        assertEquals(NOT_KNOWN, rides.shown(tram12))
    }

    @Test fun aCancellationStaysAsTheLastKnownStateUntilTakenBackOrOver() = runTest {
        told(tram12 to cancelled)
        assertEquals("Fällt aus: 12", rides.shown(connection).liveSummary())
        pass(300)
        val stale = rides.shown(connection)
        assertEquals("Fällt aus: 12 (Stand\u00A017:00)", stale.liveSummary())
        assertEquals(at(17, 0), stale.legs[1].lastKnown)

        // A new search without fresh live data plans the ride as if it ran.
        assertTrue(rides.hear(listOf(connection)).single().cancelled)
        // An answer that tells nothing takes nothing back.
        told(tram12 to null)
        assertTrue(rides.shown(tram12).cancelled)
        // A fresh one does, at once.
        told(tram12 to late(null))
        assertEquals(NOT_KNOWN, rides.shown(tram12))

        told(tram12 to cancelled)
        pass(300)
        now = at(17, 21, 59)
        assertTrue(rides.shown(tram12).cancelled)
        assertEquals(1_000L, rides.nextChange(listOf(connection)))
        now = at(17, 22)
        assertEquals(NOT_KNOWN, rides.shown(tram12))
        assertNull(rides.nextChange(listOf(connection)))
    }

    @Test fun aFreshAnswerWithoutADelayClearsItButTheGuidanceStillExpectsIt() = runTest {
        told(tram12 to late(240))
        told(tram12 to late(null))
        assertEquals(NOT_KNOWN, rides.shown(tram12))
        assertEquals(240L, rides.expected(tram12).laterDeparture)
        pass(3_600)
        assertEquals(240L, rides.expected(tram12).laterArrival)
        told(tram12 to late(0))
        assertEquals(0L, rides.expected(tram12).laterDeparture)
    }

    @Test fun walksFollowTheRideBeforeThemAndNothingIsLostOnTheWayBack() = runTest {
        // Boards late and catches up: the stops between stay within the ride.
        told(tram12 to late(600, 60), tram18 to late(-60, 0))
        val live = rides.shown(connection)
        assertEquals(listOf(at(17, 16), at(17, 20), at(17, 23)), live.legs[1].stops.map { it.arrival })
        assertEquals(at(17, 23) to at(17, 24), live.legs[2].departure to live.legs[2].arrival)
        assertEquals(at(17, 33), live.legs[3].departure)
        assertEquals(at(17, 49), live.arrival)

        pass(300)
        assertEquals(connection, rides.shown(live))
    }

    @Test fun theWayToTheFirstRideStartsEarlierWhereItLeavesBeforeItsTime() = runTest {
        told(tram12 to late(-120))
        val live = rides.shown(connection)
        assertEquals(at(16, 56), live.departure)
        assertEquals(at(17, 1), live.legs[0].arrival)
        assertEquals(at(17, 1), live.legs[1].departure)
    }

    @Test fun oneRideHasOneStateInEveryConnectionBetweenTheSameStops() = runTest {
        val other = TransitConnection(at(17, 3), at(17, 22), listOf(tram12))
        // The answer of a search tells it as well as the question about the rides.
        rides.hear(listOf(connection.copy(live = true, legs = connection.legs.map { if (it == tram12) it.copy(cancelled = true) else it })))
        assertTrue(rides.shown(other).cancelled)
        // The trip on to another stop is another matter.
        assertFalse(rides.shown(other.copy(legs = listOf(tram12.copy(to = tram18.to)))).cancelled)
    }

    /** A connection of [count] rides, named by their number; [odd] has an identifier the service refuses. */
    private fun many(count: Int, odd: Int? = null) = (1..count).map { tram12.copy(trip = if (it == odd) "nv t$it" else "nv:t$it") }

    @Test fun ridesAreAskedForInGroupsOfSixAndAFailedOneLeavesTheOthers() = runTest {
        val asked = mutableListOf<List<String>>()
        var shown = 0
        val all = many(13)
        rides.refresh(all, { group ->
            asked += group.map { it.trip }
            if (asked.size == 1) throw PlanningException("Die Fahrplanauskunft ist gerade nicht verfügbar.", Recovery.RETRY)
            group.map { late(60) }
        }) { shown++ }
        assertEquals(listOf(6, 6, 1), asked.map { it.size })
        assertEquals("nv:t7", asked[1].first())
        assertEquals(2, shown)
        assertEquals(List(6) { null } + List(7) { 60L }, all.map { rides.shown(it).departureDelay })
    }

    @Test fun anAnswerThatDoesNotFitItsGroupTellsNothing() = runTest {
        rides.refresh(many(2), { listOf(late(60)) }) { error("told") }
        assertEquals(NOT_KNOWN, rides.shown(many(1).single()))
    }

    @Test fun aServiceThatAnswersNothingIsNotAskedForTheRest() = runTest {
        var asked = 0
        rides.refresh(many(13), {
            asked++
            throw PlanningException("Zu viele Anfragen.", Recovery.RETRY, outage = true)
        }) {}
        assertEquals(1, asked)
        // Nor one without fresh live data.
        rides.refresh(many(13), {
            asked++
            null
        }) {}
        assertEquals(2, asked)
    }

    @Test fun aRideTheServiceWouldRefuseDoesNotCostItsGroupTheirState() = runTest {
        val all = many(3, odd = 2)
        rides.refresh(all, { group ->
            assertEquals(listOf("nv:t1", "nv:t3"), group.map { it.trip })
            group.map { late(0) }
        }) {}
        assertEquals(listOf(0L, null, 0L), all.map { rides.shown(it).departureDelay })
    }

    @Test fun aRideIsAskedForOnceAMinuteHoweverItIsAnswered() = runTest {
        val mine = listOf(tram12, tram18)
        assertEquals(0L, rides.dueIn(mine))
        rides.refresh(mine, { null }) {}
        assertEquals(60_000L, rides.dueIn(mine))
        pass(20)
        assertEquals(40_000L, rides.dueIn(mine))
        // A search with live data told of them just now.
        rides.hear(listOf(connection.copy(live = true)))
        assertEquals(60_000L, rides.dueIn(mine))
        pass(60)
        assertEquals(0L, rides.dueIn(mine))
        assertNull(rides.dueIn(listOf(tram12.copy(trip = null))))
    }

    @Test fun theDelayOfARideThatIsStillGuidedOutlivesItsPlannedArrival() = runTest {
        told(tram12 to late(3_600))
        pass(5_400)
        // Another search meanwhile clears out what is over.
        rides.hear(listOf(connection.copy(legs = listOf(tram18))))
        assertEquals(3_600L, rides.expected(tram12).laterArrival)
    }
}
