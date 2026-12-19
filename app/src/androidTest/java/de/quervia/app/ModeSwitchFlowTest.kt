package de.quervia.app

import android.content.pm.ActivityInfo
import android.os.SystemClock
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.DataStatus
import de.quervia.app.data.LocationAccess
import de.quervia.app.data.LocationOutcome
import de.quervia.app.data.LocationSource
import de.quervia.app.data.MapPoint
import de.quervia.app.data.NO_CAR_ROUTE
import de.quervia.app.data.Place
import de.quervia.app.data.PlaceDetails
import de.quervia.app.data.PlanningException
import de.quervia.app.data.PlanningService
import de.quervia.app.data.Recovery
import de.quervia.app.transit.PlanningZone
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.TransitLeg
import de.quervia.app.transit.TransitStop
import de.quervia.app.ui.Palette
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZonedDateTime
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap

/**
 * The header and the switch at the bottom: every mode is asked at once, each field shows its own duration, "…" while it loads
 * and the reason without a route, and switching asks nothing again. Only the planning boundary is fixed.
 * Each mode answers when the test lets it.
 */
@RunWith(AndroidJUnit4::class)
class ModeSwitchFlowTest {
    @get:Rule val compose = createEmptyComposeRule()

    @get:Rule val layout = LayoutGuard()

    private val application = ApplicationProvider.getApplicationContext<QuerviaApplication>()
    private val bonn = Place("Bonn UN Campus", "Gronau, Bonn", "Haltestelle", MapPoint(50.7200, 7.1150))
    private val zoo = Place("Köln Zoo/Flora", "Riehl, Köln", "Haltestelle", MapPoint(50.9580, 6.9730))

    // A place with opening hours, open all the time: the header of the column says nothing about them.
    private val cafe = Place("Café Flora", "Riehl, Köln", "Café", MapPoint(50.9585, 6.9720), details = PlaceDetails(openingHours = "24/7"))

    @Volatile private var regionalOffered = false
    private fun at(hour: Int, minute: Int): Instant = LocalDateTime.of(2026, 11, 18, hour, minute).atZone(PlanningZone).toInstant()

    // 45 minutes by tram.
    private val connection = TransitConnection(
        at(8, 20),
        at(9, 5),
        listOf(
            TransitLeg("TRAM", "16", null, null, null, null, null, at(8, 20), at(9, 5), 27_000.0, listOf(bonn.point, zoo.point))
        )
    )

    @Volatile private var transitAnswer = listOf(connection)

    // Ten trams every ten minutes from 08:00, north to south, three at a time and more with "Später"; each tells itself apart by its times.
    private val manyConnections = (0 until 10).map { i ->
        val departure = at(8, 0).plusSeconds(600L * i)
        val arrival = departure.plusSeconds(45 * 60)
        TransitConnection(
            departure,
            arrival,
            listOf(
                TransitLeg(
                    "TRAM", "16", null, null, "Köln Sebastianstr.",
                    TransitStop(
                        "Bonn UN Campus",
                        null
                    ),
                    TransitStop("Köln Zoo/Flora", null),
                    departure, arrival, 27_000.0, listOf(bonn.point, MapPoint(50.8300, 7.0400), zoo.point)
                )
            )
        )
    }

    private val bicycleGate = CompletableDeferred<Unit>()
    private val transitGate = CompletableDeferred<Unit>()
    private val carGate = CompletableDeferred<Unit>()
    private val bicycles = Collections.synchronizedList(mutableListOf<Pair<MapPoint, MapPoint>>())
    private val transits = AtomicInteger()
    private val cars = AtomicInteger()

    @Before fun setUp() {
        touchModeAgain()
        application.testLocation = NoLocation
        application.testClock = { LocalDateTime.of(2026, 11, 18, 7, 55).atZone(PlanningZone) }
        application.testService = object : PlanningService {
            override val mapStyle = PLAIN_MAP_STYLE
            override suspend fun dataStatus() = DataStatus(
                false, "r", null, null, null, null, planningArea = "Deutschland", carArea = "Deutschland",
                regionalOnly = regionalOffered
            )
            override suspend fun search(query: String) = listOf(
                when {
                    query.startsWith("Bonn") -> bonn
                    query.startsWith("Café") -> cafe
                    else -> zoo
                }
            )
            override suspend fun bicycleRoute(start: MapPoint, destination: MapPoint): BicycleRoute {
                bicycles += start to destination
                bicycleGate.await()
                // 20 minutes.
                return BicycleRoute(listOf(start, destination), 4_800.0, 1_200.0)
            }
            override suspend fun transitConnections(
                start: MapPoint,
                destination: MapPoint,
                time: ZonedDateTime,
                arriveBy: Boolean
            ): List<TransitConnection> {
                transits.incrementAndGet()
                transitGate.await()
                // The many trams answer like a timetable: from the asked time on, so "Später" pages through them.
                return if (transitAnswer === manyConnections) {
                    transitAnswer.filter {
                        !it.departure.isBefore(
                            time.toInstant()
                        )
                    }
                } else {
                    transitAnswer
                }
            }
            override suspend fun carRoute(start: MapPoint, destination: MapPoint): BicycleRoute {
                cars.incrementAndGet()
                carGate.await()
                throw PlanningException(NO_CAR_ROUTE, Recovery.CHANGE_DESTINATION)
            }
        }
    }

    @After fun reset() {
        listOf(bicycleGate, transitGate, carGate).forEach { it.complete(Unit) }
        application.testService = null
        application.testClock = null
        application.testLocation = null
    }

