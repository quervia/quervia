package de.quervia.app.car

import android.content.Intent
import android.view.View
import androidx.car.app.ScreenManager
import androidx.car.app.testing.SessionController
import androidx.car.app.testing.TestCarContext
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import de.quervia.app.JvmApplication
import de.quervia.app.PHONE_UPRIGHT
import de.quervia.app.data.LocationOutcome
import de.quervia.app.data.MapPoint
import de.quervia.app.data.Place
import de.quervia.app.data.PlanningService
import de.quervia.app.data.preciseSource
import de.quervia.app.guidance.EbertplatzTransfer
import de.quervia.app.guidance.NavigationScreen
import de.quervia.app.guidance.Pace
import de.quervia.app.guidance.RecordedWalk
import de.quervia.app.guidance.SilentGuidance
import de.quervia.app.guidance.WalkLine
import de.quervia.app.guidance.startTransit
import de.quervia.app.planner.NavigationRequest
import de.quervia.app.transit.PlanningZone
import de.quervia.app.ui.QuerviaTheme
import kotlinx.coroutines.flow.MutableSharedFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The phone may go dark while the car shows the guidance, and only then: the car session and the phone's screen side by side. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = JvmApplication::class, qualifiers = PHONE_UPRIGHT)
class KeepScreenOnInCarTest {
    @get:Rule val compose = createComposeRule()

    private val app = ApplicationProvider.getApplicationContext<JvmApplication>()
    private val navigation get() = app.navigation
    private val route = RecordedWalk.KOELN.route
    private val cars = mutableListOf<Car>()
    private lateinit var view: View

    private object NothingFound : PlanningService {
        override val mapStyle = "{}"
        override suspend fun search(query: String) = emptyList<Place>()
        override suspend fun bicycleRoute(start: MapPoint, destination: MapPoint) = error("not planned here")
    }

    /** Android Auto with Quervia in front. */
    private inner class Car {
        private val context = TestCarContext.createCarContext(app)
        val screens: ScreenManager get() = context.getCarService(ScreenManager::class.java)

        init {
            cars += this
            moveTo(Lifecycle.State.RESUMED)
            compose.runOnUiThread { SessionController(QuerviaCarSession(), context, Intent()).moveToState(Lifecycle.State.RESUMED) }
        }

        // As on a car, the session and its screens follow the one lifecycle; the controller would move the session alone.
        fun moveTo(state: Lifecycle.State) = compose.runOnUiThread { context.lifecycleOwner.registry.currentState = state }

        fun disconnect() {
            cars -= this
            moveTo(Lifecycle.State.DESTROYED)
        }
    }

    @Before fun openThePhone() {
        app.testGuidance = SilentGuidance
        app.testService = NothingFound
        app.testLocation = preciseSource(standingAt(route.points.first()))
        app.testClock = { EbertplatzTransfer.at(16, 58).atZone(PlanningZone) }
        compose.setContent {
            view = LocalView.current
            val shown by navigation.state.collectAsState()
            QuerviaTheme(dark = false) {
                shown?.let { NavigationScreen(it, "", navigation, {}, {}, {}, {}, {}, app.clock()) }
            }
        }
    }

    @After fun end() {
        cars.toList().forEach { it.disconnect() }
        compose.runOnUiThread { navigation.stop() }
    }

    /** Fixes for a phone at [point]; who listens later hears the last one. */
    private fun standingAt(point: MapPoint) =
        MutableSharedFlow<LocationOutcome>(replay = 1).apply { tryEmit(LocationOutcome.Fix(point, 5f, false)) }

    private fun guide(pace: Pace): MutableSharedFlow<LocationOutcome> {
        val fixes = standingAt(WalkLine(route).at(20.0))
        compose.runOnUiThread { navigation.start(route, "Neumarkt", preciseSource(fixes), pace) }
        return fixes
    }

    private fun assertKeptOn(expected: Boolean, moment: String) = compose.runOnIdle { assertEquals(moment, expected, view.keepScreenOn) }

    @Test fun aCarThatConnectsAndDisconnectsDuringTheDrive() {
        guide(Pace.CAR)
        assertKeptOn(true, "no car")
        val car = Car()
        assertKeptOn(false, "the car guides")
        car.disconnect()
        assertKeptOn(true, "disconnected")
        Car()
        assertKeptOn(false, "connected again")
    }

    @Test fun aDriveThatBeginsAndEndsInAConnectedCar() {
        Car()
        guide(Pace.CAR)
        assertKeptOn(false, "the car guides")
        compose.runOnUiThread { navigation.stop() }
        assertKeptOn(false, "nothing guides")
    }

    @Test fun anotherAppInFrontInTheCar() {
        guide(Pace.CAR)
        val car = Car()
        car.moveTo(Lifecycle.State.CREATED)
        assertKeptOn(true, "Quervia is behind another app")
        car.moveTo(Lifecycle.State.STARTED)
        assertKeptOn(false, "Quervia is in view beside another app")
    }

    @Test fun aSearchOverTheGuidanceInTheCar() {
        guide(Pace.CAR)
        val car = Car()
        compose.runOnUiThread { app.carRequests.offer(NavigationRequest.Search("Kölner Dom")) }
        assertKeptOn(true, "the car shows the search")
        compose.runOnUiThread { car.screens.popToRoot() }
        assertKeptOn(false, "back at the guidance")
    }

    @Test fun onlyADriveIsTheCars() {
        Car()
        for (pace in listOf(Pace.BICYCLE, Pace.CAR, Pace.WALK, Pace.CAR)) {
            guide(pace)
            assertKeptOn(pace != Pace.CAR, "$pace")
        }
        compose.runOnUiThread {
            navigation.startTransit(
                EbertplatzTransfer.connection,
                "Ziel",
                preciseSource(standingAt(EbertplatzTransfer.home))
            ) { emptyList() }
        }
        assertKeptOn(true, "bus and train")
    }

    @Test fun afterTheArrivalAPhoneWithoutItsCarStaysAsItIs() {
        val fixes = guide(Pace.CAR)
        val car = Car()
        assertKeptOn(false, "the car guides")
        compose.runOnUiThread { fixes.tryEmit(LocationOutcome.Fix(route.points.last(), 5f, false)) }
        compose.runOnIdle { assertTrue(navigation.state.value!!.arrived) }
        assertKeptOn(false, "at the destination")
        car.disconnect()
        assertKeptOn(false, "disconnected at the destination")
    }

    @Test fun aSessionThatEndsAfterTheNextOneBegan() {
        guide(Pace.CAR)
        val before = Car()
        Car()
        before.disconnect()
        assertKeptOn(false, "the new session guides")
    }
}
