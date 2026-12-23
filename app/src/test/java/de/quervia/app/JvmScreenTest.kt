package de.quervia.app

import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ActivityScenario
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The screen of the JVM tests stays the one of the emulator CI runs the device tests on, whatever a test does to it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = JvmApplication::class, qualifiers = PHONE_UPRIGHT)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
internal class JvmScreenTest {
    @get:Rule val compose = emptyComposeRule()

    /** The window as the app sees it: pixels, whole dp, font scale and the height of both system bars. */
    private fun windowOf(scenario: ActivityScenario<MainActivity>): String {
        var seen = ""
        compose.waitForIdle()
        scenario.onActivity {
            val window = it.window.decorView
            val bars = ViewCompat.getRootWindowInsets(window)!!.getInsets(WindowInsetsCompat.Type.systemBars())
            val told = it.resources.configuration
            seen = "${window.width}x${window.height} px, ${told.screenWidthDp}x${told.screenHeightDp} dp, " +
                "font ${told.fontScale}, bars ${bars.top}+${bars.bottom}"
        }
        return seen
    }

    @Test fun theWindowKeepsTheEmulatorsSizeThroughTurnsAndFontChanges() {
        val upright = "1080x2400 px, 411x914 dp"
        val across = "2400x1080 px, 914x411 dp"
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            assertEquals("at the start", "$upright, font 1.0, bars 63+63", windowOf(scenario))
            val steps = listOf<Pair<String, () -> Unit>>(
                "$across, font 1.0" to { compose.turnTo(scenario, across = true) },
                "$upright, font 1.0" to { compose.turnTo(scenario, across = false) },
                "$across, font 1.0" to { compose.turnTo(scenario, across = true) },
                "$across, font 1.0" to { compose.turnTo(scenario, across = true) },
                "$across, font 1.3" to { setFontScale("1.3") },
                "$across, font 2.0" to { setFontScale("2.0") },
                "$upright, font 2.0" to { compose.turnTo(scenario, across = false) },
                "$upright, font 1.3" to { setFontScale("1.3") },
                "$upright, font 1.3" to { compose.turnTo(scenario, across = false) },
                "$across, font 1.3" to { compose.turnTo(scenario, across = true) },
                "$across, font 1.0" to { setFontScale("1.0") },
                "$upright, font 1.0" to { compose.turnTo(scenario, across = false) }
            )
            steps.forEachIndexed { index, (expected, change) ->
                change()
                assertEquals("after change ${index + 1}", "$expected, bars 63+63", windowOf(scenario))
            }
        }
    }

    /** Held across, every launch starts across, also the one after a test that turned the app and closed it. */
    @Test fun thePhoneStaysAsHeldFromLaunchToLaunch() {
        for (across in listOf(true, false)) {
            val held = if (across) "2400x1080 px, 914x411 dp" else "1080x2400 px, 411x914 dp"
            holdPhone(across)
            repeat(2) { launch ->
                val scenario = ActivityScenario.launch(MainActivity::class.java)
                assertEquals("launch ${launch + 1}", "$held, font 1.0, bars 63+63", windowOf(scenario))
                compose.turnTo(scenario, !across)
                scenario.closeUpright()
            }
        }
    }

    /** Turned past the harness, the way that loses pixels: the next change must not go on with the wrong size. */
    @Test fun aScreenOfAnotherSizeFailsAtTheNextFontChange() {
        ActivityScenario.launch(MainActivity::class.java).use {
            RuntimeEnvironment.setQualifiers("+land")
            val failure = assertThrows(IllegalStateException::class.java) { setFontScale("1.3") }
            assertTrue(failure.message, "instead of 2400x1080 px" in failure.message.orEmpty())
        }
    }
}