    private fun launchAndChoose(): ActivityScenario<MainActivity> {
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription("Karte bereit").fetchSemanticsNodes().isNotEmpty() }
        for ((field, query) in listOf("destinationField" to "Köln Zoo", "startField" to "Bonn UN Campus")) {
            compose.searchAndPick(field, query)
        }
        return scenario
    }

    private fun duration(tag: String) = compose.onNodeWithTag("${tag}Duration", useUnmergedTree = true)

    private fun waitForDuration(tag: String, text: String) = compose.waitUntil(5_000) {
        compose.onAllNodes(hasTestTag("${tag}Duration") and hasText(text), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    }

    @Test fun eachFieldShowsItsOwnDurationAndSwitchingAsksNothingAgain() {
        val scenario = launchAndChoose()
        try {
            // All three are asked at once and wait for their answers.
            compose.waitUntil(5_000) { bicycles.size == 1 && transits.get() == 1 && cars.get() == 1 }
            for (tag in listOf("modeTransit", "modeBicycle", "modeCar")) {
                compose.onNodeWithTag(tag).assertIsDisplayed()
                duration(tag).assertTextEquals("…")
                compose.onNodeWithTag(tag).assertContentDescriptionContains("wird berechnet", substring = true)
            }
            compose.onNodeWithTag("routeLoading").assertTextContains("Route wird berechnet", substring = true)

            bicycleGate.complete(Unit)
            waitForDuration("modeBicycle", "20\u00A0Min.")
            compose.onNodeWithTag("routeDuration").assertIsDisplayed().assertTextEquals("20 Min.")
            // The other two are still loading.
            duration("modeTransit").assertTextEquals("…")
            duration("modeCar").assertTextEquals("…")

            transitGate.complete(Unit)
            waitForDuration("modeTransit", "45\u00A0Min.")
            carGate.complete(Unit)
            waitForDuration("modeCar", "keine Route")
            compose.onNodeWithTag("modeCar").assertContentDescriptionContains("keine Route", substring = true)
            duration("modeBicycle").assertTextEquals("20\u00A0Min.")
            duration("modeTransit").assertTextEquals("45\u00A0Min.")

            // Switching shows what is there and asks nothing again.
            compose.onNodeWithTag("modeTransit").performClick()
            compose.onNodeWithTag("modeTransit").assertIsSelected()
            compose.onNodeWithTag("connection").assertIsDisplayed()
            compose.onNodeWithTag("routeLoading").assertDoesNotExist()
            compose.onNodeWithTag("modeCar").performClick()
            compose.onNodeWithTag("routeError").assertIsDisplayed().assertTextEquals(NO_CAR_ROUTE)
            compose.onNodeWithTag("changeDestination").scrolledToWhere(scenario.across()).assertIsDisplayed()
            compose.onNodeWithTag("startNavigation").assertDoesNotExist()
            compose.onNodeWithTag("modeBicycle").performClick()
            compose.onNodeWithTag("routeDuration").assertTextEquals("20 Min.")
            compose.onNodeWithTag("startNavigation").assertTextContains("Begleiten", substring = true)
            assertEquals(1, bicycles.size)
            assertEquals(1, transits.get())
            assertEquals(1, cars.get())

            // The selected field is a frame in ink on the ground, not a second filled black part beside "Begleiten"; it is as
            // large as the others.
            val palette = paletteOf(scenario)
            for (tag in listOf("modeTransit", "modeBicycle", "modeCar")) {
                compose.onNodeWithTag(tag).performClick()
                compose.onNodeWithTag(tag).assertIsSelected()
                compose.assertFrame(tag, palette)
                val sizes = listOf("modeTransit", "modeBicycle", "modeCar").map { compose.onNodeWithTag(it).getUnclippedBoundsInRoot() }
                assertTrue(
                    "Felder verschieden hoch: $sizes",
                    sizes.all { abs((it.bottom - it.top - (sizes[0].bottom - sizes[0].top)).value) < 0.5f }
                )
            }
        } finally {
            scenario.close()
        }
    }

    @Test fun theHeaderSwapsAndOpensStartAndDestinationWithoutAskingAgain() {
        listOf(bicycleGate, transitGate, carGate).forEach { it.complete(Unit) }
        val scenario = launchAndChoose()
        try {
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("routeDuration").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("routeTitle", useUnmergedTree = true).assertIsDisplayed().assertTextEquals("Köln Zoo/Flora")
            compose.onNodeWithTag("routeFrom", useUnmergedTree = true).assertIsDisplayed().assertTextEquals("von Bonn UN Campus")
            compose.onNodeWithTag("startField").assertDoesNotExist()

            // Swapping turns the trip around and asks every mode for it.
            compose.onNodeWithTag("swapEndpoints").performClick()
            compose.onNodeWithTag("routeTitle", useUnmergedTree = true).assertTextEquals("Bonn UN Campus")
            compose.onNodeWithTag("routeFrom", useUnmergedTree = true).assertTextEquals("von Köln Zoo/Flora")
            compose.waitUntil(5_000) { bicycles.size == 2 && transits.get() == 2 && cars.get() == 2 }
            assertEquals(listOf(bonn.point to zoo.point, zoo.point to bonn.point), bicycles.toList())
            waitForDuration("modeBicycle", "20\u00A0Min.")

            // The header opens both fields; leaving them unchanged returns to the same route without a request.
            compose.onNodeWithTag("routeHeader").performClick()
            compose.onNodeWithTag("startField").assertIsDisplayed().assertTextContains("Köln Zoo/Flora")
            compose.onNodeWithTag("destinationField").assertTextContains("Bonn UN Campus")
            compose.onNodeWithTag("routeBar").assertDoesNotExist()
            // The route stays below the fields; the start is not the own position, so that is offered.
            val across = scenario.across()
            compose.onNodeWithTag("useLocation").scrolledToWhere(across).assertIsDisplayed()
            compose.onNodeWithTag("routeDuration").scrolledToWhere(across).assertIsDisplayed().assertTextEquals("20 Min.")
            compose.onNodeWithTag("selectionHint").assertDoesNotExist()
            compose.onNodeWithTag("routeDistance").scrolledToWhere(across).assertIsDisplayed()
            // The saved destinations come with the search, once a field is tapped.
            compose.onNodeWithTag("searchList").assertDoesNotExist()
            // Back from the fields, by the arrow or the system, is PlannerViewModelTest's.
            compose.onNodeWithTag("closeEditing").performClick()
            compose.onNodeWithTag("routeTitle", useUnmergedTree = true).assertTextEquals("Bonn UN Campus")
            compose.onNodeWithTag("startField").assertDoesNotExist()
            compose.onNodeWithTag("routeDuration").assertTextEquals("20 Min.")
            assertEquals(2, bicycles.size)
            assertEquals(2, transits.get())
            assertEquals(2, cars.get())

            // The back arrow closes the planning: no header and no switch remain.
            compose.onNodeWithTag("closeRoute").performClick()
            compose.onNodeWithTag("routeBar").assertDoesNotExist()
            compose.onNodeWithTag("modeSwitch").assertDoesNotExist()
            compose.onNodeWithTag("destinationField").assertIsDisplayed()
        } finally {
            scenario.close()
        }
    }

    @Test fun fromTheStripBackToTheLargeMapTheRouteFillsItAgain() {
        listOf(bicycleGate, transitGate, carGate).forEach { it.complete(Unit) }
        val scenario = launchAndChoose()
        try {
            val map = compose.loadedMap(scenario)
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("routeDuration").fetchSemanticsNodes().isNotEmpty() }
            // Bus and train show the map as a strip, which frames the trip small; back on the bicycle the large map frames it anew.
            compose.onNodeWithTag("modeTransit").performClick()
            compose.waitForStillCamera(scenario, map)
            compose.onNodeWithTag("modeBicycle").performClick()
            compose.waitForStillCamera(scenario, map)
            val span = java.util.concurrent.atomic.AtomicReference<Float>()
            val height = java.util.concurrent.atomic.AtomicReference<Float>()
            scenario.onActivity { activity ->
                val view = findMapView(activity.window.decorView)!!
                val ends = listOf(bonn.point, zoo.point).map {
                    map.projection.toScreenLocation(org.maplibre.android.geometry.LatLng(it.latitude, it.longitude))
                }
                span.set(kotlin.math.abs(ends[0].y - ends[1].y))
                height.set(view.height.toFloat())
            }
            // The trip runs north to south: it spans at least half of the large map instead of the strip's few centimetres.
            assertTrue("Route nur ${span.get()} von ${height.get()} px hoch", span.get() >= height.get() / 2)
            compose.assertEndpointsClearOfTheControls(scenario, map, listOf(bonn.point, zoo.point))
        } finally {
            scenario.close()
        }
    }

    @Test fun acrossThePlanningStillLeavesTheMapRoom() {
        listOf(bicycleGate, transitGate, carGate).forEach { it.complete(Unit) }
        val scenario = launchAndChoose()
        try {
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("routeDuration").fetchSemanticsNodes().isNotEmpty() }
            // Upright too the way to the place is the header's "i", not a band between the map and the panel.
            assertTheWayToThePlace(compose.headerHasMenu(), regional = false)
            scenario.onActivity { it.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
            compose.waitUntil(5_000) {
                val window = AtomicReference<IntArray>()
                scenario.onActivity { window.set(intArrayOf(it.window.decorView.width, it.window.decorView.height)) }
                window.get()[0] > window.get()[1]
            }
            compose.waitForIdle()
            // Header, panel and switch stand in the column beside the map, which keeps the full height of the low screen, for the
            // bicycle and for bus and train.
            for (mode in listOf("modeBicycle", "modeTransit")) {
                compose.onNodeWithTag(mode).performClick()
                compose.assertColumnBesideTheMap(scenario)
            }
            compose.onNodeWithTag("connection").performScrollTo().assertIsDisplayed()
            // The way to the destination's place view is no band that takes the map's height: in the column it is the "i" in
            // the header (at large type in its "⋮"), which stands fixed above the list and the panel.
            // The test service's timetable offers no "Nur Nahverkehr".
            assertTheWayToThePlace(compose.headerHasMenu(), regional = false)
            compose.onNodeWithTag("modeBicycle").performClick()
            compose.onNodeWithTag("startNavigation").assertIsDisplayed()
            assertTheWayToThePlace(compose.headerHasMenu(), regional = false)
        } finally {
            scenario.closeUpright()
        }
    }

    /** Every mode answers at once, bus and train with [manyConnections]; no destination saved yet. */
    private fun acrossFixture() {
        listOf(bicycleGate, transitGate, carGate).forEach { it.complete(Unit) }
        transitAnswer = manyConnections
        application.clearSavedDestinations()
    }

    private fun turn(scenario: ActivityScenario<MainActivity>, across: Boolean) {
        scenario.onActivity {
            it.requestedOrientation = if (across) ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
        compose.waitUntil(10_000) {
            val size = AtomicReference<IntArray>()
            scenario.onActivity { size.set(intArrayOf(it.window.decorView.width, it.window.decorView.height)) }
            size.get()[0] > 0 && (size.get()[0] > size.get()[1]) == across
        }
        compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription("Karte bereit").fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
    }

    private fun choose(field: String, query: String) = compose.searchAndPick(field, query)

    private fun bounds(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInWindow

    /**
     * The phone across: from 600 dp width the app stands as a column of 360 dp at the left, the map beside it in the full
     * height. Start, planning, the chosen trip and the place view live in the column, the search too; the map
     * frames the route in its own area, not under the column.
     */
    @Test fun acrossTheMapStandsBesideTheColumnInFullHeightAndFramesTheRouteInItsOwnArea() {
        acrossFixture()
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            turn(scenario, across = true)
            // Start: the search at the top of the column, the map with its button to the own position beside it.
            compose.onNodeWithTag("startSearchBar").assertIsDisplayed()
            assertWithin("planColumn", "startSearchBar")
            assertTrue("Standortknopf auf der Karte", bounds("map").contains(bounds("centerOnPosition").center))
            compose.assertColumnBesideTheMap(scenario)
            compose.onNodeWithTag("startHint").assertIsDisplayed()

            // The search stays in the column with the map beside it; the field keeps its focus.
            compose.onNodeWithTag("destinationField").performClick()
            compose.waitForIdle()
            assertWithin("planColumn", "searchList")
            compose.assertColumnBesideTheMap(scenario)
            compose.onNodeWithTag("destinationField").assertIsFocused()
            choose("destinationField", "Köln Zoo")
            choose("startField", "Bonn UN Campus")
            compose.waitUntil(
                5_000
            ) { compose.onAllNodesWithTag("modeBicycleDuration", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }

            // Bicycle: header with the way to the place, duration, "Begleiten" and the switch at the foot, all in the column.
            compose.onNodeWithTag("modeBicycle").performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("routeDuration").fetchSemanticsNodes().isNotEmpty() }
            compose.assertColumnBesideTheMap(scenario)
            // At large type the way to the place is in the header's "⋮".
            val placeWay = if (compose.headerHasMenu()) "headerMore" else "destinationPlace"
            for (tag in listOf("routeBar", placeWay, "routeDuration", "startNavigation", "modeSwitch")) {
                // Header (with the way to the place), "Begleiten" and switch stand fixed; what lies between scrolls in the panel.
                (
                    if (tag in listOf(
                            "routeBar",
                            placeWay,
                            "startNavigation",
                            "modeSwitch"
                        )
                    ) {
                        compose.onNodeWithTag(tag)
                    } else {
                        compose.onNodeWithTag(tag).performScrollTo()
                    }
                    )
                    .assertIsDisplayed()
                assertWithin("planColumn", tag)
            }
            compose.assertPanelRestsOnTheSwitch(scenario)
            val map = compose.loadedMap(scenario)
            compose.assertEndpointsClearOfTheControls(scenario, map, listOf(bonn.point, zoo.point))
            assertFills(scenario, map)

            // Bus and train: the list in the column, the map keeps the full height and the route in its own area.
            compose.onNodeWithTag("modeTransit").performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("connection").fetchSemanticsNodes().size == 3 }
            compose.assertColumnBesideTheMap(scenario)
            assertWithin("planColumn", "connectionList")
            assertWithin("planColumn", "modeSwitch")
            compose.assertEndpointsClearOfTheControls(scenario, map, listOf(bonn.point, zoo.point))

            // The chosen trip: head and band in the column, "Begleiten" fixed at its foot, the trip filling the map.
            compose.onAllNodesWithTag("connection")[1].performScrollTo().performClick()
            compose.onNodeWithTag("tripView").assertIsDisplayed()
            compose.onNodeWithTag("tripTimes", useUnmergedTree = true).assertTextContains("08:10 – 08:55", substring = true)
            compose.assertColumnBesideTheMap(scenario)
            assertWithin("planColumn", "tripView")
            compose.onNodeWithTag("guideConnection").assertIsDisplayed()
            assertEquals(
                "„Begleiten“ am Fuß der Spalte",
                navigationBarTop(
                    scenario
                ),
                bounds("guideConnection").bottom + with(density(scenario)) {
                    12f * this
                },
                2f
            )
            compose.onNodeWithTag("modeSwitch").assertDoesNotExist()
            compose.assertEndpointsClearOfTheControls(scenario, map, listOf(bonn.point, zoo.point))
            assertFills(scenario, map)

            // The place view: the sheet becomes the column, "Zurück zur Route" and the star fixed at its foot.
            compose.onNodeWithTag("closeConnection").performClick()
            compose.headerEntry("destinationPlace").performClick()
            compose.onNodeWithTag("placeView").assertIsDisplayed()
            compose.assertColumnBesideTheMap(scenario)
            assertWithin("planColumn", "placeView")
            assertEquals(
                "Knopf am Fuß der Spalte",
                navigationBarTop(scenario),
                bounds("placeRoute").bottom + with(density(scenario)) {
                    12f * this
                },
                2f
            )
            compose.onNodeWithTag("placeRoute").assertTextEquals("Zurück zur Route").performClick()
            compose.onNodeWithTag("connectionList").assertIsDisplayed()
        } finally {
            scenario.closeUpright()
        }
    }

    private fun shell(command: String) = String(
        android.os.ParcelFileDescriptor.AutoCloseInputStream(
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
        ).use { it.readBytes() }
    ).trim()

    /** Top and bottom of a node in the window, not cut by the scrolling list it stands in. */
    private fun span(node: androidx.compose.ui.semantics.SemanticsNode) =
        node.positionInWindow.y to node.positionInWindow.y + node.size.height

    /**
     * Across the list leads again. In the column the destination's place has no line of its own: the header says whether it
     * is open and its "i" opens the place view, back returns to the planning. The line with the time, "Nur Nahverkehr" and "Früher"
     * stays one line, also at 1.3 times the font size, "Früher" at its right end. Below it stand two whole connections and the start
     * of a third, at 1.3 times the font size at least one whole.
     */
    @Test fun acrossTheListLeadsWithThePlaceInTheHeaderAndOneLineAboveTheConnections() {
        acrossFixture()
        regionalOffered = true
        val fontScale = shell("settings get system font_scale").takeIf { it.isNotEmpty() && it != "null" } ?: "1.0"
        try {
            for (scale in listOf("1.0", "1.3")) {
                setFontScale(scale, ::shell)
                val scenario = ActivityScenario.launch(MainActivity::class.java)
                try {
                    turn(scenario, across = true)
                    choose("destinationField", "Café Flora")
                    choose("startField", "Bonn UN Campus")
                    compose.onNodeWithTag("modeTransit").performClick()
                    compose.waitUntil(5_000) { compose.onAllNodesWithTag("connection").fetchSemanticsNodes().size == 3 }
                    compose.waitUntil(5_000) { compose.onAllNodesWithTag("earlierConnections").fetchSemanticsNodes().isNotEmpty() }
                    compose.waitForIdle()

                    // The header: the start and the "i" to the place view; open at the arrival, the place gets no word; no line in the
                    // list.
                    compose.onNodeWithTag("arrivalNote", useUnmergedTree = true).assertDoesNotExist()
                    // Where the line is short the start is cut with "…"; TalkBack then hears the whole start.
                    val shownFrom = textOf("routeFrom")
                    assertTrue(
                        "Start: $shownFrom",
                        shownFrom == "von Bonn UN Campus" ||
                            shownFrom.endsWith("…") &&
                            "von Bonn UN Campus".startsWith(shownFrom.dropLast(1)) &&
                            shownFrom.length > "von …".length
                    )
                    if (shownFrom != "von Bonn UN Campus") {
                        compose.onNodeWithTag("routeFrom", useUnmergedTree = true).assertContentDescriptionEquals("von Bonn UN Campus")
                    }
                    // With large type only the swap stays beside the destination; the "i", the star and "Nur Nahverkehr" move into "⋮".
                    val large = scale != "1.0"
                    assertTheWayToThePlace(large)

                    // One line: the time, "Nur Nahverkehr" (with large type in "⋮") and "Früher" side by side, "Früher" at the right end.
                    val line = compose.onNodeWithTag("transitHeaderLine").fetchSemanticsNode().boundsInWindow
                    val parts = listOfNotNull(
                        "transitTime",
                        "regionalOnly".takeIf { !large },
                        "earlierConnections"
                    ).map { compose.onNodeWithTag(it).fetchSemanticsNode() }
                    // The buttons keep a touch target of 48 dp around their semantic bounds, so the line is a little higher than its
                    // tallest part; a second line would at least double it. All three stand centred on the one line.
                    val tallest = parts.maxOf { it.size.height }
                    assertTrue(
                        "Zeile mit der Zeitwahl ${line.height} px hoch, höchster Teil $tallest px (Schrift $scale)",
                        line.height < tallest * 1.5f
                    )
                    val centres = parts.map { span(it).let { (t, b) -> (t + b) / 2 } }
                    assertTrue("Teile nicht auf einer Höhe: $centres (Schrift $scale)", centres.max() - centres.min() <= 2f)
                    parts.forEach { part ->
                        val (top, bottom) = span(part)
                        assertTrue(
                            "${part.config.getOrElseNullable(
                                androidx.compose.ui.semantics.SemanticsProperties.TestTag
                            ) { null }} nicht in der einen Zeile $line (Schrift $scale)",
                            top >= line.top - 1f && bottom <= line.bottom + 1f
                        )
                    }
                    assertEquals("„Früher“ am rechten Ende (Schrift $scale)", line.right, bounds("earlierConnections").right, 2f)
                    compose.onNodeWithTag("earlierConnections").assertIsDisplayed()

                    // The connections between the header and the switch.
                    compose.onNodeWithTag("mapConnection").assertIsDisplayed()
                    assertTrue("Kartenzeiten außerhalb der Liste", bounds("map").contains(bounds("mapConnection").center))
                    val top = bounds("routeBar").bottom
                    val bottom = bounds("modeSwitch").top
                    val rows = compose.onAllNodesWithTag("connection").fetchSemanticsNodes().map { span(it) }
                    val whole = rows.count { (t, b) -> t >= top - 1f && b <= bottom + 1f }
                    if (scale == "1.0") {
                        assertTrue("Nur $whole ganze Verbindungen bei Schrift 1,0: $rows zwischen $top und $bottom", whole >= 2)
                        // Of the third, more than its padding: the start of its times.
                        val cut = 20 * density(scenario)
                        assertTrue(
                            "Von der dritten Verbindung weniger als 20 dp zu sehen: ${rows[2]} bis $bottom",
                            rows[2].first < bottom - cut
                        )
                    } else {
                        assertTrue("Keine ganze Verbindung bei Schrift 1,3: $rows zwischen $top und $bottom", whole >= 1)
                    }

                    // The "i" opens the place view; back returns to the planning with its list.
                    openThePlace()
                    compose.onNodeWithTag("placeView").assertIsDisplayed()
                    compose.onNodeWithTag("placeName").assertTextEquals("Café Flora")
                    Espresso.closeSoftKeyboard()
                    Espresso.pressBack()
                    compose.onNodeWithTag("placeView").assertDoesNotExist()
                    compose.onNodeWithTag("connectionList").assertIsDisplayed()
                    compose.onNodeWithTag("routeTitle", useUnmergedTree = true).assertTextEquals("Café Flora")
                    compose.onNodeWithTag(if (large) "headerMore" else "destinationPlace").assertIsDisplayed()
                } finally {
                    scenario.closeUpright()
                }
            }
        } finally {
            setFontScale(fontScale, ::shell)
        }
    }

    private fun openThePlace() = compose.headerEntry("destinationPlace").performClick()

    /**
     * At the usual font: the "i" beside the destination. Large type: the "i", the star and, where [regional] is offered,
     * "Nur Nahverkehr" in "⋮".
     */
    private fun assertTheWayToThePlace(large: Boolean, regional: Boolean = true) {
        if (large) {
            compose.onNodeWithTag("toggleFavorite").assertDoesNotExist()
            compose.onNodeWithTag("headerMore").assertContentDescriptionEquals("Weitere Optionen")
            assertWithinVertically("routeBar", "headerMore")
            compose.onNodeWithTag("headerMore").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "zu"))
            compose.onNodeWithTag("headerMore").performClick()
            compose.onNodeWithTag("headerMore").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "offen"))
            // Where the room below the header is short (across at 1.3), the menu scrolls.
            compose.onNodeWithTag("destinationPlace").performScrollTo().assertIsDisplayed().assertTextEquals("Ort ansehen")
            compose.onNodeWithTag("toggleFavorite").performScrollTo().assertIsDisplayed()
            if (regional) {
                compose.onNodeWithTag("regionalOnly").performScrollTo().assertIsDisplayed().assertTextEquals("Nur Nahverkehr")
                    .assertIsOff()
            } else {
                compose.onNodeWithTag("regionalOnly").assertDoesNotExist()
            }
            compose.closeHeaderMenu()
            compose.onNodeWithTag("destinationPlace").assertDoesNotExist()
        } else {
            compose.onNodeWithTag("headerMore").assertDoesNotExist()
            compose.onAllNodesWithTag("destinationPlace").assertCountEquals(1)
            compose.onNodeWithTag("destinationPlace").assertIsDisplayed().assertContentDescriptionEquals("Ort ansehen")
            assertWithinVertically("routeBar", "destinationPlace")
        }
    }

    private fun layout(tag: String): androidx.compose.ui.text.TextLayoutResult {
        val results = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode()
            .config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult].action?.invoke(results)
        return results.single()
    }

    private fun textOf(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode()
        .config[androidx.compose.ui.semantics.SemanticsProperties.Text].joinToString()

    /**
     * In the column the header keeps two lines at every font size: the destination on one, cut with "…" where needed, and
     * below it "von Mein Standort" with "Bei Ankunft geschlossen" for a place closed then, on one line. The state stays whole; where
     * the line is short the start drops its accuracy before it is cut. Swapping swaps what the header shows.
     */
    @Test fun acrossTheHeaderShowsTheWholeStartAndAPlaceClosedAtTheArrival() {
        acrossFixture()
        val longCafe = cafe.copy(
            name = "Café Flora im Botanischen Garten am Rheinufer in Riehl",
            details = PlaceDetails(openingHours = "Mo-Su off")
        )
        val service = application.testService!!
        application.testService = object : PlanningService by service {
            override suspend fun search(query: String) = listOf(if (query.startsWith("Café")) longCafe else zoo)
            override suspend fun search(query: String, near: MapPoint?) = search(query)
        }
        application.testLocation = object : LocationSource {
            override fun access() = LocationAccess.PRECISE
            override suspend fun currentFix() = LocationOutcome.Fix(bonn.point, 12f, false)
        }
        val fontScale = shell("settings get system font_scale").takeIf { it.isNotEmpty() && it != "null" } ?: "1.0"
        try {
            for (scale in listOf("1.0", "1.3")) {
                setFontScale(scale, ::shell)
                val scenario = ActivityScenario.launch(MainActivity::class.java)
                try {
                    turn(scenario, across = true)
                    choose("destinationField", "Café Flora")
                    // With location allowed the app takes the own position as the start by itself; no chip to tap.
                    compose.waitUntil(
                        5_000
                    ) { compose.onAllNodesWithTag("routeTitle", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
                    compose.onNodeWithTag("modeTransit").performClick()
                    compose.waitUntil(5_000) { compose.onAllNodesWithTag("connection").fetchSemanticsNodes().isNotEmpty() }
                    compose.waitForIdle()

                    assertHeaderWithState(scenario, scale)

                    // Swapping swaps what the header shows; the own position has no place to show.
                    compose.onNodeWithTag("swapEndpoints").performClick()
                    compose.waitUntil(5_000) { textOf("routeTitle").startsWith("Mein Standort") }
                    compose.onNodeWithTag("routeFrom", useUnmergedTree = true).assertTextEquals("von ${longCafe.name}")
                    compose.onNodeWithTag("arrivalNote", useUnmergedTree = true).assertDoesNotExist()
                    compose.onNodeWithTag("destinationPlace").assertDoesNotExist()
                } finally {
                    scenario.closeUpright()
                }
            }
        } finally {
            setFontScale(fontScale, ::shell)
        }
    }

    /**
     * The column's header at [scale]: the destination on one line, cut; below it the whole start ("von …" is never cut for the
     * state) and "Bei Ankunft geschlossen", whole, beside the start where both fit, else on a line of its own below it.
     */
    private fun assertHeaderWithState(scenario: ActivityScenario<MainActivity>, scale: String) {
        val title = layout("routeTitle")
        assertEquals("Zielname in einer Zeile (Schrift $scale)", 1, title.lineCount)
        assertTrue("Langer Zielname nicht gekürzt (Schrift $scale)", title.isLineEllipsized(0))
        val from = layout("routeFrom")
        val state = layout("arrivalNote")
        assertEquals("Bei Ankunft geschlossen", textOf("arrivalNote"))
        for ((name, text) in listOf("Start" to from, "Zustand" to state)) {
            // Not hasVisualOverflow: an ellipsized one-line text is laid out at the full width it may take, so a text shorter than
            // that counts as overflowing although it stands whole.
            assertTrue(
                "$name gekürzt (Schrift $scale): „${text.layoutInput.text}“, Platz ${text.size}, Zeilen ${text.lineCount}, " +
                    "Ende ${text.getLineRight(0)}, gekürzt ${text.isLineEllipsized(0)}, Überlauf ${text.hasVisualOverflow}, " +
                    "Absatz ${text.multiParagraph.width} x ${text.multiParagraph.height}, ${text.layoutInput.constraints}",
                text.lineCount == 1 && !text.isLineEllipsized(0) && text.getLineRight(0) <= text.size.width
            )
        }
        val fromText = textOf("routeFrom")
        assertTrue(
            "Start: $fromText (Schrift $scale)",
            fromText == "von Mein Standort · Genauigkeit ca. 10\u00A0m" || fromText == "von Mein Standort"
        )
        val fromNode = compose.onNodeWithTag("routeFrom", useUnmergedTree = true).fetchSemanticsNode()
        val stateNode = compose.onNodeWithTag("arrivalNote", useUnmergedTree = true).fetchSemanticsNode()
        val (fromBounds, stateBounds) = fromNode.boundsInWindow to stateNode.boundsInWindow
        val beside = abs(fromBounds.center.y - stateBounds.center.y) <= 2f
        assertTrue(
            "Zustand weder neben noch unter dem Start: $fromBounds, $stateBounds (Schrift $scale)",
            if (beside) stateBounds.left >= fromBounds.right - 1f else stateBounds.top >= fromBounds.bottom - 1f
        )
        // The lines of text plus the header's padding, no more.
        val header = compose.onNodeWithTag("routeHeader", useUnmergedTree = true).fetchSemanticsNode().size.height
        val lines = compose.onNodeWithTag("routeTitle", useUnmergedTree = true).fetchSemanticsNode().size.height +
            if (beside) maxOf(fromNode.size.height, stateNode.size.height) else fromNode.size.height + stateNode.size.height
        assertTrue("Kopfleiste $header px, Zeilen $lines px (Schrift $scale)", header <= lines + 16 * density(scenario) + 2f)
    }

    /** Turning the phone keeps destination, chosen connection and scroll position, across and upright again. */
    @Test fun turningThePhoneKeepsTheDestinationTheChosenConnectionAndTheScrollPosition() {
        acrossFixture()
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            turn(scenario, across = false)
            choose("destinationField", "Köln Zoo")
            choose("startField", "Bonn UN Campus")
            compose.onNodeWithTag("modeTransit").performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("connection").fetchSemanticsNodes().size == 3 }
            // Two pages more with "Später", then scrolled down to it: the first rows have left the list.
            for (rows in listOf(6, 9)) {
                compose.onNodeWithTag("laterConnections").performScrollTo().performClick()
                compose.waitUntil(5_000) { compose.onAllNodesWithTag("connection").fetchSemanticsNodes().size == rows }
            }
            compose.onNodeWithTag("laterConnections").performScrollTo()
            compose.onAllNodesWithTag("connection")[0].assertIsNotDisplayed()
            val shown = shownRows()
            assertTrue("Zeilen sichtbar", shown.isNotEmpty())

            // Across the list stands where it was scrolled to, not at its top; upright again, the same rows are shown as before.
            turn(scenario, across = true)
            compose.onNodeWithTag("routeTitle", useUnmergedTree = true).assertTextEquals("Köln Zoo/Flora")
            compose.onNodeWithTag("modeTransit").assertIsSelected()
            compose.onAllNodesWithTag("connection")[0].assertIsNotDisplayed()
            turn(scenario, across = false)
            compose.onNodeWithTag("routeTitle", useUnmergedTree = true).assertTextEquals("Köln Zoo/Flora")
            assertEquals("dieselben Zeilen nach zweimal Drehen", shown, shownRows())

            // The chosen trip stays open with its connection when the phone turns, and back returns to the list where it was.
            compose.onAllNodesWithTag("connection")[shown.last()].performClick()
            val times = compose.onNodeWithTag("tripTimes", useUnmergedTree = true).fetchSemanticsNode()
                .config[androidx.compose.ui.semantics.SemanticsProperties.Text].joinToString()
            for (across in listOf(true, false)) {
                turn(scenario, across)
                compose.onNodeWithTag("tripView").assertIsDisplayed()
                compose.onNodeWithTag("tripTimes", useUnmergedTree = true).assertTextEquals(times)
                compose.onNodeWithTag("guideConnection").assertIsDisplayed()
            }
            Espresso.pressBack()
            compose.onNodeWithTag("tripView").assertDoesNotExist()
            assertEquals("Liste nach der Fahrt, wo sie war", shown, shownRows())
        } finally {
            scenario.closeUpright()
        }
    }

    /** The indices of the connection rows shown whole in the list. */
    private fun shownRows(): List<Int> {
        compose.waitForIdle()
        val list = bounds("connectionList")
        return compose.onAllNodesWithTag("connection").fetchSemanticsNodes().mapIndexedNotNull { index, node ->
            index.takeIf { node.boundsInWindow.top >= list.top - 1f && node.boundsInWindow.bottom <= list.bottom + 1f }
        }
    }

    private fun assertWithinVertically(outer: String, inner: String) {
        val o = bounds(outer)
        val i = compose.onNodeWithTag(inner).fetchSemanticsNode().boundsInWindow
        assertTrue(
            "$inner $i liegt nicht in $outer $o",
            i.top >= o.top - 1f && i.bottom <= o.bottom + 1f && i.left >= o.left - 1f && i.right <= o.right + 1f
        )
    }

    private fun assertWithin(outer: String, inner: String) {
        val o = bounds(outer)
        val i = compose.onNodeWithTag(inner).fetchSemanticsNode().boundsInWindow
        assertTrue("$inner $i liegt nicht in $outer $o", i.left >= o.left - 1f && i.right <= o.right + 1f)
    }

    /** The route north to south spans at least half the map's free height: it fills the map instead of being a short stroke. */
    private fun assertFills(scenario: ActivityScenario<MainActivity>, map: MapLibreMap) {
        compose.waitForStillCamera(scenario, map)
        val span = AtomicReference<Float>()
        val height = AtomicReference<Float>()
        scenario.onActivity { activity ->
            val ends = listOf(bonn.point, zoo.point).map { map.projection.toScreenLocation(LatLng(it.latitude, it.longitude)) }
            span.set(kotlin.math.abs(ends[0].y - ends[1].y))
            height.set(findMapView(activity.window.decorView)!!.height.toFloat())
        }
        assertTrue("Strecke nur ${span.get()} von ${height.get()} px hoch", span.get() >= height.get() / 2)
    }

    private fun density(scenario: ActivityScenario<MainActivity>): Float {
        val density = AtomicReference<Float>()
        scenario.onActivity { density.set(it.resources.displayMetrics.density) }
        return density.get()
    }

    private fun navigationBarTop(scenario: ActivityScenario<MainActivity>): Float {
        val top = AtomicReference<Float>()
        scenario.onActivity { activity ->
            val root = activity.window.decorView
            val bar = ViewCompat.getRootWindowInsets(root)!!.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
            top.set((root.height - bar).toFloat())
        }
        return top.get()
    }
}

