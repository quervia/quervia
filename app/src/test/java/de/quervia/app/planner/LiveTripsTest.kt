package de.quervia.app.planner

import de.quervia.app.data.PlanningException
import de.quervia.app.data.PlanningService
import de.quervia.app.guidance.Navigation
import de.quervia.app.transit.LiveRides
import de.quervia.app.transit.NO_LIVE
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.TransitLeg
import de.quervia.app.transit.TransitStop
import de.quervia.app.transit.TravelMode
import de.quervia.app.transit.TripRef
import de.quervia.app.transit.TripStatus
import de.quervia.app.transit.notKnown
import de.quervia.app.transit.punctuality
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** How the planning keeps the live state of what it shows, on the test's own clock, which starts at 8:00. */
@OptIn(ExperimentalCoroutinesApi::class)
internal class LiveTripsTest : PlannerTestBase() {
    private val asked = mutableListOf<List<String>>()

    /** What the service says of each trip; null: it has no fresh live data. */
    private var answer: (TripRef) -> TripStatus? = { late(60) }
    private var fails: PlanningException? = null
    private var fresh = true

    /** How long the service takes to answer. */
    private var takes = 0L

    private fun late(seconds: Long) = TripStatus(false, seconds, seconds)
    private val gone = TripStatus(true, null, null)

    private val service: PlanningService = object : FakeService() {
        override suspend fun tripStatus(trips: List<TripRef>): List<TripStatus?>? {
            asked += trips.map { it.trip }
            delay(takes)
            fails?.let { throw it }
            return if (fresh) trips.map(answer) else null
        }
    }

    private fun stop(name: String) = TransitStop(name, null, "nv:$name")

    private fun tram(trip: Int, from: Int, to: Int) =
        leg("TRAM", stop("s$trip"), stop("s${trip + 1}"), at(8, from)..at(8, to), line = "$trip")
            .copy(trip = "nv:t$trip", serviceDate = "2026-11-18")

    private fun of(vararg legs: TransitLeg) = TransitConnection(legs.first().departure, legs.last().arrival, legs.toList())

    private val short = of(tram(1, 10, 30))
    private val other = of(tram(2, 20, 50))

    private class Screen(val state: MutableStateFlow<PlannerState>, val rides: LiveRides)

    private fun TestScope.showing(
        vararg connections: TransitConnection,
        open: Int? = null,
        change: PlannerState.() -> PlannerState = {
            this
        }
    ): Screen {
        val clock = { at(8, 0).toEpochMilli() + testScheduler.currentTime }
        val rides = LiveRides(clock) { testScheduler.currentTime }
        val state = MutableStateFlow(
            PlannerState(
                start = Endpoint(start),
                destination = Endpoint(end),
                mode = TravelMode.TRANSIT,
                connections = rides.hear(connections.toList()),
                fieldConnection = connections.first(),
                expanded = open,
                requestedAt = morning
            ).change()
        )
        val trips = LiveTrips(state, rides, { service }) { java.time.Instant.ofEpochMilli(clock()) }
        backgroundScope.launch { trips.follow() }
        runCurrent()
        return Screen(state, rides)
    }

    private fun TestScope.pass(minutes: Int) {
        advanceTimeBy(minutes * 60_000L)
        runCurrent()
    }

    private val Screen.first get() = state.value.connections!!.first()

    @Test fun `the open trip is asked for once a minute, a list not at all`() = runTest(dispatcher) {
        val screen = showing(short, other)
        pass(3)
        assertEquals(emptyList<List<String>>(), asked)

        screen.state.value = screen.state.value.copy(expanded = 0)
        runCurrent()
        assertEquals(listOf(listOf("nv:t1")), asked)
        assertEquals(at(8, 11), screen.first.departure)
        assertEquals("1\u00A0Min. später", screen.first.punctuality()!!.text)
        pass(5)
        assertEquals(6, asked.size)

        // Closed again, nothing more is asked.
        screen.state.value = screen.state.value.copy(expanded = null)
        pass(5)
        assertEquals(6, asked.size)
    }

    @Test fun `a trip closed before its answer came is asked for again when it is opened`() = runTest(dispatcher) {
        takes = 500
        val screen = showing(short, other, open = 0)
        fun open(index: Int) {
            screen.state.value = screen.state.value.copy(expanded = index)
            runCurrent()
        }
        advanceTimeBy(100)
        open(1)
        advanceTimeBy(100)
        open(0)
        advanceTimeBy(1_000)
        assertEquals(60L, screen.first.rides.single().departureDelay)
        assertEquals(listOf("nv:t1", "nv:t2", "nv:t1"), asked.flatten())
        // An answer that came counts for its minute.
        open(1)
        advanceTimeBy(1_000)
        open(0)
        advanceTimeBy(1_000)
        assertEquals(4, asked.size)
    }

