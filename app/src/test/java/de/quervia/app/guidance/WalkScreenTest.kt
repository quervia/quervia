package de.quervia.app.guidance

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import de.quervia.app.data.LocationOutcome
import de.quervia.app.data.PlanningService
import de.quervia.app.planner.Endpoint
import de.quervia.app.planner.PlannerState
import de.quervia.app.planner.PlannerViewModel
import de.quervia.app.planner.RouteAnswer
import de.quervia.app.planner.RoutePanel
import de.quervia.app.transit.TravelMode
import de.quervia.app.ui.COLUMN_WIDTH
import de.quervia.app.ui.QuerviaTheme
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What a walk shows on the screen, planned and guided. No field leads there yet, so only these tests open it. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h914dp-420dpi")
class WalkScreenTest {
    @get:Rule val compose = createComposeRule()

    @Before fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After fun tearDown() = Dispatchers.resetMain()

    private val now = Instant.parse("2026-12-01T11:00:00Z")

    /** Guided [before] metres short of step [index] of [walk]. */
    private fun guided(walk: RecordedWalk, index: Int, before: Double): Navigation {
        val route = walk.route
        val line = WalkLine(route)
        val start = Navigator(route, Pace.WALK).update(LocationOutcome.Fix(route.points.first(), 5f, false))!!
        val step = route.steps[index]
        val at = (listOf(start.next to 0.0) + start.upcoming).first { it.first === step }.second + start.metersToNext
        val progress = Navigator(route, Pace.WALK).update(LocationOutcome.Fix(line.at(at - before), 5f, false))
        return Navigation(route, "Toelleturm", progress, pace = Pace.WALK)
    }

    private fun showGuidance(navigation: Navigation, wide: Boolean, fontScale: Float) {
        val actions = GuidanceActions({}, {}, {}, {}, {}, NavigationSession())
        compose.setContent {
            val view = guidanceView(navigation, muted = false, notificationsOff = false, now = now)
            val screen = GuidanceScreen(navigation, view, now, wide, GuidanceLayout(), actions)
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                QuerviaTheme(dark = false) {
                    if (wide) {
                        Box(Modifier.width(COLUMN_WIDTH).height(340.dp)) {
                            BoxWithConstraints { GuidanceColumn(screen, constraints.maxHeight) }
                        }
                    } else {
                        Column(Modifier.width(411.dp)) {
                            StepHead(screen, larger = false)
                            FootBar(screen)
                        }
                    }
                }
            }
        }
    }

    private fun assertStairsAheadAreNamed(wide: Boolean, fontScale: Float) {
        val route = RecordedWalk.WUPPERTAL.route
        val stairs = route.steps.indexOfFirst { it.street == "Hans-Joachim-Thias-Weg" }
        showGuidance(guided(RecordedWalk.WUPPERTAL, stairs, before = 30.0), wide, fontScale)
        compose.onNodeWithTag("maneuverText", useUnmergedTree = true).assertIsDisplayed()
            .assertTextContains("Weiter über die Treppe auf Hans-Joachim-Thias-Weg")
        compose.onNodeWithTag("maneuverDistance", useUnmergedTree = true).assertIsDisplayed().assertTextContains("30 m")
    }

    @Test fun theHeadNamesStairsStraightAheadWithTheirStreet() = assertStairsAheadAreNamed(wide = false, fontScale = 1f)

    @Test fun atTwiceTheFontTheHeadStillNamesThem() = assertStairsAheadAreNamed(wide = false, fontScale = 2f)

    @Config(qualifiers = "w914dp-h411dp-land-420dpi")
    @Test
    fun acrossTheHeadNamesThemToo() = assertStairsAheadAreNamed(wide = true, fontScale = 1.3f)

    @Test fun thePlannedWalkSaysZuFussAndStartsWithLosgehen() {
        val route = RecordedWalk.KOELN.route
        val state = PlannerState(
            start = Endpoint(route.points.first(), "Kölner Dom"),
            destination = Endpoint(route.points.last(), "Neumarkt"),
            mode = TravelMode.WALK,
            walk = RouteAnswer(route)
        )
        val model = PlannerViewModel(object : PlanningService {
            override val mapStyle = ""
            override suspend fun search(query: String) = emptyList<de.quervia.app.data.Place>()
            override suspend fun bicycleRoute(start: de.quervia.app.data.MapPoint, destination: de.quervia.app.data.MapPoint) = route
        })
        compose.setContent {
            QuerviaTheme(dark = false) {
                Column(Modifier.width(360.dp).height(600.dp)) {
                    RoutePanel(state, false, model, {}, {}, {}, {}, column = true, modifier = Modifier)
                }
            }
        }
        compose.onNodeWithContentDescription("Zu Fuß").assertIsDisplayed()
        compose.onNodeWithTag("routeDuration").assertTextContains("19 Min.")
        compose.onNodeWithText("Losgehen").assertIsDisplayed()
        compose.onNodeWithText("Links abbiegen auf Domplatte").assertIsDisplayed()
    }
}
