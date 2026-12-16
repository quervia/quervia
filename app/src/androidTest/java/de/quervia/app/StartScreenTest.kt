package de.quervia.app

import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.PatternMatcher
import android.os.SystemClock
import android.view.KeyEvent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onChildren
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.toSize
import androidx.core.graphics.toColorInt
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import de.quervia.app.about.IMPRINT_URL
import de.quervia.app.about.PRIVACY_URL
import de.quervia.app.about.SOURCE_URL
import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.MapPoint
import de.quervia.app.data.Place
import de.quervia.app.data.PlanningException
import de.quervia.app.data.PlanningService
import de.quervia.app.data.PreferencesDestinationStore
import de.quervia.app.data.SavedDestinations
import de.quervia.app.data.endpointHint
import de.quervia.app.guidance.LARGE_FONT
import de.quervia.app.map.MAP_ATTRIBUTION
import de.quervia.app.map.PIN_EDGE_DP
import de.quervia.app.map.PIN_HEAD_ABOVE_TIP_DP
import de.quervia.app.map.STOPS_SOURCE
import de.quervia.app.map.STOP_DISC
import de.quervia.app.map.STOP_IMAGE
import de.quervia.app.map.metersBetween
import de.quervia.app.place.STOP_RELOAD_MILLIS
import de.quervia.app.planner.Endpoint
import de.quervia.app.transit.Departure
import de.quervia.app.transit.NearStop
import de.quervia.app.transit.PlanningZone
import de.quervia.app.transit.StopDepartures
import de.quervia.app.transit.StopLine
import de.quervia.app.transit.StopRef
import java.time.LocalDateTime
import java.time.ZonedDateTime
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Point

/**
 * The start screen asks only "Wohin?", fixed at the top, with the saved destinations at the thumb; start, mode and route
 * appear once a destination is chosen and go again on close.
 */
@RunWith(AndroidJUnit4::class)
class StartScreenTest {
    @get:Rule val compose = createEmptyComposeRule()

    @get:Rule val layout = LayoutGuard()

    @get:Rule val withoutLocation = WithoutLocation()

    private val application = ApplicationProvider.getApplicationContext<QuerviaApplication>()
    private val zoo = Place("Köln Zoo/Flora", "Riehl, Köln", "Haltestelle", MapPoint(50.9580, 6.9730))

    @Before fun setUp() {
        touchModeAgain()
        application.clearSavedDestinations()
        application.testService = searchAndCycle(listOf(zoo), 3_000.0, 700.0)
    }

