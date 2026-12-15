package de.quervia.app

import android.content.Context
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso.closeSoftKeyboard
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.MapPoint
import de.quervia.app.data.Place
import de.quervia.app.data.PlanningService
import de.quervia.app.data.PreferencesDestinationStore
import de.quervia.app.data.SavedDestinations
import de.quervia.app.planner.Endpoint
import de.quervia.app.planner.PointSelection
import de.quervia.app.planner.fieldLabel
import java.util.Collections
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Real on-device store; each launch builds a new ViewModel that reads it again, like after a restart. */
@RunWith(AndroidJUnit4::class)
class SavedDestinationsFlowTest {
    @get:Rule val compose = createEmptyComposeRule()

    @get:Rule val layout = LayoutGuard()

    @get:Rule val withoutLocation = WithoutLocation()

    private val application = ApplicationProvider.getApplicationContext<QuerviaApplication>()
    private val bonn = Place("Bonn UN Campus", "Gronau, Bonn", "Haltestelle", MapPoint(50.7200, 7.1150))
    private val zoo = Place("Köln Zoo/Flora", "Riehl, Köln", "Haltestelle", MapPoint(50.9580, 6.9730))
    private val routes = Collections.synchronizedList(mutableListOf<Pair<MapPoint, MapPoint>>())

    @Before fun setUp() {
        application.clearSavedDestinations()
        application.testService = object : PlanningService {
            override val mapStyle = PLAIN_MAP_STYLE
            override suspend fun search(query: String) = listOf(if (query.startsWith("Bonn")) bonn else zoo)
            override suspend fun bicycleRoute(start: MapPoint, destination: MapPoint): BicycleRoute {
                routes += start to destination
                return BicycleRoute(listOf(start, destination), 27_000.0, 5_600.0)
            }
        }
    }

    @After fun reset() {
        application.testService = null
        application.clearSavedDestinations()
    }