/**
 * Across the column stands at the left edge, 360 dp wide plus a cut-out or the navigation buttons at that side, with the
 * map beside it from the top to the bottom edge of the window, not under it.
 */
internal fun ComposeTestRule.assertColumnBesideTheMap(scenario: ActivityScenario<MainActivity>) {
    waitForIdle()
    val window = AtomicReference<IntArray>()
    val start = AtomicReference<Float>()
    val density = AtomicReference<Float>()
    scenario.onActivity { activity ->
        val root = activity.window.decorView
        window.set(intArrayOf(root.width, root.height))
        val insets = ViewCompat.getRootWindowInsets(root)!!
            .getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
        start.set(insets.left.toFloat())
        density.set(activity.resources.displayMetrics.density)
    }
    val column = onNodeWithTag("planColumn").fetchSemanticsNode().boundsInWindow
    val map = onNodeWithTag("map").fetchSemanticsNode().boundsInWindow
    val problems = listOfNotNull(
        "Spalte beginnt bei ${column.left}".takeIf { column.left > 1f },
        "Spalte ${column.width} px breit statt 360 dp (${360 * density.get() + start.get()} px)"
            .takeIf { kotlin.math.abs(column.width - (360 * density.get() + start.get())) > 2f },
        "Karte beginnt bei ${map.left}, Spalte endet bei ${column.right}".takeIf { map.left < column.right - 1f },
        "Karte reicht von ${map.top} bis ${map.bottom}, Fenster ${window.get()[1]} px hoch".takeIf {
            map.top > 1f || map.bottom < window.get()[1] - 1f
        },
        "Karte endet bei ${map.right}, Fenster ${window.get()[0]} px breit".takeIf { map.right < window.get()[0] - 1f }
    )
    if (problems.isNotEmpty()) fail("Spalte und Karte stehen nicht nebeneinander: " + problems.joinToString("; "))
}