    @After fun reset() {
        application.testService = null
        application.testClock = null
        application.stopReloadMillis = STOP_RELOAD_MILLIS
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

    private fun texts(node: SemanticsNode) = node.config[SemanticsProperties.Text].map { it.text }

    private fun waitForMap() = compose.waitUntil(15_000) {
        compose.onAllNodesWithContentDescription("Karte bereit").fetchSemanticsNodes().isNotEmpty()
    }

    private fun chooseZoo() {
        compose.searchAndPick("destinationField", "Zoo")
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

    /**
     * At a larger font a long name takes two lines: the fields of the row still share the height of the tallest, their labels
     * one line, and the row fades out where it runs on under the edge.
     */
    @Test fun atALargerFontTheSavedFieldsShareOneHeight() {
        val fontScale = shell("settings get system font_scale").takeIf { it.isNotEmpty() && it != "null" } ?: "1.0"
        setFontScale("1.3", ::shell)
        try {
            PreferencesDestinationStore(application).save(
                SavedDestinations(
                    favorites = listOf(
                        Endpoint(MapPoint(50.7320, 7.0968), "Bonn Hauptbahnhof", station = true),
                        Endpoint(MapPoint(50.9413, 6.9583), "Kölner Dom")
                    ),
                    recents = listOf(Endpoint(MapPoint(50.9330, 6.9300), "Rathenauplatz"), Endpoint(zoo.point, zoo.name, station = true))
                )
            )
            val scenario = ActivityScenario.launch(MainActivity::class.java)
            try {
                // Fields side by side are the upright layout; across the saved destinations are rows in the column.
                compose.turnTo(scenario, across = false)
                waitForMap()
                compose.waitUntil(
                    5_000
                ) { compose.besideColumn() == null && compose.onAllNodesWithTag("quickDestination").fetchSemanticsNodes().size == 4 }
                val fields = compose.onAllNodesWithTag("quickDestination").fetchSemanticsNodes()
                val heights = fields.map { it.size.height }
                assertTrue("Felder verschieden hoch: $heights", heights.max() - heights.min() <= 1)
                val labels = compose.onAllNodes(hasText("Favorit") or hasText("Zuletzt"), useUnmergedTree = true)
                    .fetchSemanticsNodes().map { it.positionInWindow.y }
                assertTrue("Beschriftungen nicht auf einer Linie: $labels", labels.max() - labels.min() <= 1f)
                // The fade lies over the row's viewport, whose end is the screen's edge; the tagged content scrolls under it.
                val row = compose.onNodeWithTag("savedRow").fetchSemanticsNode().boundsInRoot
                val image = compose.onRoot().captureToImage().asAndroidBitmap()
                val surface = paletteOf(scenario).surface.toArgb()
                val edge = (row.top.toInt() until row.bottom.toInt().coerceAtMost(image.height))
                    .map { image.getPixel(image.width - 1, it) }.filterNot { sameColour(it, surface) }
                assertTrue("Reihe endet ohne Verlauf: ${edge.map { Integer.toHexString(it) }}", edge.isEmpty())
                val density = compose.onRoot().fetchSemanticsNode().layoutInfo.density.density
                val fade = fadeWidth(image, row, surface, density)
                assertEquals("Verlauf am Ende der Reihe in dp", 24f, fade / density, 2f)
            } finally {
                scenario.closeUpright()
            }
        } finally {
            setFontScale(fontScale, ::shell)
        }
    }

    /**
     * A map point has no name, so its field text is „Kartenpunkt · 50.7374, 7.0952“: in the row of saved fields and in the
     * search's lists it wraps at the joint without leaving the „·“ at a line's end.
     */
    @Test fun aSavedMapPointNeverWrapsAtItsDot() {
        val fontScale = shell("settings get system font_scale").takeIf { it.isNotEmpty() && it != "null" } ?: "1.0"
        setFontScale("1.3", ::shell)
        try {
            PreferencesDestinationStore(application).save(
                SavedDestinations(
                    favorites = listOf(Endpoint(MapPoint(50.7374, 7.0952))),
                    recents = listOf(Endpoint(MapPoint(50.9330, 6.9300)))
                )
            )
            val scenario = ActivityScenario.launch(MainActivity::class.java)
            try {
                compose.turnTo(scenario, across = false)
                waitForMap()
                compose.waitUntil(5_000) { compose.onAllNodesWithTag("quickDestination").fetchSemanticsNodes().size == 2 }
                assertNoDotAtBreak(scenario.activity())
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

    /**
     * The page about Quervia opens from the end of the search's saved lists and from the notes below a plan. It names the
     * version and the data sources, its rows open source code, imprint and privacy in the browser, and back returns to where it
     * was opened.
     */
    @Test fun theAboutPageNamesVersionAndSourcesAndOpensTheSourceCode() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val browser = { url: String ->
            val uri = Uri.parse(url)
            instrumentation.addMonitor(
                IntentFilter(Intent.ACTION_VIEW).apply {
                    addDataScheme(uri.scheme)
                    addDataAuthority(uri.host, null)
                    addDataPath(uri.path, PatternMatcher.PATTERN_LITERAL)
                },
                null,
                true
            )
        }
        val monitors = listOf(SOURCE_URL, IMPRINT_URL, PRIVACY_URL).associateWith(browser)
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            waitForMap()
            compose.onNodeWithTag("destinationField").performClick()
            compose.awaitKeyboard(scenario)
            compose.onNodeWithTag("aboutQuervia").performScrollTo().performClick()
            compose.onNodeWithTag("aboutScreen").assertIsDisplayed()
            compose.onNodeWithText("Über Quervia").assertIsDisplayed()
            compose.onNodeWithTag("aboutVersion").assertTextEquals("Version ${BuildConfig.VERSION_NAME}")
            // The search below is hidden from a screen reader, and a keyboard moves only through the page.
            compose.onNodeWithTag("searchList").assertDoesNotExist()
            // A real key event, which leaves touch mode as a keyboard does; Tab goes through the page's controls in order.
            for (tag in listOf("closeAbout", "aboutSource", "aboutImprint", "aboutPrivacy")) {
                pressTab(instrumentation, tag)
                compose.onNode(isFocused()).assert(hasTestTag(tag) and hasAnyAncestor(hasTestTag("aboutScreen")))
            }
            assertEquals(
                listOf("Karte, Suche und Routen", "Ungefährer Ort beim Start"),
                compose.onAllNodesWithTag("aboutDataSource").fetchSemanticsNodes().map { texts(it).first() }
            )
            compose.onAllNodesWithTag("aboutDataSource")[0].performScrollTo().assertIsDisplayed()
                .assertTextContains(MAP_ATTRIBUTION, substring = true)
            compose.onAllNodesWithTag("aboutDataSource").onLast().performScrollTo().assertIsDisplayed()
            compose.onNodeWithTag("aboutSource").assertTextContains("GNU AGPL 3.0", substring = true)
            for ((tag, url) in listOf("aboutSource" to SOURCE_URL, "aboutImprint" to IMPRINT_URL, "aboutPrivacy" to PRIVACY_URL)) {
                compose.onNodeWithTag(tag).performScrollTo().performClick()
                compose.waitUntil(5_000) { monitors.getValue(url).hits == 1 }
            }
            assertEquals(listOf(1, 1, 1), monitors.values.map { it.hits })

            Espresso.pressBack()
            compose.onNodeWithTag("aboutScreen").assertDoesNotExist()
            compose.onNodeWithTag("searchList").assertIsDisplayed()
            compose.onNodeWithTag("closeSearch").performClick()

            chooseZoo()
            compose.onNodeWithTag("routeNotes").performScrollTo().performClick()
            compose.onNodeWithTag("aboutFromNotes").performScrollTo().performClick()
            compose.onNodeWithTag("aboutScreen").assertIsDisplayed()
            compose.onNodeWithTag("closeAbout").performClick()
            compose.onNodeWithTag("aboutScreen").assertDoesNotExist()
            compose.onNodeWithTag("destinationField").assertTextContains("Köln Zoo/Flora")
        } finally {
            scenario.close()
            monitors.values.forEach(instrumentation::removeMonitor)
            // The Tab keys left touch mode for the whole display; later runs on this emulator would start without it.
            instrumentation.setInTouchMode(true)
        }
    }

    /** A Tab key, then the control [tag] is awaited focused: the semantics follow the focus a frame later. */
    private fun pressTab(instrumentation: android.app.Instrumentation, tag: String) {
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_TAB)
        compose.waitUntilFocused(tag)
    }

    /** Testers never see the adb-reverse address; development builds keep it. */
    @Test fun theEndpointDialogShowsTheAdbHintOnlyInDebugBuilds() {
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription("Karte bereit").fetchSemanticsNodes().isNotEmpty() }
            chooseZoo()
            compose.onNodeWithTag("routeNotes").performScrollTo().performClick()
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

    // A stop tapped on the start map: its lines and next departures in the place view.

    private val now = LocalDateTime.of(2026, 11, 18, 8, 0).atZone(PlanningZone)
    private val line = StopLine("16", "TRAM", null, null, null)
    private val board = StopDepartures(
        "Barbarossaplatz",
        "stop-1",
        live = true,
        departures = listOf(
            Departure(line, "Bonn", now.plusMinutes(3).toInstant(), now.plusMinutes(4).toInstant(), true, "2", false, "t1", "stop-1"),
            Departure(line, "Sürth", now.plusMinutes(12).toInstant(), null, false, "1", true, "t2", "stop-1")
        ),
        lines = listOf(line)
    )

    @Volatile private var shownBoard = board
    private val asked = Collections.synchronizedList(mutableListOf<StopRef>())
    private val failing = AtomicBoolean(false)

    private val cafe = MapPoint(50.94, 6.965)

    /**
     * The start view's map of [STOP_MAP_STYLE]. The search knows the stop with six lines; the café's place answer names the stop
     * as its nearest.
     */
    private val service = object : PlanningService {
        override val mapStyle = STOP_MAP_STYLE
        override suspend fun search(query: String) = listOf(
            Place(
                "Barbarossaplatz",
                "Neustadt-Süd, Köln",
                "Haltestelle",
                stopPoint,
                lines = listOf("12", "15", "16", "18", "E", "N").map { StopLine(it, "TRAM", null, null, null) }
            )
        )
        override suspend fun place(name: String, point: MapPoint) = if (name == "Café Reichard") {
            Place(name, "Altstadt-Nord, Köln", "Café", point, nearStop = NearStop("Barbarossaplatz", stopPoint, 240, listOf(line)))
        } else {
            Place(name, "Neustadt-Süd, Köln", null, point)
        }
        override suspend fun bicycleRoute(start: MapPoint, destination: MapPoint) = BicycleRoute(listOf(start, destination), 1.0, 1.0)
        override suspend fun departures(stop: StopRef, limit: Int, time: ZonedDateTime?): StopDepartures {
            asked += stop
            if (failing.get()) throw PlanningException("Keine Verbindung")
            return shownBoard
        }
    }

    @Test fun aStopTappedOnTheMapShowsItsLinesAndNextDepartures() {
        application.testClock = { now }
        application.testService = service
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            tapStop(scenario)
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("departureRow").fetchSemanticsNodes().size == 2 }
            compose.onNodeWithTag("placeName").assertTextEquals("Barbarossaplatz")
            compose.onNodeWithTag("placeKind").assertTextContains("Haltestelle", substring = true)
            compose.onNodeWithTag("stopLines").assertIsDisplayed().onChildren().assertCountEquals(1)
            val rows = compose.onAllNodesWithTag("departureRow")
            rows[0].assertIsDisplayed().assertTextContains("Bonn", substring = true).assertTextContains("4 Min.", substring = true)
            rows[1].assertTextContains("Sürth", substring = true).assertTextContains("fällt aus", substring = true)
            compose.onNodeWithTag("departuresNoLive").assertDoesNotExist()
            val named = asked.single() as StopRef.Named
            assertEquals("Barbarossaplatz", named.name)
            assertEquals(50.94, named.point.latitude, 0.0001)
            assertEquals(6.96, named.point.longitude, 0.0001)
            assertPinWithTheStopsH(scenario)
        } finally {
            scenario.close()
        }
    }

