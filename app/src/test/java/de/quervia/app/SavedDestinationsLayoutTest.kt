package de.quervia.app

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import de.quervia.app.data.MapPoint
import de.quervia.app.data.PreferencesDestinationStore
import de.quervia.app.data.SavedDestinations
import de.quervia.app.planner.Endpoint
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
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private val COORDINATES = Regex("""\d+\.\d{3}, \d+\.\d{3}""")

/** The saved destinations at the thumb at larger fonts, in the app itself with an empty box in the map's place. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [34], application = JvmApplication::class, qualifiers = PHONE_UPRIGHT)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
internal class SavedDestinationsLayoutTest(private val heldAcross: Boolean) {
    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "held across: {0}")
        fun held() = HELD_BOTH_WAYS
    }

    @Before fun hold() = holdPhone(heldAcross)

    @get:Rule val compose = emptyComposeRule()

    @get:Rule val layout = LayoutGuard()

    @get:Rule val withoutLocation = WithoutLocation()

    private val application = ApplicationProvider.getApplicationContext<QuerviaApplication>()

    @Before fun answerSearch() {
        application.testService = searchAndCycle(emptyList())
    }

    @After fun reset() {
        application.testService = null
        application.clearSavedDestinations()
    }

    /**
     * A map point has no name, so its field text is „Kartenpunkt · 50.7374, 7.0952“: in the row of saved fields and in the
     * search's lists it wraps at the joint without leaving the „·“ at a line's end.
     */
    @Test fun aSavedMapPointNeverWrapsAtItsDot() = withSavedFields("1.3") { scenario ->
        assertNoDotAtBreak(scenario.activity())
        assertSavedMapPointsWhole()
        compose.onNodeWithTag("destinationField").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("favorite").fetchSemanticsNodes().isNotEmpty() }
        assertNoDotAtBreak(scenario.activity())
    }

    /**
     * At font scale 2.0 a saved map point's field says „Kartenpunkt“ unbroken and, below, either its whole coordinates or
     * nothing: no line ends in an ellipsis, no word is split.
     */
    @Test fun aSavedMapPointFieldShowsItsWordAndItsCoordinatesWholeOrNot() = withSavedFields("2.0") { assertSavedFieldLines() }

    /** Where the field has the room, the map point's coordinates stand below its word, with three decimals. */
    @Test fun aSavedMapPointFieldShowsItsCoordinatesWhereTheyFit() = withSavedFields("1.0") {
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
    @Test fun aSavedFieldWidensForItsLongestWordWithinTheRow() = withSavedFields(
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

    /**
     * At a larger font a long name takes two lines: the fields of the row still share the height of the tallest, their labels
     * one line, and the row fades out where it runs on under the edge.
     */
    @Test fun atALargerFontTheSavedFieldsShareOneHeight() {
        setFontScale("1.3")
        PreferencesDestinationStore(application).save(
            SavedDestinations(
                favorites = listOf(
                    Endpoint(MapPoint(50.7320, 7.0968), "Bonn Hauptbahnhof", station = true),
                    Endpoint(MapPoint(50.9413, 6.9583), "Kölner Dom")
                ),
                recents = listOf(
                    Endpoint(MapPoint(50.9330, 6.9300), "Rathenauplatz"),
                    Endpoint(MapPoint(50.9580, 6.9730), "Köln Zoo/Flora", station = true)
                )
            )
        )
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            // Fields side by side are the upright layout; across the saved destinations are rows in the column.
            compose.turnTo(scenario, across = false)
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
    }

    private fun withSavedFields(
        fontScaleToSet: String,
        favourite: Endpoint = Endpoint(MapPoint(50.7374, 7.0952)),
        check: (ActivityScenario<MainActivity>) -> Unit
    ) {
        setFontScale(fontScaleToSet)
        PreferencesDestinationStore(application).save(
            SavedDestinations(favorites = listOf(favourite), recents = listOf(Endpoint(MapPoint(50.9330, 6.9300))))
        )
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            compose.turnTo(scenario, across = false)
            // Across, the saved destinations are rows in the column with the same tag.
            compose.waitUntil(
                5_000
            ) { compose.besideColumn() == null && compose.onAllNodesWithTag("quickDestination").fetchSemanticsNodes().size == 2 }
            check(scenario)
        } finally {
            scenario.closeUpright()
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
