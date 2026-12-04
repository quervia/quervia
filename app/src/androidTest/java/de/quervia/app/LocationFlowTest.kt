package de.quervia.app

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Collections

/** Location states and the permission answer are simulated deterministically; no personal positions are used. */
@RunWith(AndroidJUnit4::class)
class LocationFlowTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val application = ApplicationProvider.getApplicationContext<OpenMapsApplication>()
    // Public point in front of Köln Hauptbahnhof.
    private val cologneStation = MapPoint(50.9430, 6.9585)
    private val bonnStation = Place("Bonn Hauptbahnhof", "Zentrum, Bonn", "Bahnhof", MapPoint(50.7319, 7.0973))
    private val amHof = Place("Am Hof 1", "Altstadt-Nord, Köln", "Adresse", MapPoint(50.9394, 6.9583))
    private val routes = Collections.synchronizedList(mutableListOf<Pair<MapPoint, MapPoint>>())

    private class SimulatedLocation(var access: LocationAccess, val outcome: LocationOutcome) : LocationSource {
        @Volatile var fixes = 0
        override fun access() = access
        override suspend fun currentFix(): LocationOutcome { fixes++; return if (access == LocationAccess.NONE) LocationOutcome.Denied else outcome }
    }

    private fun deterministicPlanning() {
        application.testService = object : PlanningService {
            override val mapStyle = """{"version":8,"sources":{},"layers":[{"id":"background","type":"background","paint":{"background-color":"#e4ebdb"}}]}"""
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
        application.testPermissionAnswer = { prompts += answer; location.access = answer; answer }
        return prompts
    }

    @After fun reset() {
        application.testService = null
        application.testLocation = null
        application.testPermissionAnswer = null
    }

    private fun chooseDestination() {
        compose.onNodeWithTag("destinationField").performTextInput("Bonn Hauptbahnhof")
        compose.onNodeWithTag("destinationField").performImeAction()
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("searchResult").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Bahnhof · Zentrum, Bonn").performClick()
    }

    private fun waitForMap() =
        compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription("Karte bereit").fetchSemanticsNodes().isNotEmpty() }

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
            compose.onNodeWithTag("routeFrom", useUnmergedTree = true).assertTextEquals("von Ungefährer Standort · ± 1,2 km")
            compose.onNodeWithTag("routeTitle", useUnmergedTree = true).assertTextContains("Bonn Hauptbahnhof")
            assertEquals(listOf(cologneStation to bonnStation.point), routes.toList())
            val read = location.fixes

            // Replace the location start manually; no further position is read for it. The header opens the fields (#209).
            compose.onNodeWithTag("routeHeader").performClick()
            // The route stays below the fields, and the own position is not offered again as the start it already is (#344).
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

    @Test fun deniedPermissionOffersManualPlanning() {
        deterministicPlanning()
        val location = SimulatedLocation(LocationAccess.NONE, LocationOutcome.Fix(cologneStation, 10f, approximate = false))
        val prompts = simulate(location, LocationAccess.NONE)
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            waitForMap()
            chooseDestination()
            assertEquals(0, prompts.size)
            compose.onNodeWithTag("useLocation").performClick()
            compose.onNodeWithTag("locationNotice").assertTextContains("Standort nicht freigegeben", substring = true)
            assertEquals(listOf(LocationAccess.NONE), prompts.toList())
            assertEquals(0, location.fixes)
            compose.onNodeWithTag("useLocation").assertIsEnabled()

            compose.onNodeWithTag("startField").performTextInput("Am Hof 1")
            compose.onNodeWithTag("startFieldSearch").performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("searchResult").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Adresse · Altstadt-Nord, Köln").performClick()
            compose.onNodeWithTag("locationNotice").assertDoesNotExist()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("routeDuration").fetchSemanticsNodes().isNotEmpty() }
            assertEquals(listOf(amHof.point to bonnStation.point), routes.toList())
        } finally {
            scenario.close()
        }
    }

    @Test fun locationSwitchedOffExplainsTheManualAlternative() {
        deterministicPlanning()
        val location = SimulatedLocation(LocationAccess.PRECISE, LocationOutcome.Disabled)
        val prompts = simulate(location, LocationAccess.PRECISE)
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            waitForMap()
            // With location already granted, choosing a destination tries the own position as start by itself.
            chooseDestination()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("locationNotice").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("locationNotice").assertTextContains("ausgeschaltet", substring = true)
            // Already granted: no second permission prompt.
            assertEquals(0, prompts.size)
            compose.onNodeWithTag("dismissLocationNotice").performClick()
            compose.onNodeWithTag("locationNotice").assertDoesNotExist()
            compose.onNodeWithTag("selectionHint").assertTextContains("Start", substring = true)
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
            compose.onNodeWithTag("routeFrom", useUnmergedTree = true).assertTextEquals("von Mein Standort · ± 20 m")
            compose.onNodeWithTag("routeDistance").assertTextContains(" km", substring = true)
        } finally {
            scenario.close()
        }
    }
}
