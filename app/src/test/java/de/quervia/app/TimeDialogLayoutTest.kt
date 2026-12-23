package de.quervia.app

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import de.quervia.app.planner.TimeDialog
import de.quervia.app.transit.PlanningZone
import de.quervia.app.transit.TransitTime
import de.quervia.app.ui.QuerviaTheme
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = JvmApplication::class, qualifiers = PHONE_ACROSS)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
internal class TimeDialogLayoutTest {
    @get:Rule val compose = createComposeRule()

    @Test fun acrossAllChoicesAndTheTimeFitWithoutScrolling() = checkLayout("1.0", true)

    @Test fun acrossAtLargerTypeAllChoicesCanBeReached() = checkLayout("1.3", false)

    @Test fun acrossAtDoubleTypeAllChoicesCanBeReached() = checkLayout("2.0", false)

    private fun checkLayout(scale: String, together: Boolean) {
        setFontScale(scale)
        val now = ZonedDateTime.of(2026, 11, 18, 7, 55, 0, 0, PlanningZone)
        compose.setContent {
            QuerviaTheme { TimeDialog(TransitTime.Now, now, {}) { _, _ -> null } }
        }
        val confirm = compose.onNodeWithTag("confirmTime")
        val before = confirm.fetchSemanticsNode().boundsInRoot
        // Left and vertical edges only: with "Jetzt" the rows are wider, which moves nothing.
        val rows = {
            listOf("timeNow", "timeDepart", "timeArrive").map {
                val row = compose.onNodeWithTag(it).fetchSemanticsNode().boundsInRoot
                Triple(row.left, row.top, row.bottom)
            }
        }
        val rowsNow = if (together) rows() else null
        compose.onNodeWithTag("timeDepart").performScrollTo().performClick()
        val more = compose.onNodeWithTag("moreTimeChoices")
        if (together) {
            assertEquals(before, confirm.fetchSemanticsNode().boundsInRoot)
            more.assertDoesNotExist()
            // The rows must not jump away under the finger when the mode changes.
            for (mode in listOf("timeArrive", "timeNow", "timeDepart")) {
                compose.onNodeWithTag(mode).performClick()
                assertEquals(mode, rowsNow, rows())
                assertEquals(mode, before, confirm.fetchSemanticsNode().boundsInRoot)
            }
        } else {
            more.assertIsDisplayed()
        }
        for (tag in listOf("timeNow", "timeDepart", "timeArrive", "dayToday", "dayTomorrow", "pickDate", "timeInput", "confirmTime")) {
            val target = compose.onNodeWithTag(tag)
            if (!together && tag != "confirmTime") target.performScrollTo()
            val node = target.assertIsDisplayed().fetchSemanticsNode()
            assertEquals(tag, node.size.height.toFloat(), node.boundsInRoot.height, 1f)
            assertEquals(tag, node.size.width.toFloat(), node.boundsInRoot.width, 1f)
        }
        val clock = compose.onNodeWithTag("timeInput").fetchSemanticsNode().boundsInRoot
        val day = compose.onNodeWithTag("pickDate").fetchSemanticsNode().boundsInRoot
        if (together) {
            assertTrue(
                "$clock beside $day",
                clock.left >= day.right
            )
        } else {
            assertTrue("$clock below $day", clock.top >= day.bottom)
        }
    }
}
