package de.quervia.app

import android.graphics.Bitmap
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.core.app.ActivityScenario
import de.quervia.app.data.LocationOutcome
import de.quervia.app.transit.PassedStop
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.TransitStop
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * What the guidance says at larger fonts, in the app itself with an empty box in the map's place: names, times and facts stand
 * whole, and lines break where they may.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [34], application = JvmApplication::class, qualifiers = PHONE_UPRIGHT)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
internal class TransitGuidanceTextTest(private val heldAcross: Boolean) : TransitGuidanceTestBase() {
    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "held across: {0}")
        fun held() = HELD_BOTH_WAYS
    }

    @Before fun hold() = holdPhone(heldAcross)

    /** The tram 16 from the same stop to Friesenplatz, then the tram 5 from there: an offer with a further ride after "dann". */
    private fun laterWithATransfer(): TransitConnection {
        fun i(hour: Int, minute: Int): Instant = at(hour, minute).toInstant()
        val planned = connection()
        val friesen = TransitStop("Friesenplatz", null, "nv:f")
        return TransitConnection(
            i(7, 58),
            i(8, 33),
            listOf(
                planned.legs[0].copy(arrival = i(8, 13)),
                planned.legs[1].copy(
                    line = "16",
                    headsign = "Niehl",
                    to = friesen,
                    departure = i(8, 13),
                    arrival = i(8, 20),
                    points = listOf(stopPoint, friesenplatz),
                    stops = listOf(PassedStop("Gottesweg", gottesweg, i(8, 16))),
                    trip = "nv:t9"
                ),
                planned.legs[1].copy(
                    line = "5",
                    headsign = "Sparkasse Am Butzweilerhof",
                    from = friesen,
                    departure = i(8, 22),
                    arrival = i(8, 32),
                    points = listOf(friesenplatz, end),
                    stops = emptyList(),
                    trip = "nv:t10"
                ),
                planned.legs[2].copy(departure = i(8, 32), arrival = i(8, 33))
            )
        )
    }

    /** At each of the system's font [scales], runs [check] on a guidance of its own, from two minutes before the walk starts. */
    private fun guidedAt(vararg scales: String, check: (ActivityScenario<MainActivity>) -> Unit) = atFontScales(*scales) {
        now = at(7, 58)
        asked.clear()
        searches.clear()
        guided(check)
    }

    /**
     * At 1.3 times the font size the band of the next stops in the vehicle keeps the stop to get off at and the next stop whole;
     * the stop passed last makes room first, where before it was cut short ("Zollstockgü…").
     */
    @Test fun atLargerFontTheBandKeepsTheStopToGetOffAtWhole() = guidedAt("1.3") { scenario ->
        compose.waitUntil(5_000) { asked.isNotEmpty() }
        now = at(8, 5)
        fixes.trySend(LocationOutcome.Fix(at0805, 8f, false))
        waitForText("maneuverDistance", "Noch 3 Halte")
        stops().assertContentDescriptionEquals("Nächste Halte: Gottesweg, Friesenplatz. Aussteigen: Ebertplatz, 1\u00A0Min. später")
        // Upright the short band, across the stops one below the other: the same names, whole.
        val band = if (across()) "stopColumn" else "nextStops"
        compose.onNodeWithTag("${band}Exit", useUnmergedTree = true).assertTextEquals("Ebertplatz")
        cutShort("${band}Exit")?.let { fail("Ausstieg gekürzt: $it") }
        // In the order they stand: the row holding the vehicle is drawn over its neighbours, which also moves it last among them.
        val down = across()
        val between = compose.onAllNodesWithTag("${band}Stop", useUnmergedTree = true).fetchSemanticsNodes()
            .sortedBy { if (down) it.positionInRoot.y else it.positionInRoot.x }
        assertEquals("Gottesweg", between.first().config[androidx.compose.ui.semantics.SemanticsProperties.Text].joinToString())
        cutShort(between.first())?.let { fail("Nächster Halt gekürzt: $it") }
        // The passed stop is either gone or whole, never "Zollstockgü…".
        if (compose.onAllNodesWithTag("${band}Passed", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()) {
            cutShort("${band}Passed")?.let { fail("Gefahrener Halt gekürzt: $it") }
        }
        // Across, the exit is in view without scrolling, and the foot with the arrival and "Beenden" stays below the rows.
        assertWholeInView("${band}Exit")
        if (across()) {
            val rows = rowsArea()
            val window = compose.onNodeWithTag("guidanceColumn").fetchSemanticsNode().boundsInRoot
            listOf("navigationArrival", "stopNavigation").forEach { tag ->
                val node = compose.onNodeWithTag(tag).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
                assertTrue(
                    "$tag $node nicht ganz unter den Zeilen $rows in $window",
                    node.top >= rows.second - 1 && node.bottom <= window.bottom + 1
                )
            }
            // At 1.3 times the font size the head still stands whole above the rows, at the upright size where needed.
            assertWholeOnScreen("maneuverDistance")
        }
    }

    /**
     * The current step stays in view with the open course: upright the head above it; across, where the course takes the whole
     * column below the status bar, where the rider is in the course, whole, with its close button fixed above it.
     */
    private fun assertTheStepInViewWithTheCourse(scenario: ActivityScenario<MainActivity>) {
        if (across()) {
            compose.onAllNodesWithTag("maneuver").assertCountEquals(0)
            compose.onAllNodesWithTag("guidanceFoot").assertCountEquals(0)
            val sheet = compose.onNodeWithTag("timelineSheet").fetchSemanticsNode().positionInRoot.y
            assertTrue("Verlauf beginnt bei $sheet unter der Statusleiste", sheet >= statusBarHeight(scenario) - 1)
            assertWholeInView("hereMarker")
            compose.onNode(hasTestTag("closeTimeline") and !hasAnyAncestor(hasTestTag("timeline"))).assertIsDisplayed()
            return
        }
        assertTrue(
            compose.onNodeWithTag("maneuver").getUnclippedBoundsInRoot().bottom <=
                compose.onNodeWithTag("timelineSheet").getUnclippedBoundsInRoot().top
        )
    }

    /**
     * Across, the departure strip stands whole above the foot, its delay included: where it does not fit below the head, the head
     * scrolls with it, while the band stays in the foot.
     */
    private fun assertTheDelayStandsAboveTheFoot() {
        compose.waitForIdle()
        compose.onNodeWithTag("guidanceBand").assertIsDisplayed()
        compose.onNodeWithTag("thenManeuver").inColumn()
        compose.waitForIdle()
        val later = compose.onNodeWithTag("departureCountdown", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val foot = compose.onNodeWithTag("guidanceFoot").getUnclippedBoundsInRoot()
        assertTrue("„später“ $later, Fuß $foot", later.bottom <= foot.top)
        cutShort("departureCountdown")?.let { fail("Verspätung gekürzt: $it") }
    }

    /**
     * At twice the font size the time of arrival stays on one line, and the open course leaves the current step in view: upright
     * below the head, across in the course that takes the column.
     */
    @Test fun atTwiceTheFontSizeTheCourseLeavesTheStepAndTheArrivalReadable() = guidedAt("2.0") { scenario ->
        compose.waitUntil(5_000) { asked.isNotEmpty() }
        fixes.trySend(LocationOutcome.Fix(home, 8f, false))
        waitForText("maneuverText", "Zur Haltestelle Zollstockgürtel")
        if (across()) assertTheDelayStandsAboveTheFoot()
        assertEquals(1, lineCount("navigationArrival"))
        cutShort("navigationArrival")?.let { fail("Ankunft gekürzt: $it") }
        compose.onNodeWithTag("navigationArrival").assertTextEquals("08:24")
        // What remains below the arrival stands whole, wrapped below it where it must.
        compose.onNodeWithTag("navigationRemaining", useUnmergedTree = true).assertTextContains("Min.", substring = true)
        cutShort("navigationRemaining")?.let { fail("Restzeit gekürzt: $it") }
        assertTheFootControlsKeepTheirWords()
        compose.onNodeWithTag("showTimeline").inColumn().performClick()
        compose.onNodeWithTag("timelineSheet").inColumn().assertIsDisplayed()
        assertTheStepInViewWithTheCourse(scenario)
        // Upright the foot stays below the open steps; across they cover it.
        if (!across()) assertTheFootControlsKeepTheirWords()
        // The search by hand stands at the top of the open steps, and the course below it keeps a height of its own.
        compose.onNodeWithTag("replanTransit").inColumn().assertIsDisplayed()
        compose.onNodeWithTag("timeline").inColumn().assertIsDisplayed()
    }

    /**
     * At a larger font the rows of facts wrap: in the vehicle, at „Gleich aussteigen“ and in the open steps no line begins or
     * ends with „·“; the dot goes where the line wraps.
     */
    @Test fun atALargerFontNoLineBeginsOrEndsWithTheDot() = guidedAt("1.3") { scenario ->
        val wrapped = mutableSetOf<String>()
        compose.waitUntil(5_000) { asked.isNotEmpty() }
        fixes.trySend(LocationOutcome.Fix(home, 8f, false))
        waitForText("maneuverText", "Zur Haltestelle Zollstockgürtel")
        assertNoDotAtBreakIn(scenario, wrapped)

        now = at(8, 5)
        fixes.trySend(LocationOutcome.Fix(at0805, 8f, false))
        waitForText("maneuverDistance", "Noch 3 Halte")
        assertNoDotAtBreakIn(scenario, wrapped)
        compose.onNodeWithTag("showTimeline").inColumn().performClick()
        compose.onNodeWithTag("timelineSheet").inColumn().assertIsDisplayed()
        assertNoDotAtBreakIn(scenario, wrapped)
        compose.onNodeWithTag("closeTimeline").inColumn().performClick()

        now = at(8, 21)
        fixes.trySend(LocationOutcome.Fix(at0821, 8f, false))
        waitForText("maneuverDistance", "Gleich aussteigen")
        compose.onNodeWithTag("maneuverText").assertTextEquals("Nächster Halt: Ebertplatz ·\u00A008:23 ·\u00A0dein Ziel")
        assertNoDotAtBreakIn(scenario, wrapped)
        // Without a wrapped row of facts the checks above would hold for any joining.
        assertTrue("kein Text mit „·“ bricht um", wrapped.isNotEmpty())
    }

    /** No line on screen begins or ends with „·“; texts joined by it that wrap onto more lines are added to [wrapped]. */
    private fun assertNoDotAtBreakIn(scenario: ActivityScenario<MainActivity>, wrapped: MutableSet<String>) {
        compose.waitForIdle()
        lateinit var activity: MainActivity
        scenario.onActivity { activity = it }
        assertNoDotAtBreak(activity)
        compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), useUnmergedTree = true)
            .fetchSemanticsNodes()
            .flatMap { node ->
                mutableListOf<TextLayoutResult>().also {
                    node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(
                        it
                    )
                }
            }
            .filter { layout -> layout.lineCount > 1 && layout.layoutInput.text.text.let { "·" in it || "\n" in it } }
            .forEach { wrapped += it.layoutInput.text.text }
    }

    /**
     * At twice the font size "Schritte" open in the tram: a line the sheet's lower edge would cut is not drawn until scrolled to,
     * never cut through its letters, upright and across.
     */
    @Test fun atTwiceTheFontSizeTheStepsCutNoLineThroughItsLetters() = atFontScales("2.0") {
        now = at(7, 58)
        guided { scenario ->
            val surface = paletteOf(scenario).surface.toArgb()
            fixes.trySend(LocationOutcome.Fix(stopPoint, 8f, false))
            waitForText("maneuverText", "Richtung Merkenich ·\u00A0Gleis\u00A01")
            now = at(8, 5)
            fixes.trySend(LocationOutcome.Fix(at0805, 8f, false))
            waitForText("maneuverDistance", "Noch 3 Halte")
            for (across in listOf(false, true)) {
                compose.turnTo(scenario, across)
                if (compose.onAllNodesWithTag("timeline").fetchSemanticsNodes().isEmpty()) {
                    compose.onNodeWithTag("showTimeline").inColumn().performClick()
                }
                compose.waitUntil(5_000) { compose.onAllNodesWithTag("timeline").fetchSemanticsNodes().isNotEmpty() }
                compose.waitForIdle()
                assertNoLineCutThroughItsLetters("across=$across", "timeline", surface)
                scrollALineOntoTheEnd("across=$across", "timeline")
                assertNoLineCutThroughItsLetters("across=$across, gescrollt", "timeline", surface)
            }
        }
    }

    /** The text laid out in [container]. */
    private fun textsIn(container: String) =
        compose.onAllNodes(hasAnyAncestor(hasTestTag(container)), useUnmergedTree = true).fetchSemanticsNodes()
            .filter { SemanticsActions.GetTextLayoutResult in it.config && it.layoutInfo.isPlaced }

    /**
     * Scrolls [container] until its lower edge runs through the middle of a line, where a mere fade would leave the upper half of
     * the letters to be seen.
     */
    private fun scrollALineOntoTheEnd(what: String, container: String) {
        val lane = compose.onNodeWithTag(container)
        val middles = {
            textsIn(container).flatMap { node ->
                val layouts = mutableListOf<TextLayoutResult>()
                node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
                layouts.take(1).flatMap { layout ->
                    (0 until layout.lineCount).map { node.positionInRoot.y + (layout.getLineTop(it) + layout.getLineBottom(it)) / 2 }
                }
            }
        }
        val end = lane.fetchSemanticsNode().boundsInRoot.bottom
        val next = middles().filter { it > end }.min()
        lane.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, next - end) }
        compose.waitForIdle()
        assertTrue("$what: keine Zeile auf der Unterkante $end: ${middles()}", middles().any { kotlin.math.abs(it - end) <= 1 })
    }

    /**
     * Every line of text in [container] that its lower edge cuts is covered whole in the [surface] colour: what of it lies inside
     * shows no letter. Pixels, as the cover is drawn, not laid out.
     */
    private fun assertNoLineCutThroughItsLetters(what: String, container: String, surface: Int) {
        val bounds = { compose.onNodeWithTag(container).fetchSemanticsNode().boundsInRoot }
        val places = { bounds() to textsIn(container).map { Triple(it.id, it.positionInRoot, it.size) } }
        lateinit var image: Bitmap
        // The sheet scrolls again as its sizes settle; picture and places belong together only where nothing moved in between.
        compose.waitUntil(5_000) {
            val before = places()
            image = compose.onRoot().captureToImage().asAndroidBitmap()
            places() == before
        }
        val view = bounds()
        assertEquals("$what: Inhalt am Ursprung des Fensters", Offset.Zero, compose.onRoot().fetchSemanticsNode().positionInWindow)
        textsIn(container).forEach { node ->
            val layouts = mutableListOf<TextLayoutResult>()
            node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
            val layout = layouts.firstOrNull() ?: return@forEach
            val top = node.positionInRoot.y
            val left = node.positionInRoot.x
            for (line in 0 until layout.lineCount) {
                val from = top + layout.getLineTop(line)
                val to = top + layout.getLineBottom(line)
                if (from >= view.bottom - 1 || to <= view.bottom + 1 || to <= view.top) continue
                val xs = (
                    left + layout.getLineLeft(
                        line
                    )
                    ).toInt() until (left + layout.getLineRight(line)).toInt().coerceAtMost(image.width)
                val ys = maxOf(from, view.top).toInt() until view.bottom.toInt().coerceAtMost(image.height)
                val inked = ys.flatMap { y -> xs.filter { x -> !sameColour(image.getPixel(x, y), surface) }.map { x -> x to y } }
                val ink = inked.size
                val seen = (inked.take(1) + inked.takeLast(1)).joinToString { (x, y) -> "($x,$y) #%08X".format(image.getPixel(x, y)) }
                val foot = compose.onAllNodesWithTag("guidanceFoot").fetchSemanticsNodes().firstOrNull()?.boundsInRoot
                var lane = node.parent
                while (lane != null && SemanticsProperties.VerticalScrollAxisRange !in lane.config) lane = lane.parent
                val range = lane?.config?.get(SemanticsProperties.VerticalScrollAxisRange)
                val sheet = compose.onNodeWithTag("timelineSheet").fetchSemanticsNode()
                assertEquals(
                    "$what: Zeile ${line + 1} von „${layout.layoutInput.text}“ ($from–$to) am unteren Rand von $view angeschnitten; " +
                        "Bildlauf ${lane?.boundsInRoot} (${lane?.size}) bei ${range?.value?.invoke()} von ${range?.maxValue?.invoke()}, " +
                        "Blatt ${sheet.boundsInRoot} (${sheet.size}), Fuß $foot; Tinte $seen gegen #%08X".format(surface),
                    0,
                    ink
                )
            }
        }
    }

    /**
     * "an 08:36 · 7 Min. später · dann [18]": the dot before "dann" is the same joint as the dot between the facts, as wide and
     * right after them.
     */
    @Test fun theOffersCostHasOneKindOfDot() {
        cancelled = setOf("nv:t1")
        replacement = laterWithATransfer()
        guidedAt("1.0", "1.3", "2.0") { scenario ->
            compose.turnTo(scenario, across = false)
            bringAbout(Break.CANCELLED)
            compose.waitUntil(
                5_000
            ) { compose.onAllNodesWithTag("offerThenJoint", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
            compose.waitForIdle()
            compose.onNodeWithTag("offerThenJoint", useUnmergedTree = true).assertIsDisplayed()
            compose.onNodeWithTag("offerThen", useUnmergedTree = true).assertIsDisplayed()
            val (between, before) = compose.offerCostJoints()
            assertEquals("the dot between the facts $between px, the one before „dann“ $before px", between, before, 1f)
        }
    }

    /**
     * At twice the font size "dann" and the pill of the ride after it share a line in the offer's cost, wherever the line wraps.
     */
    @Test fun atTwiceTheFontSizeDannAndItsPillStayTogether() {
        cancelled = setOf("nv:t1")
        replacement = laterWithATransfer()
        now = at(7, 58)
        atFontScales("2.0") {
            guided { scenario ->
                compose.turnTo(scenario, across = false)
                bringAbout(Break.CANCELLED)
                compose.waitUntil(
                    5_000
                ) { compose.onAllNodesWithTag("offerThen", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithTag("offerThen", useUnmergedTree = true).assertIsDisplayed()
                val word = compose.onNode(hasText("dann") and hasAnyAncestor(hasTestTag("offerThen")), useUnmergedTree = true)
                    .fetchSemanticsNode().boundsInRoot
                val pill = compose.onNode(hasTestTag("lineBadge") and hasAnyAncestor(hasTestTag("offerThen")), useUnmergedTree = true)
                    .fetchSemanticsNode().boundsInRoot
                assertTrue("„dann“ $word und Pille $pill nicht in einer Zeile", pill.center.y in word.top..word.bottom)
                assertTrue("Pille $pill nicht rechts von „dann“ $word", pill.left >= word.right)
            }
        }
    }
}

/**
 * In the offer's cost beside "dann": the width of the first dot between its facts as drawn, and of the dot before "dann", both
 * from where the text before them ends; px.
 */
private fun SemanticsNodeInteractionsProvider.offerCostJoints(): Pair<Float, Float> {
    val costNode = onNode(hasAnyAncestor(hasTestTag("offerCost")) and hasText("an ", substring = true), useUnmergedTree = true)
        .fetchSemanticsNode()
    val layouts = mutableListOf<TextLayoutResult>()
    costNode.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
    val cost = layouts.single()
    val shown = cost.layoutInput.text.text
    val joint = Regex("""[ \u00A0]·[ \u00A0]""").find(shown) ?: error("no dot in „$shown“")
    val between = cost.getHorizontalPosition(joint.range.last + 1, true) - cost.getHorizontalPosition(joint.range.first, true)
    val end = costNode.positionInRoot.x + cost.getLineRight(cost.lineCount - 1)
    val dot = onNodeWithTag("offerThenJoint", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
    val then = onNodeWithTag("offerThen", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
    assertTrue("the dot before „dann“ $dot right after the cost ending at $end", kotlin.math.abs(dot.left - end) <= 1f)
    return between to (then.left - end)
}
