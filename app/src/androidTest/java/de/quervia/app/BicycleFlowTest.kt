package de.quervia.app

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PointF
import android.graphics.RectF
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.children
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.Climb
import de.quervia.app.data.LocationOutcome
import de.quervia.app.data.MapPoint
import de.quervia.app.data.Place
import de.quervia.app.data.PlanningService
import de.quervia.app.map.FIXED_MAP_TAG
import de.quervia.app.map.MAP_ATTRIBUTION
import de.quervia.app.map.PointKind
import de.quervia.app.transit.cssHex
import de.quervia.app.ui.MORE_BELOW
import de.quervia.app.ui.Palette
import de.quervia.app.ui.paletteFor
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.geojson.Point

@RunWith(AndroidJUnit4::class)
class BicycleFlowTest {
    @get:Rule val compose = emptyComposeRule()

    @get:Rule val layout = LayoutGuard()

    @get:Rule val withoutLocation = WithoutLocation()
    private val routes = Collections.synchronizedList(mutableListOf<Pair<MapPoint, MapPoint>>())

    @Test fun chooseTwoMapPointsAndReadBicycleRoute() {
        val application = ApplicationProvider.getApplicationContext<QuerviaApplication>()
        application.clearSavedDestinations()
        application.testService = object : PlanningService {
            override val mapStyle = PLAIN_MAP_STYLE
            override suspend fun search(query: String) = emptyList<Place>()
            override suspend fun bicycleRoute(start: MapPoint, destination: MapPoint): BicycleRoute {
                routes += start to destination
                return BicycleRoute(listOf(start, destination), 3200.0, 720.0, climb = Climb(48, 12))
            }
        }
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            // Native MapLibre receives real touch events, only the planning adapter is deterministic.
            compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription("Karte bereit").fetchSemanticsNodes().isNotEmpty() }
            val originalMap = AtomicReference<MapLibreMap>()
            scenario.onActivity { activity -> findMapView(activity.window.decorView)!!.getMapAsync { originalMap.set(it) } }
            compose.waitUntil(5_000) { originalMap.get() != null }
            // A route away from the default Cologne viewport must stay visible after recreation.
            compose.runOnIdle { originalMap.get().moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(50.733, 7.099), 13.5)) }
            compose.onNodeWithTag("map").performTouchInput { click(Offset(width * .35f, height * .34f)) }
            // MapLibre confirms a single tap after its double-tap recognition interval.
            compose.waitUntil(5_000) {
                compose.onAllNodes(
                    hasTestTag("destinationField") and hasText("Kartenpunkt", substring = true)
                ).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("map").performTouchInput { click(Offset(width * .65f, height * .47f)) }
            compose.waitUntil(15_000) { compose.onAllNodesWithTag("routeDuration").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("routeDuration").assertTextEquals("12 Min.")
            assertRouteFacts(scenario)
            compose.onNodeWithTag("routeClimb").performScrollTo().assertIsDisplayed()
                .assertTextEquals("48\u00A0m bergauf, 12\u00A0m bergab")
            // The first tap chose the destination, the second the start; the map draws each like its field.
            val (start, destination) = routes.last()
            compose.assertEndpointsLikeTheFields(scenario, originalMap.get(), start, destination)
            // With large type the taller panel may frame the route anew: either way both ends lie on the free map.
            compose.assertEndpointsClearOfTheControls(scenario, originalMap.get(), listOf(start, destination))
            val shown = compose.viewCentre(scenario, originalMap.get())
            val zoom = AtomicReference<Double>()
            scenario.onActivity { zoom.set(originalMap.get().cameraPosition.zoom) }
            scenario.recreate()
            compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription("Karte bereit").fetchSemanticsNodes().isNotEmpty() }
            val restoredMap = AtomicReference<MapLibreMap>()
            scenario.onActivity { activity -> findMapView(activity.window.decorView)!!.getMapAsync { restoredMap.set(it) } }
            compose.waitUntil(5_000) { restoredMap.get() != null }
            // The rebuilt map shows the same place in the middle of the view at the same zoom, and the route as before.
            val restored = compose.viewCentre(scenario, restoredMap.get())
            assertEquals(shown.latitude, restored.latitude, .0001)
            assertEquals(shown.longitude, restored.longitude, .0001)
            scenario.onActivity { assertEquals(zoom.get(), restoredMap.get().cameraPosition.zoom, .001) }
            compose.assertEndpointsClearOfTheControls(scenario, restoredMap.get(), listOf(start, destination))
            compose.onNodeWithTag("routeDuration").assertTextEquals("12 Min.")
            compose.assertEndpointsLikeTheFields(scenario, restoredMap.get(), start, destination)
            compose.onNodeWithTag("routeFrom", useUnmergedTree = true).assertTextContains("von Kartenpunkt", substring = true)
            compose.onNodeWithTag("routeNotes").performScrollTo().performClick()
            compose.onNodeWithTag("planRoute").performScrollTo().assertIsEnabled()
            compose.assertMapAttributionShown()
        } finally {
            scenario.close()
            application.testService = null
        }
    }

    private fun assertRouteFacts(scenario: ActivityScenario<MainActivity>) {
        // In the low column move the facts clear of the fade before measuring them.
        if (scenario.lowColumn()) compose.inView(compose.onNodeWithTag("routeArrival"))
        compose.onNodeWithTag("routeDistance").assertIsDisplayed().assertTextEquals("3,2 km")
        compose.onNodeWithTag("routeArrival").assertIsDisplayed()
        // Whole above the fade, not only partly displayed: assertIsDisplayed passes for a line cut in half.
        val panel = compose.onNodeWithTag("routePanel").fetchSemanticsNode().boundsInRoot
        val fade = with(compose.density) { MORE_BELOW.toPx() }
        for (tag in listOf("routeDistance", "routeArrival")) {
            val node = compose.onNodeWithTag(tag).fetchSemanticsNode()
            val line = node.boundsInRoot
            assertEquals("$tag height", node.size.height.toFloat(), line.height, .5f)
            assertTrue("$tag whole above the fade: $line in $panel", line.bottom <= panel.bottom - fade)
        }
        compose.assertControlWholeOrAbsent(scenario, "routeNotesLabel", "routePanel")
    }

    /** Street and town names of the base map that lie on the bicycle's band move beside it or give way in the planning. */
    @Test fun noNameOfTheBaseMapLiesOnTheBikeRoute() {
        val start = Place("Gottesweg", "Köln", null, MapPoint(50.9260, 6.9300))
        val corner = MapPoint(50.9345, 6.9300)
        val end = Place("Venloer Straße", "Köln", null, MapPoint(50.9345, 6.9400))
        val application = ApplicationProvider.getApplicationContext<QuerviaApplication>()
        application.testService = object : PlanningService {
            override val mapStyle = namesOnTheWay(start.point, corner, end.point)
            override suspend fun search(query: String) = listOf(if (query.startsWith("Gottes")) start else end)
            override suspend fun bicycleRoute(start: MapPoint, destination: MapPoint) =
                BicycleRoute(listOf(start, corner, destination), 1_900.0, 420.0)
        }
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            val map = compose.loadedMap(scenario)
            compose.searchAndPick("destinationField", "Venloer")
            compose.searchAndPick("startField", "Gottesweg")
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("routeDuration").fetchSemanticsNodes().isNotEmpty() }
            compose.waitForStillCamera(scenario, map)
            compose.assertNoBaseNamesOnTheRoute(scenario, map, "Rad in der Planung")
        } finally {
            scenario.close()
            application.testService = null
        }
    }

    @Test fun aLongRouteKeepsStartAndDestinationClearOfTheControls() {
        // Public places; the start in Bonn lies at the lower edge of the framed route, where the attribution is.
        val bonn = Place("Bonn Hauptbahnhof", "Bonn", "Bahnhof", MapPoint(50.7320, 7.0972))
        val zoo = Place("Kölner Zoo", "Riehl, Köln", "Zoo", MapPoint(50.9588, 6.9773))
        val application = ApplicationProvider.getApplicationContext<QuerviaApplication>()
        application.testService = object : PlanningService {
            override val mapStyle = PLAIN_MAP_STYLE
            override suspend fun search(query: String) = if (query.startsWith("Bonn")) listOf(bonn) else listOf(zoo)
            override suspend fun bicycleRoute(start: MapPoint, destination: MapPoint) =
                BicycleRoute(listOf(start, destination), 31_000.0, 6_900.0)
        }
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            val map = compose.loadedMap(scenario)
            for ((field, query) in listOf("destinationField" to "Kölner Zoo", "startField" to "Bonn Hauptbahnhof")) {
                compose.searchAndPick(field, query)
            }
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("routeDuration").fetchSemanticsNodes().isNotEmpty() }
            compose.assertEndpointsLikeTheFields(scenario, map, bonn.point, zoo.point)
            compose.assertEndpointsClearOfTheControls(scenario, map, listOf(bonn.point, zoo.point))
            // Recreated (rotation, design change) the map shows the same section, without the framing's padding shifting it.
            scenario.recreate()
            val restored = compose.loadedMap(scenario)
            compose.assertEndpointsLikeTheFields(scenario, restored, bonn.point, zoo.point)
            compose.assertEndpointsClearOfTheControls(scenario, restored, listOf(bonn.point, zoo.point))
            // Turned to the other side and back, as the phone is in the hand: start and destination stay clear of the status
            // bar and the controls, also across, where the map runs under the status bar.
            val across = AtomicReference<Boolean>()
            scenario.onActivity { across.set(it.window.decorView.width > it.window.decorView.height) }
            for (side in listOf(!across.get(), across.get())) {
                scenario.onActivity {
                    it.requestedOrientation =
                        if (side) ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                }
                compose.waitUntil(10_000) {
                    val size = AtomicReference<IntArray>()
                    scenario.onActivity { size.set(intArrayOf(it.window.decorView.width, it.window.decorView.height)) }
                    size.get()[0] > 0 && (size.get()[0] > size.get()[1]) == side
                }
                val turned = compose.loadedMap(scenario)
                compose.waitUntil(5_000) { compose.onAllNodesWithTag("routeDuration").fetchSemanticsNodes().isNotEmpty() }
                compose.assertEndpointsLikeTheFields(scenario, turned, bonn.point, zoo.point)
                compose.assertEndpointsClearOfTheControls(scenario, turned, listOf(bonn.point, zoo.point))
            }
        } finally {
            scenario.closeUpright()
            application.testService = null
        }
    }
}

