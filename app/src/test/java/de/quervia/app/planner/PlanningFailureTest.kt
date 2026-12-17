package de.quervia.app.planner

import android.app.Application
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.width
import de.quervia.app.data.PlanningProblem
import de.quervia.app.data.Recovery
import de.quervia.app.ui.QuerviaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w360dp-h640dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlanningFailureTest {
    @get:Rule val compose = createComposeRule()

    @Test fun retryButtonUsesDesignHeightAndFullWidthInLightTheme() = assertRetryButton(dark = false)

    @Test fun retryButtonUsesDesignHeightAndFullWidthInDarkTheme() = assertRetryButton(dark = true)

    private fun assertRetryButton(dark: Boolean) {
        var retries = 0
        compose.setContent {
            QuerviaTheme(dark = dark) {
                Box(Modifier.width(360.dp).padding(16.dp)) {
                    PlanningFailure(
                        PlanningProblem(
                            "Der eigene Routendienst ist gerade nicht verfügbar. Bitte erneut versuchen.",
                            Recovery.RETRY
                        ),
                        retry = { retries++ },
                        changeTime = {},
                        edit = {}
                    )
                }
            }
        }
        val button = compose.onNodeWithTag("retryPlan").assertIsDisplayed()
        button.assertHeightIsAtLeast(52.dp)
        // Full width inside the 360 dp host minus 16 dp outer and 16 dp card padding on each side (296 dp).
        assertTrue("expected full-width retry button", button.getUnclippedBoundsInRoot().width >= 290.dp)
        button.performClick()
        assertEquals(1, retries)
    }

    @Test fun outlinedRecoveryButtonsUseDesignHeightAndTriggerTheirActions() {
        val triggered = mutableListOf<String>()
        compose.setContent {
            QuerviaTheme(dark = false) {
                Column(Modifier.width(360.dp).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    for (recovery in listOf(Recovery.CHANGE_TIME, Recovery.CHANGE_START, Recovery.CHANGE_DESTINATION)) {
                        PlanningFailure(
                            PlanningProblem("Für diese Zeit liegt kein Sollfahrplan vor.", recovery),
                            retry = { triggered += "retry" },
                            changeTime = { triggered += "time" },
                            edit = { triggered += "edit:${recovery.name}" }
                        )
                    }
                }
            }
        }
        for (tag in listOf("changeTime", "changeStart", "changeDestination")) {
            val button = compose.onNodeWithTag(tag).assertIsDisplayed()
            button.assertHeightIsAtLeast(52.dp)
            assertTrue("expected full-width button $tag", button.getUnclippedBoundsInRoot().width >= 290.dp)
            button.performClick()
        }
        assertEquals(listOf("time", "edit:CHANGE_START", "edit:CHANGE_DESTINATION"), triggered)
    }

    @Test fun noneRecoveryShowsOnlyTheErrorMessage() {
        compose.setContent {
            QuerviaTheme(dark = false) {
                Box(Modifier.width(360.dp).padding(16.dp)) {
                    PlanningFailure(PlanningProblem("Keine Fahrradroute gefunden.", Recovery.NONE), {}, {}, {})
                }
            }
        }
        compose.onNodeWithTag("routeError").assertIsDisplayed()
        compose.onNodeWithTag("retryPlan").assertDoesNotExist()
        compose.onNodeWithTag("changeTime").assertDoesNotExist()
        compose.onNodeWithTag("changeStart").assertDoesNotExist()
        compose.onNodeWithTag("changeDestination").assertDoesNotExist()
    }
}
