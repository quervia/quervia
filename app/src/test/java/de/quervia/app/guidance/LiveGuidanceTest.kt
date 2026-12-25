package de.quervia.app.guidance

import de.quervia.app.data.MapPoint
import de.quervia.app.guidance.EbertplatzTransfer.a
import de.quervia.app.guidance.EbertplatzTransfer.at
import de.quervia.app.guidance.EbertplatzTransfer.b
import de.quervia.app.guidance.EbertplatzTransfer.c
import de.quervia.app.guidance.EbertplatzTransfer.connection
import de.quervia.app.guidance.EbertplatzTransfer.tram12
import de.quervia.app.guidance.EbertplatzTransfer.tram18
import de.quervia.app.transit.NO_LIVE
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.TripRef
import de.quervia.app.transit.TripStatus
import kotlinx.coroutines.ExperimentalCoroutinesApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A guidance while the live data go away and come back. The one clock is the test's; it starts at 16:58. */
@OptIn(ExperimentalCoroutinesApi::class)
class LiveGuidanceTest {
    /** The 12 leaves four minutes late and arrives five late; the 18 is on time, with six minutes left for the transfer. */
    private val bothKnown: (TripRef) -> TripStatus = { if (it.trip == "nv:t1") late(240, 300) else late(0) }

    @Test fun liveDataThatGoAndComeBackChangeNothingButAnEarlierCallToGetOff() {
        val steady = guide(at(17, 45), status = bothKnown)
        assertTrue("walks, waits, rides and changes: ${steady.minutes}", steady.minutes.map { it.stage.take(6) }.toSet().size >= 4)
        // Away at every point of the way, and back: for less and for longer than a delay counts.
        for (gone in 0..40 step 2) {
            val from = begin.plusSeconds(gone * 60L + 30)
            for (length in listOf(3L, 8L, 20L)) {
                val broken =
                    guide(at(17, 45), live = { it.isBefore(from) || it.isAfter(from.plusSeconds(length * 60)) }, status = bothKnown)
                val what = "live data gone from minute $gone for $length"
                assertEquals("$what: no search for another connection", 0, broken.searches)
                if (length < 5) {
                    assertEquals(what, steady.minutes, broken.minutes)
                    assertEquals(what, steady.said.map(::withoutState), broken.said.map(::withoutState))
                } else {
                    assertEquals(what, steady.minutes.map(::roughly), broken.minutes.map(::roughly))
                    assertOnlyCalledEarlier(what, steady, broken)
                }
            }
        }
    }

    /** The minute without how many stops are left and whether to get ready. */
    private fun roughly(minute: Minute) = minute.copy(stage = minute.stage.substringBefore(","))

    /**
     * The same is said in the same order; getting off is called earlier or as before, "Jetzt" once more where that was too early. A delay
     * that grows old only after the planned arrival leaves no time to get ready: "Jetzt" then comes first, before the call to get ready.
     */
    private fun assertOnlyCalledEarlier(what: String, steady: GuidedRide, broken: GuidedRide) {
        val ready = "Nächste Haltestelle aussteigen"
        val said = broken.said.map(::withoutState)
        assertEquals(what, steady.said.map(::withoutState).filterNot { ready in it }, said.distinct().filterNot { ready in it })
        val again = said.groupBy { it }.filterValues { it.size > 1 }
        assertTrue(
            "$what: $again",
            again.isEmpty() || again.keys.single().startsWith("Jetzt aussteigen") && again.values.single().size == 2
        )
        for (exit in listOf("Ebertplatz", "Slabystr.")) {
            val now = broken.whenSaid("Jetzt aussteigen: $exit").first()
            assertTrue("$what: $exit", now <= steady.whenSaid("Jetzt aussteigen: $exit").single())
            assertTrue(
                "$what: $exit",
                minOf(now, broken.whenSaid("$ready: $exit").firstOrNull() ?: now) <= steady.whenSaid("$ready: $exit").single()
            )
        }
    }

    /** What is said without how the ride runs and when it leaves, which may go back to the timetable. */
    private fun withoutState(text: String) = text.replace(Regex(" um \\d\\d:\\d\\d, ($NO_LIVE|pünktlich|\\S+ Minuten? später)"), " …")

    @Test fun aTransferHeldByTheLateNextRideIsNotSaidToBeMissedWithoutLiveData() {
        // By the timetable the 18 left at 17:34; both are a quarter of an hour late.
        val ride = guide(at(17, 48), live = { it.isBefore(at(17, 20)) }) { late(900) }
        assertEquals(emptyList<String>(), ride.said.filter { "Anschluss" in it || "verpasst" in it })
        assertEquals(setOf<String?>(null), ride.minutes.map { it.problem }.toSet())
        // On the way to the 18, which leaves at 17:49.
        assertEquals("walk 2", ride.minutes.single { it.at == at(17, 45) }.stage)
    }

    @Test fun waitingForALateRideGoesOnWhenItsDelayIsNoLongerKnown() {
        val waiting = listOf(at(17, 0), at(17, 2), at(17, 9), at(17, 12)).associateWith { a }
        val ride = guide(at(17, 14), seen = waiting, live = { it.isBefore(at(17, 1)) }) { late(720) }
        val at1712 = ride.times.single { it.at == at(17, 12) }
        assertEquals("wait 1", at1712.stage.name())
        // Shown is the timetable, never a delay from a quarter of an hour ago, and never "pünktlich".
        assertEquals(at(17, 3), at1712.boarding!!.departure)
        assertNull(at1712.boarding.departureDelay)
        assertEquals("said once: ${ride.said}", 1, ride.said.count { it.startsWith("Stadtbahn 12") })
        assertNull(at1712.problem)
    }

