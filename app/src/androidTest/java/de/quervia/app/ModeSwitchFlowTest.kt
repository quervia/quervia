package de.quervia.app

import android.content.pm.ActivityInfo
import android.os.SystemClock
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import de.quervia.app.ui.Palette
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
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
internal class ModeSwitchFlowTest : ModeSwitchTestBase() {
    @Before fun touch() = touchModeAgain()

    private fun duration(tag: String) = compose.onNodeWithTag("${tag}Duration", useUnmergedTree = true)

    private fun waitForDuration(tag: String, text: String) = compose.waitUntil(5_000) {
        compose.onAllNodes(hasTestTag("${tag}Duration") and hasText(text), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    }

    @Test fun eachFieldShowsItsOwnDurationAndSwitchingAsksNothingAgain() {
        val scenario = launchAndChoose()
        try {
            // All four are asked at once and wait for their answers.
            compose.waitUntil(5_000) { bicycles.size == 1 && transits.get() == 1 && cars.get() == 1 && walks.get() == 1 }
            for (tag in MODE_FIELDS) {
                compose.onNodeWithTag(tag).assertIsDisplayed()
                duration(tag).assertTextEquals("…")
                compose.onNodeWithTag(tag).assertContentDescriptionContains("wird berechnet", substring = true)
            }
            compose.onNodeWithTag("routeLoading").assertTextContains("Route wird berechnet", substring = true)

            bicycleGate.complete(Unit)
            waitForDuration("modeBicycle", "20\u00A0Min.")
            compose.onNodeWithTag("routeDuration").assertIsDisplayed().assertTextEquals("20 Min.")
            // The others are still loading.
            duration("modeTransit").assertTextEquals("…")
            duration("modeCar").assertTextEquals("…")
            duration("modeWalk").assertTextEquals("…")

            transitGate.complete(Unit)
            waitForDuration("modeTransit", "45\u00A0Min.")
            carGate.complete(Unit)
            waitForDuration("modeCar", "außerhalb")
            compose.onNodeWithTag("modeCar").assertContentDescriptionContains("außerhalb", substring = true)
            walkGate.complete(Unit)
            waitForDuration("modeWalk", "zu weit")
            compose.onNodeWithTag("modeWalk").assertContentDescriptionContains("zu weit", substring = true)
            duration("modeBicycle").assertTextEquals("20\u00A0Min.")
            duration("modeTransit").assertTextEquals("45\u00A0Min.")

            // Switching shows what is there and asks nothing again.
            compose.onNodeWithTag("modeTransit").performClick()
            compose.onNodeWithTag("modeTransit").assertIsSelected()
            compose.onNodeWithTag("connection").assertIsDisplayed()
            compose.onNodeWithTag("routeLoading").assertDoesNotExist()
            compose.onNodeWithTag("modeCar").performClick()
            compose.onNodeWithTag("routeError").assertIsDisplayed().assertTextEquals(carRefusal.userMessage)
            compose.onNodeWithTag("changeDestination").scrolledToWhere(scenario.across()).assertIsDisplayed()
            compose.onNodeWithTag("startNavigation").assertDoesNotExist()
            compose.onNodeWithTag("modeBicycle").performClick()
            compose.onNodeWithTag("routeDuration").assertTextEquals("20 Min.")
            compose.onNodeWithTag("startNavigation").assertTextContains("Begleiten", substring = true)
            assertEquals(1, bicycles.size)
            assertEquals(1, transits.get())
            assertEquals(1, cars.get())
            assertEquals(1, walks.get())

            // The selected field is a frame in ink on the ground, not a second filled black part beside "Begleiten"; it is as
            // large as the others.
            val palette = paletteOf(scenario)
            for (tag in MODE_FIELDS) {
                compose.onNodeWithTag(tag).performClick()
                compose.onNodeWithTag(tag).assertIsSelected()
                compose.assertFrame(tag, palette)
                val sizes = MODE_FIELDS.map { compose.onNodeWithTag(it).getUnclippedBoundsInRoot() }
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
        everyModeAnswers()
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
            compose.waitUntil(5_000) { bicycles.size == 2 && transits.get() == 2 && cars.get() == 2 && walks.get() == 2 }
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
            assertEquals(2, walks.get())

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
        everyModeAnswers()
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

private val MODE_FIELDS = listOf("modeTransit", "modeBicycle", "modeWalk", "modeCar")
