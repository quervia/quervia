package de.quervia.app

import android.content.Context
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.MapPoint
import de.quervia.app.data.Place
import de.quervia.app.data.PlanningService
import de.quervia.app.data.PreferencesDestinationStore
import de.quervia.app.data.SavedDestinations
import de.quervia.app.planner.Endpoint
import java.util.Collections
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Real on-device store; each launch builds a new ViewModel that reads it again, like after a restart. */
@RunWith(AndroidJUnit4::class)
class SavedDestinationsFlowTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Before fun withoutLocation() {
        ApplicationProvider.getApplicationContext<OpenMapsApplication>().testLocation = NoLocation
    }

    @After fun locationBack() {
        ApplicationProvider.getApplicationContext<OpenMapsApplication>().testLocation = null
    }

    private val application = ApplicationProvider.getApplicationContext<OpenMapsApplication>()
    private val bonn = Place("Bonn UN Campus", "Gronau, Bonn", "Haltestelle", MapPoint(50.7200, 7.1150))
    private val zoo = Place("Köln Zoo/Flora", "Riehl, Köln", "Haltestelle", MapPoint(50.9580, 6.9730))
    private val routes = Collections.synchronizedList(mutableListOf<Pair<MapPoint, MapPoint>>())

    private fun clearStore() = application.getSharedPreferences("destinations", Context.MODE_PRIVATE).edit().clear().commit()

    @Before fun setUp() {
        clearStore()
        application.testService = object : PlanningService {
            override val mapStyle = """{"version":8,"sources":{},"layers":[{"id":"background","type":"background","paint":{"background-color":"#e4ebdb"}}]}"""
            override suspend fun search(query: String) = listOf(if (query.startsWith("Bonn")) bonn else zoo)
            override suspend fun bicycleRoute(start: MapPoint, destination: MapPoint): BicycleRoute {
                routes += start to destination
                return BicycleRoute(listOf(start, destination), 27_000.0, 5_600.0)
            }
        }
    }

    @After fun reset() {
        application.testService = null
        clearStore()
    }

    private fun launch(): ActivityScenario<MainActivity> = ActivityScenario.launch(MainActivity::class.java).also {
        compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription("Karte bereit").fetchSemanticsNodes().isNotEmpty() }
    }

    private fun choose(field: String, query: String) {
        compose.onNodeWithTag(field).performTextInput(query)
        compose.onNodeWithTag(field).performImeAction()
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("searchResult").fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodesWithTag("searchResult")[0].performClick()
        // A destination hit opens the place view first.
    }

    private fun planBonnToZoo() {
        choose("destinationField", "Köln Zoo")
        choose("startField", "Bonn UN Campus")
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("routeDuration").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun savedFavouriteSurvivesARestartAndPlansANewRoute() {
        var scenario = launch()
        try {
            planBonnToZoo()
            compose.onNodeWithTag("toggleFavorite").assertContentDescriptionContains("Ziel merken", substring = true).performClick()
            compose.onNodeWithTag("toggleFavorite").assertContentDescriptionContains("Favorit entfernen", substring = true)
        } finally {
            scenario.close()
        }

        scenario = launch()
        try {
            compose.onNodeWithTag("destinationField").assert(!hasText("Köln Zoo", substring = true))
            compose.onNodeWithTag("startField").assertDoesNotExist()
            // The field opens the search with the saved destinations; kind and place survive the restart.
            compose.onNodeWithTag("destinationField").performClick()
            compose.onNodeWithText("Nur auf diesem Gerät gespeichert.").assertIsDisplayed()
            compose.onNodeWithTag("recentDestination").assertTextContains("Köln Zoo/Flora").assertTextContains("Haltestelle · Riehl, Köln")
            compose.onNodeWithTag("favorite").assertTextContains("Köln Zoo/Flora").performClick()
            compose.onNodeWithTag("savedList").assertDoesNotExist()
            choose("startField", "Bonn UN Campus")
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("routeDuration").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("routeTitle", useUnmergedTree = true).assertTextEquals("Köln Zoo/Flora")
            compose.onNodeWithTag("toggleFavorite").assertContentDescriptionContains("Favorit entfernen", substring = true)
            assertEquals(listOf(bonn.point to zoo.point, bonn.point to zoo.point), routes.toList())
        } finally {
            scenario.close()
        }
    }

    @Test fun aStationStaysAStationAfterARestartAndAMapPointStaysAPoint() {
        clearStore()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val station = Endpoint(MapPoint(50.7320436, 7.0967647), "Bonn Hauptbahnhof", station = true)
        val point = Endpoint(MapPoint(50.94, 6.96), null)
        PreferencesDestinationStore(context).save(SavedDestinations(favorites = listOf(station), recents = listOf(point, station)))
        assertEquals(SavedDestinations(listOf(station), listOf(point, station)), PreferencesDestinationStore(context).load())
    }

    @Test fun deletedFavouritesAndRecentsStayDeletedAfterARestart() {
        var scenario = launch()
        try {
            planBonnToZoo()
            compose.onNodeWithTag("toggleFavorite").performClick()
            // The saved destinations come with the fields, opened from the header.
            compose.onNodeWithTag("routeHeader").performClick()
            compose.onNodeWithTag("destinationField").performClick()
            compose.onNodeWithTag("favorite").assertIsDisplayed()
            compose.onNodeWithTag("removeFavorite").performClick()
            compose.onNodeWithTag("noFavorites").assertIsDisplayed()
            compose.onNodeWithTag("clearRecents").performClick()
            compose.onNodeWithTag("noRecents").assertIsDisplayed()
            compose.onNodeWithTag("closeSearch").performClick()
            compose.onNodeWithTag("savedList").assertDoesNotExist()
            compose.onNodeWithTag("closeEditing").performClick()
            compose.onNodeWithTag("toggleFavorite").assertContentDescriptionContains("Ziel merken", substring = true)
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
            compose.onNodeWithTag("useLocation").assertIsDisplayed()
            compose.onNodeWithTag("noFavorites").assertIsDisplayed()
            compose.onNodeWithTag("favorite").assertDoesNotExist()
            compose.onNodeWithTag("recentDestination").assertTextContains("Köln Zoo/Flora")
            compose.onNodeWithTag("closeSearch").performClick()
            compose.onNodeWithTag("savedList").assertDoesNotExist()
        } finally {
            scenario.close()
        }
    }
}
