package de.quervia.app

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.text.AnnotatedString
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

@RunWith(AndroidJUnit4::class)
class SavedDestinationsFlowTest {
    @get:Rule val compose = emptyComposeRule()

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
     * Taps [tag] in the open search with [tapWhereItStands]: the keyboard comes and goes there, and a `performClick` caught by it can
     * arrive as a drag of the list, which leaves everything as it was. The tap has to bring up [shown] or take [gone] away.
     */
    private fun tapInSearch(tag: String, shown: String? = null, gone: String? = null) {
        require(shown != null || gone != null) { "$tag: nothing to tell a taken tap by" }
        compose.tapWhereItStands(compose.onNodeWithTag(tag), tag) {
            (shown == null || compose.onAllNodesWithTag(shown).fetchSemanticsNodes().isNotEmpty()) &&
                (gone == null || compose.onAllNodesWithTag(gone).fetchSemanticsNodes().isEmpty())
        }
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
            // The field opens the search with the saved destinations; kind and place survive the restart. The favourite is also the
            // recent destination and stands once, under "Favoriten".
            compose.onNodeWithTag("destinationField").performClick()
            compose.awaitKeyboard(scenario)
            compose.onNodeWithText("Nur auf diesem Gerät gespeichert.").scrolledToWhere(scenario.across()).assertIsDisplayed()
            compose.onNodeWithTag("recentDestination").assertDoesNotExist()
            compose.onNodeWithTag("favorite").assertTextContains("Köln Zoo/Flora").assertTextContains("Haltestelle · Riehl, Köln")
                .scrolledToWhere(scenario.across())
            tapInSearch("favorite", gone = "savedList")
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
            val list = inOneTurn { compose.onNodeWithTag("searchList").fetchSemanticsNode().boundsInRoot }
            val row = inOneTurn { compose.onNodeWithTag("favorite").fetchSemanticsNode().boundsInRoot }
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
            tapInSearch("removeFavorite", shown = "removedFavorite")
            // The × leaves a row in its place to take it back; "Rückgängig" makes it a favourite again.
            compose.onNodeWithTag("favorite").assertDoesNotExist()
            compose.onNodeWithTag("noFavorites").assertDoesNotExist()
            scenario.recreate()
            compose.waitUntil(10_000) { compose.onAllNodesWithTag("removedFavorite").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("removedFavorite").scrolledToWhere(scenario.across()).assertIsDisplayed()
            compose.onNode(hasText("entfernt", substring = true) and hasAnyAncestor(hasTestTag("removedFavorite"))).assertIsDisplayed()
            compose.onNodeWithTag("undoRemoveFavorite").assertTextEquals("Rückgängig")
            tapInSearch("undoRemoveFavorite", gone = "removedFavorite")
            compose.onNodeWithTag("removedFavorite").assertDoesNotExist()
            compose.onNodeWithTag("favorite").scrolledToWhere(scenario.across()).assertIsDisplayed()
            tapInSearch("removeFavorite", shown = "removedFavorite")
            compose.onNodeWithTag("removedFavorite").scrolledToWhere(scenario.across()).assertIsDisplayed()
            compose.onNodeWithTag("clearRecents").scrolledToWhere(scenario.across())
            tapInSearch("clearRecents", shown = "noRecents")
            compose.onNodeWithTag("noRecents").scrolledToWhere(scenario.across()).assertIsDisplayed()
            // Clearing the recents leaves the favourite's undo in place.
            compose.onNodeWithTag("removedFavorite").scrolledToWhere(scenario.across()).assertIsDisplayed()
            tapInSearch("closeSearch", gone = "savedList")
            compose.onNodeWithTag("savedList").assertDoesNotExist()
            // Closed, the search no longer offers to take it back.
            compose.onNodeWithTag("destinationField").performClick()
            compose.awaitKeyboard(scenario)
            compose.onNodeWithTag("noFavorites").scrolledToWhere(scenario.across()).assertIsDisplayed()
            compose.onNodeWithTag("removedFavorite").assertDoesNotExist()
            tapInSearch("closeSearch", gone = "savedList")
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
            tapInSearch("closeSearch", gone = "savedList")
            compose.onNodeWithTag("savedList").assertDoesNotExist()
        } finally {
            scenario.close()
        }
    }