    /**
     * A busy stop: across, its many lines stay in one row of whole pills ending in "+n", so at least two whole departures stand above
     * "Route hierhin"; upright the lines wrap. A direction too long for its row wraps instead of being cut. Across at large fonts
     * two do not fit at once: there each can be scrolled into view whole.
     */
    @Test fun aBusyStopKeepsTwoWholeDeparturesInView() {
        application.testClock = { now }
        application.testService = service
        val lines = (1..14).map { StopLine("${100 + it}", "BUS", null, null, null) }
        shownBoard = board.copy(
            lines = lines,
            departures = (0 until 4).map { k ->
                val at = now.plusMinutes(3L + 5 * k).toInstant()
                val direction = if (k == 0) "Köln Bocklemünd Görlinger-Zentrum" else "Sürth"
                Departure(lines[k], direction, at, at, true, null, false, "b$k", "stop-1")
            }
        )
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            tapStop(scenario)
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("departureRow").fetchSemanticsNodes().size == 4 }
            val across = scenario.across()
            val pill = compose.onAllNodesWithTag("lineBadge", useUnmergedTree = true)[0].getUnclippedBoundsInRoot()
            val row = compose.onNodeWithTag("stopLines").getUnclippedBoundsInRoot()
            if (across) {
                assertTrue(
                    "Linien quer in mehr als einer Reihe: $row, Pille $pill",
                    row.bottom - row.top < (pill.bottom - pill.top) * 2
                )
                compose.assertWholePillsThenMore(lines)
            }
            val button = compose.onNodeWithTag("placeRoute").getUnclippedBoundsInRoot()
            val rows = compose.onAllNodesWithTag("departureRow")
            val headScrolls = across && scenario.fontScale() > LARGE_FONT
            for (k in 0..1) {
                val bounds = rows[k].scrolledToWhere(headScrolls).assertIsDisplayed().getUnclippedBoundsInRoot()
                assertTrue("Abfahrt $k nicht ganz zu sehen: $bounds über $button", bounds.bottom <= button.top)
                val node = rows[k].fetchSemanticsNode()
                assertEquals("Abfahrt $k beschnitten", node.size.height.toFloat(), node.boundsInRoot.height, 1f)
            }
            // The long direction stands whole on at most two lines.
            compose.onNode(hasTestTag("departureHeadsign") and hasText("Görlinger-Zentrum", substring = true), useUnmergedTree = true)
                .assert(
                    SemanticsMatcher("ganz, ohne Auslassung") { node ->
                        val result = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
                        node.config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult].action?.invoke(result)
                        result.first().let { it.lineCount <= 2 && !it.isLineEllipsized(it.lineCount - 1) }
                    }
                )
        } finally {
            scenario.close()
        }
    }

    @Test fun theDeparturesAreAskedAgainInFrontButNotInTheBackground() {
        application.testClock = { now }
        application.testService = service
        // Every 400 ms instead of every minute, so the test sees the reloads come and stop.
        application.stopReloadMillis = RELOAD_IN_TEST
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            tapStop(scenario)
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("departureRow").fetchSemanticsNodes().size == 2 }
            compose.waitUntil(5_000) { asked.size >= 3 }
            scenario.moveToState(Lifecycle.State.CREATED)
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            val inBackground = asked.size
            // The absence of requests over several intervals is what is checked, so that time has to pass.
            SystemClock.sleep(RELOAD_IN_TEST * 4)
            assertEquals("im Hintergrund gefragt", inBackground, asked.size)
            scenario.moveToState(Lifecycle.State.RESUMED)
            compose.waitUntil(5_000) { asked.size > inBackground }
        } finally {
            scenario.close()
        }
    }

    @Test fun aFailedReloadKeepsTheLinesAndOffersToTryAgain() {
        application.testClock = { now }
        application.testService = service
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            tapStop(scenario)
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("departureRow").fetchSemanticsNodes().size == 2 }
            assertEquals(1, asked.size)
            failing.set(true)
            // Coming back to the front asks again, well before the next minute.
            scenario.moveToState(Lifecycle.State.CREATED)
            scenario.moveToState(Lifecycle.State.RESUMED)
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("departuresFailed").fetchSemanticsNodes().isNotEmpty() }
            assertEquals(2, asked.size)
            compose.onNodeWithTag("departureRow").assertDoesNotExist()
            compose.onNodeWithTag("stopLines").assertIsDisplayed()
            compose.onNodeWithTag("departuresFailed", useUnmergedTree = true).assertIsDisplayed()
            failing.set(false)
            compose.onNodeWithTag("departuresRetry").scrolledToWhere(scenario.across()).assertIsDisplayed()
                .assertTextEquals("Erneut versuchen").performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("departureRow").fetchSemanticsNodes().size == 2 }
            assertEquals(3, asked.size)
        } finally {
            scenario.close()
        }
    }

    @Test fun aStopHitShowsItsLinesAndAPlaceNamesItsNearestStopWhichOpensAsTheStop() {
        application.testClock = { now }
        application.testService = service
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            waitForMap()
            compose.onNodeWithTag("destinationField").performClick()
            compose.onNodeWithTag("destinationField").performTextInput("Barbarossa")
            compose.onNodeWithTag("destinationField").performImeAction()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("searchResult").fetchSemanticsNodes().size == 1 }
            // Four lines, then "+2" for the rest.
            val pills = compose.onNodeWithTag("stopLinePills", useUnmergedTree = true).assertIsDisplayed().onChildren()
            pills.assertCountEquals(5)
            pills.onLast().assertTextEquals("+2")
            compose.onNodeWithTag("searchResult").assertTextContains("Haltestelle", substring = true)
        } finally {
            scenario.close()
        }
        awaitSettledConfiguration()
        val again = ActivityScenario.launch(MainActivity::class.java)
        try {
            compose.tapSymbol(again, "poi", cafe)
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("nearStop").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("placeName").assertTextEquals("Café Reichard")
            compose.onNodeWithTag("nearStop").assertTextContains("Barbarossaplatz", substring = true)
                .assertTextContains("zu Fuß", substring = true).performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("departureRow").fetchSemanticsNodes().size == 2 }
            compose.onNodeWithTag("placeName").assertTextEquals("Barbarossaplatz")
            // Back returns to the café, not to the map.
            Espresso.pressBack()
            compose.onNodeWithTag("placeName").assertTextEquals("Café Reichard")
            compose.onNodeWithTag("nearStop").assertIsDisplayed()
        } finally {
            again.close()
        }
    }

    /**
     * Across, a stop opened 100 m from the own position, whose disc would lie half under the column's edge: the map shifts a
     * little, without zooming, so the disc (its 20 dp halo) is whole on the map or wholly beside it. Before, it was cut in half.
     */
    @Test fun acrossTheOwnPositionBesideAnOpenedStopIsWholeOrOffTheMap() {
        val own = MapPoint(stopPoint.latitude, stopPoint.longitude - 0.0014)
        // The stop 40 dp from the map's edge at the column, the position about 30 dp further, across that edge.
        val (scenario, map) = openStopAcrossBeside(own, 5f, TAP_ZOOM, stopPoint, 40)
        try {
            discWholeOrOff(scenario, map, own, stopPoint)?.let { fail("Standort halb unter der Spalte: $it") }
        } finally {
            scenario.closeUpright()
        }
    }

    /**
     * Across, a stop opened 70 m from the own position, close in, with an accuracy of 10 m: the light circle around the disc is
     * larger than its halo and would be cut by the column's edge. The map shifts it whole onto the free map or wholly beside it.
     */
    @Test fun acrossTheAccuracyCircleBesideAnOpenedStopIsWholeOrOffTheMap() {
        val own =
            MapPoint(stopPoint.latitude, stopPoint.longitude - 70.0 / de.quervia.app.data.metersPerDegreeLongitude(stopPoint.latitude))
        // Close in, the position's disc 4 dp from the map's edge at the column, its circle of 10 m well across that edge.
        val (scenario, map) = openStopAcrossBeside(own, 10f, CLOSE_ZOOM, own, 4)
        try {
            val density = InstrumentationRegistry.getInstrumentation().targetContext.resources.displayMetrics.density
            val circle = AtomicReference<Float>()
            scenario.onActivity {
                circle.set((10.0 * de.quervia.app.map.pixelsPerMeter(map.cameraPosition.zoom, own.latitude, density)).toFloat())
            }
            assertTrue("Kreis ${circle.get()} px nicht größer als der Halo", circle.get() > 20 * density)
            discWholeOrOff(scenario, map, own, stopPoint, circle.get())?.let { fail("Genauigkeitskreis halb unter der Spalte: $it") }
        } finally {
            scenario.closeUpright()
        }
    }

    /**
     * Starts across with the own position at [own], [accuracy] metres, and opens the stop as [openStopAcrossBeside] does. The
     * scenario, still open, and its map once the camera is still.
     */
    private fun openStopAcrossBeside(
        own: MapPoint,
        accuracy: Float,
        zoom: Double,
        edged: MapPoint,
        edgeDp: Int
    ): Pair<ActivityScenario<MainActivity>, MapLibreMap> {
        application.testLocation = object : de.quervia.app.data.LocationSource {
            override fun access() = de.quervia.app.data.LocationAccess.PRECISE
            override suspend fun currentFix() = de.quervia.app.data.LocationOutcome.Fix(own, accuracy, false)
        }
        application.testClock = { now }
        application.testService = service
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        // A failure before the test has its scenario closes it here, upright for the next test.
        return runCatching { scenario to compose.openStopAcrossBeside(scenario, zoom, edged, edgeDp) }
            .onFailure { scenario.closeUpright() }.getOrThrow()
    }

    private fun tapStop(scenario: ActivityScenario<MainActivity>) = compose.tapSymbol(scenario, "stops-dot", stopPoint)

    /**
     * The tapped stop is marked by the pin that carries the H, standing on the stop; its own H on the map is gone (the stop is
     * the one selected), so the H appears once.
     */
    private fun assertPinWithTheStopsH(scenario: ActivityScenario<MainActivity>) {
        val map = AtomicReference<MapLibreMap>()
        scenario.onActivity { activity -> findMapView(activity.window.decorView)!!.getMapAsync { map.set(it) } }
        compose.waitUntil(5_000) { map.get() != null }
        // Close enough in for the stops' H, whose source the map only reads where a layer draws it.
        closeInOnTheStop(scenario, map.get())
        val seen = AtomicReference("")
        val ok = runCatching {
            compose.waitUntil(5_000) {
                var done = false
                scenario.onActivity { activity ->
                    val view = findMapView(activity.window.decorView)!!
                    val screen = android.graphics.RectF(0f, 0f, view.width.toFloat(), view.height.toFloat())
                    val pins = map.get().queryRenderedFeatures(screen, "place")
                    val style = map.get().style!!
                    val selected = style.getSourceAs<GeoJsonSource>(STOPS_SOURCE)
                        ?.querySourceFeatures(Expression.eq(Expression.get("selected"), Expression.literal(true))).orEmpty()
                    val pin = pins.singleOrNull()?.let { it.getBooleanProperty("stop") to (it.geometry() as Point) }
                    seen.set("Nadeln ${pins.size} $pin, ausgewählte Haltestellen ${selected.map { it.geometry() }}")
                    fun Point.near(meters: Double) = metersBetween(MapPoint(latitude(), longitude()), stopPoint) < meters
                    // A feature spanning tiles comes once per tile: all of them must be the one stop.
                    done = pin != null &&
                        pin.first &&
                        pin.second.near(1.0) &&
                        selected.isNotEmpty() &&
                        selected.all { (it.geometry() as Point).near(50.0) }
                }
                done
            }
        }
        assertTrue("Nadel mit H auf der Haltestelle: ${seen.get()}", ok.isSuccess)
        assertOnlyThePinShowsTheH(scenario, map.get())
    }

    /**
     * Zoomed in to the stop's H (zoom 16 and more), the H's yellow is only in the pin's head, none below the pin where the
     * stop's own H stands; once the place view is closed, the stop's own H is drawn there again.
     */
    private fun assertOnlyThePinShowsTheH(scenario: ActivityScenario<MainActivity>, map: MapLibreMap) {
        val (inPin, below) = yellowAtTheStop(scenario, map)
        assertTrue("kein Gelb im Kopf der Nadel", inPin > 0)
        assertEquals("Gelb des eigenen H unter der Nadel", 0, below)
        Espresso.pressBack()
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("placeView").fetchSemanticsNodes().isEmpty() }
        // Closing may move the map (across the column changes): close in on the stop again, where its own H now stands.
        compose.waitForStillCamera(scenario, map)
        closeInOnTheStop(scenario, map)
        val drawn = runCatching { compose.waitUntil(5_000) { yellowAtTheStop(scenario, map).second > 0 } }
        assertTrue("eigenes H nach dem Schließen nicht gezeichnet, ${whereIsTheStop(scenario, map)}", drawn.isSuccess)
    }

    /** Zooms to [H_ZOOM] around the stop, where it stands on screen, and waits for the camera to stand still. */
    private fun closeInOnTheStop(scenario: ActivityScenario<MainActivity>, map: MapLibreMap) {
        scenario.onActivity {
            val at = map.projection.toScreenLocation(LatLng(stopPoint.latitude, stopPoint.longitude))
            val pivot = android.graphics.Point(at.x.toInt(), at.y.toInt())
            map.moveCamera(CameraUpdateFactory.zoomBy(H_ZOOM - map.cameraPosition.zoom, pivot))
        }
        compose.waitForStillCamera(scenario, map)
    }

    private fun whereIsTheStop(scenario: ActivityScenario<MainActivity>, map: MapLibreMap): String {
        val where = AtomicReference("")
        scenario.onActivity { activity ->
            val view = findMapView(activity.window.decorView)!!
            val at = map.projection.toScreenLocation(LatLng(stopPoint.latitude, stopPoint.longitude))
            val stops = map.style?.getSourceAs<GeoJsonSource>(STOPS_SOURCE)?.querySourceFeatures(null).orEmpty()
            val source = stops.map { it.properties() }
            where.set("Zoom ${map.cameraPosition.zoom}, Haltestelle bei $at in ${view.width}x${view.height}, Quelle $source")
        }
        return where.get()
    }

    /** Yellow pixels of a stop sign in the pin's head over the stop, and in the lower half of the stop's own H below the pin. */
    private fun yellowAtTheStop(scenario: ActivityScenario<MainActivity>, map: MapLibreMap): Pair<Int, Int> {
        val yellow = STOP_DISC.toColorInt()
        val counted = AtomicReference(0 to 0)
        val snapped = java.util.concurrent.CountDownLatch(1)
        scenario.onActivity { activity ->
            val dp = activity.resources.displayMetrics.density
            val at = map.projection.toScreenLocation(LatLng(stopPoint.latitude, stopPoint.longitude))
            map.snapshot { bitmap ->
                fun yellowIn(left: Float, top: Float, right: Float, bottom: Float): Int {
                    var n = 0
                    for (y in top.toInt().coerceAtLeast(0) until bottom.toInt().coerceAtMost(bitmap.height)) {
                        for (x in left.toInt().coerceAtLeast(0) until right.toInt().coerceAtMost(bitmap.width)) {
                            if (near(bitmap.getPixel(x, y), yellow)) n++
                        }
                    }
                    return n
                }
                val head = at.y - PIN_HEAD_ABOVE_TIP_DP * dp
                counted.set(
                    yellowIn(at.x - 8 * dp, head - 8 * dp, at.x + 8 * dp, head + 8 * dp) to
                        yellowIn(at.x - 11 * dp, at.y + (PIN_EDGE_DP + 1) * dp, at.x + 11 * dp, at.y + 11 * dp)
                )
                snapped.countDown()
            }
        }
        assertTrue("kein Kartenbild", snapped.await(5, java.util.concurrent.TimeUnit.SECONDS))
        return counted.get()
    }

    private fun near(a: Int, b: Int) = android.graphics.Color.alpha(a) == 255 &&
        kotlin.math.abs(android.graphics.Color.red(a) - android.graphics.Color.red(b)) +
        kotlin.math.abs(android.graphics.Color.green(a) - android.graphics.Color.green(b)) +
        kotlin.math.abs(android.graphics.Color.blue(a) - android.graphics.Color.blue(b)) < 40

    /** Taps the symbol at [point] in [layer] once the map draws it on screen. */
}

