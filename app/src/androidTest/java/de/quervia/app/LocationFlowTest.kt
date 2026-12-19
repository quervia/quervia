package de.quervia.app

import android.content.res.Configuration
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.LocationAccess
import de.quervia.app.data.LocationOutcome
import de.quervia.app.data.LocationSource
import de.quervia.app.data.MapPoint
import de.quervia.app.data.Place
import de.quervia.app.data.PlanningService
import java.util.Collections
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Location states and the permission answer are simulated deterministically; no personal positions are used. What the dialog asks
 * for and what follows its answer (refused, location off, granted before) is PlannerViewModelTest's; here the screen's
 * way from the chip through the dialog to the route.
 */
@RunWith(AndroidJUnit4::class)
class LocationFlowTest {
    @get:Rule val compose = createEmptyComposeRule()

    @get:Rule val layout = LayoutGuard()

    private val application = ApplicationProvider.getApplicationContext<QuerviaApplication>()

    // Public point in front of Köln Hauptbahnhof.
    private val cologneStation = MapPoint(50.9430, 6.9585)
    private val bonnStation = Place("Bonn Hauptbahnhof", "Zentrum, Bonn", "Bahnhof", MapPoint(50.7319, 7.0973))
    private val amHof = Place("Am Hof 1", "Altstadt-Nord, Köln", "Adresse", MapPoint(50.9394, 6.9583))
    private val routes = Collections.synchronizedList(mutableListOf<Pair<MapPoint, MapPoint>>())

    private class SimulatedLocation(var access: LocationAccess, val outcome: LocationOutcome) : LocationSource {
        @Volatile var fixes = 0
        override fun access() = access
        override suspend fun currentFix(): LocationOutcome {
            fixes++
            return if (access == LocationAccess.NONE) LocationOutcome.Denied else outcome
        }
    }

    private fun deterministicPlanning() {
        application.testService = object : PlanningService {
            override val mapStyle = PLAIN_MAP_STYLE
            override suspend fun search(query: String) = if (query.startsWith("Am Hof")) listOf(amHof) else listOf(bonnStation)
            override suspend fun bicycleRoute(start: MapPoint, destination: MapPoint): BicycleRoute {
                routes += start to destination
                return BicycleRoute(listOf(start, destination), 27_400.0, 5_700.0)
            }
        }
    }

    private fun simulate(location: SimulatedLocation, answer: LocationAccess): MutableList<LocationAccess> {
        val prompts = Collections.synchronizedList(mutableListOf<LocationAccess>())
        application.testLocation = location
        application.testPermissionDialog = {
            prompts += answer
            location.access = answer
        }
        return prompts
    }

    @After fun reset() {
        application.testService = null
        application.testLocation = null
        application.testPermissionDialog = null
    }

    private fun chooseDestination() {
        compose.onNodeWithTag("destinationField").performTextInput("Bonn Hauptbahnhof")
        compose.onNodeWithTag("destinationField").performImeAction()
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("searchResult").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Bahnhof · Zentrum, Bonn").performClick()
    }

    private fun waitForMap() = compose.waitUntil(15_000) {
        compose.onAllNodesWithContentDescription("Karte bereit").fetchSemanticsNodes().isNotEmpty()
    }

    @Test fun grantedApproximateLocationStartsTheRouteAndCanBeReplaced() {
        deterministicPlanning()
        val location = SimulatedLocation(LocationAccess.NONE, LocationOutcome.Fix(cologneStation, 1_200f, approximate = true))
        val prompts = simulate(location, LocationAccess.APPROXIMATE)
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            waitForMap()
            // Merely starting the app neither asks for permission nor reads a position.
            assertEquals(0, prompts.size)
            assertEquals(0, location.fixes)
            chooseDestination()
            compose.onNodeWithTag("useLocation").performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("routeDuration").fetchSemanticsNodes().isNotEmpty() }
            assertEquals(listOf(LocationAccess.APPROXIMATE), prompts.toList())
            compose.assertStartSaidWhole("von Ungefährer Standort · Genauigkeit ca. 1,2\u00A0km")
            compose.onNodeWithTag("routeTitle", useUnmergedTree = true).assertTextContains("Bonn Hauptbahnhof")
            assertEquals(listOf(cologneStation to bonnStation.point), routes.toList())
            val read = location.fixes

            // Replace the location start manually; no further position is read for it. The header opens the fields.
            compose.onNodeWithTag("routeHeader").performClick()
            // The route stays below the fields, and the own position is not offered again as the start it already is.
            compose.onNodeWithTag("startField").assertIsDisplayed()
            compose.onNodeWithTag("routeDuration").assertIsDisplayed()
            compose.onNodeWithTag("selectionHint").assertDoesNotExist()
            compose.onNodeWithTag("useLocation").assertDoesNotExist()
            compose.onNodeWithTag("startField").performTextClearance()
            compose.onNodeWithTag("startField").performTextInput("Am Hof 1")
            compose.onNodeWithTag("startFieldSearch").performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("searchResult").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Adresse · Altstadt-Nord, Köln").performClick()
            compose.waitUntil(5_000) { routes.size == 2 }
            assertEquals(amHof.point to bonnStation.point, routes.last())
            compose.onNodeWithTag("routeFrom", useUnmergedTree = true).assertTextEquals("von Am Hof 1")
            assertEquals(read, location.fixes)
        } finally {
            scenario.close()
        }
    }

    @Test fun simulatedLocationStartPlansARealRegionalRoute() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("realBackend") == "true")
        val location = SimulatedLocation(LocationAccess.PRECISE, LocationOutcome.Fix(cologneStation, 15f, approximate = false))
        simulate(location, LocationAccess.PRECISE)
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            waitForMap()
            compose.onNodeWithTag("destinationField").performTextInput("Bonn Hauptbahnhof")
            compose.onNodeWithTag("destinationField").performImeAction()
            compose.waitUntil(20_000) { compose.onAllNodesWithTag("searchResult").fetchSemanticsNodes().isNotEmpty() }
            compose.onAllNodesWithTag("searchResult")[0].performClick()
            compose.waitUntil(60_000) { compose.onAllNodesWithTag("routeDuration").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("routeFrom", useUnmergedTree = true).assertTextEquals("von Mein Standort · Genauigkeit ca. 20\u00A0m")
            compose.onNodeWithTag("routeDistance").assertTextContains(" km", substring = true)
        } finally {
            scenario.close()
        }
    }
}

/**
 * The start line below the destination: [full], or where the line is too short for the own position's accuracy, the start
 * without it; TalkBack hears [full] either way. Upright at the usual font the line holds it whole.
 */
internal fun ComposeTestRule.assertStartSaidWhole(full: String) {
    val node = onNodeWithTag("routeFrom", useUnmergedTree = true).assertIsDisplayed().fetchSemanticsNode().config
    val shown = node[SemanticsProperties.Text].joinToString { it.text }
    val said = node.getOrNull(SemanticsProperties.ContentDescription)?.single() ?: shown
    assertEquals(full, said)
    assertTrue(
        "„$shown“ is neither the start nor the start without its accuracy",
        shown == full || shown == full.substringBefore(" · Genauigkeit ca.")
    )
    val shape = InstrumentationRegistry.getInstrumentation().targetContext.resources.configuration
    if (shape.orientation == Configuration.ORIENTATION_PORTRAIT && shape.fontScale <= 1f) {
        assertEquals("upright at the usual font the accuracy stands", full, shown)
    }
}
