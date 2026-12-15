package de.quervia.app

import android.content.Context
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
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

    /**
     * Across, the list below the field shrinks while the keyboard slides in; what is scrolled into view before it stands can end up
     * below the fold again. Waits until the list ends where the keyboard begins. An emulator with a hardware keyboard shows none.
     */
    private fun awaitKeyboard(scenario: ActivityScenario<MainActivity>) {
        if (!scenario.across()) return
        try {
            compose.waitUntil(2_000) { scenario.keyboardTop() > 0 }
        } catch (_: ComposeTimeoutException) {
            return
        }
        compose.waitUntil(5_000) {
            val list = compose.onAllNodesWithTag("searchList").fetchSemanticsNodes().firstOrNull()?.boundsInRoot
            list != null && list.bottom <= scenario.keyboardTop() + 1
        }
    }

    /** Where the keyboard begins in the window, in px; 0 while none is shown. */
    private fun ActivityScenario<MainActivity>.keyboardTop(): Int {
        var top = 0
        onActivity { activity ->
            val view = activity.window.decorView
            val insets = ViewCompat.getRootWindowInsets(view)
            if (insets?.isVisible(WindowInsetsCompat.Type.ime()) == true) {
                top = view.height - insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            }
        }
        return top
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
            awaitKeyboard(scenario)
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

    @Test fun deletedFavouritesAndRecentsStayDeletedAfterARestart() {
        var scenario = launch()
        try {
            planBonnToZoo()
            compose.headerEntry("toggleFavorite").performClick()
            // The saved destinations come with the fields, opened from the header.
            compose.onNodeWithTag("routeHeader").performClick()
            compose.onNodeWithTag("destinationField").performClick()
            awaitKeyboard(scenario)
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
            awaitKeyboard(scenario)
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
