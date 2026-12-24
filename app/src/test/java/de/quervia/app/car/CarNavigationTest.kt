package de.quervia.app.car

import android.app.Application
import android.os.Looper
import android.text.Spanned
import androidx.car.app.OnDoneCallback
import androidx.car.app.model.Action
import androidx.car.app.model.CarText
import androidx.car.app.model.Distance
import androidx.car.app.model.DurationSpan
import androidx.car.app.navigation.NavigationManager
import androidx.car.app.navigation.model.Maneuver
import androidx.car.app.navigation.model.MessageInfo
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.car.app.navigation.model.RoutingInfo
import androidx.car.app.testing.TestCarContext
import androidx.car.app.testing.navigation.TestNavigationManager
import androidx.test.core.app.ApplicationProvider
import de.quervia.app.data.AvoidedClosure
import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.Incidents
import de.quervia.app.data.Jam
import de.quervia.app.data.LocationAccess
import de.quervia.app.data.LocationOutcome
import de.quervia.app.data.LocationSource
import de.quervia.app.data.MapPoint
import de.quervia.app.guidance.Navigation
import de.quervia.app.guidance.NavigationProgress
import de.quervia.app.guidance.NavigationSession
import de.quervia.app.guidance.Navigator
import de.quervia.app.guidance.Pace
import de.quervia.app.guidance.RouteStep
import de.quervia.app.guidance.Turn
import de.quervia.app.planner.Endpoint
import de.quervia.app.transit.PlanningZone
import java.time.LocalDateTime
import kotlin.math.ceil
import kotlin.math.roundToLong
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The car display: what Android Auto shows of the phone's navigation, and what the driver can do there. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CarNavigationTest {
    @Test fun theRouteCoversStopDotsButLeavesTheFirstNameAndAllLaterSymbolsAboveIt() {
        assertEquals("street", carRouteAnchor(sequenceOf("stops-dot", "street", "town")))
        assertEquals("town", carRouteAnchor(sequenceOf("town", "street")))
        assertNull(carRouteAnchor(sequenceOf("stops-dot")))
        assertNull(carRouteAnchor(emptySequence()))
    }

    private val start = MapPoint(50.9300, 6.9300)
    private val corner = MapPoint(50.9345, 6.9300)
    private val end = MapPoint(50.9345, 6.9400)

    // About 500 m north, then right onto the B 55 for about 700 m.
    private val route = BicycleRoute(
        listOf(start, corner, end),
        1200.0,
        120.0,
        listOf(
            RouteStep(Turn.DEPART, "Gottesweg", start, 500.0),
            RouteStep(Turn.RIGHT, null, corner, 700.0, ref = "B 55", towards = "Zentrum")
        )
    )
    private val noon = LocalDateTime.of(2026, 11, 27, 12, 0).atZone(PlanningZone)
    private val carContext = TestCarContext.createCarContext(ApplicationProvider.getApplicationContext())

    private class FakeMap : CarMapControls {
        override var following = true
        var zoomed = 0.0
        override fun recenter() {
            following = true
        }
        override fun zoomBy(steps: Double) {
            zoomed += steps
        }
    }

    private class Fixes : LocationSource {
        val flow = MutableSharedFlow<LocationOutcome>()
        override fun access() = LocationAccess.PRECISE
        override suspend fun currentFix() = LocationOutcome.NoFix
        override fun fixes() = flow
    }

    private val CarText?.plain get() = this?.toCharSequence()?.toString()

    private fun fix(lat: Double, lon: Double) = LocationOutcome.Fix(MapPoint(lat, lon), 5f, false)

    private fun NavigationCarScreen.template() = onGetTemplate() as NavigationTemplate

    private fun click(action: Action) {
        action.onClickDelegate!!.sendClick(object : OnDoneCallback {})
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun NavigationTemplate.action(title: String) = actionStrip!!.actions.single { it.title.plain == title }

    @Test fun aCarNavigationStartedOnThePhoneShowsTurnDistanceAndArrivalAndEndsFromTheCar() {
        val dispatcher = StandardTestDispatcher()
        runTest(dispatcher) {
            val fixes = Fixes()
            val session = NavigationSession(TestScope(dispatcher))
            val screen = NavigationCarScreen(carContext, session, FakeMap(), clock = { noon })
            assertEquals(NavigationCarScreen.IDLE_TITLE, (screen.template().navigationInfo as MessageInfo).title.plain)
            assertTrue(screen.template().actionStrip!!.actions.none { it.title.plain == "Beenden" })

            session.start(route, "Kölner Dom", fixes, Pace.CAR)
            advanceUntilIdle()
            assertTrue("waits for the first position", (screen.template().navigationInfo as RoutingInfo).isLoading)

            fixes.flow.emit(fix(50.9310, 6.9300))
            advanceUntilIdle()
            val driving = screen.template()
            val routing = driving.navigationInfo as RoutingInfo
            assertEquals("Rechts abbiegen auf die B 55", routing.currentStep!!.cue.plain)
            assertEquals("B 55", routing.currentStep!!.road.plain)
            assertEquals(Maneuver.TYPE_TURN_NORMAL_RIGHT, routing.currentStep!!.maneuver!!.type)
            assertEquals(400.0, routing.currentDistance!!.displayDistance, 0.0)
            assertEquals(Distance.UNIT_METERS, routing.currentDistance!!.displayUnit)
            val estimate = driving.destinationTravelEstimate!!
            assertEquals(1.1, estimate.remainingDistance!!.displayDistance, 0.0)
            assertEquals(Distance.UNIT_KILOMETERS_P1, estimate.remainingDistance!!.displayUnit)
            val remaining = session.state.value!!.progress!!.remainingSeconds
            assertEquals(
                noon.plusSeconds(remaining.roundToLong()).toEpochSecond(),
                estimate.arrivalTimeAtDestination!!.timeSinceEpochMillis / 1000
            )
            assertEquals("whole minutes as on the phone", ceil(remaining / 60).toLong() * 60, estimate.remainingTimeSeconds)

            click(driving.action("Beenden"))
            assertNull("ending in the car ends the phone's navigation", session.state.value)
            assertEquals(NavigationCarScreen.IDLE_TITLE, (screen.template().navigationInfo as MessageInfo).title.plain)
        }
    }

    @Test fun leavingTheRouteAndArrivingAreShownInTheCar() {
        val dispatcher = StandardTestDispatcher()
        runTest(dispatcher) {
            val fixes = Fixes()
            val session = NavigationSession(TestScope(dispatcher))
            val screen = NavigationCarScreen(carContext, session, FakeMap(), clock = { noon })
            session.start(route, "Kölner Dom", fixes, Pace.CAR)
            advanceUntilIdle()
            fixes.flow.emit(fix(50.9310, 6.9300))
            advanceUntilIdle()
            fixes.flow.emit(fix(50.9312, 6.9310))
            advanceUntilIdle()
            val away = screen.template().navigationInfo as MessageInfo
            assertEquals("Abseits der Route.", away.title.plain)
            assertEquals("Ziel: Kölner Dom", away.text.plain)

            fixes.flow.emit(fix(50.9345, 6.9399))
            advanceUntilIdle()
            val arrived = screen.template()
            assertEquals("Ziel erreicht", (arrived.navigationInfo as MessageInfo).title.plain)
            click(arrived.action("Fertig"))
            assertNull(session.state.value)
        }
    }

    /** the car is an arrow in the direction of travel by the phone's rule while on the route, else a dot. */
    @Test fun theCarIsAnArrowInItsDirectionOfTravelOnlyOnTheRoute() {
        val dispatcher = StandardTestDispatcher()
        runTest(dispatcher) {
            val fixes = Fixes()
            val session = NavigationSession(TestScope(dispatcher))
            fun mark() = carMark(session.state.value).features().orEmpty()
            fun heading() = mark().single().getNumberProperty(de.quervia.app.map.HEADING)?.toDouble()
            assertTrue("no car without a navigation", carMark(null).features().orEmpty().isEmpty())
            session.start(route, "Kölner Dom", fixes, Pace.CAR)
            advanceUntilIdle()
            assertTrue("no car before the first fix", mark().isEmpty())

            fixes.flow.emit(fix(50.9310, 6.9300))
            advanceUntilIdle()
            assertEquals(0.0, heading()!!, 1.0)
            fixes.flow.emit(fix(50.9345, 6.9320))
            advanceUntilIdle()
            assertEquals(90.0, heading()!!, 1.0)

            fixes.flow.emit(LocationOutcome.Fix(MapPoint(50.9346, 6.9330), 150f, false))
            advanceUntilIdle()
            assertNull("a fix too coarse to guide by has no direction", heading())
            fixes.flow.emit(fix(50.9352, 6.9340))
            advanceUntilIdle()
            assertNull("away from the route the stretch's direction is not the car's", heading())
            fixes.flow.emit(fix(50.9345, 6.9399))
            advanceUntilIdle()
            assertNull("at the destination the car stands", heading())
        }
    }

    @Test fun aBicycleNavigationIsNotTakenForACarNavigation() {
        val dispatcher = StandardTestDispatcher()
        runTest(dispatcher) {
            val fixes = Fixes()
            val session = NavigationSession(TestScope(dispatcher))
            val screen = NavigationCarScreen(carContext, session, FakeMap(), clock = { noon })
            session.start(route, "Kölner Dom", fixes, Pace.BICYCLE)
            advanceUntilIdle()
            fixes.flow.emit(fix(50.9310, 6.9300))
            advanceUntilIdle()
            val template = screen.template()
            assertEquals(NavigationCarScreen.OTHER_TITLE, (template.navigationInfo as MessageInfo).title.plain)
            assertTrue("the car cannot end a ride it does not show", template.actionStrip!!.actions.none { it.title.plain == "Beenden" })
        }
    }

    @Test fun aWalkStaysOnThePhone() {
        val dispatcher = StandardTestDispatcher()
        runTest(dispatcher) {
            val fixes = Fixes()
            val session = NavigationSession(TestScope(dispatcher))
            val screen = NavigationCarScreen(carContext, session, FakeMap(), clock = { noon })
            session.start(route, "Kölner Dom", fixes, Pace.WALK)
            advanceUntilIdle()
            fixes.flow.emit(fix(50.9310, 6.9300))
            advanceUntilIdle()
            assertEquals(NavigationCarScreen.OTHER_TITLE, (screen.template().navigationInfo as MessageInfo).title.plain)
        }
    }

    @Test fun soundAndMapAreControlledFromTheCar() {
        val session = NavigationSession(TestScope())
        val map = FakeMap()
        val screen = NavigationCarScreen(carContext, session, map, clock = { noon })
        val sound = screen.template().actionStrip!!.actions.single()
        click(sound)
        assertTrue("muted for this and the next ride", session.muted.value)

        val mapActions = screen.template().mapActionStrip!!.actions
        assertEquals(Action.PAN, mapActions.first())
        assertEquals("no recenter button while the map follows the car", 3, mapActions.size)
        click(mapActions[1])
        click(mapActions[2])
        click(mapActions[2])
        assertEquals(-1.0, map.zoomed, 0.0)

        map.following = false
        val panned = screen.template().mapActionStrip!!.actions
        assertEquals(4, panned.size)
        click(panned[1])
        assertTrue(map.following)
    }

    @Test fun androidAutoHearsWhenTheCarNavigationStartsMovesOnAndEnds() {
        val manager = carContext.getCarService(TestNavigationManager::class.java)
        var stopped = 0
        var autoDrive = 0
        val link =
            CarNavigationLink(
                carContext.getCarService(NavigationManager::class.java),
                onStop = { stopped++ },
                onAutoDrive = { autoDrive++ },
                clock = { noon },
                icon = { null }
            )
        val navigator = Navigator(route, closeFollow = Pace.CAR.thenWithin)
        val first = navigator.update(fix(50.9310, 6.9300))
        val navigation = Navigation(route, "Kölner Dom", progress = first, pace = Pace.CAR)

        link.show(Navigation(route, "Kölner Dom", pace = Pace.BICYCLE).copy(progress = first))
        assertEquals("a bicycle ride is not announced to the car", 0, manager.navigationStartedCount)
        link.show(Navigation(route, "Kölner Dom", pace = Pace.WALK).copy(progress = first))
        assertEquals("nor is a walk", 0, manager.navigationStartedCount)

        link.show(navigation)
        link.show(navigation.copy(progress = navigator.update(fix(50.9320, 6.9300))))
        assertEquals(1, manager.navigationStartedCount)
        val trips = manager.tripsSent
        assertEquals(2, trips.size)
        assertEquals("Rechts abbiegen auf die B 55", trips[0].steps.single().cue.plain)
        assertEquals("Kölner Dom", trips[0].destinations.single().name.plain)
        assertEquals("B 55", trips[0].currentRoad.plain)
        assertFalse(trips[0].isLoading)

        link.show(navigation.copy(routeNotice = "Abseits der Route – neue Route wird berechnet …"))
        assertTrue("replanning shows as loading, without the old steps", manager.tripsSent.last().isLoading)
        assertTrue(manager.tripsSent.last().steps.isEmpty())

        link.show(navigation.copy(progress = navigator.update(fix(50.9345, 6.9399))))
        assertEquals("arrival ends the navigation in the car", 1, manager.navigationEndedCount)

        link.show(navigation)
        assertEquals(2, manager.navigationStartedCount)
        manager.navigationManagerCallback!!.onStopNavigation()
        assertEquals("another navigation app took over", 1, stopped)
        manager.navigationManagerCallback!!.onAutoDriveEnabled()
        assertEquals("Google's review asks for a simulated drive", 1, autoDrive)
        link.show(null)
        assertEquals(2, manager.navigationEndedCount)
        link.close()
        assertNull(manager.navigationManagerCallback)
    }

    @Test fun turnsBecomeAndroidAutoManoeuvresAsDrivenInGermany() {
        fun step(turn: Turn, exit: String? = null) = RouteStep(turn, null, start, 0.0, exit = exit)
        val expected = mapOf(
            Turn.DEPART to Maneuver.TYPE_DEPART, Turn.CONTINUE to Maneuver.TYPE_STRAIGHT,
            Turn.SLIGHT_LEFT to Maneuver.TYPE_TURN_SLIGHT_LEFT, Turn.LEFT to Maneuver.TYPE_TURN_NORMAL_LEFT,
            Turn.SHARP_LEFT to Maneuver.TYPE_TURN_SHARP_LEFT, Turn.SLIGHT_RIGHT to Maneuver.TYPE_TURN_SLIGHT_RIGHT,
            Turn.RIGHT to Maneuver.TYPE_TURN_NORMAL_RIGHT, Turn.SHARP_RIGHT to Maneuver.TYPE_TURN_SHARP_RIGHT,
            Turn.UTURN to Maneuver.TYPE_U_TURN_LEFT, Turn.ROUNDABOUT to Maneuver.TYPE_ROUNDABOUT_ENTER_CCW,
            Turn.KEEP_LEFT to Maneuver.TYPE_KEEP_LEFT, Turn.KEEP_RIGHT to Maneuver.TYPE_KEEP_RIGHT, Turn.ARRIVE to Maneuver.TYPE_DESTINATION
        )
        assertEquals(Turn.entries.toSet(), expected.keys)
        expected.forEach { (turn, type) -> assertEquals(turn.name, type, maneuverType(step(turn))) }

        val roundabout = carStep(step(Turn.ROUNDABOUT, exit = "2")) { null }
        assertEquals(Maneuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CCW, roundabout.maneuver!!.type)
        assertEquals(2, roundabout.maneuver!!.roundaboutExitNumber)
        assertEquals("Im Kreisverkehr 2. Ausfahrt", roundabout.cue.plain)
        assertNull("an exit Android Auto cannot count is left out", roundaboutExit(step(Turn.ROUNDABOUT, exit = "0")))
        assertNull(roundaboutExit(step(Turn.RIGHT, exit = "2")))
        // Every turn has its own arrow on the car display.
        assertEquals(Turn.entries.size, Turn.entries.map(::turnIcon).toSet().size)
    }

    @Test fun theCarShowsTheSameMinutesAsThePhone() {
        // Android Auto formats durations itself and rounds down; the phone rounds up (108.6 s are "2 Min." there).
        val start = MapPoint(50.9357, 6.9472)
        val progress =
            NavigationProgress(
                start, 0.0, 0.0,
                RouteStep(
                    Turn.DEPART,
                    "Neumarkt",
                    start,
                    1_446.0
                ),
                1_446.0, null, null, 1_446.0, 108.6, false
            )
        val estimate = destinationEstimate(progress, noon)
        assertEquals(120L, estimate.remainingTimeSeconds)
        assertEquals(
            "the arrival stays the phone's",
            noon.plusSeconds(109).toEpochSecond(),
            estimate.arrivalTimeAtDestination!!.timeSinceEpochMillis / 1000
        )

        val row = RoutePreviewCarScreen.routeRow(
            CarPlan.Ready(Endpoint(start, "Dom"), BicycleRoute(listOf(start, start), 1_446.0, 108.6, emptyList())),
            noon
        )
        val title = row.title!!.toCharSequence() as Spanned
        // The arrival is the shown start plus the shown minutes: 109 s count as 2 started minutes.
        assertEquals("2 Min. · Ankunft ca. 12:02", title.toString())
        assertEquals(120L, title.getSpans(0, title.length, DurationSpan::class.java).single().durationSeconds)
        assertEquals(1, row.texts.size)

        // Jams count in the duration and arrival, and the row says what they cost.
        val jammed = RoutePreviewCarScreen.routeRow(
            CarPlan.Ready(
                Endpoint(start, "Dom"),
                BicycleRoute(listOf(start, start), 1_446.0, 108.6, emptyList(), listOf(Jam(100.0, 900.0, 720.0, "A 3", standing = true)))
            ),
            noon
        )
        val jammedTitle = jammed.title!!.toCharSequence() as Spanned
        assertEquals("14 Min. · Ankunft ca. 12:14", jammedTitle.toString())
        assertEquals(840L, jammedTitle.getSpans(0, jammedTitle.length, DurationSpan::class.java).single().durationSeconds)
        assertEquals("Mit 12 Min. Stau auf der A 3", jammed.texts[1].toString())

        // A route planned around a closure says so on the same line.
        val around = RoutePreviewCarScreen.routeRow(
            CarPlan.Ready(
                Endpoint(start, "Dom"),
                BicycleRoute(
                    listOf(start, start),
                    1_446.0,
                    108.6,
                    emptyList(),
                    listOf(Jam(100.0, 900.0, 720.0, "A 3", standing = true)),
                    incidents = Incidents(emptyList(), listOf(AvoidedClosure("A 4", "A4 gesperrt")))
                )
            ),
            noon
        )
        assertEquals("Umfährt Vollsperrung auf der A 4 · Mit 12 Min. Stau auf der A 3", around.texts[1].toString())
    }

    @Test fun distancesUseTheSameStepsAsOnThePhone() {
        fun shown(meters: Double) = carDistance(meters).let { it.displayDistance to it.displayUnit }
        assertEquals(0.0 to Distance.UNIT_METERS, shown(3.0))
        assertEquals(90.0 to Distance.UNIT_METERS, shown(88.0))
        assertEquals(100.0 to Distance.UNIT_METERS, shown(96.0))
        assertEquals(950.0 to Distance.UNIT_METERS, shown(960.0))
        assertEquals(1.0 to Distance.UNIT_KILOMETERS_P1, shown(980.0))
        assertEquals(12.3 to Distance.UNIT_KILOMETERS_P1, shown(12_340.0))
    }
}
