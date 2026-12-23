package de.quervia.app

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso
import de.quervia.app.data.LocationAccess
import de.quervia.app.data.LocationOutcome
import de.quervia.app.data.LocationSource
import de.quervia.app.data.MapPoint
import de.quervia.app.data.PlaceDetails
import de.quervia.app.data.PlanningService
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The header and the switch across, in the app itself with an empty box in the map's place. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [34], application = JvmApplication::class, qualifiers = PHONE_UPRIGHT)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
internal class ModeSwitchLayoutTest(private val heldAcross: Boolean) : ModeSwitchTestBase() {
    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "held across: {0}")
        fun held() = HELD_BOTH_WAYS
    }

    @Before fun hold() = holdPhone(heldAcross)

    @Test fun acrossThePlanningStillLeavesTheMapRoom() {
        listOf(bicycleGate, transitGate, carGate).forEach { it.complete(Unit) }
        for (scale in listOf("1.0", "1.3", "2.0")) {
            setFontScale(scale)
            planningLeavesTheMapRoom()
        }
    }

    private fun planningLeavesTheMapRoom() {
        val scenario = launchAndChoose()
        try {
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("routeDuration").fetchSemanticsNodes().isNotEmpty() }
            // Upright too the way to the place is the header's "i", not a band between the map and the panel.
            assertTheWayToThePlace(compose.headerHasMenu(), regional = false)
            compose.turnTo(scenario, across = true)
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

    /**
     * Across the list leads again. In the column the destination's place has no line of its own: the header says whether it
     * is open and its "i" opens the place view, back returns to the planning. The line with the time, "Nur Nahverkehr" and "Früher"
     * stays one line, also at 1.3 times the font size, "Früher" at its right end. Below it stand two whole connections and the start
     * of a third. At 1.3 the list opens with two whole connections and the time row scrolled out above them.
     */
    @Test fun acrossTheListLeadsWithThePlaceInTheHeaderAndOneLineAboveTheConnections() {
        acrossFixture()
        regionalOffered = true
        for (scale in listOf("1.0", "1.3")) checkListAcross(scale)
    }

    private fun checkListAcross(scale: String) {
        setFontScale(scale)
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            compose.turnTo(scenario, across = true)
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

            compose.onNodeWithTag("mapConnection").assertIsDisplayed()
            assertTrue("Kartenzeiten außerhalb der Liste", bounds("map").contains(bounds("mapConnection").center))
            compose.assertInitialConnections(density(scenario), scale)
            if (large) compose.onNodeWithTag("transitHeaderLine").performScrollTo()
            compose.assertTimeLine(scale, large)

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
        for (scale in listOf("1.0", "1.3")) {
            setFontScale(scale)
            val scenario = ActivityScenario.launch(MainActivity::class.java)
            try {
                compose.turnTo(scenario, across = true)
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
            fromText == "von Mein Standort · Radius 10\u00A0m" || fromText == "von Mein Standort"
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

    private fun assertWithinVertically(outer: String, inner: String) {
        val o = bounds(outer)
        val i = compose.onNodeWithTag(inner).fetchSemanticsNode().boundsInWindow
        assertTrue(
            "$inner $i liegt nicht in $outer $o",
            i.top >= o.top - 1f && i.bottom <= o.bottom + 1f && i.left >= o.left - 1f && i.right <= o.right + 1f
        )
    }
}

/** Top and bottom of a node in the window, not cut by the scrolling list it stands in. */
private fun span(node: androidx.compose.ui.semantics.SemanticsNode) = node.positionInWindow.y to node.positionInWindow.y + node.size.height

private fun ComposeTestRule.assertInitialConnections(density: Float, scale: String) {
    // The connections between the header and the switch.
    val top = onNodeWithTag("routeBar").fetchSemanticsNode().boundsInWindow.bottom
    val bottom = onNodeWithTag("modeSwitch").fetchSemanticsNode().boundsInWindow.top
    val rows = onAllNodesWithTag("connection").fetchSemanticsNodes().map { span(it) }
    val whole = rows.count { (t, b) -> t >= top - 1f && b <= bottom + 1f }
    assertTrue("Nur $whole ganze Verbindungen bei Schrift $scale: $rows zwischen $top und $bottom", whole >= 2)
    if (scale == "1.0") {
        // Of the third, more than its padding: the start of its times.
        val cut = 20 * density
        assertTrue(
            "Von der dritten Verbindung weniger als 20 dp zu sehen: ${rows[2]} bis $bottom",
            rows[2].first < bottom - cut
        )
    }
}

private fun ComposeTestRule.assertTimeLine(scale: String, large: Boolean) {
    // One line: the time, "Nur Nahverkehr" (with large type in "⋮") and "Früher" side by side, "Früher" at the right end.
    val line = onNodeWithTag("transitHeaderLine").fetchSemanticsNode().boundsInWindow
    val parts = listOfNotNull(
        "transitTime",
        "regionalOnly".takeIf { !large },
        "earlierConnections"
    ).map { onNodeWithTag(it).fetchSemanticsNode() }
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
    assertEquals(
        "„Früher“ am rechten Ende (Schrift $scale)",
        line.right,
        onNodeWithTag("earlierConnections").fetchSemanticsNode().boundsInWindow.right,
        2f
    )
    onNodeWithTag("earlierConnections").assertIsDisplayed()
}
