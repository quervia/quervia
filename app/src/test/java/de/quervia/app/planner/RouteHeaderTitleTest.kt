package de.quervia.app.planner

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import de.quervia.app.data.MapPoint
import de.quervia.app.ui.QuerviaTheme
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The route header's title for a map point, „Kartenpunkt · 50.7380, 7.0952“, wraps at its joint and never beside the „·“. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h914dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RouteHeaderTitleTest {
    @get:Rule val compose = createComposeRule()

    private val state = PlannerState(
        start = Endpoint(MapPoint(50.7330, 7.0990), "Start"),
        destination = Endpoint(MapPoint(50.7380, 7.0952))
    )
    private val fontScale = mutableFloatStateOf(1f)
    private val width = mutableIntStateOf(411)
    private val column = mutableStateOf(false)

    private fun show() = compose.setContent {
        val density = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale.floatValue)) {
            QuerviaTheme(dark = false) {
                Box(Modifier.width(width.intValue.dp)) { RouteHeader(state, {}, {}, {}, {}, column = column.value) }
            }
        }
    }

    private fun titleLines(): List<String> {
        val results = mutableListOf<TextLayoutResult>()
        val node = compose.onNodeWithTag("routeTitle", useUnmergedTree = true).fetchSemanticsNode()
        node.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(results)
        val layout = results.single()
        return (0 until layout.lineCount).map {
            layout.layoutInput.text.text.substring(layout.getLineStart(it), layout.getLineEnd(it, visibleEnd = true)).trim()
        }
    }

    @Test fun theMapPointsTitleWrapsAtItsJointUprightAndBesideTheMap() {
        show()
        // Upright on the phone, and in the 360 dp column beside the map.
        for ((beside, room) in listOf(false to 411, true to 360)) {
            for (scale in listOf(1f, 1.3f, 2f)) {
                column.value = beside
                width.intValue = room
                fontScale.floatValue = scale
                compose.waitForIdle()
                val lines = titleLines()
                val where = "column=$beside, font $scale: $lines"
                assertTrue("Titel bei $where", lines.joinToString(" ").startsWith("Kartenpunkt"))
                for (line in lines) {
                    assertFalse("Zeile endet mit „·“ bei $where", line.endsWith("·"))
                    assertFalse("Zeile beginnt mit „·“ bei $where", line.startsWith("·"))
                }
            }
        }
    }
}