/**
 * Map style for test services: background only, so no tile server is needed. The app's own glyphs are in it, as in the real
 * style: without them MapLibre sets no text at all, and the route's stop names would never be drawn.
 */
internal const val PLAIN_MAP_STYLE =
    """{"version":8,"glyphs":"asset://glyphs/{fontstack}/{range}.pbf","sources":{},""" +
        """"layers":[{"id":"background","type":"background","paint":{"background-color":"#e4ebdb"}}]}"""

/** A planning service on the plain map that finds [hits] for every query and rides straight there by bicycle. */
internal fun searchAndCycle(hits: List<Place>, meters: Double = 1_000.0, seconds: Double = 300.0) = object : PlanningService {
    override val mapStyle = PLAIN_MAP_STYLE
    override suspend fun search(query: String) = hits
    override suspend fun bicycleRoute(start: MapPoint, destination: MapPoint) = BicycleRoute(listOf(start, destination), meters, seconds)
}

/**
 * What is drawn of the control [tag] in the scrolling [panel] stands whole above the panel's fade or is not drawn at all, so it
 * never shows half transparent: where it reaches into the fade, every pixel of it is the surface's.
 */
internal fun ComposeTestRule.assertControlWholeOrAbsent(scenario: ActivityScenario<MainActivity>, tag: String, panel: String) {
    waitForIdle()
    val area = onNodeWithTag(panel).fetchSemanticsNode().boundsInRoot
    val control = onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
    val fade = with(density) { MORE_BELOW.toPx() }
    // Without more below, no fade is drawn and the control stands whole as it should.
    val range = onNodeWithTag(panel).fetchSemanticsNode().config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)
    val more = range != null && range.value() < range.maxValue() - 1
    if (!more || control.bottom <= area.bottom - fade + 1 || control.top >= area.bottom) return
    val surface = paletteOf(scenario).surface.toArgb()
    val image = onRoot().captureToImage().asAndroidBitmap()
    val ys = control.top.toInt().coerceAtLeast(0) until minOf(control.bottom, area.bottom).toInt().coerceAtMost(image.height)
    val xs = control.left.toInt().coerceAtLeast(0) until control.right.toInt().coerceAtMost(image.width)
    val inked = ys.sumOf { y -> xs.count { x -> !sameColour(image.getPixel(x, y), surface) } }
    assertEquals("$tag $control reicht in die Ausblendung über ${area.bottom - fade} und ist dabei zu sehen", 0, inked)
}

