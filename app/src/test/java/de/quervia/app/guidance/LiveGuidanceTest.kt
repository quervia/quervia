package de.quervia.app.guidance

import de.quervia.app.data.LocationOutcome
import de.quervia.app.data.MapPoint
import de.quervia.app.data.preciseSource
import de.quervia.app.guidance.EbertplatzTransfer.a
import de.quervia.app.guidance.EbertplatzTransfer.at
import de.quervia.app.guidance.EbertplatzTransfer.b
import de.quervia.app.guidance.EbertplatzTransfer.c
import de.quervia.app.guidance.EbertplatzTransfer.connection
import de.quervia.app.guidance.EbertplatzTransfer.tram12
import de.quervia.app.transit.LiveRides
import de.quervia.app.transit.NO_LIVE
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.TripRef
import de.quervia.app.transit.TripStatus
import java.time.Instant
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A guidance while the live data go away and come back. The one clock is the test's; it starts at 16:58. */
@OptIn(ExperimentalCoroutinesApi::class)
class LiveGuidanceTest {
    private val begin = at(16, 58)

    private fun late(departure: Long, arrival: Long = departure) = TripStatus(false, departure, arrival)

    /** A minute of the guidance as the rider sees and hears it. */
    private data class Minute(val at: Instant, val stage: String, val problem: String?)

    private class Ride(
        val minutes: List<Minute>,
        val said: List<String>,
        val searches: Int,
        val asked: List<List<String>>,
        val times: List<TransitProgress>
    )

    /**
     * Guides along [followed] until [until], a fix of [seen] in every minute it names; [status] is what the service says of a trip,
     * [live] whether it has fresh live data at that moment.
     */
    private fun guide(
        until: Instant,
        seen: Map<Instant, MapPoint> = emptyMap(),
        followed: TransitConnection = connection,
        live: (Instant) -> Boolean = { true },
        status: (TripRef) -> TripStatus
    ): Ride {
        val dispatcher = StandardTestDispatcher()
        val minutes = mutableListOf<Minute>()
        val times = mutableListOf<TransitProgress>()
        val said = mutableListOf<String>()
        val asked = mutableListOf<List<String>>()
        var searches = 0
        runTest(dispatcher) {
            val now = { begin.plusMillis(testScheduler.currentTime) }
            val fixes = MutableSharedFlow<LocationOutcome>()
            val recorder = object : Guidance {
                override fun announce(announcement: Announcement, speak: Boolean) {
                    said += announcement.text
                }
            }
            val session = NavigationSession(TestScope(dispatcher), guidance = { recorder }, clock = { now().toEpochMilli() })
            val rides = LiveRides({ now().toEpochMilli() }) { testScheduler.currentTime }
            val feed = LiveFeed(rides) { trips ->
                asked += trips.map { it.trip }
                if (live(now())) trips.map(status) else null
            }
            session.startTransit(followed, "Slabystr.", preciseSource(fixes), feed) {
                searches++
                emptyList()
            }
            runCurrent()
            while (now().isBefore(until)) {
                seen[now()]?.let { fixes.emit(LocationOutcome.Fix(it, 8f, false)) }
                runCurrent()
                val transit = session.state.value!!.transit!!
                times += transit
                minutes += Minute(now(), transit.stage.name(), transit.problem?.text)
                advanceTimeBy(60_000)
                runCurrent()
            }
            session.stop()
        }
        return Ride(minutes, said, searches, asked, times)
    }

    private fun TransitStage.name() = when (this) {
        is TransitStage.Walk -> "walk $leg"
        is TransitStage.Wait -> "wait $leg"
        is TransitStage.Ride -> "ride $leg, $stopsLeft${if (getOffNext) ", off" else ""}${if (exitSoon) " now" else ""}"
        TransitStage.Arrived -> "arrived"
    }

    /** The 12 leaves four minutes late and arrives five late; the 18 is on time, with six minutes left for the transfer. */
    private val bothKnown: (TripRef) -> TripStatus = { if (it.trip == "nv:t1") late(240, 300) else late(0) }

    @Test fun liveDataThatGoAndComeBackChangeNeitherAStageNorAnAnnouncement() {
        val steady = guide(at(17, 45), status = bothKnown)
        assertTrue("walks, waits, rides and changes: ${steady.minutes}", steady.minutes.map { it.stage.take(6) }.toSet().size >= 4)
        // Away for longer than a delay counts, at every point of the way, and back.
        for (gone in 0..40 step 2) {
            val from = begin.plusSeconds(gone * 60L + 30)
            for (length in listOf(3L, 8L, 20L)) {
                val broken =
                    guide(at(17, 45), live = { it.isBefore(from) || it.isAfter(from.plusSeconds(length * 60)) }, status = bothKnown)
                val what = "live data gone from minute $gone for $length"
                assertEquals(what, steady.minutes, broken.minutes)
                assertEquals(what, steady.said.map(::withoutState), broken.said.map(::withoutState))
                assertEquals("$what: no search for another connection", 0, broken.searches)
            }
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
