package de.quervia.app.guidance

import de.quervia.app.data.AvoidedClosure
import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.Incident
import de.quervia.app.data.Incidents
import de.quervia.app.data.Jam
import de.quervia.app.data.LocationOutcome
import de.quervia.app.data.MapPoint
import de.quervia.app.data.preciseSource
import de.quervia.app.guidance.CornerRide.route
import de.quervia.app.guidance.CornerRide.start
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class NavigatorTest {
    @Test fun onlyAnotherPreciseFixCanTriggerAReplanAfterSixSecondsAway() = runTest {
        val fixes = MutableSharedFlow<LocationOutcome>()
        val asked = mutableListOf<MapPoint>()
        val session = NavigationSession(backgroundScope, clock = { testScheduler.currentTime })
        session.start(route, null, preciseSource(fixes)) {
            asked += it
            route
        }
        runCurrent()
        val away = LocationOutcome.Fix(MapPoint(50.9312, 6.9310), 5f, false)
        fixes.emit(away)
        advanceTimeBy(7000)
        fixes.emit(LocationOutcome.Disabled)
        fixes.emit(LocationOutcome.Denied)
        fixes.emit(LocationOutcome.NoFix)
        fixes.emit(away.copy(accuracyMeters = 100f))
        runCurrent()
        assertTrue(asked.isEmpty())
        fixes.emit(away)
        runCurrent()
        assertEquals(listOf(away.point), asked)
    }

    @Test fun aLateRouteCannotReplaceTheNextSessionOrAnnounceItself() = runTest {
        val fixes = MutableSharedFlow<LocationOutcome>()
        val routes = mutableListOf<BicycleRoute>()
        val said = mutableListOf<String>()
        val recorder = object : Guidance {
            override fun announce(announcement: Announcement, speak: Boolean) {
                said += announcement.text
            }
        }
        val session =
            NavigationSession(backgroundScope, guidance = { recorder }, clock = { testScheduler.currentTime }, onRoute = { routes += it })
        val answer = CompletableDeferred<BicycleRoute>()
        session.start(route, null, preciseSource(fixes)) {
            withContext(NonCancellable) { answer.await() }
        }
        runCurrent()
        val away = LocationOutcome.Fix(MapPoint(50.9312, 6.9310), 5f, false)
        fixes.emit(away)
        advanceTimeBy(7000)
        fixes.emit(away)
        advanceTimeBy(2100)
        assertEquals("Abseits der Route. Neue Route wird berechnet.", said.last())
        val before = said.toList()
        val replacement = route.copy(points = route.points.reversed())
        session.start(replacement, null, preciseSource(fixes))
        answer.complete(route)
        runCurrent()
        assertEquals(replacement, session.state.value!!.route)
        assertNull(session.state.value!!.routeNotice)
        assertEquals(listOf(route, replacement), routes)
        assertEquals(before, said)
    }

    private fun fix(lat: Double, lon: Double, accuracy: Float? = 8f) = LocationOutcome.Fix(MapPoint(lat, lon), accuracy, false)

    @Test fun theNextTurnItsDistanceAndTheRestOfTheWayFollowTheRider() {
        val navigator = Navigator(route)
        val first = navigator.update(fix(50.9310, 6.93003))!!
        assertEquals(Turn.RIGHT, first.next.turn)
        assertEquals("Rechts abbiegen auf Venloer Straße", first.next.instruction())
        assertEquals(389.0, first.metersToNext, 5.0)
        assertEquals(Turn.SLIGHT_LEFT, first.then?.turn)
        assertEquals(689.0, first.remainingMeters, 6.0)
        assertEquals(first.remainingMeters / 4.0, first.remainingSeconds, 1.0)
        assertEquals(0.0, first.bearing, 1.0)
        assertFalse(first.arrived)

        val pastCorner = navigator.update(fix(50.9345, 6.9302))!!
        assertEquals(Turn.SLIGHT_LEFT, pastCorner.next.turn)
        assertEquals("Leicht links", pastCorner.next.instruction())
        assertEquals(90.0, pastCorner.bearing, 1.0)
        assertNull(pastCorner.then)
    }

    /** The rider is an arrow in the direction of travel only while on the route with a fix good enough to guide by. */
    @Test fun theRiderHasADirectionOfTravelOnlyOnTheRouteWithAGoodFix() {
        val navigator = Navigator(route)
        assertNull("before the first fix there is no direction", Navigation(route).heading)
        val north = navigator.update(fix(50.9310, 6.93003))!!
        assertEquals(0.0, Navigation(route, progress = north).heading!!, 1.0)
        val east = navigator.update(fix(50.9345, 6.9302))!!
        assertEquals(90.0, Navigation(route, progress = east).heading!!, 1.0)
        assertNull(
            "a fix too coarse to guide by is drawn as a dot",
            Navigation(route, progress = east, roughFix = fix(50.9346, 6.9310, accuracy = 150f)).heading
        )
        val away = Navigator(route).update(fix(50.9310, 6.9310))!!
        assertTrue(away.offRouteMeters > Navigator.OFF_ROUTE)
        assertNull("away from the route the stretch's direction is not the rider's", Navigation(route, progress = away).heading)
        val there = navigator.update(fix(50.9345, 6.9342))!!
        assertTrue(there.arrived)
        assertNull("at the destination the rider stands", Navigation(route, progress = there).heading)
    }

    @Test fun aStrayFixBehindOrAnImpreciseOneDoesNotUndoProgress() {
        val navigator = Navigator(route)
        val ahead = navigator.update(fix(50.9330, 6.9300))!!
        assertEquals(ahead, navigator.update(fix(50.9312, 6.9300, accuracy = 120f)))
        val back = navigator.update(fix(50.9315, 6.9300))!!
        assertEquals(ahead.remainingMeters, back.remainingMeters, 0.5)
        assertEquals(ahead.position.latitude, back.position.latitude, 1e-6)
        assertNull(Navigator(route).update(fix(50.9310, 6.9300, accuracy = 200f)))
    }

    @Test fun beingFarFromTheRouteIsMeasuredAndArrivalEndsTheGuidance() {
        val navigator = Navigator(route)
        val off = navigator.update(fix(50.9320, 6.9310))!!
        assertEquals(70.0, off.offRouteMeters, 5.0)
        assertEquals(MapPoint(50.9320, 6.9310), off.position)
        val there = navigator.update(fix(50.9345, 6.9341))!!
        assertTrue(there.arrived)
        assertEquals(Turn.ARRIVE, there.next.turn)
        assertEquals("Zum Ziel", there.next.instruction())
    }

    @Test fun aRouteWithoutStepsStillLeadsToTheDestination() {
        val progress = Navigator(route.copy(steps = emptyList())).update(fix(50.9310, 6.9300))!!
        assertEquals(Turn.ARRIVE, progress.next.turn)
        assertEquals(progress.remainingMeters, progress.metersToNext, 0.01)
    }

    @Test fun distancesAreRoundedTheWayARiderReadsThem() {
        assertEquals("50 m", distanceLabel(47.0))
        assertEquals("400 m", distanceLabel(389.0))
        assertEquals("1,0 km", distanceLabel(980.0))
        assertEquals("1,3 km", distanceLabel(1_340.0))
    }

    @Test fun roundaboutsNameTheirExit() {
        assertEquals(
            "Im Kreisverkehr 2. Ausfahrt auf Aachener Straße",
            RouteStep(Turn.ROUNDABOUT, "Aachener Straße", start, 10.0, "2").instruction()
        )
    }

    @Test fun distancesAlongARouteAcrossGermanyAreMeasuredOnTheSphere() {
        val cologne = MapPoint(50.94, 6.95)
        val south = MapPoint(48.14, 6.95)
        val munich = MapPoint(48.14, 11.57)
        val navigator =
            Navigator(BicycleRoute(listOf(cologne, south, munich), 654_000.0, 21_600.0, listOf(RouteStep(Turn.DEPART, null, cologne, 0.0))))
        val progress = navigator.update(LocationOutcome.Fix(cologne, 5f, false))!!
        // 311 km south, then 343 km east along 48.14° N; a flat projection at Köln's latitude would make the second part 324 km.
        assertEquals(654_000.0, progress.remainingMeters, 2_000.0)
    }

    /** A motorway northwards, 10 km in 300 s, with a jam from 5 to 7 km that costs six minutes; a degree of latitude there is 111.2 km. */
    private val jammed = BicycleRoute(
        listOf(MapPoint(50.7000, 7.1000), MapPoint(50.7000 + 10_000 / 111_226.0, 7.1000)),
        10_000.0,
        300.0,
        jams = listOf(Jam(5_000.0, 7_000.0, 360.0, "A 59", standing = true))
    )

    private fun at(meters: Double) = fix(50.7000 + meters / 111_226.0, 7.1000)

    @Test fun theRestOfTheWayCountsWhatTheJamsAheadStillCost() {
        val navigator = Navigator(jammed)
        val start = navigator.update(at(0.0))!!
        assertEquals(300.0 + 360.0, start.remainingSeconds, 2.0)
        assertEquals(5_000.0, start.jam!!.meters, 10.0)
        val inside = navigator.update(at(6_000.0))!!
        // Half the jam is behind, so half its delay is still to come.
        assertEquals(120.0 + 180.0, inside.remainingSeconds, 2.0)
        assertEquals(0.0, inside.jam!!.meters, 0.0)
        assertEquals("Stau auf der A 59 · 6 Min. länger", jamLabel(inside.jam!!))
        val past = navigator.update(at(8_000.0))!!
        assertEquals(60.0, past.remainingSeconds, 2.0)
        assertNull(past.jam)
        assertEquals("Stau in 5,0 km auf der A 59 · 6 Min. länger", jamLabel(start.jam!!))
        // A distance that would read "0 m" is left out, as inside the jam.
        assertEquals("Stau auf der A 59 · 6 Min. länger", jamLabel(JamAhead(jammed.jams!!.single(), 2.0)))
    }

    @Test fun theNextIncidentIsTheFirstNotYetPassedAndAClosureOnTheRouteOutweighsOneAvoided() {
        val works = Incident(1_000.0, 2_000.0, "A 1", "roadworks", "A1 Baustelle", closed = false)
        val crash = Incident(4_000.0, 4_100.0, null, "accident", "Unfall", closed = false)
        val route = BicycleRoute(
            listOf(MapPoint(50.7, 7.1), MapPoint(50.7 + 6_000 / 111_226.0, 7.1)),
            6_000.0,
            300.0,
            incidents = Incidents(listOf(works, crash), emptyList())
        )
        val navigator = Navigator(route)
        fun at(meters: Double) = LocationOutcome.Fix(MapPoint(50.7 + meters / 111_226.0, 7.1), 5f, false)
        val start = navigator.update(at(0.0))!!.incident!!
        assertEquals(works, start.incident)
        assertEquals("Baustelle in 1,0 km auf der A 1", incidentLabel(start))
        assertEquals("Baustelle auf der A 1", incidentLabel(navigator.update(at(1_500.0))!!.incident!!))
        assertEquals("Unfall in 1,5 km", incidentLabel(navigator.update(at(2_500.0))!!.incident!!))
        assertNull(navigator.update(at(5_000.0))!!.incident)

        val closed = works.copy(closed = true, road = "A 4")
        assertEquals("Umfährt Vollsperrung auf der A 57", routeClosuresLabel(Incidents(listOf(works), listOf(AvoidedClosure("A 57", "x")))))
        assertEquals(
            "Führt durch eine Vollsperrung auf der A 4",
            routeClosuresLabel(Incidents(listOf(closed), listOf(AvoidedClosure("A 57", "x"))))
        )
        assertNull(routeClosuresLabel(Incidents(listOf(works), emptyList())))
        assertNull(routeClosuresLabel(null))
    }

    @Test fun aClosureInsideRoadworksIsAnnouncedBeforeTheDriverReachesIt() {
        val works = Incident(1_000.0, 5_000.0, "A 1", "roadworks", "A1 Baustelle", closed = false)
        val closed = Incident(3_000.0, 3_500.0, "A 1", "roadClosed", "A1 gesperrt", closed = true)
        val route = BicycleRoute(
            listOf(MapPoint(50.7, 7.1), MapPoint(50.7 + 6_000 / 111_226.0, 7.1)),
            6_000.0,
            300.0,
            incidents = Incidents(listOf(works, closed), emptyList())
        )
        val navigator = Navigator(route)
        fun at(meters: Double) = LocationOutcome.Fix(MapPoint(50.7 + meters / 111_226.0, 7.1), 5f, false)
        val inWorks = navigator.update(at(2_000.0))!!
        assertEquals("Baustelle auf der A 1", incidentLabel(inWorks.incident!!))
        assertEquals("Vollsperrung in 1,0 km auf der A 1", incidentLabel(inWorks.nextIncident!!))
        assertNull(navigator.update(at(3_200.0))!!.nextIncident)
        assertEquals("the closure ahead is shown over the roadworks", closed, shownIncident(inWorks)!!.incident)
    }

    @Test fun aClosureBeyondReachDoesNotHideTheReportTheDriverIsIn() {
        val works = Incident(1_000.0, 5_000.0, "A 1", "roadworks", "A1 Baustelle", closed = false)
        val far = Incident(30_000.0, 31_000.0, "A 1", "roadClosed", "A1 gesperrt", closed = true)
        val route = BicycleRoute(
            listOf(MapPoint(50.7, 7.1), MapPoint(50.7 + 40_000 / 111_226.0, 7.1)),
            40_000.0,
            1_800.0,
            incidents = Incidents(listOf(works, far), emptyList())
        )
        val navigator = Navigator(route)
        fun at(meters: Double) = LocationOutcome.Fix(MapPoint(50.7 + meters / 111_226.0, 7.1), 5f, false)
        assertEquals(works, shownIncident(navigator.update(at(2_000.0))!!)!!.incident)
        assertNull("nothing within reach", shownIncident(navigator.update(at(6_000.0))!!))
        assertEquals(far, shownIncident(navigator.update(at(15_000.0))!!)!!.incident)
    }

    @Test fun aKindTheAppDoesNotKnowIsCalledAnObstruction() {
        val odd = Incident(0.0, 10.0, null, "flooding", "Überflutung", closed = false)
        assertEquals("Behinderung", incidentLabel(IncidentAhead(odd, 0.0)))
        assertEquals("Pannenfahrzeug", incidentLabel(IncidentAhead(odd.copy(kind = "brokenDownVehicle"), 0.0)))
        assertEquals("Behinderung", incidentLabel(IncidentAhead(odd.copy(kind = null), 0.0)))
    }

    @Test fun congestionOffTheMotorwayIsCalledAJamLikeTheMotorwayOnes() {
        val queue = Incident(0.0, 10.0, "B 1", "queuingTraffic", "B1 Stau", closed = false)
        assertEquals("Stockender Verkehr in 1,5 km auf der B 1", incidentLabel(IncidentAhead(queue, 1_500.0)))
        assertEquals("Stau auf der B 1", incidentLabel(IncidentAhead(queue.copy(kind = "stationaryTraffic"), 0.0)))
        assertEquals("Stockender Verkehr", incidentLabel(IncidentAhead(queue.copy(road = null, kind = "slowTraffic"), 0.0)))
    }

    @Test fun theJamsOfARouteAreNamedWithTheirRoads() {
        assertEquals(
            "Mit 7 Min. Stau auf der A 59 und A 3",
            routeJamsLabel(
                listOf(
                    Jam(0.0, 1.0, 360.0, "A 59", true),
                    Jam(2.0, 3.0, 30.0, null, false),
                    Jam(4.0, 5.0, 20.0, "A 3", true),
                    Jam(6.0, 7.0, 10.0, "A 59", true)
                )
            )
        )
    }
}