    @Test fun `seven and more rides of the open trip all have their live state`() = runTest(dispatcher) {
        val long = of(*Array(8) { tram(it + 1, 5 * it + 5, 5 * it + 8) })
        val screen = showing(long, open = 0)
        assertEquals(listOf(6, 2), asked.map { it.size })
        assertEquals("nv:t1", asked[0][0])
        assertTrue(screen.first.rides.all { it.departureDelay == 60L })
        pass(1)
        assertEquals("two requests a minute", 4, asked.size)
    }

    @Test fun `without fresh live data the open trip goes back to its timetable after five minutes and forth by itself`() = runTest(
        dispatcher
    ) {
        answer = { late(120) }
        val screen = showing(short, open = 0)
        fresh = false
        pass(4)
        assertEquals(at(8, 12), screen.first.departure)
        pass(1)
        assertEquals(at(8, 10), screen.first.departure)
        assertNull(screen.first.punctuality())
        assertTrue("„$NO_LIVE“, not on time", screen.first.notKnown)
        assertFalse(screen.state.value.live)

        fresh = true
        pass(1)
        assertEquals(at(8, 12), screen.first.departure)
        assertTrue(screen.state.value.live)
    }

    @Test fun `a list that is not asked about ages as well`() = runTest(dispatcher) {
        val live = of(tram(1, 13, 33).copy(departureDelay = 180, arrivalDelay = 180)).copy(live = true)
        val screen = showing(live, other)
        pass(4)
        assertEquals("3\u00A0Min. später", screen.first.punctuality()!!.text)
        pass(1)
        assertEquals(at(8, 10), screen.first.departure)
        assertTrue(screen.first.notKnown)
        assertEquals(emptyList<List<String>>(), asked)
    }

    @Test fun `a cancellation marks its time after five minutes and goes with the planned arrival`() = runTest(dispatcher) {
        answer = { gone }
        val screen = showing(short, open = 0)
        fresh = false
        pass(4)
        assertNull(screen.first.rides.single().lastKnown)
        pass(1)
        assertEquals(at(8, 0), screen.first.rides.single().lastKnown)
        pass(24)
        assertTrue(screen.first.cancelled)
        pass(1)
        assertFalse("8:30, its planned arrival, has passed", screen.first.cancelled)
    }

    @Test fun `the open trip is asked for until its latest live arrival`() = runTest(dispatcher) {
        answer = { late(600) }
        showing(short, open = 0)
        fresh = false
        pass(39)
        assertEquals("also while nothing is known of it", 40, asked.size)
        pass(10)
        assertTrue("arrived at 8:40: ${asked.size}", asked.size in 40..41)
    }

    @Test fun `a service that is overrun is asked once a minute, not once a group`() = runTest(dispatcher) {
        fails = PlanningException("Zu viele Anfragen.", outage = true)
        showing(of(*Array(8) { tram(it + 1, 5 * it + 5, 5 * it + 8) }), open = 0)
        pass(2)
        assertEquals(3, asked.size)
    }

    @Test fun `during a guidance the planning asks for nothing`() = runTest(dispatcher) {
        val screen = showing(short, open = 0)
        screen.state.value = screen.state.value.copy(navigation = Navigation(route, "Ziel"))
        pass(5)
        assertEquals(1, asked.size)
    }

    @Test fun `a suggestion whose ride is cancelled goes, and closes where it was open`() = runTest(dispatcher) {
        val suggested = of(leg("BICYCLE", null, stop("s1"), at(8, 2)..at(8, 10)), tram(1, 10, 25))
        val screen = showing(other, open = SUGGESTION) { copy(bikeAndRide = suggested) }
        assertEquals(at(8, 11), screen.state.value.openConnection!!.rides.single().departure)
        answer = { gone }
        pass(1)
        assertNull(screen.state.value.bikeAndRide)
        assertNull(screen.state.value.expanded)
        assertEquals(listOf(other), screen.state.value.connections)
    }

    @Test fun `an open suggestion stays though its delay no longer makes it the faster one`() = runTest(dispatcher) {
        answer = { late(3_600) }
        val suggested = of(leg("BICYCLE", null, stop("s1"), at(8, 2)..at(8, 10)), tram(1, 10, 25))
        val screen = showing(other, open = SUGGESTION) { copy(bikeAndRide = suggested) }
        assertNull(screen.state.value.suggestion)
        assertEquals(at(9, 25), screen.state.value.openConnection!!.arrival)
    }

    @Test fun `the transit field moves on when its connection is cancelled`() = runTest(dispatcher) {
        answer = { gone }
        val screen = showing(short, other, open = 0)
        assertEquals(other, screen.state.value.fieldConnection)
        assertTrue(screen.state.value.openConnection!!.cancelled)
    }
}
