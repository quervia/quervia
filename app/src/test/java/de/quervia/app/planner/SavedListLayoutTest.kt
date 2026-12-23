package de.quervia.app.planner

import android.app.Application
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import de.quervia.app.data.MapPoint
import de.quervia.app.data.SavedDestinations
import de.quervia.app.ui.QuerviaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private const val NOTE = "Nur auf diesem Gerät gespeichert."

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h900dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SavedListLayoutTest {
    @get:Rule val compose = createComposeRule()

    private val fontScale = mutableFloatStateOf(1f)

    private fun show() = compose.setContent {
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale.floatValue)) {
            QuerviaTheme(dark = false) {
                SearchList(
                    PlannerState(saved = SavedDestinations(recents = listOf(Endpoint(MapPoint(50.94, 6.96), "Ziel")))),
                    PointSelection.DESTINATION,
                    choose = {},
                    retry = {},
                    chooseSaved = { _, _ -> },
                    remove = {},
                    undoRemove = {},
                    clearRecents = {},
                    about = {},
                    useLocation = {},
                    modifier = Modifier.width(360.dp)
                )
            }
        }
    }

    private fun note() = compose.onNodeWithText(NOTE).performScrollTo().assertIsDisplayed().fetchSemanticsNode()

    private fun button() = compose.onNodeWithTag("clearRecents").performScrollTo().assertIsDisplayed().fetchSemanticsNode()

    private fun assertNoWordBroken(note: SemanticsNode) {
        val layout = mutableListOf<TextLayoutResult>().also {
            note.config[SemanticsActions.GetTextLayoutResult].action?.invoke(
                it
            )
        }.single()
        for (line in 1 until layout.lineCount) {
            assertEquals("line $line starts inside a word", ' ', NOTE[layout.getLineStart(line) - 1])
        }
    }

    /** The note wraps beside "Letzte Ziele löschen" as long as its words fit there; only then the button takes a line of its own. */
    @Test fun theButtonLeavesTheNoteOnlyWhereItsWordsNoLongerFit() {
        show()
        for (scale in listOf(1f, 1.3f, 2f)) {
            fontScale.floatValue = scale
            compose.waitForIdle()
            val button = button()
            val note = note()
            assertNoWordBroken(note)
            val least = with(compose.density) { 48.dp.toPx() }
            assertTrue("button ${button.size} at $scale", button.size.height >= least)
            val below = button.positionInRoot.y >= note.positionInRoot.y + note.size.height
            assertEquals("button below the note at $scale", scale == 2f, below)
        }
    }
}
