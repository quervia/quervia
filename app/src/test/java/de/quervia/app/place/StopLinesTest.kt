package de.quervia.app.place

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onChildren
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import de.quervia.app.planner.StopBoard
import de.quervia.app.transit.StopLine
import de.quervia.app.ui.QuerviaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The stop's lines in the column across: whole pills in one line, then "+n", which speaks the lines it stands for. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h914dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StopLinesTest {
    @get:Rule val compose = createComposeRule()

    private fun show(count: Int) {
        val lines = (1..count).map { StopLine("${100 + it}", "BUS", null, null, null) }
        val board = StopBoard.Failed(lines)
        compose.setContent { QuerviaTheme(dark = false) { Box(Modifier.width(328.dp)) { StopLines(board, wrap = false) } } }
    }

    private fun shownPills() = compose.onAllNodes(hasTestTag("lineBadge") and hasAnyAncestor(hasTestTag("stopLines")), true)
        .fetchSemanticsNodes()

    @Test fun `the row of lines across keeps whole pills and makes room for the plus label of the rest`() {
        val pills = List(10) { 40 }
        // All ten fit: 10 * 40 + 9 * 6 = 454, no label.
        assertEquals(10, shownWholeLines(pills, 6, 454) { 30 })
        // One short: seven pills (7 * 40 + 6 * 6 = 316), a gap and "+3" of 30 make 352.
        assertEquals(7, shownWholeLines(pills, 6, 352) { 30 })
        assertEquals(6, shownWholeLines(pills, 6, 351) { 30 })
        // A wider label for more left out is measured for that count.
        assertEquals(6, shownWholeLines(pills, 6, 352) { rest -> if (rest >= 4) 30 else 80 })
        // Not even one pill and the label: only the label.
        assertEquals(0, shownWholeLines(pills, 6, 50) { 30 })
    }

    @Test fun `only the pills shown and the label are in the row, and it does not scroll`() {
        show(14)
        val pills = shownPills()
        assertTrue("${pills.size} Pillen", pills.size in 1 until 14)
        val row = compose.onNodeWithTag("stopLines")
        assertFalse(row.fetchSemanticsNode().config.contains(SemanticsActions.ScrollBy))
        row.onChildren().assertCountEquals(pills.size + 1)
        val more = compose.onNodeWithTag("stopLinesMore", useUnmergedTree = true).fetchSemanticsNode()
        assertEquals(listOf("+${14 - pills.size}"), more.config[SemanticsProperties.Text].map { it.text })
        val spoken = more.config[SemanticsProperties.ContentDescription].single()
        assertTrue(spoken, spoken.startsWith("weitere: Linie ${101 + pills.size}") && spoken.endsWith("Linie 114"))
        val right = pills.maxOf { it.boundsInRoot.right }
        assertTrue(more.boundsInRoot.left >= right && more.boundsInRoot.right <= 328 * 3f + 0.5f)
    }

    @Test fun `lines that fit stand whole without a label`() {
        show(3)
        assertEquals(3, shownPills().size)
        compose.onNodeWithTag("stopLines").onChildren().assertCountEquals(3)
        assertTrue(compose.onAllNodes(hasTestTag("stopLinesMore"), true).fetchSemanticsNodes().isEmpty())
    }
}