/** Closes in on the symbol [layer] draws for [point] until it stands drawn and still, then taps it. */
private fun ComposeTestRule.tapSymbol(scenario: ActivityScenario<MainActivity>, layer: String, point: MapPoint) {
    waitUntil(15_000) { onAllNodesWithContentDescription("Karte bereit").fetchSemanticsNodes().isNotEmpty() }
    val map = AtomicReference<MapLibreMap>()
    scenario.onActivity { activity -> findMapView(activity.window.decorView)!!.getMapAsync { map.set(it) } }
    waitUntil(5_000) { map.get() != null }
    // Close in on the symbol where it stands: the start view depends on where earlier tests left the map, and from afar the
    // stop beside the café would lie under the same finger. Zooming around the symbol keeps it clear of the search card.
    waitForStillCamera(scenario, map.get())
    val symbol = AtomicReference<android.graphics.PointF>()
    // The map's own start flight can still carry the camera away after a stall, so the zoom is applied again until the symbol
    // stands drawn, and the symbol must still stand there once the camera rests: a late flight moves it from under the finger.
    var tries = 0
    while (symbol.get() == null && tries++ < 3) {
        val drawn = {
            scenario.onActivity { activity ->
                val camera = map.get()
                val at = camera.projection.toScreenLocation(LatLng(point.latitude, point.longitude))
                val closer = (if (layer == "poi") POI_TAP_ZOOM else TAP_ZOOM) - camera.cameraPosition.zoom
                if (closer > 0) {
                    camera.moveCamera(CameraUpdateFactory.zoomBy(closer, android.graphics.Point(at.x.toInt(), at.y.toInt())))
                } else {
                    symbol.set(drawnSymbolAt(activity, camera, layer, point))
                }
            }
            symbol.get() != null
        }
        runCatching { waitUntil(15_000, drawn) }
        waitForStillCamera(scenario, map.get())
        scenario.onActivity { activity -> symbol.set(drawnSymbolAt(activity, map.get(), layer, point)) }
    }
    assertNotNull("Symbol $layer nicht gezeichnet bei Zoom ${map.get().cameraPosition.zoom}", symbol.get())
    onNodeWithTag("map").performTouchInput { click(Offset(symbol.get().x, symbol.get().y)) }
}

