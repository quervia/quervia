package de.quervia.app.guidance

import android.view.View
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.v2.createComposeRule
import de.quervia.app.JvmApplication
import de.quervia.app.PHONE_UPRIGHT
import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.LocationOutcome
import de.quervia.app.transit.PlanningZone
import de.quervia.app.ui.QuerviaTheme
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The guidance keeps the screen on for the way and no longer: a phone left in its mount goes dark after the arrival. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = JvmApplication::class, qualifiers = PHONE_UPRIGHT)
class KeepScreenOnTest {
    @get:Rule val compose = createComposeRule()

    private lateinit var view: View

    private fun assertOnUntilArrival(before: Navigation, after: Navigation) {
        assertFalse(before.arrived)
        assertTrue(after.arrived)
        var shown by mutableStateOf<Navigation?>(before)
        compose.setContent {
            view = LocalView.current
            QuerviaTheme(dark = false) {
                shown?.let { NavigationScreen(it, "", NavigationSession(), {}, {}, {}, {}, {}, { NOW }) }
            }
        }
        compose.runOnIdle { assertTrue("on the way", view.keepScreenOn) }
        shown = after
        compose.runOnIdle { assertFalse("at the destination", view.keepScreenOn) }
        shown = before
        compose.runOnIdle { assertTrue("on the way again", view.keepScreenOn) }
        shown = null
        compose.runOnIdle { assertFalse("after the guidance", view.keepScreenOn) }
    }

    private fun onStreet(pace: Pace) {
        val route = RecordedWalk.KOELN.route

        // Another navigator for each place: on foot one does not believe a leap to the destination.
        fun at(meters: Double) = Navigation(
            route,
            "Neumarkt",
            Navigator(route, pace).update(LocationOutcome.Fix(WalkLine(route).at(meters), 5f, false)),
            pace = pace
        )
        assertOnUntilArrival(at(20.0), at(WalkLine(route).length))
    }

    @Test fun byBicycle() = onStreet(Pace.BICYCLE)

    @Test fun byCar() = onStreet(Pace.CAR)

    @Test fun onFoot() = onStreet(Pace.WALK)

    @Test fun byBusAndTrain() {
        val connection = EbertplatzTransfer.connection
        val route = BicycleRoute(connection.points, 0.0, 0.0)
        fun after(minute: Int, last: Boolean): Navigation {
            val guide = TransitGuide(connection)
            val place = if (last) EbertplatzTransfer.goal else EbertplatzTransfer.home
            val progress = guide.update(LocationOutcome.Fix(place, 5f, false), EbertplatzTransfer.at(if (last) 17 else 16, minute))
            return Navigation(route, "Ziel", connection = connection, transit = progress)
        }
        assertOnUntilArrival(after(58, last = false), after(55, last = true))
    }

    private companion object {
        val NOW = EbertplatzTransfer.at(17, 0).atZone(PlanningZone)
    }
}
