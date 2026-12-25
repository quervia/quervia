package de.quervia.app

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.toSize
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.MapPoint
import de.quervia.app.data.Place
import de.quervia.app.data.PlanningService
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * What a tap on "Hinweise" brings into view across, where the panel below the open fields is low, in the app itself with an empty
 * box in the map's place: by bus and train with a destination and no start yet.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = JvmApplication::class, qualifiers = PHONE_ACROSS)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
internal class RouteNotesLayoutTest {
    @get:Rule val compose = emptyComposeRule()

    @get:Rule val layout = LayoutGuard()

    @get:Rule val withoutLocation = WithoutLocation()

    private val application = ApplicationProvider.getApplicationContext<QuerviaApplication>()

    @Before fun answerSearch() {
        holdPhone(across = true)
        application.clearSavedDestinations()
        application.testService = object : PlanningService {
            override val mapStyle = PLAIN_MAP_STYLE
            override suspend fun search(query: String) =
                listOf(Place("Köln Zoo/Flora", "Riehl, Köln", "Haltestelle", MapPoint(50.9580, 6.9730)))
            override suspend fun bicycleRoute(start: MapPoint, destination: MapPoint) =
                BicycleRoute(listOf(start, destination), 27_000.0, 5_600.0)
        }
    }

    @After fun reset() {
        application.testService = null
    }

    @Test fun atNormalFontHinweiseStaysAndTheFirstNoteStandsWholeBelowIt() = withNotesOpened("1.0") {
        assertWholeInPanel("routeNotes")
        assertWholeInPanel("scheduleNotice")
    }

    @Test fun atALargeFontTheFirstNoteStandsWhole() = withNotesOpened("1.3") { assertWholeInPanel("scheduleNotice") }

    /** The panel is hardly higher than the note's three lines: they need the room the blank above them would take. */
    @Test fun atTwiceTheFontTheFirstNoteStandsWhole() = withNotesOpened("2.0") { assertWholeInPanel("scheduleNotice") }

    private fun withNotesOpened(font: String, check: () -> Unit) {
        setFontScale(font)
        ActivityScenario.launch(MainActivity::class.java).use {
            compose.awaitMap()
            compose.searchAndPick("destinationField", "Köln Zoo")
            compose.onNodeWithTag("modeTransit").performClick()
            compose.onNodeWithTag("routeNotes").performScrollTo().performClick()
            compose.waitForIdle()
            check()
        }
    }

    private fun assertWholeInPanel(tag: String) {
        val panel = bounds("routePanel")
        val at = bounds(tag)
        assertTrue("$tag $at whole in the panel $panel", at.top >= panel.top && at.bottom <= panel.bottom)
    }

    /** Unclipped, so a node that scrolls out of the panel keeps its whole height. */
    private fun bounds(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().run { Rect(positionInRoot, size.toSize()) }
}