/**
 * Turns [scenario] across, moves its map to [zoom] with [edged] [edgeDp] dp from its edge at the column, and opens the stop
 * there with a tap; its map once the camera is still.
 */
private fun ComposeTestRule.openStopAcrossBeside(
    scenario: ActivityScenario<MainActivity>,
    zoom: Double,
    edged: MapPoint,
    edgeDp: Int
): MapLibreMap {
    turnTo(scenario, across = true)
    val map = AtomicReference<MapLibreMap>()
    scenario.onActivity { activity -> findMapView(activity.window.decorView)!!.getMapAsync { map.set(it) } }
    waitUntil(5_000) { map.get() != null }
    waitForStillCamera(scenario, map.get())
    val density = InstrumentationRegistry.getInstrumentation().targetContext.resources.displayMetrics.density
    scenario.onActivity {
        val camera = map.get()
        camera.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(stopPoint.latitude, stopPoint.longitude), zoom))
        val at = camera.projection.toScreenLocation(LatLng(edged.latitude, edged.longitude))
        val middle = camera.projection.toScreenLocation(camera.cameraPosition.target!!)
        val target = camera.projection.fromScreenLocation(android.graphics.PointF(middle.x + at.x - edgeDp * density, middle.y))
        camera.moveCamera(CameraUpdateFactory.newLatLng(target))
    }
    waitForStillCamera(scenario, map.get())
    // Below zoom 16 the stop is a dot, from there on its symbol.
    tapSymbol(scenario, if (zoom < 16) "stops-dot" else "stops", stopPoint)
    waitUntil(5_000) { onAllNodesWithTag("departureRow").fetchSemanticsNodes().isNotEmpty() }
    waitForStillCamera(scenario, map.get())
    return map.get()
}

