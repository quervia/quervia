package de.quervia.app.ui

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A direction or a stop's name laid out with the app's fonts never leaves a short last word alone on a line. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h914dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class KeepTailLayoutTest {
    @get:Rule val compose = createComposeRule()

    private val width = mutableIntStateOf(400)

    @Test
    fun aDirectionNeverEndsOnALoneAbbreviation() {
        val direction = "Richtung Köln Buchheim Herler Str."
        var laid: TextLayoutResult? = null
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 1.3f)) {
                QuerviaTheme(dark = false) {
                    Box(Modifier.width(width.intValue.dp)) {
                        JoinedText(direction, style = Quervia.type.bodySmall, onTextLayout = { laid = it })
                    }
                }
            }
        }
        var wrapped = 0
        for (dp in 120..400 step 4) {
            width.intValue = dp
            compose.waitForIdle()
            val lines = lines(laid!!)
            if (lines.size > 1) wrapped++
            assertFalse("$dp dp: $lines", lines.any { it == "Str." })
            assertTrue("$dp dp: $lines", lines.last().endsWith("Herler Str."))
        }
        assertTrue("the direction never wrapped, so this proves nothing", wrapped > 0)
    }

    /** Where the held pair is wider than the line, the name wraps before its short last word rather than break inside a word. */
    @Test
    fun aPairTooWideForTheLineWrapsBeforeItsLastWordInstead() {
        var laid: TextLayoutResult? = null
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
                QuerviaTheme(dark = false) {
                    Box(Modifier.width(width.intValue.dp)) {
                        JoinedText("Mönchengladbach Hbf", style = Quervia.type.body, onTextLayout = { laid = it })
                    }
                }
            }
        }
        var split = 0
        for (dp in 240..480 step 4) {
            width.intValue = dp
            compose.waitForIdle()
            val lines = lines(laid!!)
            if (lines.size > 1) split++
            assertTrue("$dp dp: $lines", lines.size == 1 || lines == listOf("Mönchengladbach", "Hbf"))
        }
        assertTrue("the name never wrapped, so this proves nothing", split > 0)
    }

    private fun lines(text: TextLayoutResult) =
        (0 until text.lineCount).map { text.layoutInput.text.text.substring(text.getLineStart(it), text.getLineEnd(it)).trim() }

    @Test
    fun theShortLastWordOfEachPartHoldsOnToTheWordBefore() {
        assertEquals("Richtung Köln Buchheim Herler Str.", keepTail("Richtung Köln Buchheim Herler Str."))
        assertEquals("Bonn Hbf${SEP}Gleis 1", keepTail("Bonn Hbf${SEP}Gleis 1"))
        assertEquals("Köln Barbarossaplatz", keepTail("Köln Barbarossaplatz"))
        assertEquals("Hbf", keepTail("Hbf"))
    }
}