    /** A second launch in a test follows a close; the display may still be turning back then, which stalls a window launched into it. */
    private fun launch(): ActivityScenario<MainActivity> {
        awaitSettledConfiguration()
        return ActivityScenario.launch(MainActivity::class.java).also {
            compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription("Karte bereit").fetchSemanticsNodes().isNotEmpty() }
        }
    }

    private fun choose(field: String, query: String) = compose.searchAndPick(field, query)

    private fun planBonnToZoo() {
        choose("destinationField", "Köln Zoo")
        choose("startField", "Bonn UN Campus")
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("routeDuration").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun savedFavouriteSurvivesARestartAndPlansANewRoute() {
        var scenario = launch()
        try {
            planBonnToZoo()
            compose.assertFavoriteSays("Ziel merken")
            compose.headerEntry("toggleFavorite").performClick()
            compose.assertFavoriteSays("Favorit entfernen")
        } finally {
            scenario.close()
        }

        scenario = launch()
        try {
            compose.onNodeWithTag("destinationField").assert(!hasText("Köln Zoo", substring = true))
            compose.onNodeWithTag("startField").assertDoesNotExist()
            // The field opens the search with the saved destinations; kind and place survive the restart.
            compose.onNodeWithTag("destinationField").performClick()
            compose.awaitKeyboard(scenario)
            compose.onNodeWithText("Nur auf diesem Gerät gespeichert.").scrolledToWhere(scenario.across()).assertIsDisplayed()
            compose.onNodeWithTag("recentDestination").assertTextContains("Köln Zoo/Flora").assertTextContains("Haltestelle · Riehl, Köln")
            compose.onNodeWithTag("favorite").assertTextContains("Köln Zoo/Flora").scrolledToWhere(scenario.across()).performClick()
            compose.onNodeWithTag("savedList").assertDoesNotExist()
            choose("startField", "Bonn UN Campus")
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("routeDuration").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("routeTitle", useUnmergedTree = true).assertTextEquals("Köln Zoo/Flora")
            compose.assertFavoriteSays("Favorit entfernen")
            assertEquals(listOf(bonn.point to zoo.point, bonn.point to zoo.point), routes.toList())
        } finally {
            scenario.close()
        }
    }

    @Test fun aStationStaysAStationAfterARestartAndAMapPointStaysAPoint() {
        application.clearSavedDestinations()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val station = Endpoint(MapPoint(50.7320436, 7.0967647), "Bonn Hauptbahnhof", station = true)
        val point = Endpoint(MapPoint(50.94, 6.96), null)
        PreferencesDestinationStore(context).save(SavedDestinations(favorites = listOf(station), recents = listOf(point, station)))
        assertEquals(SavedDestinations(listOf(station), listOf(point, station)), PreferencesDestinationStore(context).load())
    }

    /**
     * Above the keyboard the field typed in stands whole between status bar and keyboard, and a whole row of the list can be
     * scrolled into view; the fields that gave way for it come back with their labels once the keyboard closes.
     */
    @Test fun theFieldTypedInAndARowOfTheListStandAboveTheKeyboard() {
        val scenario = launch()
        try {
            planBonnToZoo()
            compose.headerEntry("toggleFavorite").performClick()
            compose.onNodeWithTag("routeHeader").performClick()
            compose.onNodeWithTag("startField").performClick()
            compose.awaitKeyboard(scenario)
            val statusBar = scenario.statusBarHeight()
            val keyboard = scenario.keyboardTop().takeIf { it > 0 } ?: scenario.windowHeight()
            for (field in listOf("startField", "destinationField")) {
                val bounds = compose.onAllNodesWithTag(field).fetchSemanticsNodes().firstOrNull()?.boundsInRoot ?: continue
                assertTrue(
                    "$field $bounds not whole between status bar $statusBar and keyboard $keyboard",
                    bounds.top >= statusBar - 1 && bounds.bottom <= keyboard + 1
                )
            }
            compose.onNodeWithTag("startField").assertIsDisplayed()
            compose.onNodeWithTag("favorite").performScrollTo().assertIsDisplayed()
            val list = compose.onNodeWithTag("searchList").fetchSemanticsNode().boundsInRoot
            val row = compose.onNodeWithTag("favorite").fetchSemanticsNode().boundsInRoot
            assertTrue(
                "row $row not whole in list $list above keyboard $keyboard",
                row.top >= list.top - 1 && row.bottom <= minOf(list.bottom, keyboard.toFloat()) + 1
            )

            closeSoftKeyboard()
            compose.waitUntil(5_000) { scenario.keyboardTop() == 0 }
            for ((field, label) in listOf(
                "startField" to fieldLabel(PointSelection.START, active = true, pill = false, empty = false),
                "destinationField" to fieldLabel(PointSelection.DESTINATION, active = false, pill = false, empty = false)
            )) {
                compose.onNodeWithTag(field).assertIsDisplayed()
                compose.onNode(hasText(label) and hasAnyAncestor(hasTestTag(field)), useUnmergedTree = true).assertIsDisplayed()
            }
        } finally {
            scenario.close()
        }
    }

    @Test fun deletedFavouritesAndRecentsStayDeletedAfterARestart() {
        var scenario = launch()
        try {
            planBonnToZoo()
            compose.headerEntry("toggleFavorite").performClick()
            // The saved destinations come with the fields, opened from the header.
            compose.onNodeWithTag("routeHeader").performClick()
            compose.onNodeWithTag("destinationField").performClick()
            compose.awaitKeyboard(scenario)
            compose.onNodeWithTag("favorite").scrolledToWhere(scenario.across()).assertIsDisplayed()
            compose.onNodeWithTag("removeFavorite").performClick()
            compose.onNodeWithTag("noFavorites").scrolledToWhere(scenario.across()).assertIsDisplayed()
            compose.onNodeWithTag("clearRecents").scrolledToWhere(scenario.across()).performClick()
            compose.onNodeWithTag("noRecents").scrolledToWhere(scenario.across()).assertIsDisplayed()
            compose.onNodeWithTag("closeSearch").performClick()
            compose.onNodeWithTag("savedList").assertDoesNotExist()
            compose.onNodeWithTag("closeEditing").performClick()
            compose.assertFavoriteSays("Ziel merken")
        } finally {
            scenario.close()
        }

        scenario = launch()
        try {
            // Nothing saved: the start screen has no row of saved destinations; a new destination comes back as the only recent one.
            compose.onNodeWithTag("savedRow").assertDoesNotExist()
            compose.onNodeWithTag("quickDestination").assertDoesNotExist()
            choose("destinationField", "Köln Zoo")
            // The search for the start offers the own position first, then the saved destinations.
            compose.onNodeWithTag("startField").performClick()
            compose.awaitKeyboard(scenario)
            compose.onNodeWithTag("useLocation").assertIsDisplayed()
            compose.onNodeWithTag("noFavorites").scrolledToWhere(scenario.across()).assertIsDisplayed()
            compose.onNodeWithTag("favorite").assertDoesNotExist()
            compose.onNodeWithTag("recentDestination").assertTextContains("Köln Zoo/Flora")
            compose.onNodeWithTag("closeSearch").performClick()
            compose.onNodeWithTag("savedList").assertDoesNotExist()
        } finally {
            scenario.close()
        }
    }
}