private val stopPoint = MapPoint(50.94, 6.96)

/**
 * One stop symbol in the middle of the start view, in the layer the map draws stops in, and a café beside it, as circles so no
 * glyphs are needed. The map reads the stops from the world source only where a layer draws it; as in the real style, one does
 * at every zoom (`world-read`, invisible), as the stops' dots end at zoom 16.
 */
private val STOP_MAP_STYLE = """{"version":8,"sources":{"world":{"type":"geojson","data":{"type":"FeatureCollection","features":[
            {"type":"Feature","geometry":{"type":"Point","coordinates":[6.96,50.94]},"properties":{"name":"Barbarossaplatz","class":"bus"}}]}},
            "pois":{"type":"geojson","data":{"type":"FeatureCollection","features":[
            {"type":"Feature","geometry":{"type":"Point","coordinates":[6.965,50.94]},"properties":{"name":"Café Reichard"}}]}},
            "$STOPS_SOURCE":{"type":"geojson","data":{"type":"FeatureCollection","features":[]}}},
            "layers":[{"id":"background","type":"background","paint":{"background-color":"#e4ebdb"}},
            {"id":"stops-dot","type":"circle","source":"world","paint":{"circle-radius":12,"circle-color":"#5c5c5c"}},
            {"id":"world-read","type":"circle","source":"world","paint":{"circle-radius":1,"circle-opacity":0}},
            {"id":"poi","type":"circle","source":"pois","paint":{"circle-radius":12,"circle-color":"#8a4b00"}},
            {"id":"stops","type":"symbol","source":"$STOPS_SOURCE","minzoom":16,
             "layout":{"icon-image":"$STOP_IMAGE","icon-allow-overlap":true}}]}"""

