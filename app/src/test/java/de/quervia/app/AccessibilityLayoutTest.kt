package de.quervia.app

import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import de.quervia.app.map.MAP_ATTRIBUTION
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The planning's layout across and at larger fonts, in the app itself with an empty box in the map's place. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = JvmApplication::class, qualifiers = PHONE_UPRIGHT)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
internal class AccessibilityLayoutTest : AccessibilityTestBase() {
    /** Opens the app at the system's font [scale], runs [check] on it and closes it upright. */
    private fun opened(scale: String, check: (ActivityScenario<MainActivity>) -> Unit) {
        setFontScale(scale)
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription("Karte bereit").fetchSemanticsNodes().isNotEmpty() }
            check(scenario)
        } finally {
            scenario.closeUpright()
        }
    }

    /** As [opened], with the trip from Bonn to Köln Zoo planned by bicycle. */
    private fun planned(scale: String, check: (ActivityScenario<MainActivity>) -> Unit) = opened(scale) { scenario ->
        compose.searchAndPick("destinationField", "Köln Zoo")
        compose.searchAndPick("startField", "Bonn UN Campus")
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("routeDuration").fetchSemanticsNodes().isNotEmpty() }
        check(scenario)
    }

    /**
     * Across at 1.3 times the font size the panel below the fields is hardly higher than "Hinweise". A tap on it brings the
     * notes into view, the first of them whole, instead of folding them out below the panel's edge with only the arrow turning.
     */
    @Test fun acrossWithALargeFontTheOpenedNotesComeIntoView() = opened("1.3") { scenario ->
        compose.turnTo(scenario, across = true)
        // Only the destination: the fields stay open above the panel, which leaves it low.
        compose.searchAndPick("destinationField", "Köln Zoo")
        compose.onNodeWithTag("modeTransit").performClick()
        compose.onNodeWithTag("planColumn").assertIsDisplayed()
        compose.onNodeWithTag("routeNotes").performScrollTo().performClick()
        compose.waitForIdle()
        // Measured unclipped: the whole first note within the panel's window.
        val notice = compose.onNodeWithTag("scheduleNotice").assertIsDisplayed().fetchSemanticsNode().let {
            it.positionInRoot.y to it.positionInRoot.y + it.size.height
        }
        val panel = compose.onNodeWithTag(
            "routePanel"
        ).fetchSemanticsNode().let { it.positionInRoot.y to it.positionInRoot.y + it.size.height }
        assertTrue("first note $notice whole in the panel $panel", notice.first >= panel.first && notice.second <= panel.second)
    }

    /**
     * Across at 1.3 times the font size the page about Quervia covers the whole screen, its bar stays whole and every row can be
     * scrolled to and tapped at its full height; back returns to the column.
     */
    @Test fun acrossWithALargeFontTheAboutPageKeepsEveryRowReachable() = opened("1.3") { scenario ->
        compose.turnTo(scenario, across = true)
        compose.onNodeWithTag("planColumn").assertIsDisplayed()
        compose.onNodeWithTag("destinationField").performClick()
        compose.onNodeWithTag("aboutQuervia").performScrollTo().performClick()
        val root = compose.onRoot().fetchSemanticsNode().size
        val page = compose.onNodeWithTag("aboutScreen").assertIsDisplayed().fetchSemanticsNode().size
        assertEquals("the page covers column and map", root, page)
        val density = compose.onRoot().fetchSemanticsNode().layoutInfo.density.density
        for (tag in listOf("aboutSource", "aboutImprint", "aboutPrivacy")) {
            val row = compose.onNodeWithTag(tag).performScrollTo().assertIsDisplayed().assertHasClickAction().fetchSemanticsNode()
            assertTrue("$tag is lower than 44 dp", row.size.height >= 44 * density - 1)
        }
        compose.onAllNodesWithTag("aboutDataSource").onLast().performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("closeAbout").assertIsDisplayed()
        compose.onNodeWithText("Über Quervia").assertIsDisplayed()
        assertEquals(emptyList<String>(), unnamedControls())
        compose.onNodeWithTag("closeAbout").performClick()
        compose.onNodeWithTag("aboutScreen").assertDoesNotExist()
        compose.onNodeWithTag("searchList").assertIsDisplayed()
    }

    @Test fun acrossAtLargeTypeTwoConnectionsStandWholeAboveTheSwitch() = planned("1.3") { scenario ->
        compose.turnTo(scenario, across = true)
        compose.onNodeWithTag("modeTransit").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("connection").fetchSemanticsNodes().size == 2 }
        compose.waitForIdle()
        val list = compose.onNodeWithTag("connectionList").fetchSemanticsNode().boundsInRoot
        for (row in compose.onAllNodesWithTag("connection").fetchSemanticsNodes()) {
            val top = row.positionInRoot.y
            val bottom = top + row.size.height
            assertTrue("Connection $top..$bottom outside $list", top >= list.top - 1 && bottom <= list.bottom + 1)
        }
        assertLaterButtonWholeOrHidden(list.bottom)
        compose.transitTimeInView().assertIsDisplayed()
        compose.onNodeWithTag("earlierConnections").assertIsDisplayed()
    }

    private fun assertLaterButtonWholeOrHidden(bottom: Float) {
        val button = compose.onNodeWithTag("laterConnections").fetchSemanticsNode()
        val top = button.positionInRoot.y
        val fade = with(button.layoutInfo.density) { de.quervia.app.ui.MORE_BELOW.toPx() }
        if (top >= bottom || top + button.size.height <= bottom - fade) return

        // Semantics still expose covered content, so check the pixels where the label and chevron would be.
        val image = compose.onRoot().captureToImage().asAndroidBitmap()
        val left = button.positionInRoot.x.toInt()
        for (y in top.toInt() until bottom.toInt()) {
            val ground = image.getPixel(left, y)
            assertTrue("Partly visible later button at y=$y", (left until left + button.size.width).all { image.getPixel(it, y) == ground })
        }
    }

    /**
     * Across at twice the font size the column still shows one whole connection between its head and the switch, and no field
     * of the switch breaks its duration: the fields stay at 1.3 there.
     */
    @Test fun acrossAtTwiceTheFontSizeTheListKeepsAWholeConnectionAndTheDurationsWhole() = planned("2.0") { scenario ->
        compose.turnTo(scenario, across = true)
        compose.onNodeWithTag("modeTransit").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("connection").fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
        val list = compose.onNodeWithTag("connectionList").fetchSemanticsNode().boundsInRoot
        val switch = compose.onNodeWithTag("modeSwitch").fetchSemanticsNode().boundsInRoot
        val first = compose.onAllNodesWithTag("connection").fetchSemanticsNodes().first()
        val top = first.positionInRoot.y
        val bottom = top + first.size.height
        assertTrue(
            "erste Verbindung $top..$bottom, Liste ${list.top}..${list.bottom}, Umschalter ab ${switch.top}",
            top >= list.top - 1 && bottom <= switch.top + 1
        )
        for (tag in listOf("modeTransit", "modeBicycle", "modeCar")) {
            val lines = mutableListOf<androidx.compose.ui.text.TextLayoutResult>().also {
                compose.onNodeWithTag("${tag}Duration", useUnmergedTree = true).fetchSemanticsNode()
                    .config[SemanticsActions.GetTextLayoutResult].action?.invoke(it)
            }.single().lineCount
            assertEquals("$tag: Dauer in einer Zeile", 1, lines)
        }
        compose.onNodeWithTag("modeBicycleDuration", useUnmergedTree = true).assertTextEquals("1\u00A0Std. 34\u00A0Min.")
        assertStartNotCut()
        // The destination in the head wraps rather than being cut.
        val title = mutableListOf<androidx.compose.ui.text.TextLayoutResult>().also {
            compose.onNodeWithTag("routeTitle", useUnmergedTree = true).fetchSemanticsNode()
                .config[SemanticsActions.GetTextLayoutResult].action?.invoke(it)
        }.single()
        cutShort(title)?.let { fail("Ziel im Kopf gekürzt: $it") }
    }

    /**
     * Across at twice the font size, the marked connection scrolled so that only a sliver of it stands above the switch, less than
     * half its first line: that sliver is covered with the list's ground, its bar with it, so no bar stands at full strength
     * where its row's words are faded out. Before, the bar stood as a stray mark above the faded row.
     */
    @Test fun acrossAtTwiceTheFontSizeTheMarkedRowsBarGoesWithItsRow() = planned("2.0") { scenario ->
        compose.turnTo(scenario, across = true)
        compose.onNodeWithTag("modeTransit").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("markedConnection").fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
        val density = InstrumentationRegistry.getInstrumentation().targetContext.resources.displayMetrics.density
        val list = compose.onNodeWithTag("connectionList")
        val viewport = list.fetchSemanticsNode().boundsInRoot
        // The marked row's top a few pixels above where the fade over the list's end begins.
        val target = viewport.bottom - 24 * density - 4 * density
        val top = compose.onNodeWithTag("markedConnection").fetchSemanticsNode().positionInRoot.y
        list.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, top - target) }
        compose.waitForIdle()
        val marked = compose.onNodeWithTag("markedConnection").fetchSemanticsNode()
        val times = compose.onAllNodes(hasTestTag("connectionTimes") and hasAnyAncestor(hasTestTag("markedConnection")), true)
            .fetchSemanticsNodes().single()
        val middle = times.positionInRoot.y + times.size.height / 2f
        val rowTop = marked.positionInRoot.y
        assertTrue(
            "Zeile nicht als Streifen über dem Ende: Zeile ab $rowTop, erste Zeile Mitte $middle, Liste bis ${viewport.bottom}",
            rowTop < viewport.bottom && middle > viewport.bottom - 12 * density
        )
        val image = compose.onRoot().captureToImage().asAndroidBitmap()
        val x = (marked.positionInRoot.x + 2 * density).toInt()
        val dark = (rowTop.toInt().coerceAtLeast(viewport.top.toInt()) until viewport.bottom.toInt()).filter { y ->
            val pixel = image.getPixel(x, y)
            android.graphics.Color.red(pixel) < 200
        }
        assertEquals("Balken der markierten Zeile sichtbar bei y", emptyList<Int>(), dark)
    }

    /**
     * At twice the font size the sources line of the map above the connections, or the "i" in its place, covers less than a
     * tenth of the map, upright and across; the "i" opens the full text.
     */
    @Test fun atTwiceTheFontSizeTheSourcesCoverLittleOfTheListsMap() = planned("2.0") { scenario ->
        compose.onNodeWithTag("modeTransit").performClick()
        for (across in listOf(false, true)) {
            compose.turnTo(scenario, across)
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("connection").fetchSemanticsNodes().isNotEmpty() }
            compose.waitForIdle()
            val map = compose.onNodeWithTag("map").fetchSemanticsNode().boundsInRoot
            val sources = compose.onNodeWithTag("mapAttribution").fetchSemanticsNode()
            val covered = sources.size.width.toFloat() * sources.size.height
            assertTrue(
                "across=$across: Quellen ${sources.boundsInRoot} außerhalb der Karte $map",
                map.contains(sources.boundsInRoot.center)
            )
            assertTrue("across=$across: Quellen decken $covered von ${map.width * map.height}", covered * 10 < map.width * map.height)
            val sign = sources.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().contains("Quellen der Karte")
            if (sign) {
                compose.onNodeWithTag("mapAttribution").performClick()
                compose.onNode(hasText(MAP_ATTRIBUTION) and hasAnyAncestor(hasTestTag("mapAttributionText"))).assertIsDisplayed()
                compose.onNodeWithText("Schließen").performClick()
                compose.onNodeWithTag("mapAttributionText").assertDoesNotExist()
            } else {
                compose.onNodeWithText(MAP_ATTRIBUTION).assertIsDisplayed()
            }
        }
    }
}
