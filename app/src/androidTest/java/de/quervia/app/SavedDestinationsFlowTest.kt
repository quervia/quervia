package de.quervia.app

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso.closeSoftKeyboard
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Real on-device store; each launch builds a new ViewModel that reads it again, like after a restart. */
private val COORDINATES = Regex("""\d+\.\d{3}, \d+\.\d{3}""")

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
                .scrolledToWhere(scenario.across()).performClick()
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
            // The × leaves a row in its place to take it back; "Rückgängig" makes it a favourite again.
            compose.onNodeWithTag("favorite").assertDoesNotExist()
            compose.onNodeWithTag("noFavorites").assertDoesNotExist()
            scenario.recreate()
            compose.waitUntil(10_000) { compose.onAllNodesWithTag("removedFavorite").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("removedFavorite").scrolledToWhere(scenario.across()).assertIsDisplayed()
            compose.onNode(hasText("entfernt", substring = true) and hasAnyAncestor(hasTestTag("removedFavorite"))).assertIsDisplayed()
            compose.onNodeWithTag("undoRemoveFavorite").assertTextEquals("Rückgängig").performClick()
            compose.onNodeWithTag("removedFavorite").assertDoesNotExist()
            compose.onNodeWithTag("favorite").scrolledToWhere(scenario.across()).assertIsDisplayed()
            compose.onNodeWithTag("removeFavorite").performClick()
            compose.onNodeWithTag("removedFavorite").scrolledToWhere(scenario.across()).assertIsDisplayed()
            compose.onNodeWithTag("clearRecents").scrolledToWhere(scenario.across()).performClick()
            compose.onNodeWithTag("noRecents").scrolledToWhere(scenario.across()).assertIsDisplayed()
            // Clearing the recents leaves the favourite's undo in place.
            compose.onNodeWithTag("removedFavorite").scrolledToWhere(scenario.across()).assertIsDisplayed()
            compose.onNodeWithTag("closeSearch").performClick()
            compose.onNodeWithTag("savedList").assertDoesNotExist()
            // Closed, the search no longer offers to take it back.
            compose.onNodeWithTag("destinationField").performClick()
            compose.awaitKeyboard(scenario)
            compose.onNodeWithTag("noFavorites").scrolledToWhere(scenario.across()).assertIsDisplayed()
            compose.onNodeWithTag("removedFavorite").assertDoesNotExist()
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
                .performClick()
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
            compose.onNodeWithTag("clearRecents").performScrollTo().assertIsDisplayed().performClick()
            compose.onNodeWithTag("clearRecents").assertDoesNotExist()
            compose.onNodeWithTag("removeFavorite").performScrollTo().performClick()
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

    /**
     * A map point has no name, so its field text is „Kartenpunkt · 50.7374, 7.0952“: in the row of saved fields and in the
     * search's lists it wraps at the joint without leaving the „·“ at a line's end.
     */
    @OnlyIn("hoch")
    @Test
    fun aSavedMapPointNeverWrapsAtItsDot() {
        val fontScale = shell("settings get system font_scale").takeIf { it.isNotEmpty() && it != "null" } ?: "1.0"
        try {
            setFontScale("1.3", ::shell)
            PreferencesDestinationStore(application).save(
                SavedDestinations(
                    favorites = listOf(Endpoint(MapPoint(50.7374, 7.0952))),
                    recents = listOf(Endpoint(MapPoint(50.9330, 6.9300)))
                )
            )
            val scenario = ActivityScenario.launch(MainActivity::class.java)
            try {
                compose.turnTo(scenario, across = false)
                compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription("Karte bereit").fetchSemanticsNodes().isNotEmpty() }
                compose.waitUntil(5_000) { compose.onAllNodesWithTag("quickDestination").fetchSemanticsNodes().size == 2 }
                assertNoDotAtBreak(scenario.activity())
                assertSavedMapPointsWhole()
                compose.onNodeWithTag("destinationField").performClick()
                compose.waitUntil(5_000) { compose.onAllNodesWithTag("favorite").fetchSemanticsNodes().isNotEmpty() }
                assertNoDotAtBreak(scenario.activity())
            } finally {
                scenario.closeUpright()
            }
        } finally {
            setFontScale(fontScale, ::shell)
        }
    }

    /**
     * At font scale 2.0 a saved map point's field says „Kartenpunkt“ unbroken and, below, either its whole coordinates or
     * nothing: no line ends in an ellipsis, no word is split.
     */
    @OnlyIn("hoch")
    @Test
    fun aSavedMapPointFieldShowsItsWordAndItsCoordinatesWholeOrNot() = withSavedFields("2.0") { assertSavedFieldLines() }

    /** Where the field has the room, the map point's coordinates stand below its word, with three decimals. */
    @OnlyIn("hoch")
    @Test
    fun aSavedMapPointFieldShowsItsCoordinatesWhereTheyFit() = withSavedFields("1.0") {
        assertSavedFieldLines()
        val shown = compose.onAllNodes(isCoordinates and hasAnyAncestor(hasTestTag("quickDestination")), useUnmergedTree = true)
            .fetchSemanticsNodes().filter { it.size.width > 0 }
        assertEquals(2, shown.size)
        assertEquals(
            listOf("50.737, 7.095", "50.933, 6.930"),
            shown.map { it.config[SemanticsProperties.Text].single().text }.sorted()
        )
    }

    /** A saved place whose one word is wider than 160 dp widens its field instead of breaking the word. */
    @OnlyIn("hoch")
    @Test
    fun aSavedFieldWidensForItsLongestWordWithinTheRow() = withSavedFields(
        "2.0",
        favourite = Endpoint(MapPoint(50.7374, 7.0952), label = "Hauptbahnhof")
    ) {
        val field = compose.onAllNodes(hasTestTag("quickDestination") and hasText("Hauptbahnhof")).fetchSemanticsNodes()
            .single()
        val word = compose.onAllNodes(hasText("Hauptbahnhof") and hasAnyAncestor(hasTestTag("quickDestination")), true)
            .fetchSemanticsNodes().single()
        assertEquals("Das Wort steht ungebrochen", 1, textLayout(word).lineCount)
        cutShort(textLayout(word))?.let { fail("Wort gekürzt: $it") }
        val screen = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext.resources.displayMetrics
        val limit = screen.widthPixels - 32 * screen.density
        assertTrue("Feld ${field.size.width} px breiter als die Zeile ($limit px)", field.size.width <= limit)
    }

    private fun withSavedFields(fontScaleToSet: String, favourite: Endpoint = Endpoint(MapPoint(50.7374, 7.0952)), check: () -> Unit) {
        val fontScale = shell("settings get system font_scale").takeIf { it.isNotEmpty() && it != "null" } ?: "1.0"
        try {
            setFontScale(fontScaleToSet, ::shell)
            PreferencesDestinationStore(application).save(
                SavedDestinations(favorites = listOf(favourite), recents = listOf(Endpoint(MapPoint(50.9330, 6.9300))))
            )
            val scenario = ActivityScenario.launch(MainActivity::class.java)
            try {
                compose.turnTo(scenario, across = false)
                compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription("Karte bereit").fetchSemanticsNodes().isNotEmpty() }
                compose.waitUntil(5_000) { compose.onAllNodesWithTag("quickDestination").fetchSemanticsNodes().size == 2 }
                check()
            } finally {
                scenario.closeUpright()
            }
        } finally {
            setFontScale(fontScale, ::shell)
        }
    }

    private val isCoordinates = SemanticsMatcher("Koordinaten") { node ->
        val texts = if (SemanticsProperties.Text in node.config) node.config[SemanticsProperties.Text] else emptyList()
        texts.any { COORDINATES.matches(it.text) }
    }

    private fun textLayout(node: SemanticsNode) = mutableListOf<TextLayoutResult>().also {
        node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(it)
    }.single()

    private fun assertSavedFieldLines() {
        val inField = hasAnyAncestor(hasTestTag("quickDestination"))
        val words = compose.onAllNodes(hasText("Kartenpunkt") and inField, useUnmergedTree = true).fetchSemanticsNodes()
        assertEquals(2, words.size)
        words.forEach { node ->
            val layout = textLayout(node)
            assertEquals("Kartenpunkt ist ein Wort, eine Zeile", 1, layout.lineCount)
            assertEquals("Kartenpunkt", layout.layoutInput.text.text)
            cutShort(layout)?.let { fail("Kartenpunkt gekürzt: $it") }
        }
        // A line that does not fit takes no room; one that stands is whole.
        compose.onAllNodes(isCoordinates and inField, useUnmergedTree = true).fetchSemanticsNodes().filter { it.size.width > 0 }
            .forEach { node ->
                val layout = textLayout(node)
                assertEquals("Koordinaten ganz in einer Zeile", 1, layout.lineCount)
                assertFalse("Koordinaten ohne „…“", layout.layoutInput.text.text.contains('…'))
                cutShort(layout)?.let { fail("Koordinaten gekürzt: $it") }
            }
    }

    private fun assertSavedMapPointsWhole() {
        val points = compose.onAllNodes(
            hasText("Kartenpunkt", substring = true) and hasAnyAncestor(hasTestTag("quickDestination")),
            useUnmergedTree = true
        ).fetchSemanticsNodes()
        assertEquals(2, points.size)
        points.forEach { node ->
            val layout = mutableListOf<TextLayoutResult>().also { node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(it) }
            cutShort(layout.single())?.let { fail("Kartenpunkt in „Gespeichert“ gekürzt: $it") }
        }
    }

    private fun ActivityScenario<MainActivity>.activity(): MainActivity {
        lateinit var found: MainActivity
        onActivity { found = it }
        return found
    }

    private fun shell(command: String) = String(
        android.os.ParcelFileDescriptor.AutoCloseInputStream(
            InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
        ).use { it.readBytes() }
    ).trim()
}
