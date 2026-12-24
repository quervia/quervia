package de.quervia.app.planner

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import de.quervia.app.about.AboutScreen
import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.DataStatus
import de.quervia.app.data.MapPoint
import de.quervia.app.data.NO_WALK_ROUTE
import de.quervia.app.data.Place
import de.quervia.app.data.PlanningProblem
import de.quervia.app.data.PlanningService
import de.quervia.app.data.Recovery
import de.quervia.app.data.WALK_TOO_FAR
import de.quervia.app.guidance.RecordedWalk
import de.quervia.app.transit.PlanningZone
import de.quervia.app.transit.TravelMode
import de.quervia.app.ui.ModeSwitch
import de.quervia.app.ui.QuerviaTheme
import java.time.LocalDateTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The panel of a planned walk, with a walk the gateway answered: its facts, its first steps, and why there is none. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h914dp-420dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WalkPanelLayoutTest {
    @get:Rule val compose = createComposeRule()

    @Before fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After fun tearDown() = Dispatchers.resetMain()

    private val now = LocalDateTime.of(2026, 12, 1, 14, 0).atZone(PlanningZone)
    private val route = RecordedWalk.KOELN.route
    private val planned = PlannerState(
        start = Endpoint(route.points.first(), "Kölner Dom"),
        destination = Endpoint(route.points.last(), "Neumarkt"),
        mode = TravelMode.WALK,
        offersWalk = true,
        walk = RouteAnswer(route)
    )
    private val model by lazy {
        PlannerViewModel(
            object : PlanningService {
                override val mapStyle = ""
                override suspend fun search(query: String) = emptyList<Place>()
                override suspend fun bicycleRoute(start: MapPoint, destination: MapPoint) =
                    BicycleRoute(listOf(start, destination), 1.0, 1.0)
            },
            now = { now }
        )
    }

    private data class Look(val state: PlannerState, val width: Int = 360, val scale: Float = 1f, val column: Boolean = false)

    private val look = mutableStateOf(Look(planned))
    private var guided = 0

    private fun show() = compose.setContent {
        val shown = look.value
        val state = shown.state
        val column = shown.column
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, shown.scale)) {
            QuerviaTheme(dark = false) {
                // Across, what a phone 411 dp high leaves below its status bar.
                Column(Modifier.width(shown.width.dp).then(if (column) Modifier.height(387.dp) else Modifier)) {
                    if (column) RouteHeader(state, {}, {}, {}, {}, column = true)
                    val rest = if (column) Modifier.weight(1f) else Modifier
                    RoutePanel(state, false, model, { guided++ }, {}, {}, {}, column = column, modifier = rest)
                    ModeSwitch(state, select = {}, column = column)
                }
            }
        }
    }

    @Test fun theFactsOfAWalkStandWithoutThoseOfARide() {
        show()
        val looks = listOf(false, true).flatMap { column ->
            listOf(320, 360).flatMap { width -> listOf(1f, 1.3f, 2f).map { scale -> Look(planned, width, scale, column) } }
        }
        looks.forEachIndexed { before, shown ->
            look.value = shown
            compose.waitForIdle()
            val walker = hasContentDescription("Zu Fuß") and hasAnyAncestor(hasTestTag("routePanel"))
            inView("routeDuration").assertTextEquals("19 Min.").assertContentDescriptionEquals("19 Minuten")
            compose.onNode(walker, useUnmergedTree = true).assertIsDisplayed()
            inView("routeDistance").assertTextEquals("1,3 km")
            inView("routeArrival").assertTextContains("an 14:19", substring = true)
            inView("routeTimeLevel").assertTextEquals("Zeit ohne Steigungen")
            compose.onNodeWithTag("routeClimb").assertDoesNotExist()
            compose.onNodeWithTag("routeTraffic").assertDoesNotExist()
            // Across with the largest type "Begleiten" scrolls with the facts, everywhere else it stands.
            val start = if (shown.column && shown.scale > 1.3f) inView("startNavigation") else compose.onNodeWithTag("startNavigation")
            start.assertIsDisplayed().performClick()
            compose.waitForIdle()
            assertEquals(before + 1, guided)
        }
    }

    private fun inView(tag: String) = compose.onNodeWithTag(tag).performScrollTo().assertIsDisplayed()

    @Test fun acrossTheFirstStepsStandAboveBegleiten() {
        look.value = Look(planned, column = true)
        show()
        compose.onNodeWithTag("firstSteps").assertIsDisplayed()
        compose.onNodeWithText("Losgehen").assertIsDisplayed()
    }

    @Test fun thePanelSaysWhyThereIsNoWalk() {
        show()
        for (problem in listOf(
            PlanningProblem(WALK_TOO_FAR, Recovery.CHANGE_MODE),
            PlanningProblem(NO_WALK_ROUTE, Recovery.NONE),
            PlanningProblem("Das Ziel liegt außerhalb des Gebiets Deutschland.", Recovery.CHANGE_DESTINATION)
        )) {
            look.value = Look(planned.copy(walk = RouteAnswer(error = problem)))
            compose.onNodeWithTag("routeError").assertIsDisplayed().assertTextEquals(problem.message)
            compose.onNodeWithTag("startNavigation").assertDoesNotExist()
            compose.onNodeWithTag("routeTimeLevel").assertDoesNotExist()
        }
        compose.onNodeWithTag("changeDestination").assertIsDisplayed()
        val down = PlanningProblem("Die Routenplanung ist gerade nicht verfügbar.", Recovery.RETRY)
        look.value = Look(planned.copy(walk = RouteAnswer(error = down)))
        compose.onNodeWithTag("routeError").assertTextEquals("Zu Fuß: Die Routenplanung ist gerade nicht verfügbar.")
        compose.onNodeWithTag("retryPlan").assertIsDisplayed()
    }

    @Test fun thePageAboutQuerviaNamesWalkingOnlyWhereTheServicePlansIt() {
        val status = mutableStateOf(DataStatus(false, "r", null, null, null, null, walk = true))
        compose.setContent { QuerviaTheme(dark = false) { AboutScreen(status.value) {} } }
        val walking = hasText("Plant Wege zu Fuß, mit Rad, Auto, Bus und Bahn", substring = true)
        compose.onNode(walking).assertIsDisplayed()
        status.value = status.value.copy(walk = false)
        compose.onNode(walking).assertDoesNotExist()
        compose.onNode(hasText("Plant Wege mit Rad, Auto, Bus und Bahn", substring = true)).assertIsDisplayed()
    }
}
