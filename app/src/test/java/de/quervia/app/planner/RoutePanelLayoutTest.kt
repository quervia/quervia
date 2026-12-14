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
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.Climb
import de.quervia.app.data.MapPoint
import de.quervia.app.data.PlanningService
import de.quervia.app.ui.QuerviaTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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

    private fun assertFactsWhole(scale: Float, room: Int) {
        val panel = checkNotNull(placed("routePanel")) { "panel" }
        val button = checkNotNull(placed("startNavigation")) { "button" }
        val duration = checkNotNull(placed("routeDuration")) { "the duration always stays" }
        val where = "at font scale $scale in $room dp"
        assertTrue("the duration stands whole above the button $where", duration.bottom <= panel.bottom)
        assertTrue("the button stands below the panel $where", button.top >= panel.bottom)
        for (tag in listOf("routeDistance", "routeArrival", "routeClimb")) {
            val line = placed(tag) ?: continue
            assertTrue("$tag is whole or gone $where: $line in $panel", line.bottom <= panel.bottom && line.top >= panel.top)
        }
        val shown = listOf("routeDistance", "routeArrival", "routeClimb").map { placed(it) != null }
        assertTrue("distance, arrival and climb give way together $where", shown.distinct().size == 1)
    }

    @Test fun theFactsStandWholeOrGiveWayWholeAboveTheButton() {
        show()
        for (scale in listOf(1f, 1.3f, 2f)) {
            fontScale.floatValue = scale
            for (r in 140..320 step 10) {
                room.intValue = r
                compose.waitForIdle()
                assertFactsWhole(scale, r)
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

    @Test fun theLineGivesWayWhereTheButtonLeavesNoRoomForIt() {
        show()
        fontScale.floatValue = 2f
        room.intValue = 150
        compose.waitForIdle()
        assertNull(placed("routeDistance"))
        assertNotNull(placed("routeDuration"))
    }
}
