package de.quervia.app

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.MapPoint
import de.quervia.app.data.Place
import de.quervia.app.data.PlanningService
import de.quervia.app.data.PreferencesDestinationStore
import de.quervia.app.data.SavedDestinations
import de.quervia.app.data.endpointHint
import de.quervia.app.map.MAP_ATTRIBUTION
import de.quervia.app.planner.Endpoint
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The start screen asks only "Wohin?", fixed at the top, with the saved destinations at the thumb; start, mode and route
 * appear once a destination is chosen and go again on close.
 */
@RunWith(AndroidJUnit4::class)
class StartScreenTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Before fun withoutLocation() {
        ApplicationProvider.getApplicationContext<OpenMapsApplication>().testLocation = NoLocation
    }

    @After fun locationBack() {
        ApplicationProvider.getApplicationContext<OpenMapsApplication>().testLocation = null
    }

    private val application = ApplicationProvider.getApplicationContext<OpenMapsApplication>()
    private val zoo = Place("Köln Zoo/Flora", "Riehl, Köln", "Haltestelle", MapPoint(50.9580, 6.9730))

    @Before fun setUp() {
        application.getSharedPreferences("destinations", android.content.Context.MODE_PRIVATE).edit().clear().commit()
        application.testService = object : PlanningService {
            override val mapStyle = """{"version":8,"sources":{},"layers":[{"id":"background","type":"background","paint":{"background-color":"#e4ebdb"}}]}"""
            override suspend fun search(query: String) = listOf(zoo)
            override suspend fun bicycleRoute(start: MapPoint, destination: MapPoint) = BicycleRoute(listOf(start, destination), 3_000.0, 700.0)
        }
    }

    @After fun reset() {
        application.testService = null
    }

    private fun assertSearchOnly(saved: Boolean) {
        compose.onNodeWithTag("startSearchBar").assertIsDisplayed()
        compose.onNodeWithTag("destinationField").assertIsDisplayed()
        compose.onNodeWithTag("startField").assertDoesNotExist()
        compose.onNodeWithTag("modeSwitch").assertDoesNotExist()
        compose.onNodeWithTag("modeBicycle").assertDoesNotExist()
        compose.onNodeWithTag("useLocation").assertDoesNotExist()
        // Without saved destinations there is no row at all; the map reaches the bottom edge.
        if (saved) compose.onNodeWithTag("savedRow").assertIsDisplayed() else compose.onNodeWithTag("savedRow").assertDoesNotExist()
        compose.onNodeWithTag("searchList").assertDoesNotExist()
    }

    /**
     * A saved destination of this [kind] ("Favorit" or "Zuletzt") at the thumb: upright a field naming its kind; across a
     * row in the column under its caption.
     */
    private fun savedField(kind: String, name: String): SemanticsMatcher = if (compose.besideColumn() == null) {
        hasTestTag("quickDestination") and hasText(kind) and hasText(name)
    } else {
        hasTestTag(
            "quickDestination"
        ) and hasText(name) and hasAnyAncestor(hasTestTag(if (kind == "Favorit") "savedFavorites" else "savedRecents"))
    }

    private fun waitForMap() = compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription("Karte bereit").fetchSemanticsNodes().isNotEmpty() }

    private fun chooseZoo() {
        compose.onNodeWithTag("destinationField").performTextInput("Zoo")
        compose.onNodeWithTag("destinationField").performImeAction()
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("searchResult").fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodesWithTag("searchResult")[0].performClick()
    }

    @Test fun onlyTheSearchShowsUntilADestinationIsChosenAndClosingOrBackReturnsToIt() {
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            waitForMap()
            assertSearchOnly(saved = false)

            chooseZoo()
            compose.onNodeWithTag("destinationField").assertTextContains("Köln Zoo/Flora")
            compose.onNodeWithTag("startField").assertIsDisplayed()
            compose.onNodeWithTag("modeBicycle").assertIsSelected()
            compose.onNodeWithTag("useLocation").assertIsDisplayed()
            compose.onNodeWithTag("selectionHint").assertTextContains("Start", substring = true)
            // Tapping the chosen destination selects its text, so typing replaces it instead of appending.
            compose.onNodeWithTag("destinationField").performClick()
            compose.onNodeWithTag("searchList").assertIsDisplayed()
            compose.onNodeWithTag("destinationField").performTextInput("Zo")
            compose.onNodeWithTag("destinationField").assert(hasText("Zo")).assert(!hasText("Flora", substring = true))
            compose.onNodeWithTag("closeSearch").performClick()
            compose.onNodeWithTag("searchList").assertDoesNotExist()

            compose.onNodeWithTag("closeRoute").performClick()
            // The chosen destination is now a recent one at the thumb; a tap plans to it again.
            assertSearchOnly(saved = true)
            compose.onNode(savedField("Zuletzt", "Köln Zoo/Flora")).performClick()
            compose.onNodeWithTag("destinationField").assertTextContains("Köln Zoo/Flora")
            compose.onNodeWithTag("startField").assertIsDisplayed()
            compose.onNodeWithTag("savedRow").assertDoesNotExist()

            Espresso.pressBack()
            assertSearchOnly(saved = true)
        } finally {
            scenario.close()
        }
    }

    /**
     * Favourites first, then the recent ones that are no favourite; each field at least 48 dp high and at most 160 dp wide, a long
     * name cut with an ellipsis. A tap plans to the destination. The whole lists are in the search, which covers the row.
     */
    @Test fun theSavedDestinationsLieAtTheThumbFavouritesFirst() {
        val long = Endpoint(MapPoint(50.9413, 6.9583), "Hohe Domkirche St. Petrus, Domkloster, Altstadt-Nord, Köln am Rhein")
        val home = Endpoint(MapPoint(50.9300, 6.9400), "Zuhause")
        val zooStop = Endpoint(zoo.point, zoo.name, station = true)
        val bonn = Endpoint(MapPoint(50.7320, 7.0968), "Bonn Hbf", station = true)
        PreferencesDestinationStore(
            application
        ).save(SavedDestinations(favorites = listOf(home, long), recents = listOf(zooStop, home, bonn)))
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            waitForMap()
            assertSearchOnly(saved = true)
            val fields = compose.onAllNodesWithTag("quickDestination").fetchSemanticsNodes()
            fun texts(node: androidx.compose.ui.semantics.SemanticsNode) = node.config[androidx.compose.ui.semantics.SemanticsProperties.Text].map { it.text }
            val density = compose.onRoot().fetchSemanticsNode().layoutInfo.density.density
            val row = compose.onNodeWithTag("savedRow").fetchSemanticsNode().boundsInWindow
            if (compose.besideColumn() == null) {
                assertEquals(
                    listOf(
                        listOf("Favorit", "Zuhause"),
                        listOf("Favorit", long.label),
                        listOf("Zuletzt", "Köln Zoo/Flora"),
                        listOf("Zuletzt", "Bonn Hbf")
                    ),
                    fields.map(::texts)
                )
                // The row runs on to the right. Measured unclipped: boundsInWindow is cut to the visible part of the row.
                assertEquals(fields.sortedBy { it.positionInWindow.x }, fields)
                for (field in fields) {
                    assertTrue("${texts(field)} ist niedriger als 48 dp", field.size.height >= 48 * density - 1)
                    assertTrue("${texts(field)} ist breiter als 160 dp", field.size.width <= 160 * density + 1)
                }
                // The map and its controls end above the row.
                assertTrue(compose.onNodeWithTag("map").fetchSemanticsNode().boundsInWindow.bottom <= row.top + 1)
                assertTrue(compose.onNodeWithTag("centerOnPosition").fetchSemanticsNode().boundsInWindow.bottom <= row.top)
                assertTrue(compose.onNodeWithText(MAP_ATTRIBUTION).fetchSemanticsNode().boundsInWindow.bottom <= row.top)
            } else {
                // Across the saved destinations stand as rows in the column below the search, under "Favoriten" and
                // "Zuletzt", top to bottom; the map with its controls stands beside them.
                for ((kind, name) in listOf(
                    "Favorit" to "Zuhause",
                    "Favorit" to long.label!!,
                    "Zuletzt" to "Köln Zoo/Flora",
                    "Zuletzt" to "Bonn Hbf"
                )) {
                    compose.onNode(savedField(kind, name)).performScrollTo().assertIsDisplayed()
                }
                assertEquals(
                    listOf("Zuhause", long.label, "Köln Zoo/Flora", "Bonn Hbf"),
                    fields.sortedBy {
                        it.positionInWindow.y
                    }.map { texts(it).first() }
                )
                for (field in fields) assertTrue("${texts(field)} ist niedriger als 48 dp", field.size.height >= 48 * density - 1)
                val map = compose.onNodeWithTag("map").fetchSemanticsNode().boundsInWindow
                assertTrue("Karte beginnt bei ${map.left}, Ziele enden bei ${row.right}", map.left >= row.right - 1)
                for (control in listOf(compose.onNodeWithTag("centerOnPosition"), compose.onNodeWithText(MAP_ATTRIBUTION))) {
                    assertTrue(map.contains(control.fetchSemanticsNode().boundsInWindow.center))
                }
            }

            // The search shows both whole lists in their order and hides the row; back from it shows the row again.
            compose.onNodeWithTag("destinationField").performClick()
            compose.onNodeWithTag("savedList").assertIsDisplayed()
            compose.onNodeWithTag("savedRow").assertDoesNotExist()
            assertEquals(
                listOf("Zuhause", long.label),
                compose.onAllNodesWithTag("favorite").fetchSemanticsNodes().map { texts(it).first() }
            )
            assertEquals(
                listOf(
                    "Köln Zoo/Flora",
                    "Zuhause",
                    "Bonn Hbf"
                ),
                compose.onAllNodesWithTag("recentDestination").fetchSemanticsNodes().map {
                    texts(it).first()
                }
            )
            compose.onNodeWithTag("closeSearch").performClick()
            compose.onNodeWithTag("savedList").assertDoesNotExist()
            compose.onNodeWithTag("savedRow").assertIsDisplayed()

            compose.onNode(hasTestTag("quickDestination") and hasText("Bonn Hbf")).performScrollTo().performClick()
            compose.onNodeWithTag("destinationField").assertTextContains("Bonn Hbf")
            compose.onNodeWithTag("startField").assertIsDisplayed()
            compose.onNodeWithTag("savedRow").assertDoesNotExist()
        } finally {
            scenario.close()
        }
    }

    /** Testers never see the adb-reverse address; development builds keep it. */
    @Test fun theEndpointDialogShowsTheAdbHintOnlyInDebugBuilds() {
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription("Karte bereit").fetchSemanticsNodes().isNotEmpty() }
            chooseZoo()
            compose.onNodeWithTag("routeNotes").performClick()
            compose.onNodeWithTag("endpointSettings").performScrollTo().performClick()
            compose.onNodeWithText("Eigener Dienstendpunkt").assertIsDisplayed()
            val hint = compose.onNodeWithTag("endpointHint")
            hint.assertTextEquals(endpointHint(BuildConfig.DEBUG))
            if (BuildConfig.DEBUG) {
                hint.assertTextContains("adb reverse: http://127.0.0.1:18750", substring = true)
            } else {
                hint.assert(!hasText("adb", substring = true))
            }
            compose.onNodeWithText("Abbrechen").performClick()
            compose.onNodeWithText("Eigener Dienstendpunkt").assertDoesNotExist()
        } finally {
            scenario.close()
        }
    }
}