// Shared by the map flows (bicycle, transit, position): how start and destination are really drawn.
/** A start or destination as the map really draws it: its kind, its place and the colour in its middle. */
internal data class DrawnEndpoint(val kind: String?, val point: MapPoint, val middle: Int, val where: String = "")

/** The point in the middle of [map]'s view, once its camera stands still. */
internal fun ComposeTestRule.viewCentre(scenario: ActivityScenario<MainActivity>, map: MapLibreMap): LatLng {
    waitForStillCamera(scenario, map)
    val centre = AtomicReference<LatLng>()
    scenario.onActivity { activity ->
        val view = findMapView(activity.window.decorView)!!
        centre.set(map.projection.fromScreenLocation(PointF(view.width / 2f, view.height / 2f)))
    }
    return centre.get()
}

/**
 * The map's sources are shown: as their line, or, where the line does not fit the map (large type, a low map), as the "i"
 * that opens them.
 */
internal fun ComposeTestRule.assertMapAttributionShown() {
    waitForIdle()
    val sign = onNodeWithTag("mapAttribution").assertIsDisplayed().fetchSemanticsNode()
        .config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().contains("Quellen der Karte")
    // The line grows with the system font up to 1.3; at the usual font it fits the maps of these flows.
    val fontScale = InstrumentationRegistry.getInstrumentation().targetContext.resources.configuration.fontScale
    assertFalse("„i“ statt der Quellenzeile bei Schrift $fontScale", sign && fontScale <= 1f)
    if (sign) {
        onNodeWithTag("mapAttribution").performClick()
        onNode(hasText(MAP_ATTRIBUTION) and hasAnyAncestor(hasTestTag("mapAttributionText"))).assertIsDisplayed()
        onNodeWithText("Schließen").performClick()
        onNodeWithTag("mapAttributionText").assertDoesNotExist()
    } else {
        onNodeWithText(MAP_ATTRIBUTION).assertIsDisplayed()
    }
}

/** The main map; a fixed map over it, such as the trip's inset, is passed by. */
internal fun findMapView(view: View): MapView? = (view as? MapView)?.takeIf { it.tag != FIXED_MAP_TAG }
    ?: (view as? ViewGroup)?.children?.firstNotNullOfOrNull(::findMapView)

/** Types [query] into the [field] (its test tag), sends it and picks the first hit. */
internal fun ComposeTestRule.searchAndPick(field: String, query: String, timeoutMillis: Long = 5_000) {
    onNodeWithTag(field).performTextInput(query)
    onNodeWithTag(field).performImeAction()
    waitUntil(timeoutMillis) { onAllNodesWithTag("searchResult").fetchSemanticsNodes().isNotEmpty() }
    tapHit()
}

/** Taps the search hit [hit] with [tapWhereItStands]. A choice closes the search in the same turn, whatever the planning then does. */
internal fun ComposeTestRule.tapHit(hit: SemanticsNodeInteraction = onAllNodesWithTag("searchResult").onFirst()) =
    tapWhereItStands(hit.performScrollTo(), "The search hit") { onAllNodesWithTag("searchList").fetchSemanticsNodes().isEmpty() }

