package de.quervia.app.planner

import android.view.View
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.SoftwareKeyboardController
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import de.quervia.app.JvmApplication
import de.quervia.app.PHONE_UPRIGHT
import de.quervia.app.ui.QuerviaTheme
import java.time.Duration
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowSystemClock

/**
 * The keyboard of the search's fields when an earlier one, dismissed before it had opened, hides late. There is no keyboard on the JVM:
 * the test lets it come and go as Android reports it to the window, in the order seen on an emulator whose keyboard starts cold.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = JvmApplication::class, qualifiers = PHONE_UPRIGHT)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
internal class InterruptedKeyboardTest {
    @get:Rule val compose = createComposeRule()

    private lateinit var view: View
    private var shown = false
    private var seen = false
    private var asked = 0
    private var composed = 0
    private var pause: CompletableDeferred<Unit>? = null

    private val keyboard = object : SoftwareKeyboardController {
        override fun show() {
            asked++
            report(true)
        }

        override fun hide() = report(false)
    }

    /** On its own, so that what it reads composes nothing else again. */
    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    private fun SeeTheKeyboard() {
        seen = WindowInsets.isImeVisible
    }

    @Before fun showTheFields() = compose.setContent {
        SideEffect { composed++ }
        view = LocalView.current
        SeeTheKeyboard()
        CompositionLocalProvider(
            LocalSoftwareKeyboardController provides keyboard,
            LocalInterruptedKeyboard provides rememberInterruptedKeyboard {
                InterruptedKeyboard { CompletableDeferred<Unit>().also { pause = it }.await() }
            }
        ) {
            QuerviaTheme {
                Column {
                    for (target in PointSelection.entries) {
                        SearchField(target, endpoint = null, active = true, onFocus = {}, onType = {}, onSearch = {})
                    }
                }
            }
        }
    }

    /** Android tells the window that the keyboard is there or gone. */
    private fun report(there: Boolean) {
        shown = there
        val insets = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, if (there) 300 else 0))
            .setVisible(WindowInsetsCompat.Type.ime(), there)
            .build()
        ViewCompat.dispatchApplyWindowInsets(view, insets)
    }

    private fun keyboard(there: Boolean) {
        compose.runOnIdle { report(there) }
        compose.runOnIdle { assertEquals("the app sees the keyboard", there, seen) }
    }

    /** The first field gives its keyboard up before it is there, and the second is tapped. */
    private fun interruptTheFirstAndTapTheSecond() {
        compose.onNodeWithTag("destinationField").performClick()
        compose.onNodeWithTag("startField").performClick().assertIsFocused()
        asked = 0
    }

    /** Ends the pause the app is in, if any. Time stands still otherwise, so a slow machine changes nothing. */
    private fun letThePausePass() {
        compose.runOnIdle { pause?.complete(Unit) }
        compose.waitForIdle()
    }

    @Test fun aLateHidingDoesNotLeaveTheFieldWithoutAKeyboard() {
        interruptTheFirstAndTapTheSecond()
        keyboard(true)
        keyboard(false)
        letThePausePass()
        assertTrue(shown)
        compose.onNodeWithTag("startField").assertIsFocused()
    }

    /** The late hiding can come so soon after the keyboard that the app never sees one. */
    @Test fun aKeyboardThatNeverAppearsIsAskedForAgain() {
        interruptTheFirstAndTapTheSecond()
        letThePausePass()
        assertTrue(shown)
        assertEquals(1, asked)
    }

    /** Asked for between two hidings, the keyboard would run into the second. */
    @Test fun itIsAskedForOnceTheKeyboardStaysGone() {
        interruptTheFirstAndTapTheSecond()
        repeat(2) {
            keyboard(true)
            keyboard(false)
        }
        assertEquals(0, asked)
        letThePausePass()
        assertTrue(shown)
        letThePausePass()
        assertEquals(1, asked)
    }

    @Test fun aKeyboardTheUserClosesStaysClosed() {
        interruptTheFirstAndTapTheSecond()
        keyboard(true)
        ShadowSystemClock.advanceBy(Duration.ofMillis(OPEN_MILLIS))
        keyboard(false)
        letThePausePass()
        assertFalse(shown)
        assertEquals(0, asked)
    }

    /** The interrupted keyboard came and went before the next field was tapped: nothing is outstanding, so whoever closes it means it. */
    @Test fun onceTheInterruptedOneIsGoneTheNextToGoStaysGone() {
        compose.onNodeWithTag("destinationField").performClick()
        compose.runOnIdle { view.clearFocus() }
        keyboard(true)
        keyboard(false)
        compose.onNodeWithTag("startField").performClick().assertIsFocused()
        asked = 0
        keyboard(true)
        keyboard(false)
        letThePausePass()
        assertFalse(shown)
        assertEquals(0, asked)
    }

    @Test fun theScreenIsNotComposedAgainWhenTheKeyboardComesOrGoes() {
        compose.waitForIdle()
        val before = composed
        keyboard(true)
        keyboard(false)
        assertEquals(before, composed)
    }

    @Test fun afterASearchItStaysHidden() {
        interruptTheFirstAndTapTheSecond()
        compose.onNodeWithTag("startField").performTextInput("Bonn")
        keyboard(true)
        compose.onNodeWithTag("startField").performImeAction()
        asked = 0
        letThePausePass()
        assertFalse(shown)
        assertEquals(0, asked)
    }
}