    /**
     * "×" empties the field being typed in with one tap: the hits go, the saved destinations come back and the field keeps the
     * focus for the next word. A favourite stands once in them, under "Favoriten", not again under "Zuletzt".
     */
    @Test fun theCrossEmptiesTheFieldAndAFavouriteIsListedOnce() {
        val hbf = Endpoint(MapPoint(50.7320, 7.0968), "Bonn Hbf", station = true)
        val flora = Endpoint(zoo.point, zoo.name, station = true)
        PreferencesDestinationStore(application).save(SavedDestinations(favorites = listOf(hbf), recents = listOf(hbf, flora)))
        fun titles(tag: String) =
            compose.onAllNodesWithTag(tag).fetchSemanticsNodes().map { it.config[SemanticsProperties.Text].first().text }
        val scenario = launch()
        try {
            compose.onNodeWithTag("destinationField").performClick()
            compose.onNodeWithTag("savedList").assertIsDisplayed()
            assertEquals(listOf("Bonn Hbf"), titles("favorite"))
            assertEquals(listOf("Köln Zoo/Flora"), titles("recentDestination"))
            // An empty field has nothing to clear.
            compose.onNodeWithTag("destinationFieldClear").assertDoesNotExist()

            compose.onNodeWithTag("destinationField").performTextInput("Köln Zoo")
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("searchResult").fetchSemanticsNodes().size == 1 }
            compose.onNodeWithTag("destinationFieldClear").assertIsDisplayed().assertContentDescriptionEquals("Eingabe löschen")
            tapInSearch("destinationFieldClear", gone = "searchResults")
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("searchResults").fetchSemanticsNodes().isEmpty() }
            compose.onNodeWithTag(
                "destinationField"
            ).assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("")))
                .assertIsFocused()
            compose.onNodeWithTag("savedList").assertIsDisplayed()
            compose.onNodeWithTag("destinationFieldClear").assertDoesNotExist()
            assertEquals(listOf("Bonn Hbf"), titles("favorite"))
        } finally {
            scenario.close()
        }
    }

    /**
     * Where the only recent destination is a favourite, "Zuletzt" is left out but its history can still be deleted; it stays
     * deleted when the star goes, instead of coming back under "Zuletzt".
     */
    @Test fun historyHiddenBehindAFavouriteCanStillBeDeleted() {
        val flora = Endpoint(zoo.point, zoo.name, station = true)
        val store = PreferencesDestinationStore(application)
        store.save(SavedDestinations(favorites = listOf(flora), recents = listOf(flora)))
        val scenario = launch()
        try {
            compose.onNodeWithTag("destinationField").performClick()
            compose.awaitKeyboard(scenario)
            compose.onNodeWithTag("favorite").assertTextContains("Köln Zoo/Flora")
            compose.onNodeWithTag("recentDestination").assertDoesNotExist()
            compose.onNodeWithTag("noRecents").assertDoesNotExist()
            compose.onNodeWithText("Zuletzt").assertDoesNotExist()
            compose.onNodeWithTag("clearRecents").performScrollTo().assertIsDisplayed()
            tapInSearch("clearRecents", gone = "clearRecents")
            compose.onNodeWithTag("clearRecents").assertDoesNotExist()
            compose.onNodeWithTag("removeFavorite").performScrollTo()
            tapInSearch("removeFavorite", shown = "removedFavorite")
            compose.onNodeWithTag("removedFavorite").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("Zuletzt").performScrollTo().assertIsDisplayed()
            compose.onNodeWithTag("noRecents").performScrollTo().assertIsDisplayed()
            compose.onNodeWithTag("recentDestination").assertDoesNotExist()
            // Stored too: a restart would bring nothing back.
            compose.waitUntil(5_000) { store.load() == SavedDestinations() }
        } finally {
            scenario.close()
        }
    }
}