/**
 * Null where the own position's disc (its 20 dp halo, or a [circle] of that many pixels around it where larger) at [own] stands
 * whole in the map or wholly beside it, and [place] in it; else where they stand.
 */
private fun discWholeOrOff(
    scenario: ActivityScenario<MainActivity>,
    map: MapLibreMap,
    own: MapPoint,
    place: MapPoint,
    circle: Float = 0f
): String? {
    val seen = AtomicReference<String?>()
    scenario.onActivity { activity ->
        val view = findMapView(activity.window.decorView)!!
        val disc = maxOf(20 * activity.resources.displayMetrics.density, circle)
        val at = map.projection.toScreenLocation(LatLng(own.latitude, own.longitude))
        val whole = at.x - disc >= 0f && at.x + disc <= view.width
        val outside = at.x + disc <= 0f || at.x - disc >= view.width
        val stop = map.projection.toScreenLocation(LatLng(place.latitude, place.longitude))
        val ok = (whole || outside) && stop.x in 0f..view.width.toFloat()
        seen.set(if (ok) null else "Standort bei ${at.x} (Scheibe ±$disc) in 0..${view.width}, Ort bei ${stop.x}")
    }
    return seen.get()
}

private const val RELOAD_IN_TEST = 400L

/** Where [layer] draws its symbol for [point] on screen, or null while none stands there inside the map. */
private fun drawnSymbolAt(activity: MainActivity, map: MapLibreMap, layer: String, point: MapPoint): android.graphics.PointF? {
    val view = findMapView(activity.window.decorView)!!
    val at = map.projection.toScreenLocation(LatLng(point.latitude, point.longitude))
    val inside = at.x in 0f..view.width.toFloat() && at.y in 0f..view.height.toFloat()
    return at.takeIf { inside && map.queryRenderedFeatures(it, layer).isNotEmpty() }
}

