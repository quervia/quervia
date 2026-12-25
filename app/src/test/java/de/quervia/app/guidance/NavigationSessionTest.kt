package de.quervia.app.guidance

import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.LocationOutcome
import de.quervia.app.data.MapPoint
import de.quervia.app.data.NO_CONNECTION
import de.quervia.app.data.PlanningException
import de.quervia.app.data.Recovery
import de.quervia.app.data.preciseSource
import de.quervia.app.guidance.EbertplatzTransfer.at
import de.quervia.app.guidance.EbertplatzTransfer.b
import de.quervia.app.guidance.EbertplatzTransfer.c
import de.quervia.app.guidance.EbertplatzTransfer.connection
import de.quervia.app.guidance.EbertplatzTransfer.d
import de.quervia.app.guidance.EbertplatzTransfer.goal
import de.quervia.app.guidance.EbertplatzTransfer.home
import de.quervia.app.guidance.EbertplatzTransfer.stopB
import de.quervia.app.guidance.EbertplatzTransfer.stopC
import de.quervia.app.guidance.EbertplatzTransfer.stopD
import de.quervia.app.transit.LiveRides
import de.quervia.app.transit.PlanningZone
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.TransitLeg
import de.quervia.app.transit.TransitStop
import de.quervia.app.transit.TripRef
import de.quervia.app.transit.TripStatus
import de.quervia.app.transit.planned
import java.time.LocalDateTime
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class NavigationSessionTest {
    private val start = MapPoint(50.9300, 6.9300)
    private val corner = MapPoint(50.9345, 6.9300)
    private val route = BicycleRoute(
        listOf(start, corner),
        500.0,
        125.0,
        listOf(
            RouteStep(Turn.DEPART, "Gottesweg", start, 500.0)
        )
    )

    @Test fun theSessionOutlivesItsScreensAndStopsListeningWhenEnded() {
        val dispatcher = StandardTestDispatcher()
        runTest(dispatcher) {
            val fixes = MutableSharedFlow<LocationOutcome>()
            var listening = 0
            var started = 0
            val source = preciseSource(fixes.onSubscription { listening++ }.onCompletion { listening-- })
            val said = mutableListOf<Pair<String, Boolean>>()
            var saved: Boolean? = null
            val recorder = object : Guidance {
                override val problem = "keine Stimme"
                override fun announce(announcement: Announcement, speak: Boolean) {
                    said += announcement.text to speak
                }
            }
            val session =
                NavigationSession(TestScope(dispatcher), onStart = { started++ }, guidance = { recorder }, saveMuted = { saved = it })
            session.start(route, "Venloer Straße", source)
            advanceUntilIdle()
            assertEquals(1, started)
            assertEquals(1, listening)
            fixes.emit(LocationOutcome.Fix(MapPoint(50.9310, 6.9300), 8f, false))
            advanceUntilIdle()
            assertEquals(389.0, session.state.value!!.progress!!.remainingMeters, 5.0)
            assertEquals("keine Stimme", session.state.value!!.speechProblem)
            session.toggleMute()
            assertEquals(true, saved)
            fixes.emit(LocationOutcome.Fix(MapPoint(50.9344, 6.9300), 5f, false))
            advanceUntilIdle()
            assertEquals(listOf("Navigation gestartet. Dem Weg zum Ziel folgen." to true, "Ziel erreicht." to false), said)
            session.stop()
            advanceUntilIdle()
            assertNull(session.state.value)
            assertEquals(0, listening)
        }
    }

    @Test fun theNotificationNamesTheNextTurnAndTheArrival() {
        val noon = LocalDateTime.of(2026, 11, 24, 12, 0).atZone(PlanningZone)
        assertEquals(
            "Navigation läuft" to "Warte auf Standort …",
            guidanceView(Navigation(route, "Venloer Straße"), muted = false, notificationsOff = false, noon.toInstant()).notification
        )
        val progress = Navigator(route.copy(steps = route.steps + RouteStep(Turn.RIGHT, "Venloer Straße", corner, 0.0)))
            .update(LocationOutcome.Fix(MapPoint(50.9310, 6.9300), 8f, false))
        assertEquals(
            "400 m · Rechts abbiegen auf Venloer Straße" to "Ankunft ca. 12:01 · 400 m bis Venloer Straße",
            guidanceView(
                Navigation(route, "Venloer Straße", progress),
                muted = false,
                notificationsOff = false,
                noon.toInstant()
            ).notification
        )
        val arrived = Navigator(route).update(LocationOutcome.Fix(corner, 5f, false))
        assertEquals(
            "Ziel erreicht" to "Venloer Straße",
            guidanceView(
                Navigation(route, "Venloer Straße", arrived),
                muted = false,
                notificationsOff = false,
                noon.toInstant()
            ).notification
        )
    }

    // Without passed stops, so the rides are also checked when the planner names none.
    private val planned = connection.copy(legs = connection.legs.map { it.copy(stops = emptyList()) })
    private val tram12 = planned.legs[1]

    @Test fun leavingTheRouteForAWhileReplansFromHereAndAFailureIsRetriedLater() {
        val dispatcher = StandardTestDispatcher()
        runTest(dispatcher) {
            val fixes = MutableSharedFlow<LocationOutcome>()
            val source = preciseSource(fixes)
            var now = 0L
            val asked = mutableListOf<MapPoint>()
            var fail = true
            val said = mutableListOf<String>()
            val recorder = object : Guidance {
                override fun announce(announcement: Announcement, speak: Boolean) {
                    said += announcement.text
                }
            }
            val routes = mutableListOf<BicycleRoute>()
            var ended = 0
            val session =
                NavigationSession(
                    TestScope(dispatcher),
                    guidance = { recorder },
                    clock = { now },
                    onRoute = { routes += it },
                    onEnd = { ended++ }
                )
            session.start(route, "Venloer Straße", source) { from ->
                asked += from
                if (fail) error("offline")
                BicycleRoute(listOf(from, corner), 400.0, 100.0, listOf(RouteStep(Turn.DEPART, null, from, 400.0)))
            }
            advanceUntilIdle()
            suspend fun at(seconds: Long, lat: Double, lon: Double, accuracy: Float = 5f) {
                now = seconds * 1000
                fixes.emit(LocationOutcome.Fix(MapPoint(lat, lon), accuracy, false))
                advanceUntilIdle()
            }
            at(0, 50.9310, 6.9300)
            at(1, 50.9312, 6.9310)
            assertEquals("Abseits der Route.", session.state.value!!.routeNotice)
            at(5, 50.9314, 6.9320, accuracy = 60f)
            assertEquals(emptyList<MapPoint>(), asked)
            at(7, 50.9316, 6.9310)
            assertEquals(listOf(MapPoint(50.9316, 6.9310)), asked)
            assertEquals("Abseits der Route – neue Route gerade nicht möglich. Neuer Versuch in Kürze.", session.state.value!!.routeNotice)
            assertEquals("Abseits der Route. Neue Route wird berechnet.", said.last())
            at(15, 50.9318, 6.9310)
            assertEquals(1, asked.size)
            fail = false
            at(22, 50.9320, 6.9310)
            assertEquals(2, asked.size)
            val replanned = session.state.value!!
            assertNull(replanned.routeNotice)
            assertEquals(asked.last(), replanned.route.points.first())
            assertEquals(0.0, replanned.progress!!.offRouteMeters, 0.5)
            assertEquals("Neue Route. Dem Weg zum Ziel folgen.", said.last())
            at(23, 50.9322, 6.9308)
            assertNull(session.state.value!!.routeNotice)
            assertEquals(listOf(route, replanned.route), routes)
            session.stop()
            assertEquals(1, ended)
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun guidanceRejectsAConnectionWithoutLegs() {
        TransitGuide(planned.copy(legs = emptyList()))
    }

    @Test(expected = IllegalArgumentException::class)
    fun guidanceRejectsALegWithoutGeometryBeforeFollowingIt() {
        TransitGuide(planned.copy(legs = listOf(tram12.copy(points = emptyList()))))
    }

    @Test fun withoutAWayToReplanTheRiderIsOnlyToldToBeAway() {
        val dispatcher = StandardTestDispatcher()
        runTest(dispatcher) {
            val fixes = MutableSharedFlow<LocationOutcome>()
            val source = preciseSource(fixes)
            val session = NavigationSession(TestScope(dispatcher))
            session.start(route, null, source)
            advanceUntilIdle()
            fixes.emit(LocationOutcome.Fix(MapPoint(50.9312, 6.9310), 5f, false))
            advanceUntilIdle()
            assertEquals("Abseits der Route.", session.state.value!!.routeNotice)
            fixes.emit(LocationOutcome.Fix(MapPoint(50.9315, 6.9300), 5f, false))
            advanceUntilIdle()
            assertNull(session.state.value!!.routeNotice)
            session.stop()
        }
    }

    /**
     * The navigation's foreground service ends on [Navigation.arrived]. A walk that reaches its stop must not count as
     * arrived, or the service stops while the guidance goes on, and Android 17 then silences the ride's announcements in the
     * background. A fix of 45 m is good enough for the walk's own navigator but not to leave the walk.
     */
    @Test fun reachingTheStopOnFootIsNotTheArrivalOfTheConnection() {
        val dispatcher = StandardTestDispatcher()
        runTest(dispatcher) {
            fun at(hour: Int, minute: Int) = LocalDateTime.of(2026, 11, 24, hour, minute).atZone(PlanningZone).toInstant()
            val home = MapPoint(50.9060, 6.9440)
            val stop = MapPoint(50.9050, 6.9440)
            val goal = MapPoint(50.9510, 6.9594)
            val connection = TransitConnection(
                at(16, 58),
                at(17, 22),
                listOf(
                    TransitLeg(
                        "WALK", null, null, null, null, null, TransitStop("Zollstockgürtel", "1"), at(16, 58), at(17, 3), 111.0,
                        listOf(home, stop), steps = listOf(RouteStep(Turn.DEPART, "Alfterstraße", home, 111.0))
                    ),
                    TransitLeg(
                        "TRAM", "12", null, null, "Merkenich", TransitStop("Zollstockgürtel", "1"), TransitStop("Ebertplatz", null),
                        at(17, 3), at(17, 22), 6_000.0, listOf(stop, goal)
                    )
                )
            )
            val fixes = MutableSharedFlow<LocationOutcome>()
            val source = preciseSource(fixes)
            var now = at(17, 0)
            val session = NavigationSession(TestScope(dispatcher), clock = { now.toEpochMilli() })
            session.startTransit(connection, "Ebertplatz", source) { emptyList() }
            // The guidance ticks forever; ending it in any case keeps a failed assertion from running the clock without end.
            try {
                runCurrent()
                fixes.emit(LocationOutcome.Fix(stop, 45f, false))
                runCurrent()
                val atStop = session.state.value!!
                assertTrue((atStop.transit!!.stage as TransitStage.Walk).progress!!.arrived)
                assertFalse(atStop.arrived)

                now = at(17, 23)
                fixes.emit(LocationOutcome.Fix(goal, 8f, false))
                runCurrent()
                assertTrue(session.state.value!!.arrived)
            } finally {
                session.stop()
            }
        }
    }

    /**
     * In a train fixes are often coarser than guidance accepts. The rider stays where the last precise fix put them, but the map
     * is shown where the device is now, so "Zur Position" does not jump back minutes along the line.
     */
    @Test fun aFixTooCoarseToGuideByIsStillShownUntilAPreciseOneFollows() {
        val dispatcher = StandardTestDispatcher()
        runTest(dispatcher) {
            fun at(hour: Int, minute: Int) = LocalDateTime.of(2026, 11, 24, hour, minute).atZone(PlanningZone).toInstant()
            val bonn = MapPoint(50.7320, 7.0970)
            val bruehl = MapPoint(50.8290, 6.9050)
            val koeln = MapPoint(50.9430, 6.9590)
            val connection = TransitConnection(
                at(12, 33),
                at(13, 0),
                listOf(
                    TransitLeg(
                        "REGIONAL_RAIL", "RB 48", null, null, "Wuppertal", TransitStop("Bonn Hbf", "2"), TransitStop("Köln Hbf", "6"),
                        at(12, 33), at(13, 0), 30_000.0, listOf(bonn, bruehl, koeln)
                    )
                )
            )
            val fixes = MutableSharedFlow<LocationOutcome>()
            val source = preciseSource(fixes)
            val now = at(12, 40)
            val session = NavigationSession(TestScope(dispatcher), clock = { now.toEpochMilli() })
            session.startTransit(connection, "Köln Hbf", source) { emptyList() }
            try {
                runCurrent()
                assertNull(session.state.value!!.shownPosition)
                fixes.emit(LocationOutcome.Fix(bonn, 12f, false))
                runCurrent()
                assertEquals(bonn, session.state.value!!.shownPosition)
                assertNull(session.state.value!!.roughFix)

                val coarse = LocationOutcome.Fix(bruehl, 300f, false)
                fixes.emit(coarse)
                runCurrent()
                val inTrain = session.state.value!!
                assertEquals(bonn, inTrain.rider)
                assertEquals(coarse, inTrain.roughFix)
                assertEquals(bruehl, inTrain.shownPosition)
                // A clock tick without a fix keeps it.
                advanceTimeBy(16_000)
                runCurrent()
                assertEquals(bruehl, session.state.value!!.shownPosition)

                fixes.emit(LocationOutcome.Fix(koeln, 10f, false))
                runCurrent()
                assertNull(session.state.value!!.roughFix)
                assertEquals(koeln, session.state.value!!.shownPosition)
            } finally {
                session.stop()
            }
        }
    }

    @Test fun onABicycleACoarseFixIsShownButDoesNotMoveTheGuidance() {
        val dispatcher = StandardTestDispatcher()
        runTest(dispatcher) {
            val fixes = MutableSharedFlow<LocationOutcome>()
            val source = preciseSource(fixes)
            val session = NavigationSession(TestScope(dispatcher))
            session.start(route, "Venloer Straße", source)
            runCurrent()
            fixes.emit(LocationOutcome.Fix(MapPoint(50.9310, 6.9300), 8f, false))
            runCurrent()
            val guided = session.state.value!!.progress!!
            val coarse = LocationOutcome.Fix(MapPoint(50.9330, 6.9310), 120f, false)
            fixes.emit(coarse)
            runCurrent()
            assertEquals(guided, session.state.value!!.progress)
            assertEquals(coarse.point, session.state.value!!.shownPosition)
            fixes.emit(LocationOutcome.Fix(MapPoint(50.9320, 6.9300), 8f, false))
            runCurrent()
            assertNull(session.state.value!!.roughFix)
            assertEquals(session.state.value!!.rider, session.state.value!!.shownPosition)
            session.stop()
        }
    }

    private val bus = TransitLeg(
        "BUS", "140", null, null, "Ostheim", TransitStop("Ebertplatz", "B", "nv:e"), stopD,
        at(17, 36), at(17, 44), 2_000.0, listOf(c, d), trip = "nv:t3", serviceDate = "2026-11-24"
    )
    private val onFoot = TransitLeg("WALK", null, null, null, null, stopD, null, at(17, 44), at(17, 52), 450.0, listOf(d, goal))

    /** From Ebertplatz: the bus instead of the Stadtbahn 18, eight minutes later. */
    private val byBus = TransitConnection(at(17, 36), at(17, 52), listOf(bus, onFoot))

    /** From home: on foot to the tram 12, then the bus. */
    private val fromHome = TransitConnection(at(17, 0), at(17, 52), listOf(planned.legs[0], tram12, planned.legs[2], bus, onFoot))

    private class Rider(
        val session: NavigationSession,
        val fixes: MutableSharedFlow<LocationOutcome>,
        val said: MutableList<String>,
        val asked: MutableList<ReplanStart>,
        val trips: MutableList<List<TripRef>>
    )

    /** Accompanies [planned] at 17:00 with [status] as the live data and [replan] as the new search; the test moves [clock]. */
    private fun TestScope.ride(
        dispatcher: kotlinx.coroutines.test.TestDispatcher,
        clock: () -> java.time.Instant,
        status: (List<TripRef>) -> List<TripStatus>,
        replan: suspend (ReplanStart) -> List<TransitConnection>
    ): Rider {
        val fixes = MutableSharedFlow<LocationOutcome>()
        val source = preciseSource(fixes)
        val said = mutableListOf<String>()
        val asked = mutableListOf<ReplanStart>()
        val trips = mutableListOf<List<TripRef>>()
        val recorder = object : Guidance {
            override fun announce(announcement: Announcement, speak: Boolean) {
                said += announcement.text
            }
        }
        val session = NavigationSession(TestScope(dispatcher), guidance = { recorder }, clock = { clock().toEpochMilli() })
        val rides = LiveRides({ clock().toEpochMilli() }) { testScheduler.currentTime }
        val live = LiveFeed(rides) {
            trips += it
            status(it)
        }
        session.startTransit(planned, "Slabystr.", source, live) {
            asked += it
            replan(it)
        }
        return Rider(session, fixes, said, asked, trips)
    }

    @Test fun aCancelledRideAheadIsReplacedByItselfAndSaidInOneGo() {
        val dispatcher = StandardTestDispatcher()
        runTest(dispatcher) {
            var now = at(17, 0)
            val rider = ride(dispatcher, { now }, { trips -> trips.map { TripStatus(it.trip == "nv:t2", 0, 0) } }) { listOf(fromHome) }
            try {
                rider.fixes.emit(LocationOutcome.Fix(home, 8f, false))
                runCurrent()
                val state = rider.session.state.value!!
                // Asked once, from where the rider is, at once.
                assertEquals(listOf(ReplanStart(home, null, at(17, 0))), rider.asked)
                assertEquals(fromHome, state.connection!!.planned)
                // The replacement is offered, not taken: the guidance leads along it until the rider takes it or boards the bus.
                assertEquals(
                    TransitReplan(
                        reason = "Stadtbahn 18 fällt aus.",
                        switched = true,
                        from = rider.asked.single(),
                        replaced = Replaced(
                            planned.legs[3],
                            cancelled = true,
                            why = null,
                            arrival = at(17, 49),
                            trips = setOf("nv:t1", "nv:t2")
                        )
                    ),
                    state.replan
                )
                assertTrue(state.replan!!.pending)
                // The break and the offer in one sentence each, then the step to do now.
                assertEquals(
                    "Stadtbahn 18 fällt aus. Stattdessen Linie 140 um 17:36 ab Gleis B, ohne Live-Daten. " +
                        "Zu Fuß zur Haltestelle Zollstockgürtel. Stadtbahn 12 Richtung Merkenich, Gleis 1 um 17:03, pünktlich.",
                    rider.said.last()
                )
                assertFalse(rider.said.contains("Stadtbahn 18 fällt aus."))
                assertEquals(at(17, 52), state.transit!!.arrival)
                // From now on the live data is asked for the rides of the new connection.
                now = at(17, 1)
                advanceTimeBy(61_000)
                runCurrent()
                assertEquals(listOf("nv:t1", "nv:t3"), rider.trips.last().map { it.trip })
                assertEquals(1, rider.asked.size)
            } finally {
                rider.session.stop()
            }
        }
    }

    @Test fun aReplacementIsTakenByTappingItOrByBoardingItsFirstNewRide() {
        val dispatcher = StandardTestDispatcher()
        runTest(dispatcher) {
            var now = at(17, 0)
            val rider = ride(dispatcher, { now }, { trips -> trips.map { TripStatus(it.trip == "nv:t2", 0, 0) } }) { listOf(fromHome) }
            try {
                rider.fixes.emit(LocationOutcome.Fix(home, 8f, false))
                runCurrent()
                assertTrue(rider.session.state.value!!.replan!!.pending)
                // Riding the tram 12 that the replacement keeps as planned does not take it.
                now = at(17, 10)
                advanceTimeBy(15_000)
                runCurrent()
                assertTrue(rider.session.state.value!!.replan!!.pending)
                // On the bus, its first new ride, it is taken.
                now = at(17, 40)
                advanceTimeBy(15_000)
                runCurrent()
                assertTrue(rider.session.state.value!!.transit!!.stage is TransitStage.Ride)
                assertNull(rider.session.state.value!!.replan)
            } finally {
                rider.session.stop()
            }
            val tapping = ride(dispatcher, { now }, { trips -> trips.map { TripStatus(it.trip == "nv:t2", 0, 0) } }) { listOf(fromHome) }
            try {
                now = at(17, 0)
                tapping.fixes.emit(LocationOutcome.Fix(home, 8f, false))
                runCurrent()
                tapping.session.takeOffer()
                assertNull(tapping.session.state.value!!.replan)
                assertEquals(fromHome, tapping.session.state.value!!.connection!!.planned)
            } finally {
                tapping.session.stop()
            }
        }
    }

    @Test fun anotherSearchWhileAReplacementIsOfferedLeavesItOffered() {
        val dispatcher = StandardTestDispatcher()
        runTest(dispatcher) {
            val now = at(17, 0)
            val rider = ride(dispatcher, { now }, { trips -> trips.map { TripStatus(it.trip == "nv:t2", 0, 0) } }) { listOf(fromHome) }
            try {
                rider.fixes.emit(LocationOutcome.Fix(home, 8f, false))
                runCurrent()
                val offered = rider.session.state.value!!.replan!!
                assertTrue(offered.pending)
                // "Andere Verbindungen" by hand: the search runs and ends, the replacement is still only offered.
                rider.session.replanTransit()
                assertTrue(rider.session.state.value!!.replan!!.pending)
                runCurrent()
                val after = rider.session.state.value!!.replan!!
                assertTrue(after.pending)
                assertEquals(offered.replaced, after.replaced)
                assertEquals(fromHome, rider.session.state.value!!.connection!!.planned)
            } finally {
                rider.session.stop()
            }
        }
    }

    @Test fun inTheTramACancelledConnectionIsReplacedFromTheStopToGetOffAtAndAnotherOptionKeepsTheTramToo() {
        val dispatcher = StandardTestDispatcher()
        runTest(dispatcher) {
            val now = at(17, 10)
            val slower =
                TransitConnection(
                    at(17, 40),
                    at(17, 58),
                    listOf(
                        bus.copy(line = "150", trip = "nv:t4", departure = at(17, 40), arrival = at(17, 50)),
                        onFoot.copy(departure = at(17, 50), arrival = at(17, 58))
                    )
                )
            val rider = ride(dispatcher, { now }, { trips -> trips.map { TripStatus(it.trip == "nv:t2", 0, 0) } }) { listOf(slower, byBus) }
            try {
                runCurrent()
                assertEquals(listOf(ReplanStart(b, stopB, at(17, 22), ride = 1)), rider.asked)
                val switched = rider.session.state.value!!
                assertEquals(listOf(tram12) + byBus.legs, switched.connection!!.legs)
                assertEquals(listOf(slower), switched.replan!!.options)
                assertTrue(
                    rider.said.last(),
                    rider.said.last().startsWith(
                        "Stadtbahn 18 fällt aus. Stattdessen Linie 140 in 26 Minuten ab Gleis B, ohne Live-Daten. "
                    )
                )
                rider.session.adopt(slower)
                runCurrent()
                assertEquals(listOf(tram12) + slower.legs, rider.session.state.value!!.connection!!.legs)
                assertNull(rider.session.state.value!!.replan)
            } finally {
                rider.session.stop()
            }
        }
    }

    @Test fun aTransferForeseenToFailIsOfferedFromTheStopToGetOffAtAndTheOldConnectionStays() {
        val dispatcher = StandardTestDispatcher()
        runTest(dispatcher) {
            var now = at(17, 8)
            // The tram 12 arrives at 17:33:40, a minute's walk before the Stadtbahn 18 at 17:34.
            val rider =
                ride(dispatcher, {
                    now
                }, { trips ->
                    trips.map {
                        TripStatus(
                            false,
                            0,
                            if (it.trip == "nv:t1") 700 else 0
                        )
                    }
                }) { listOf(byBus, byBus.copy(arrival = at(18, 30))) }
            try {
                runCurrent()
                val state = rider.session.state.value!!
                assertEquals(listOf(ReplanStart(b, stopB, at(17, 33, 40), ride = 1)), rider.asked)
                assertEquals(planned, state.connection)
                assertEquals(listOf(byBus, byBus.copy(arrival = at(18, 30))), state.replan!!.options)
                assertEquals("Anschluss an Stadtbahn 18 ist laut Live-Daten nicht zu schaffen.", state.replan!!.reason)
                assertFalse(state.replan!!.switched)
                assertEquals(
                    "Anschluss an Stadtbahn 18 ist laut Live-Daten nicht zu schaffen. Andere Verbindung möglich: " +
                        "Bus 140 Richtung Ostheim, Gleis B um 17:36, ohne Live-Daten, Ankunft 17:52.",
                    rider.said.last()
                )
                // The offer stands; it is not asked again every tick or minute.
                now = at(17, 10)
                advanceTimeBy(120_000)
                runCurrent()
                assertEquals(1, rider.asked.size)

                rider.session.adopt(byBus)
                runCurrent()
                val adopted = rider.session.state.value!!
                // The tram 12 the rider sits in stays ahead, with its live delay.
                assertEquals(listOf(tram12) + byBus.legs, adopted.connection!!.legs)
                assertNull(adopted.replan)
                assertEquals(at(17, 33, 40), (adopted.transit!!.stage as TransitStage.Ride).arrival)
                assertTrue(rider.said.last(), rider.said.last().startsWith("Neue Verbindung, Ankunft 17:52. "))
            } finally {
                rider.session.stop()
            }
        }
    }

    @Test fun aDeclinedOfferIsNotMadeAgainButTheConnectionIsReplacedOnceItsDepartureIsOver() {
        val dispatcher = StandardTestDispatcher()
        runTest(dispatcher) {
            var now = at(17, 8)
            val rider =
                ride(
                    dispatcher,
                    { now },
                    { trips -> trips.map { TripStatus(false, 0, if (it.trip == "nv:t1") 700 else 0) } }
                ) { listOf(byBus) }
            try {
                runCurrent()
                rider.session.dismissReplan()
                assertNull(rider.session.state.value!!.replan)
                now = at(17, 20)
                advanceTimeBy(15_000)
                runCurrent()
                assertEquals(1, rider.asked.size)
                // A minute after the Stadtbahn 18 left, the clock has the rider on it, but the live data said it could not be reached.
                now = at(17, 35)
                advanceTimeBy(15_000)
                runCurrent()
                assertEquals(2, rider.asked.size)
                // Without any fix the rider is taken to be at the stop of the Stadtbahn 18.
                assertEquals(ReplanStart(c, stopC, at(17, 35)), rider.asked.last())
                assertEquals(byBus, rider.session.state.value!!.connection)
                assertTrue(
                    rider.said.last(),
                    rider.said.last().startsWith(
                        "Anschluss an Stadtbahn 18 verpasst. Stattdessen Linie 140 in 1 Minute ab Gleis B, ohne Live-Daten."
                    )
                )
            } finally {
                rider.session.stop()
            }
        }
    }

    @Test fun aFailedSearchSaysWhyOnceAndIsRetriedAMinuteLater() {
        val dispatcher = StandardTestDispatcher()
        runTest(dispatcher) {
            var now = at(17, 0)
            var answer: () -> List<TransitConnection> = { throw PlanningException(NO_CONNECTION, Recovery.CHANGE_TIME) }
            val rider = ride(dispatcher, { now }, { trips -> trips.map { TripStatus(it.trip == "nv:t2", 0, 0) } }) { answer() }
            try {
                runCurrent()
                assertEquals(
                    TransitReplan(
                        reason = "Stadtbahn 18 fällt aus.",
                        failure = "Keine andere Verbindung gefunden.",
                        from = rider.asked.single()
                    ),
                    rider.session.state.value!!.replan
                )
                assertEquals("Stadtbahn 18 fällt aus. Gerade keine neue Verbindung gefunden.", rider.said.last())
                assertEquals(planned, rider.session.state.value!!.connection)
                answer = { error("offline") }
                now = at(17, 0, 45)
                advanceTimeBy(45_000)
                runCurrent()
                assertEquals(1, rider.asked.size)
                now = at(17, 1)
                advanceTimeBy(15_000)
                runCurrent()
                assertEquals(2, rider.asked.size)
                assertEquals(
                    "Neue Suche gerade nicht möglich. Bitte gleich erneut versuchen.",
                    rider.session.state.value!!.replan!!.failure
                )
                assertEquals(1, rider.said.count { it.contains("Gerade keine neue Verbindung") })
                answer = { listOf(fromHome) }
                now = at(17, 2)
                advanceTimeBy(60_000)
                runCurrent()
                assertEquals(fromHome, rider.session.state.value!!.connection!!.planned)
            } finally {
                rider.session.stop()
            }
        }
    }

    @Test fun byHandTheRestOfTheWayIsSearchedAndShownWithoutLeavingTheConnection() {
        val dispatcher = StandardTestDispatcher()
        runTest(dispatcher) {
            val now = at(17, 10)
            // The planned connection itself comes back as well; it is no other connection and not offered.
            val rider =
                ride(
                    dispatcher,
                    { now },
                    { trips -> trips.map { TripStatus(false, 0, 0) } }
                ) { listOf(planned.copy(legs = planned.legs.drop(2)), byBus) }
            try {
                runCurrent()
                assertNull(rider.session.state.value!!.replan)
                assertTrue(rider.asked.isEmpty())
                rider.session.replanTransit()
                assertTrue(rider.session.state.value!!.replan!!.searching)
                runCurrent()
                val shown = rider.session.state.value!!.replan!!
                assertEquals(listOf(ReplanStart(b, stopB, at(17, 22), ride = 1)), rider.asked)
                assertEquals(TransitReplan(options = listOf(byBus), manual = true, from = rider.asked.single()), shown)
                assertEquals(planned, rider.session.state.value!!.connection)
                assertFalse(rider.said.any { it.contains("Verbindung") })
                rider.session.dismissReplan()
                assertNull(rider.session.state.value!!.replan)
            } finally {
                rider.session.stop()
            }
        }
    }
}
