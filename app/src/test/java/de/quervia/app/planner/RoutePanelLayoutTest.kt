package de.quervia.app.planner

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.Climb
import de.quervia.app.data.MapPoint
import de.quervia.app.data.PlanningService
import de.quervia.app.ui.MORE_BELOW
import de.quervia.app.ui.QuerviaTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w360dp-h640dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RoutePanelLayoutTest {
    @get:Rule val compose = createComposeRule()

    @Before fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After fun tearDown() = Dispatchers.resetMain()

    private val start = MapPoint(50.943, 6.958)
    private val end = MapPoint(50.937, 6.974)

    private val service = object : PlanningService {
        override val mapStyle = ""
        override suspend fun search(query: String) = emptyList<de.quervia.app.data.Place>()
        override suspend fun bicycleRoute(start: MapPoint, destination: MapPoint) =
            BicycleRoute(listOf(start, destination), 30_400.0, 5_400.0)
    }

    private val model by lazy { PlannerViewModel(service) }

    private val room = androidx.compose.runtime.mutableIntStateOf(0)

    private val fontScale = androidx.compose.runtime.mutableFloatStateOf(1f)

    private fun show(editing: Boolean = false) {
        val state = PlannerState(
            start = Endpoint(start, "Start"),
            destination = Endpoint(end, "Ziel"),
            editing = editing,
            bicycle = RouteAnswer(route = BicycleRoute(listOf(start, end), 30_400.0, 5_400.0, climb = Climb(230, 180)))
        )
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale.floatValue)) {
                QuerviaTheme(dark = false) {
                    Column(Modifier.width(360.dp).height(room.intValue.dp)) {
                        RoutePanel(state, false, model, {}, {}, {}, {}, column = true, modifier = Modifier)
                    }
                }
            }
        }
    }

    /** The node's bounds where it is placed, else null: a line that gave way whole is not placed. */
    private fun placed(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().singleOrNull()
        ?.takeIf {
            it.layoutInfo.isPlaced
        }?.let { Rect(it.positionInRoot, androidx.compose.ui.geometry.Size(it.size.width.toFloat(), it.size.height.toFloat())) }

    /**
     * Distance and arrival follow the duration wherever the panel stands, and the climb is reached by scrolling: none of them
     * gives way.
     */
    private fun assertFactsStay(scale: Float, room: Int) {
        val where = "at font scale $scale in $room dp"
        val duration = checkNotNull(placed("routeDuration")) { "the duration $where" }
        val distance = checkNotNull(placed("routeDistance")) { "the distance $where" }
        val arrival = checkNotNull(placed("routeArrival")) { "the arrival $where" }
        assertTrue("the distance follows the duration $where", distance.top >= duration.bottom)
        assertTrue("the arrival follows the duration $where", arrival.top >= duration.bottom)
        compose.onNodeWithTag("routeClimb").performScrollTo().assertIsDisplayed()
    }

    @Test fun theFactsStayAndTheClimbIsReachedByScrolling() {
        show()
        for (scale in listOf(1f, 1.3f, 2f)) {
            fontScale.floatValue = scale
            for (r in 140..320 step 10) {
                room.intValue = r
                compose.waitForIdle()
                assertFactsStay(scale, r)
            }
        }
    }

    @Test fun theLineStaysWhereTheColumnHasRoomForIt() {
        show()
        for (scale in listOf(1f, 1.3f, 2f)) {
            fontScale.floatValue = scale
            room.intValue = 360
            compose.waitForIdle()
            assertNotNull("distance at $scale", placed("routeDistance"))
            assertNotNull("arrival at $scale", placed("routeArrival"))
            assertNotNull("climb at $scale", placed("routeClimb"))
        }
    }

    @Test fun withTheFieldsOpenAtLargeFontsTheFactsStayAndBegleitenScrollsWithThem() {
        show(editing = true)
        fontScale.floatValue = 2f
        room.intValue = 150
        compose.waitForIdle()
        assertNotNull(placed("routeDistance"))
        assertNotNull(placed("routeArrival"))
        compose.onNodeWithTag("startNavigation").performScrollTo().assertIsDisplayed()
    }

    @Test fun aFactThatOpensALineGoesWithoutItsDot() {
        val facts = listOf(Fact("8,0 km", "a"), Fact("an 08:20", "b"), Fact("ohne Verkehrslage", "c"))
        fun shown(width: Int) = factLines(facts) { it.length <= width }.map { line -> line.joinToString("") { it.text } }
        assertEquals(listOf("8,0 km ·\u00A0an 08:20 ·\u00A0ohne Verkehrslage"), shown(60))
        assertEquals(listOf("8,0 km ·\u00A0an 08:20", "ohne Verkehrslage"), shown(20))
        assertEquals(listOf("8,0 km", "an 08:20", "ohne Verkehrslage"), shown(10))
    }

    @Test fun atLargeFontsBegleitenScrollsWithTheRouteSoTheFactsStandWhole() {
        show()
        fontScale.floatValue = 2f
        room.intValue = 150
        compose.waitForIdle()
        // Bounds clipped to what the panel shows: the tag lies on the scrolling content, whose own bounds run below the button.
        val panel = compose.onNodeWithTag("routePanel").fetchSemanticsNode().boundsInRoot
        val fade = with(compose.density) { MORE_BELOW.toPx() }
        for (tag in listOf("routeDistance", "routeArrival")) {
            val line = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
            assertTrue("$tag stands whole above the fade: $line in $panel", line.height > 0 && line.bottom <= panel.bottom - fade)
        }
        compose.onNodeWithTag("routeClimb").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("startNavigation").performScrollTo().assertIsDisplayed()
    }
}
