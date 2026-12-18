package de.quervia.app.transit

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import de.quervia.app.ui.QuerviaTheme
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The head of a connection row at font scale 2.0, where the duration no longer fits beside the times. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h914dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ConnectionHeadLayoutTest {
    @get:Rule val compose = createComposeRule()

    private val now = Instant.parse("2026-11-18T07:00:00Z")

    // On foot only: "1 Std. 25 Min. · zu Fuß", and "Los in 5 Min.".
    private val walk = TransitConnection(now.plusSeconds(5 * 60), now.plusSeconds(90 * 60), emptyList())

    private val width = mutableIntStateOf(1000)

    private fun show() = compose.setContent {
        val density = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
            QuerviaTheme(dark = false) {
                Box(Modifier.width(width.intValue.dp)) { ConnectionHead(walk, day = null, now = now) }
            }
        }
    }

    private fun bounds(tag: String): Rect = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

    private fun dp(px: Float) = px / compose.density.density

    /** The natural widths of times, when to set off and the duration, in dp, read where the row has room for all. */
    private fun naturalWidths(): Triple<Float, Float, Float> {
        width.intValue = 1000
        compose.waitForIdle()
        return Triple(dp(bounds("connectionTimes").width), dp(bounds("connectionLeave").width), dp(bounds("connectionDuration").width))
    }

    @Test fun theDurationDropsBelowTheTimesAndSharesItsLineWithWhenToSetOff() {
        show()
        val (times, leave, duration) = naturalWidths()
        assertTrue("Zeiten $times breiter als Los $leave", times > leave)
        // Too narrow for times and duration, wide enough for when to set off and the duration.
        width.intValue = (leave + GAP + duration).toInt() + 2
        compose.waitForIdle()
        val timesShown = bounds("connectionTimes")
        val leaveShown = bounds("connectionLeave")
        val durationShown = bounds("connectionDuration")
        assertTrue("Dauer $durationShown unter den Zeiten $timesShown", durationShown.top >= timesShown.bottom)
        assertEquals("Los und Dauer auf einer Grundlinie", leaveShown.bottom, durationShown.bottom, 1f)
        assertTrue("Los $leaveShown links der Dauer $durationShown", leaveShown.right <= durationShown.left)
        assertEquals("Dauer am Ende", width.intValue.toFloat(), dp(durationShown.right), 1f)
    }

    @Test fun whereWhenToSetOffDoesNotFitBesideItTheDurationTakesALineOfItsOwn() {
        show()
        val (_, leave, duration) = naturalWidths()
        width.intValue = (leave + GAP + duration).toInt() - 2
        compose.waitForIdle()
        val timesShown = bounds("connectionTimes")
        val leaveShown = bounds("connectionLeave")
        val durationShown = bounds("connectionDuration")
        assertTrue("Dauer $durationShown unter den Zeiten $timesShown", durationShown.top >= timesShown.bottom)
        assertTrue("Los $leaveShown unter der Dauer $durationShown", leaveShown.top >= durationShown.bottom)
        assertEquals("Dauer ganz", duration, dp(durationShown.width), 1f)
        assertEquals("Dauer am Ende", width.intValue.toFloat(), dp(durationShown.right), 1f)
    }

    private companion object {
        const val GAP = 10f
    }
}
