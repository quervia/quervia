package de.quervia.app.planner

import android.app.Application
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.text.TextLayoutResult
import de.quervia.app.data.AvoidedClosure
import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.Incident
import de.quervia.app.data.Incidents
import de.quervia.app.data.Jam
import de.quervia.app.ui.QuerviaTheme
import de.quervia.app.ui.paletteFor
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w360dp-h640dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RouteTrafficLinesTest {
    @get:Rule val compose = createComposeRule()

    private fun route(incidents: Incidents) = BicycleRoute(
        points = emptyList(),
        meters = 1000.0,
        seconds = 600.0,
        jams = listOf(Jam(0.0, 500.0, 600.0, "A5", standing = true)),
        incidents = incidents
    )

    private fun colorOf(tag: String): Color {
        val result = mutableListOf<TextLayoutResult>()
        compose.onNodeWithTag(tag).fetchSemanticsNode().config.getOrNull(SemanticsActions.GetTextLayoutResult)!!.action!!.invoke(result)
        return result.single().layoutInput.style.color
    }

    private fun show(dark: Boolean, incidents: Incidents) {
        compose.setContent { QuerviaTheme(dark = dark) { RouteTrafficLines(route(incidents)) } }
    }

    private fun inkInTheme(dark: Boolean) {
        show(dark, Incidents(emptyList(), listOf(AvoidedClosure("A4", "closed"))))
        assertEquals(paletteFor(dark).text, colorOf("routeJams"))
        assertEquals(paletteFor(dark).text, colorOf("routeClosures"))
    }

    @Test
    fun aJamAndADetourAreInkInTheLightTheme() = inkInTheme(dark = false)

    @Test
    fun aJamAndADetourAreInkInTheDarkTheme() = inkInTheme(dark = true)

    @Test
    fun aClosureOnTheRouteStaysRed() {
        val closed = Incident(0.0, 100.0, "A4", "roadClosed", "closed", closed = true)
        show(false, Incidents(listOf(closed), emptyList()))
        assertEquals(paletteFor(false).warn, colorOf("routeClosures"))
        assertEquals(paletteFor(false).text, colorOf("routeJams"))
    }
}