/** Taps the time dialog's choice tagged [tag] with [tapWhereItStands] and requires it to be selected. */
internal fun ComposeTestRule.chooseInTimeDialog(tag: String) = tapWhereItStands(onNodeWithTag(tag).performScrollTo(), tag) {
    onAllNodes(hasTestTag(tag) and isSelected()).fetchSemanticsNodes().isNotEmpty()
}

/** Confirms the time dialog with [tapWhereItStands]: it closes, or stays open and says why the time cannot be planned. */
internal fun ComposeTestRule.confirmTime() = tapWhereItStands(onNodeWithTag("confirmTime"), "confirmTime") {
    onAllNodesWithTag("timeDialog").fetchSemanticsNodes().isEmpty() || onAllNodesWithTag("timeError").fetchSemanticsNodes().isNotEmpty()
}

/**
 * Taps [target], once, where it stands on the screen at that moment, and fails with [name] and where it tapped when the app does not
 * take the tap, that is when [taken] does not come true. The keyboard may still slide in or out, a cold one seconds later, and across it
 * moves the search's list. `performClick` reads the place on the test's thread and touches it on the main thread afterwards; when the
 * target moves in between, the touch lands beside it. Here both happen in one turn of the main thread, after any pending layout, so
 * nothing can move in between. While the keyboard leaves the target no room, it waits for it to show.
 */
internal fun ComposeTestRule.tapWhereItStands(target: SemanticsNodeInteraction, name: String, taken: () -> Boolean) {
    var tapped: String? = null
    waitUntil(5_000) {
        val node = target.fetchSemanticsNode()
        val root = node.root as? ViewRootForTest ?: return@waitUntil false
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            root.measureAndLayoutForTest()
            val shown = node.boundsInRoot
            if (node.layoutInfo.isAttached && !shown.isEmpty) {
                tapped = "${shown.center} in its $shown, ${root.view.surroundings()}"
                root.view.tap(shown.center)
            }
        }
        tapped != null
    }
    try {
        waitUntil(5_000, taken)
    } catch (timeout: ComposeTimeoutException) {
        val now = runCatching { target.fetchSemanticsNode().run { "$boundsInRoot, ${(root as? ViewRootForTest)?.view?.surroundings()}" } }
        throw AssertionError("$name did not take the tap at $tapped. Now: ${now.getOrElse { "gone: $it" }}", timeout)
    }
}

/** Where this view stands on the screen and how high the keyboard reaches into it, for a failure message. */
private fun View.surroundings(): String {
    val onScreen = IntArray(2).also(::getLocationOnScreen)
    val keyboard = ViewCompat.getRootWindowInsets(this)?.getInsets(WindowInsetsCompat.Type.ime())?.bottom
    return "view ${width}x$height at ${onScreen.toList()}, keyboard $keyboard px"
}