// Below zoom 16, where the stops beyond walking distance turn from dots into H.
private const val TAP_ZOOM = 15.5

/** Close enough that a circle of 10 m around the position is larger than its halo. */
private const val CLOSE_ZOOM = 17.5

// The "poi" layer draws from zoom 16: a start view below that, tapped at 15.5, never shows the symbol.
private const val POI_TAP_ZOOM = 16.2

/** Where the stops are drawn as H, not as dots. */
private const val H_ZOOM = 16.5

/**
 * Across, the row of line pills is one line of whole pills, then "+n" for the n of [all] left out, which TalkBack reads as
 * their lines; the row does not scroll.
 */
private fun ComposeTestRule.assertWholePillsThenMore(all: List<StopLine>) {
    val row = onNodeWithTag("stopLines").fetchSemanticsNode()
    val shown = row.boundsInRoot
    assertFalse("Reihe der Linien scrollt quer", row.config.contains(SemanticsActions.ScrollBy))
    val pills = onAllNodes(hasTestTag("lineBadge") and hasAnyAncestor(hasTestTag("stopLines")), useUnmergedTree = true)
        .fetchSemanticsNodes().map { Rect(it.positionInRoot, it.size.toSize()) }
    assertTrue("keine Pille in der Reihe", pills.isNotEmpty())
    assertTrue("nicht mehr als die Pillen, die fehlen: ${pills.size}", pills.size < all.size)
    for (pill in pills) {
        assertTrue("Pille $pill nicht ganz in der Reihe $shown", pill.left >= shown.left - 0.5f && pill.right <= shown.right + 0.5f)
    }
    val more = onNodeWithTag("stopLinesMore", useUnmergedTree = true).fetchSemanticsNode()
    val rest = all.size - pills.size
    assertEquals(listOf("+$rest"), more.config[SemanticsProperties.Text].map { it.text })
    val moreBounds = Rect(more.positionInRoot, more.size.toSize())
    assertTrue("„+$rest“ $moreBounds nicht nach der letzten Pille", moreBounds.left >= pills.maxOf { it.right })
    assertTrue("„+$rest“ $moreBounds nicht ganz in der Reihe $shown", moreBounds.right <= shown.right + 0.5f)
    val spoken = more.config[SemanticsProperties.ContentDescription].joinToString()
    for (line in all.takeLast(rest)) assertTrue("„+$rest“ nennt Linie ${line.label} nicht: $spoken", "Linie ${line.label}" in spoken)
}

/**
 * How wide the fade at the right edge of the [row] is: along the frame of the field cut there, the first pixel from the left of
 * the last 40 dp that is no longer the frame's own colour starts it.
 */
private fun fadeWidth(image: Bitmap, row: Rect, surface: Int, density: Float): Float {
    val clear = image.width - (40 * density).toInt()
    // The frame's top edge, left of the fade: its first pixel down from the row's top, then the darkest of its stroke.
    val top = (row.top.toInt() until row.bottom.toInt()).firstOrNull { !sameColour(image.getPixel(clear, it), surface) }
    assertNotNull("kein Rahmen eines Feldes am Rand der Reihe", top)
    val frameY = (top!!..top + 2).minBy { brightness(image.getPixel(clear, it)) }
    val frame = image.getPixel(clear, frameY)
    val start = (clear until image.width).first { !sameColour(image.getPixel(it, frameY), frame) }
    return (image.width - start).toFloat()
}

private fun brightness(colour: Int) = Color.red(colour) + Color.green(colour) + Color.blue(colour)
