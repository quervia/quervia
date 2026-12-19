package de.quervia.app

import android.app.Application
import android.content.res.Configuration
import android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
import android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_UNSPECIFIED
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.test.junit4.v2.createComposeRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PlannerInputModeTest {
    @get:Rule val compose = createComposeRule()

    @Test fun aWidePortraitWindowResizes() = checkMode(600, 900, SOFT_INPUT_ADJUST_RESIZE)

    @Test fun aNarrowLandscapeWindowKeepsTheDefault() = checkMode(599, 400, SOFT_INPUT_ADJUST_UNSPECIFIED)

    private fun checkMode(width: Int, height: Int, expected: Int) {
        var mode: Int? = null
        compose.setContent {
            val config = Configuration(LocalConfiguration.current).apply {
                screenWidthDp = width
                screenHeightDp = height
                orientation = if (width > height) Configuration.ORIENTATION_LANDSCAPE else Configuration.ORIENTATION_PORTRAIT
            }
            CompositionLocalProvider(LocalConfiguration provides config) { mode = plannerInputMode() }
        }
        compose.runOnIdle { assertEquals(expected, mode) }
    }
}