/** A finger down and up at [at] in this view, on the main thread. */
private fun View.tap(at: Offset) {
    val onScreen = IntArray(2).also(::getLocationOnScreen)
    val finger = arrayOf(MotionEvent.PointerProperties().apply { toolType = MotionEvent.TOOL_TYPE_FINGER })
    val place = arrayOf(
        MotionEvent.PointerCoords().apply {
            x = onScreen[0] + at.x
            y = onScreen[1] + at.y
            pressure = 1f
            size = 1f
        }
    )
    val down = SystemClock.uptimeMillis()
    for ((action, time) in listOf(MotionEvent.ACTION_DOWN to down, MotionEvent.ACTION_UP to down + TAP_MILLIS)) {
        val event = MotionEvent.obtain(down, time, action, 1, finger, place, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
        event.offsetLocation(-onScreen[0].toFloat(), -onScreen[1].toFloat())
        dispatchTouchEvent(event)
        event.recycle()
    }
}

/** How long the finger of a tap stays down, by the events' own clock. */
private const val TAP_MILLIS = 50L

internal fun ComposeTestRule.loadedMap(scenario: ActivityScenario<MainActivity>): MapLibreMap {
    waitUntil(15_000) { onAllNodes(hasContentDescription("Karte bereit")).fetchSemanticsNodes().isNotEmpty() }
    val map = AtomicReference<MapLibreMap>()
    scenario.onActivity { activity -> findMapView(activity.window.decorView)!!.getMapAsync { map.set(it) } }
    waitUntil(5_000) { map.get() != null }
    return map.get()
}

/** The palette of the design the activity shows, light or dark, as the app picks it. */
internal fun paletteOf(scenario: ActivityScenario<MainActivity>): Palette {
    var dark = false
    scenario.onActivity { dark = it.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES }
    return paletteFor(dark)
}

/**
 * Start and destination in the endpoint layer, read from the rendered map and a snapshot of its pixels;
 * null while the map has not answered the snapshot within 5 s (e.g. a just recreated map under load), or while the camera moved
 * between asking and the answer.
 */
internal fun drawnEndpoints(scenario: ActivityScenario<MainActivity>, map: MapLibreMap): List<DrawnEndpoint>? {
    val result = AtomicReference<List<DrawnEndpoint>>()
    val snapped = CountDownLatch(1)
    scenario.onActivity { activity ->
        val view = findMapView(activity.window.decorView)!!
        val asked = map.cameraPosition
        map.snapshot { bitmap ->
            // The picture is a frame drawn after the asking, the answer comes later on the main thread, where a running animation has
            // moved the camera on: the points would be projected to where they are now and read where the picture does not show them
            // (a dot's middle read beside it while the route was framed). Only a camera that stood still the whole time drew the
            // picture where the projection puts the points.
            if (map.cameraPosition != asked) {
                snapped.countDown()
                return@snapshot
            }
            val features = map.queryRenderedFeatures(RectF(0f, 0f, view.width.toFloat(), view.height.toFloat()), "endpoints")
            result.set(
                features.mapNotNull { feature ->
                    val point = feature.geometry() as? Point ?: return@mapNotNull null
                    val screen = map.projection.toScreenLocation(LatLng(point.latitude(), point.longitude()))
                    val x = screen.x.toInt().coerceIn(0, bitmap.width - 1)
                    val y = screen.y.toInt().coerceIn(0, bitmap.height - 1)
                    // For a failure message: where the middle was read and what lies 4 dp around it, to tell a misplaced read
                    // from a wrong colour.
                    val step = (4 * activity.resources.displayMetrics.density).toInt()
                    fun at(dx: Int, dy: Int) =
                        hex(bitmap.getPixel((x + dx).coerceIn(0, bitmap.width - 1), (y + dy).coerceIn(0, bitmap.height - 1)))
                    val where = "bei (${screen.x}, ${screen.y}) in Karte ${view.width}x${view.height}, " +
                        "Bild ${bitmap.width}x${bitmap.height}, " +
                        "4 dp oben ${at(0, -step)} unten ${at(0, step)} links ${at(-step, 0)} rechts ${at(step, 0)}"
                    DrawnEndpoint(
                        feature.getStringProperty("kind"),
                        MapPoint(point.latitude(), point.longitude()),
                        bitmap.getPixel(x, y),
                        where
                    )
                }
            )
            snapped.countDown()
        }
    }
    // The snapshot answers on the main thread once the next frame is drawn; this test thread only waits for it.
    return if (snapped.await(5, TimeUnit.SECONDS)) result.get() else null
}

/** Waits until the node [tag] is focused: the semantics follow a key's focus move a frame later, which a stalled frame can hold back. */
internal fun ComposeTestRule.waitUntilFocused(tag: String) =
    waitUntil(5_000) { onAllNodes(hasTestTag(tag) and isFocused()).fetchSemanticsNodes().isNotEmpty() }

/**
 * Waits until the camera has not moved for [stillMillis], half a second by default, i.e. a framing animation (600 ms) has ended.
 * A fling after a swipe slows down for longer than that: there a frame that stalls on a slow emulator shows as standing still.
 */
/**
 * Waits up to [timeoutMillis] until [check] is true and stays true for [holdMillis]: the map fades its names in and out as it places
 * them, so a moment without a name is not yet the end state.
 */
internal fun ComposeTestRule.waitUntilHolds(timeoutMillis: Long, holdMillis: Long = 1_000, check: () -> Boolean) {
    var since = -1L
    waitUntil(timeoutMillis + holdMillis) {
        val now = SystemClock.uptimeMillis()
        if (!check()) {
            since = -1L
        } else if (since < 0) {
            since = now
        }
        since >= 0 && now - since >= holdMillis
    }
}

internal fun ComposeTestRule.waitForStillCamera(scenario: ActivityScenario<MainActivity>, map: MapLibreMap, stillMillis: Long = 500) {
    var last: CameraPosition? = null
    var stillSince = 0L
    waitUntil(10_000) {
        val position = AtomicReference<CameraPosition>()
        scenario.onActivity { position.set(map.cameraPosition) }
        val now = SystemClock.uptimeMillis()
        if (position.get() != last) {
            last = position.get()
            stillSince = now
        }
        now - stillSince >= stillMillis
    }
}

/**
 * Start and destination, each with its symbol, lie on free map: below the header (or the fields and their chips), above the panel
 * and clear of the map attribution and the button to the own position. Across the map stands beside the column: they lie
 * right of the column, below the status bar and left of navigation buttons at the far side. Read in window pixels once the camera
 * stands still.
 */
internal fun ComposeTestRule.assertEndpointsClearOfTheControls(
    scenario: ActivityScenario<MainActivity>,
    map: MapLibreMap,
    points: List<MapPoint>,
    own: LocationOutcome.Fix? = null
) {
    waitForStillCamera(scenario, map)
    fun bounds(node: SemanticsNodeInteraction) = node.fetchSemanticsNode().boundsInWindow
    val column = besideColumn()
    val bars = AtomicReference<androidx.core.graphics.Insets>()
    val windowWidth = AtomicReference<Float>()
    scenario.onActivity { activity ->
        windowWidth.set(activity.window.decorView.width.toFloat())
        bars.set(
            androidx.core.view.ViewCompat.getRootWindowInsets(activity.window.decorView)!!
                .getInsets(
                    androidx.core.view.WindowInsetsCompat.Type.systemBars() or androidx.core.view.WindowInsetsCompat.Type.displayCutout()
                )
        )
    }
    // The chosen trip has its own bar in the header's place.
    val header = listOf("routeBar", "tripBar").firstOrNull { onAllNodesWithTag(it).fetchSemanticsNodes().isNotEmpty() }
    val mapArea = bounds(onNodeWithTag("map"))
    // The status bar covers the window from its top edge, the navigation buttons across from its far edge. The map usually runs
    // under them; in a window that is not drawn edge to edge it begins below them, and only its own edge counts.
    val topEnd = when {
        column != null -> maxOf(mapArea.top, bars.get().top.toFloat())
        header != null -> bounds(onNodeWithTag(header)).bottom
        else -> maxOf(bounds(onNodeWithTag("destinationField")).bottom, bounds(onNodeWithTag("useLocation")).bottom)
    }
    // The map ends where the panel or the list of connections begins.
    val mapEnd = mapArea.bottom
    // Across, the map begins where the column ends and ends before navigation buttons at the far side.
    val mapStart = column?.right ?: mapArea.left
    val mapRight = if (column != null) minOf(mapArea.right, windowWidth.get() - bars.get().right) else mapArea.right
    val controls = mapOf("Kartenhinweis" to bounds(onNodeWithText(MAP_ATTRIBUTION))) +
        (
            if (onAllNodesWithTag(
                    "centerOnPosition"
                ).fetchSemanticsNodes().isNotEmpty()
            ) {
                mapOf("Standortknopf" to bounds(onNodeWithTag("centerOnPosition")))
            } else {
                emptyMap()
            }
            )
    val symbols = mutableListOf<Pair<MapPoint, androidx.compose.ui.geometry.Rect>>()
    scenario.onActivity { activity ->
        val view = findMapView(activity.window.decorView)!!
        val origin = IntArray(2).also(view::getLocationInWindow)
        val density = activity.resources.displayMetrics.density
        points.forEach { point ->
            val screen = map.projection.toScreenLocation(LatLng(point.latitude, point.longitude))
            val centre = Offset(origin[0] + screen.x, origin[1] + screen.y)
            // The endpoint circle: 7 dp radius plus its ring of up to 3 dp. The [own] position drawn on it adds its halo of 20 dp and
            // the circle of its accuracy, as large as the projection draws it.
            val accuracy = own?.takeIf { it.point == point }?.accuracyMeters?.let { meters ->
                val north = map.projection.toScreenLocation(LatLng(point.latitude + meters / 110_574.0, point.longitude))
                screen.y - north.y
            } ?: 0f
            val radius = if (own?.point == point) maxOf(20 * density, accuracy) else 10 * density
            symbols += point to androidx.compose.ui.geometry.Rect(centre, radius)
        }
    }
    val problems = symbols.flatMap { (point, symbol) ->
        listOfNotNull(
            "$point reicht mit oben ${symbol.top} in Kopfleiste/Felder bis $topEnd".takeIf { symbol.top < topEnd },
            "$point reicht mit unten ${symbol.bottom} unter den Kartenrand $mapEnd".takeIf { symbol.bottom > mapEnd },
            "$point reicht mit links ${symbol.left} unter die Spalte bis $mapStart".takeIf { symbol.left < mapStart },
            "$point reicht mit rechts ${symbol.right} über den Kartenrand $mapRight".takeIf { symbol.right > mapRight }
        ) + controls.mapNotNull { (name, area) -> "$point $symbol überdeckt $name $area".takeIf { symbol.overlaps(area) } }
    }
    if (problems.isNotEmpty()) fail("Start oder Ziel liegt unter Bedienelementen: " + problems.joinToString("; "))
}

/**
 * The planning for the bicycle or car rests in its place: the map ends on the panel, the panel on the mode switch, the
 * switch above the system's navigation bar, and the map attribution and the button to the own position lie whole on the map. Across
 * panel and switch stand in the column beside the map instead, and the map's controls lie whole on the map above the bar.
 */
internal fun ComposeTestRule.assertPanelRestsOnTheSwitch(scenario: ActivityScenario<MainActivity>) {
    waitForIdle()
    val barTop = AtomicReference<Float>()
    scenario.onActivity { activity ->
        val root = activity.window.decorView
        val bar = androidx.core.view.ViewCompat.getRootWindowInsets(root)!!
            .getInsets(androidx.core.view.WindowInsetsCompat.Type.navigationBars()).bottom
        barTop.set((root.height - bar).toFloat())
    }
    fun bounds(tag: String) = onNodeWithTag(tag).fetchSemanticsNode().boundsInWindow
    val map = bounds("map")
    val panel = bounds("routePanel")
    val switch = bounds("modeSwitch")
    val controls = mapOf(
        "Kartenhinweis" to onNodeWithText(MAP_ATTRIBUTION).fetchSemanticsNode().boundsInWindow,
        "Standortknopf" to bounds("centerOnPosition")
    )
    val column = besideColumn()
    if (column != null) {
        val beside = listOfNotNull(
            "Tafel $panel nicht in der Spalte $column".takeIf { panel.left < column.left - 1f || panel.right > column.right + 1f },
            "Umschalter $switch nicht in der Spalte $column".takeIf { switch.left < column.left - 1f || switch.right > column.right + 1f },
            "Tafel endet bei ${panel.bottom}, Umschalter beginnt bei ${switch.top}".takeIf { panel.bottom > switch.top + 1f },
            "Umschalter endet bei ${switch.bottom}, die Navigationsleiste beginnt bei ${barTop.get()}"
                .takeIf { switch.bottom > barTop.get() + 1f }
        ) + controls.mapNotNull { (name, area) ->
            "$name $area nicht ganz auf der Karte $map über der Leiste ${barTop.get()}"
                .takeIf { area.left < map.left - 1f || area.right > map.right + 1f || area.bottom > minOf(map.bottom, barTop.get()) + 1f }
        }
        if (beside.isNotEmpty()) fail("Planung steht nicht an ihrem Platz: " + beside.joinToString("; "))
        return
    }
    val problems = listOfNotNull(
        "Karte endet bei ${map.bottom}, Tafel beginnt bei ${panel.top}".takeIf { map.bottom > panel.top + 1f },
        "Tafel endet bei ${panel.bottom}, Umschalter beginnt bei ${switch.top}".takeIf { panel.bottom > switch.top + 1f },
        "Umschalter endet bei ${switch.bottom}, die Navigationsleiste beginnt bei ${barTop.get()}"
            .takeIf { switch.bottom > barTop.get() + 1f }
    ) + controls.mapNotNull { (name, area) ->
        "$name reicht bis ${area.bottom}, unter den Kartenrand ${map.bottom}".takeIf {
            area.bottom > map.bottom + 1f
        }
    }
    if (problems.isNotEmpty()) fail("Planung steht nicht an ihrem Platz: " + problems.joinToString("; "))
}

internal fun sameColour(actual: Int, expected: Int) = abs(Color.red(actual) - Color.red(expected)) <= 6 &&
    abs(Color.green(actual) - Color.green(expected)) <= 6 &&
    abs(Color.blue(actual) - Color.blue(expected)) <= 6

private fun hex(colour: Int) = colour.cssHex()

/**
 * Waits until the map shows the start hollow (surface colour in its middle, like the start field's ring) and the
 * destination filled (accent in its middle, like the destination field's dot), each once and at its own place.
 * [checkStartMiddle] is false where something else is drawn on top of the start, e.g. the own position.
 */
internal fun ComposeTestRule.assertEndpointsLikeTheFields(
    scenario: ActivityScenario<MainActivity>,
    map: MapLibreMap,
    start: MapPoint,
    destination: MapPoint,
    checkStartMiddle: Boolean = true
) {
    val palette = paletteOf(scenario)
    val surface = palette.surface.toArgb()
    val accent = palette.accent.toArgb()

    // Rendered features come back from tiles, so their coordinates are rounded to the tile grid.
    fun near(a: MapPoint, b: MapPoint) = LatLng(a.latitude, a.longitude).distanceTo(LatLng(b.latitude, b.longitude)) < 30.0
    var last: List<DrawnEndpoint>? = emptyList()
    fun likeTheFields(): Boolean {
        // A missing snapshot counts as "not yet": the wait is for a frame drawn by a still camera, a lasting gap still fails below.
        // A point on a tile border comes back once per tile, a few metres apart; it is still drawn once (seen across).
        val drawn = drawnEndpoints(scenario, map)?.fold(emptyList<DrawnEndpoint>()) { kept, point ->
            if (kept.any { other -> other.kind == point.kind && near(other.point, point.point) }) kept else kept + point
        }.also { last = it } ?: return false
        val starts = drawn.filter { it.kind == PointKind.START.key }
        val destinations = drawn.filter { it.kind == PointKind.DESTINATION.key }
        return drawn.size == 2 &&
            starts.size == 1 &&
            destinations.size == 1 &&
            near(starts[0].point, start) &&
            near(destinations[0].point, destination) &&
            (!checkStartMiddle || sameColour(starts[0].middle, surface)) &&
            sameColour(destinations[0].middle, accent)
    }
    // The camera may still be moving to frame the route; wait for a drawn frame that shows both, not for a fixed time. The frame
    // that showed them is the answer: a second picture taken afterwards could only catch a later move and is not needed.
    var seen = false
    try {
        waitUntil(10_000) { likeTheFields().also { seen = it } }
    } catch (_: ComposeTimeoutException) { }
    if (seen) return
    val drawn = last
    if (drawn == null) {
        fail("Karte lieferte kein Bild bei stillstehender Kamera")
    } else {
        fail(
            "Start und Ziel nicht wie die Eingabefelder gezeichnet (erwartet Start ${hex(surface)} hohl, Ziel ${hex(accent)} gefüllt): " +
                drawn.joinToString("; ") { "${it.kind} ${it.point} Mitte ${hex(it.middle)} ${it.where}" }
        )
    }
}

/**
 * Puts the device back into touch mode. A key event (Tab, Enter, back by key) leaves it for the whole device, not just the
 * activity, and the next app start then gives the first field the focus, as it would for a keyboard user.
 */
internal fun touchModeAgain() = InstrumentationRegistry.getInstrumentation().setInTouchMode(true)

// Shared by the map flows (bicycle, transit, transit-guidance, navigation): what the base map draws beside the route.

/** A feature of the base map for [baseMapStyle]: its geometry and properties as GeoJSON. */
internal fun baseFeature(geometry: org.json.JSONObject, vararg properties: Pair<String, Any>): org.json.JSONObject =
    org.json.JSONObject().put("type", "Feature").put("geometry", geometry).put(
        "properties",
        org.json.JSONObject().also { json -> properties.forEach { (key, value) -> json.put(key, value) } }
    )

private fun coordinates(point: MapPoint) = org.json.JSONArray().put(point.longitude).put(point.latitude)

/** A town of the base map, whose name the place layer sets at [point]. */
internal fun baseTown(name: String, point: MapPoint) = baseFeature(
    org.json.JSONObject().put("type", "Point").put("coordinates", coordinates(point)),
    "class" to "town",
    "rank" to 1,
    "name" to name,
    "name:latin" to name
)

/** A street of the base map along [points], whose name the road layer sets along it. */
internal fun baseStreet(name: String, vararg points: MapPoint) = baseFeature(
    org.json.JSONObject().put("type", "LineString").put(
        "coordinates",
        org.json.JSONArray().also { all ->
            points.forEach {
                all.put(coordinates(it))
            }
        }
    ),
    "class" to "minor",
    "name" to name,
    "name:latin" to name
)

/** A bus stop of the base map at [point], drawn as a dot or H with its name. */
internal fun baseStop(name: String, point: MapPoint) = baseFeature(
    org.json.JSONObject().put("type", "Point").put("coordinates", coordinates(point)),
    "class" to "bus",
    "subclass" to "bus_stop",
    "rank" to 1,
    "name" to name,
    "name:latin" to name
)

/** The app's own world style, with its tiles replaced by these [features], so the test draws the real layers of the base map. */
internal fun baseMapStyle(vararg features: org.json.JSONObject): String {
    val style = org.json.JSONObject(de.quervia.app.map.worldStyle("http://127.0.0.1:9"))
    style.getJSONObject("sources").put(
        "world",
        org.json.JSONObject().put("type", "geojson")
            .put("data", org.json.JSONObject().put("type", "FeatureCollection").put("features", org.json.JSONArray(features.toList())))
    )
    // A GeoJSON source has a single layer; every layer of the style reads it.
    val layers = style.getJSONArray("layers")
    for (i in 0 until layers.length()) layers.getJSONObject(i).remove("source-layer")
    return style.toString()
}

/** The symbol layers of the base map in the app: its names and symbols, the stops' dots included. */
internal val BASE_SYMBOL_LAYERS: Array<String> = org.json.JSONObject(
    de.quervia.app.map.worldStyle("http://127.0.0.1:9")
).getJSONArray("layers")
    .let { layers -> (0 until layers.length()).map { layers.getJSONObject(it) } }
    .filter { it.getString("type") == "symbol" }.map { it.getString("id") }.toTypedArray()

/** The names of what the base map draws inside [box], in map pixels. Call on the main thread. */
internal fun baseNamesIn(map: MapLibreMap, box: androidx.compose.ui.geometry.Rect): List<String> =
    map.queryRenderedFeatures(RectF(box.left, box.top, box.right, box.bottom), *BASE_SYMBOL_LAYERS)
        .map { feature -> runCatching { feature.getStringProperty("name") }.getOrNull() ?: feature.toJson() }

/**
 * The names of what the base map draws on the route as it is drawn: within its halo and [clear] dp beside it, on the part of the
 * map in view, sampled every 2 px along and across it. Call on the main thread.
 */
internal fun baseNamesOnRoute(map: MapLibreMap, density: Float, clear: Float = de.quervia.app.map.ROUTE_ROOM_CLEAR_DP): Set<String> {
    val found = linkedSetOf<String>()
    val step = 2f
    map.style!!.getSourceAs<org.maplibre.android.style.sources.GeoJsonSource>(de.quervia.app.map.ROUTE_SOURCE)!!.querySourceFeatures(null)
        .forEach { feature ->
            val look = de.quervia.app.planner.RouteLook.valueOf(feature.getStringProperty(de.quervia.app.map.LOOK))
            // Just inside the buffer, so a name that only touches its edge does not count.
            val reach = (de.quervia.app.map.CASING.getValue(look) / 2 + clear) * density - 1f
            val line = (feature.geometry() as? org.maplibre.geojson.LineString)?.coordinates().orEmpty()
                .map { map.projection.toScreenLocation(LatLng(it.latitude(), it.longitude())).let { p -> Offset(p.x, p.y) } }
            line.zipWithNext { a, b ->
                val length = (b - a).getDistance()
                if (length == 0f) return@zipWithNext
                val along = (b - a) / length
                val across = Offset(-along.y, along.x)
                var t = 0f
                while (t <= length) {
                    val at = a + along * t
                    var s = -reach
                    while (s <= reach) {
                        val p = at + across * s
                        if (p.x in 0f..map.width && p.y in 0f..map.height) {
                            found += baseNamesIn(map, androidx.compose.ui.geometry.Rect(p.x - .5f, p.y - .5f, p.x + .5f, p.y + .5f))
                        }
                        s += step
                    }
                    t += step
                }
            }
        }
    return found
}

/**
 * The base map with the streets from [start] to [corner] and on to [end] and towns on and beside that way, whose names would lie
 * on a route along it.
 */
internal fun namesOnTheWay(start: MapPoint, corner: MapPoint, end: MapPoint) = baseMapStyle(
    baseStreet("Gottesweg", start, corner),
    baseStreet("Venloer Straße", corner, end),
    baseTown("Sülz", MapPoint(50.9320, 6.9300)),
    baseTown("Lindenthal", MapPoint(50.9345, 6.9320)),
    baseTown("Klettenberg", MapPoint(50.9310, 6.9360))
)

/** Waits until no name of the base map lies on the drawn route and fails with those still there. */
internal fun ComposeTestRule.assertNoBaseNamesOnTheRoute(scenario: ActivityScenario<MainActivity>, map: MapLibreMap, where: String) {
    val found = AtomicReference<Set<String>>(emptySet())
    val clear = runCatching {
        // Each look samples the whole route: under load one takes seconds.
        waitUntilHolds(30_000) {
            scenario.onActivity { activity -> found.set(baseNamesOnRoute(map, activity.resources.displayMetrics.density)) }
            found.get().isEmpty()
        }
    }
    assertTrue("Namen der Grundkarte auf der Route ($where): ${found.get()} ${clear.exceptionOrNull() ?: ""}", clear.isSuccess)
}