/** The column beside the map, when the window is wide enough for it; null upright. */
internal fun ComposeTestRule.besideColumn(): Rect? = onAllNodesWithTag("planColumn").fetchSemanticsNodes().firstOrNull()?.boundsInWindow

/** Where the status bar ends in the window: across the map beside the column runs up to the top edge under it. */
internal fun statusBarBottom(scenario: ActivityScenario<MainActivity>): Float {
    val bottom = AtomicReference<Float>()
    scenario.onActivity { activity ->
        bottom.set(
            ViewCompat.getRootWindowInsets(activity.window.decorView)!!.getInsets(WindowInsetsCompat.Type.statusBars()).top.toFloat()
        )
    }
    return bottom.get()
}

/**
 * The selected field [tag]: ground inside, beside its label, and its edge and thick bottom edge in ink. Measured once the
 * ripple of the tap that selected it has faded: it starts in the middle and reaches the edge only after some frames, so a
 * plain ground right after the tap does not yet mean that it is over.
 */
private fun ComposeTestRule.assertFrame(tag: String, palette: Palette) {
    val density = InstrumentationRegistry.getInstrumentation().targetContext.resources.displayMetrics.density
    fun capture() = onNodeWithTag(tag).captureToImage().asAndroidBitmap()
    fun insideOf(image: android.graphics.Bitmap) = image.getPixel((3 * density).toInt(), image.height / 2)
    var plainSince: Long? = null
    runCatching {
        waitUntil(RIPPLE_GONE_MS) {
            val plain = insideOf(capture()) == palette.ground.toArgb()
            val now = SystemClock.uptimeMillis()
            plainSince = if (plain) plainSince ?: now else null
            plainSince?.let { now - it >= RIPPLE_ARRIVED_MS } ?: false
        }
    }
    val image = capture()
    val inside = insideOf(image)
    val edge = image.getPixel((density / 2).toInt().coerceAtLeast(0), image.height / 2)
    val bottom = image.getPixel(image.width / 2, image.height - (2 * density).toInt())
    assertEquals("$tag innen", palette.ground.toArgb(), inside)
    assertEquals("$tag Rand", palette.text.toArgb(), edge)
    assertEquals("$tag unten", palette.text.toArgb(), bottom)
}

/** Longer than a ripple takes from the tap to the field's edge (about 0.1 s on the emulator). */
private const val RIPPLE_ARRIVED_MS = 500L

/** Longer than a ripple takes to fade after a tap (about 0.8 s on the emulator) plus [RIPPLE_ARRIVED_MS]. */
private const val RIPPLE_GONE_MS = 5_000L