    @Test fun onBoardALaterDepartureDoesNotSendTheRiderBackToTheStop() {
        val halfway = MapPoint((a.latitude + b.latitude) / 2, (a.longitude + b.longitude) / 2)
        val seen = mapOf(at(17, 0) to a, at(17, 6) to MapPoint(a.latitude + .01, a.longitude + .00335), at(17, 7) to halfway)
        // While it is under way the service names a departure still to come.
        var delay = 0L
        val ride = guide(at(17, 12), seen = seen, live = {
            delay = if (it.isBefore(at(17, 8))) 0 else 900
            true
        }) { late(delay) }
        val stages = ride.minutes.map { it.stage }
        assertFalse("$stages", "wait 1" in stages.dropWhile { !it.startsWith("ride 1") })
    }

    @Test fun aDelayThatFlipsToAndFroIsSaidOnce() {
        var delay = 600L
        val ride = guide(at(17, 20), seen = mapOf(at(17, 1) to a), live = {
            delay = if (it == at(17, 6)) 0 else 600
            true
        }) { late(delay) }
        // Between them the clock took the rider for on board.
        assertEquals(
            listOf("wait 1", "ride 1", "wait 1"),
            listOf(5, 6, 7).map { m -> ride.minutes.single { it.at == at(17, m) }.stage.take(6) }
        )
        assertEquals("${ride.said}", ride.said.distinct(), ride.said)
    }

    @Test fun aCancellationStaysWithItsTimeAndIsSaidOnce() {
        val ride = guide(at(17, 20), live = { it.isBefore(at(17, 0)) }) { TripStatus(it.trip == "nv:t2", null, null) }
        val problems = ride.times.map { it.problem?.shown }
        assertEquals("Stadtbahn 18 fällt aus.", problems.first())
        assertEquals("Stadtbahn 18 fällt aus (Stand\u00A016:59).", problems.last())
        assertEquals(1, ride.said.count { "fällt aus" in it })
    }

    @Test fun theTimeOfAnOldCancellationStaysWhenAReplacementIsFound() {
        val other = connection.copy(legs = connection.legs.map { if (it == tram18) it.copy(line = "16", trip = "nv:t3") else it })
        val ride = guide(
            at(17, 15),
            live = { it.isBefore(at(17, 0)) },
            found = { if (it.isBefore(at(17, 5))) emptyList() else listOf(other) }
        ) { TripStatus(it.trip == "nv:t2", null, null) }
        val replaced = ride.screens.mapNotNull { it.replan?.replaced }
        assertTrue(replaced.isNotEmpty())
        assertEquals(setOf(at(16, 59)), replaced.map { it.lastKnown }.toSet())
    }

    @Test fun aRideCancelledAfterADelayIsNamedByItsPlannedDeparture() {
        val other = connection.copy(legs = connection.legs.map { if (it == tram18) it.copy(line = "16", trip = "nv:t3") else it })
        val late = tram18.copy(departure = tram18.departure.plusSeconds(300), departureDelay = 300)
        var cancelled = false
        val ride = guide(
            at(17, 10),
            followed = connection.copy(legs = connection.legs.map { if (it == tram18) late else it }),
            live = {
                cancelled = !it.isBefore(at(17, 2))
                true
            },
            found = { if (it.isBefore(at(17, 5))) emptyList() else listOf(other) }
        ) { TripStatus(cancelled && it.trip == "nv:t2", 300, 300) }
        val heads = ride.screens.mapNotNull(::breakHead)
        assertTrue("before and with the replacement", ride.screens.any { it.replan?.replaced != null } && heads.isNotEmpty())
        assertEquals(setOf(tram18.departure to null), heads.map { it.ride.departure to it.ride.departureDelay }.toSet())
    }

    @Test fun theSearchGoesOnByItselfAfterTheClockOfTheDeviceWasSetBack() {
        val ride = guide(at(17, 12), wall = { if (it.isBefore(at(17, 5))) it else it.minusSeconds(3_600) }) {
            TripStatus(it.trip == "nv:t2", null, null)
        }
        assertTrue("${ride.searches} searches in 14 minutes", ride.searches >= 13)
    }

    @Test fun afterTheLastRideNothingIsAskedAnyMore() {
        val ride = guide(at(17, 55)) { late(0) }
        assertEquals("walk 4", ride.minutes.last().stage)
        assertEquals("once a minute from 16:58 to 17:40", 43, ride.asked.size)
        assertTrue("${ride.askedAt.last()}", ride.askedAt.last() < at(17, 41))
    }

    @Test fun allRidesOfALongConnectionAreAskedForAndTheNextOnesFirst() {
        // Seven rides more after the 12, one after the other.
        val more = (3..9).map {
            val leaves = at(17, 20).plusSeconds(it * 300L)
            tram12.copy(
                trip = "nv:t$it",
                departure = leaves,
                arrival = leaves.plusSeconds(180),
                stops = emptyList(),
                points = listOf(b, c)
            )
        }
        val long = TransitConnection(connection.departure, more.last().arrival, connection.legs.take(2) + more)
        val ride = guide(at(17, 30), followed = long) { late(60) }
        assertEquals(listOf(6, 2), ride.asked.take(2).map { it.size })
        assertEquals("nv:t1", ride.asked.first().first())
        // Arrived with the 12, the rides ahead come first.
        assertEquals("nv:t3", ride.asked.takeLast(2).first().first())
        assertTrue(ride.times.last().times.drop(1).all { it.departureDelay == 60L })
        assertEquals("two requests a minute", 2 * 33, ride.asked.size)
    }
}
