package de.quervia.app.planner

import android.view.View
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.SoftwareKeyboardController
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import de.quervia.app.JvmApplication
import de.quervia.app.PHONE_UPRIGHT
import de.quervia.app.sendSearch
import de.quervia.app.ui.QuerviaTheme
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The keyboard of the search's fields when the app changes its wish before the last one is carried out. There is no keyboard on the JVM:
 * the test lets it come and go as Android reports it to the window, in the orders seen on emulators whose keyboard starts cold.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = JvmApplication::class, qualifiers = PHONE_UPRIGHT)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
internal class PlannerKeyboardTest {
    @get:Rule val compose = createComposeRule()

    private lateinit var view: View
    private var shown = false
    private var seen = false
    private var asked = 0
    private var composed = 0
    private var hold: CompletableDeferred<Unit>? = null
    private var left = 0L
    private val sent = mutableListOf<String>()

    /** Android's side. [deaf], it drops every request, as it does while an earlier one is under way. */
    private var deaf = false
    private val android = object : SoftwareKeyboardController {
        override fun show() = ask(true)
        override fun hide() = ask(false)
        private fun ask(there: Boolean) {
            asked++
            if (!deaf) report(there)
        }
    }

    /** The keyboard's process. [behind], it carries out the app's hiding only later, by calling what is in [carriedOut]. */
    private var behind = false

    /** Its keyboard is hidden already: Android drops the request and never answers it. */
    private var hidden = false
    private val carriedOut = mutableListOf<() -> Unit>()

    /** The planning's window has the focus until a dialog opens over it. */
    private val window = object : WindowInfo {
        override var isWindowFocused by mutableStateOf(true)
    }

    /** On its own, so that what it reads composes nothing else again. */
    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    private fun SeeTheKeyboard() {
        seen = WindowInsets.isImeVisible
    }

    @Before fun showTheFields() = compose.setContent {
        view = LocalView.current
        SeeTheKeyboard()
        CompositionLocalProvider(LocalSoftwareKeyboardController provides android, LocalWindowInfo provides window) {
            ProvidePlannerKeyboard(
                hold = { millis ->
                    left = millis
                    CompletableDeferred<Unit>().also { hold = it }.await()
                },
                hideAndHear = { done ->
                    if (behind) {
                        carriedOut += done
                    } else if (!hidden) {
                        done()
                    }
                    !hidden
                }
            ) {
                SideEffect { composed++ }
                QuerviaTheme {
                    Column {
                        for (target in PointSelection.entries) {
                            SearchField(target, endpoint = null, active = true, onFocus = {}, onType = {}, onSearch = { sent += it })
                        }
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

    /** A keyboard nobody wants any more opens; what the app does about it, it does at once: no time passes. */
    private fun aLateKeyboardOpens() {
        compose.runOnIdle { report(true) }
        compose.waitForIdle()
    }

    private fun tap(field: String) {
        compose.onNodeWithTag(field).performClick().assertIsFocused()
    }

    /** What choosing a hit and closing the search do. */
    private fun letGoOfTheField() {
        compose.runOnIdle { view.clearFocus() }
        compose.waitForIdle()
    }

    /** A field gives its keyboard up before it is there, and the next one is tapped. */
    private fun interruptOneAndTapTheNext() {
        tap("destinationField")
        letGoOfTheField()
        tap("startField")
        asked = 0
    }

    /** Lets the keyboard stay as it is for [millis]. Time stands still otherwise, so a slow machine changes nothing. */
    private fun letItStay(millis: Long = HOLD_MILLIS) {
        var rest = millis
        while (rest > 0 && hold?.isActive == true) {
            val step = minOf(rest, left)
            rest -= step
            left -= step
            if (left == 0L) compose.runOnIdle { hold?.complete(Unit) }
            compose.waitForIdle()
        }
    }

    private fun assertLeft(there: Boolean, requests: Int) {
        assertEquals("the keyboard is there", there, shown)
        assertEquals("requests", requests, asked)
    }

    @Test fun aLateHidingDoesNotLeaveTheFieldWithoutAKeyboard() {
        interruptOneAndTapTheNext()
        keyboard(true)
        keyboard(false)
        letItStay()
        assertLeft(there = true, requests = 1)
        compose.onNodeWithTag("startField").assertIsFocused()
    }

    /** The late hiding can come so soon after the keyboard that the app never sees one. */
    @Test fun aKeyboardThatNeverAppearsIsAskedForAgain() {
        interruptOneAndTapTheNext()
        letItStay()
        assertLeft(there = true, requests = 1)
    }

    /** Two letters are too few for suggestions: only the search key can send them. */
    @Test fun theKeyboardsSearchKeySendsWhatIsTyped() {
        tap("startField")
        compose.onNodeWithTag("startField").performTextInput("Au")
        compose.sendSearch("startField")
        compose.runOnIdle { assertEquals(listOf("Au"), sent) }
    }

    @Test fun aKeyboardThatOpensAfterTheSearchWasSentIsHidden() {
        tap("startField")
        compose.onNodeWithTag("startField").performTextInput("Bonn")
        deaf = true
        compose.onNodeWithTag("startField").performImeAction()
        deaf = false
        asked = 0
        aLateKeyboardOpens()
        assertLeft(there = false, requests = 1)
    }

    @Test fun aKeyboardThatOpensAfterTheFieldWasLeftIsHidden() {
        tap("startField")
        letGoOfTheField()
        asked = 0
        aLateKeyboardOpens()
        assertLeft(there = false, requests = 1)
    }

    /** Hiding the first one twice does not use up the hiding of the second. */
    @Test fun aLateKeyboardHiddenOnlyAtTheSecondTryDoesNotLetTheNextOneStay() {
        tap("startField")
        letGoOfTheField()
        asked = 0
        deaf = true
        aLateKeyboardOpens()
        deaf = false
        letItStay()
        assertLeft(there = false, requests = 2)
        aLateKeyboardOpens()
        assertLeft(there = false, requests = 3)
    }

    /** However many are still expected, one that stays all the same is somebody else's. */
    @Test fun aKeyboardThatCannotBeHiddenIsLeftAlone() {
        interruptOneAndTapTheNext()
        letGoOfTheField()
        asked = 0
        deaf = true
        aLateKeyboardOpens()
        repeat(6) { letItStay() }
        assertLeft(there = true, requests = 2)
    }

    /** Two requests to show it can be on their way. */
    @Test fun aLeftoverKeyboardThatOpensOnceMoreIsHiddenOnceMore() {
        tap("startField")
        letGoOfTheField()
        asked = 0
        repeat(2) { aLateKeyboardOpens() }
        assertLeft(there = false, requests = 2)
    }

    /** Both fields left before their keyboard came: it can open for every request of both. */
    @Test fun afterTwoFieldsLeftEveryLateKeyboardIsHidden() {
        interruptOneAndTapTheNext()
        letGoOfTheField()
        asked = 0
        repeat(4) { aLateKeyboardOpens() }
        assertLeft(there = false, requests = 4)
    }

    /** The second request of a tap opens it once more, after the search was sent and its keyboard had gone. */
    @Test fun aKeyboardThatComesBackAfterTheSearchIsHidden() {
        behind = true
        sendAtOnceAndLetGo()
        asked = 0
        aLateKeyboardOpens()
        assertLeft(there = false, requests = 1)
    }

    /** Its hiding is one more the process can be behind with: the first being done says nothing about it. */
    @Test fun theHidingOfALateKeyboardDoesNotTakeTheNextOneAlong() {
        behind = true
        sendAtOnceAndLetGo()
        aLateKeyboardOpens()
        compose.runOnIdle { carriedOut.first()() }
        tap("startField")
        asked = 0
        keyboard(true)
        keyboard(false)
        letItStay()
        assertLeft(there = true, requests = 1)
    }

    /** The window counts a keyboard as there until Android has taken the request to hide it. */
    @Test fun aKeyboardStillThereWhenTheSearchIsSentIsHiddenOnlyOnce() {
        behind = true
        tap("startField")
        compose.onNodeWithTag("startField").performTextInput("Bonn")
        keyboard(true)
        asked = 0
        deaf = true
        compose.sendSearch("startField")
        compose.waitForIdle()
        assertLeft(there = true, requests = 1)
    }

    /** What the app asked for again can come late like any other. */
    @Test fun aKeyboardAskedForAgainIsHiddenTooWhenItOpensLate() {
        interruptOneAndTapTheNext()
        deaf = true
        repeat(2) { letItStay() }
        deaf = false
        letGoOfTheField()
        asked = 0
        repeat(6) { aLateKeyboardOpens() }
        assertLeft(there = false, requests = 6)
    }

    /** Keyboards that came in time are not on their way any more. */
    @Test fun earlierVisitsDoNotCountForALateKeyboard() {
        repeat(2) {
            tap("startField")
            keyboard(true)
            letGoOfTheField()
            keyboard(false)
        }
        tap("startField")
        letGoOfTheField()
        asked = 0
        repeat(4) { aLateKeyboardOpens() }
        assertLeft(there = true, requests = 2)
    }

    /** Android can drop the request to hide it as well. */
    @Test fun aLateKeyboardThatStaysIsHiddenOnceMore() {
        tap("startField")
        letGoOfTheField()
        asked = 0
        deaf = true
        aLateKeyboardOpens()
        assertLeft(there = true, requests = 1)
        deaf = false
        letItStay()
        assertLeft(there = false, requests = 2)
    }

    /** The search is sent as soon as the keyboard is there. */
    private fun sendAtOnceAndLetGo() {
        tap("destinationField")
        compose.onNodeWithTag("destinationField").performTextInput("Bonn")
        keyboard(true)
        compose.sendSearch("destinationField")
        letGoOfTheField()
        compose.runOnIdle { assertEquals("sending the search hides the keyboard", false, seen) }
    }

    /** The window counts it as gone at once, but its process hides it only after the next field was tapped. */
    @Test fun aHidingCarriedOutOnlyAtTheNextFieldDoesNotLeaveItWithoutAKeyboard() {
        behind = true
        sendAtOnceAndLetGo()
        tap("startField")
        asked = 0
        keyboard(true)
        compose.runOnIdle { carriedOut.forEach { it() } }
        keyboard(false)
        letItStay()
        assertLeft(there = true, requests = 1)
        compose.onNodeWithTag("startField").assertIsFocused()
    }

    /** One tap can ask for the keyboard twice, and the second request can bring it back after the search was sent. */
    @Test fun aKeyboardThatCameBackAfterTheSearchDoesNotLeaveTheNextFieldWithoutOne() {
        behind = true
        sendAtOnceAndLetGo()
        aLateKeyboardOpens()
        tap("startField")
        asked = 0
        keyboard(true)
        keyboard(false)
        letItStay()
        assertLeft(there = true, requests = 1)
        compose.onNodeWithTag("startField").assertIsFocused()
    }

    /** However long the first one stood. */
    @Test fun aLateHidingOfAKeyboardThatStoodDoesNotTakeTheNextOneAlong() {
        behind = true
        tap("destinationField")
        keyboard(true)
        letItStay()
        letGoOfTheField()
        keyboard(false)
        tap("startField")
        asked = 0
        keyboard(true)
        keyboard(false)
        letItStay()
        assertLeft(there = true, requests = 1)
    }

    /** A place picked or a search sent within a second, on a phone whose keyboard keeps up. */
    @Test fun afterAQuickVisitToAFieldTheNextKeyboardTheUserClosesStaysClosed() {
        sendAtOnceAndLetGo()
        assertAKeyboardClosedAtOnceStaysClosed("startField")
    }

    /** Also when it was behind, but has caught up before the next field was tapped. */
    @Test fun afterAHidingCarriedOutInTimeAClosedKeyboardStaysClosed() {
        behind = true
        sendAtOnceAndLetGo()
        compose.runOnIdle { carriedOut.forEach { it() } }
        assertAKeyboardClosedAtOnceStaysClosed("startField")
    }

    @Test fun whereNothingWasLeftToHideAClosedKeyboardStaysClosed() {
        hidden = true
        sendAtOnceAndLetGo()
        assertAKeyboardClosedAtOnceStaysClosed("startField")
    }

    /** Some keyboard may never say that it has hidden. */
    @Test fun aHidingNeverHeardOfIsNotWaitedForWithoutEnd() {
        behind = true
        sendAtOnceAndLetGo()
        letItStay(LATE_MILLIS)
        assertAKeyboardClosedAtOnceStaysClosed("startField")
    }

    /** Seen for a second it has arrived, even while its process is behind. */
    @Test fun onAProcessThatIsBehindAKeyboardClosedAfterASecondStaysClosed() {
        behind = true
        sendAtOnceAndLetGo()
        tap("startField")
        asked = 0
        keyboard(true)
        letItStay(ARRIVED_MILLIS)
        keyboard(false)
        letItStay()
        assertLeft(there = false, requests = 0)
    }

    /** The time dialog's fields have a keyboard of their own, in the same place on the screen. */
    @Test fun theKeyboardOfADialogIsLeftAlone() {
        tap("startField")
        letGoOfTheField()
        asked = 0
        compose.runOnIdle { window.isWindowFocused = false }
        keyboard(true)
        letItStay()
        assertLeft(there = true, requests = 0)
        compose.runOnIdle { window.isWindowFocused = true }
        compose.waitForIdle()
        letItStay()
        assertLeft(there = true, requests = 0)
    }

    @Test fun aKeyboardThatOpensAgainAndAgainIsNotHiddenWithoutEnd() {
        tap("startField")
        letGoOfTheField()
        asked = 0
        repeat(4) {
            aLateKeyboardOpens()
            letItStay()
        }
        assertLeft(there = true, requests = 2)
    }

    /** Asked between two hidings on their way, it would run into the second. */
    @Test fun itIsAskedOnlyOnceTheKeyboardStays() {
        interruptOneAndTapTheNext()
        repeat(2) {
            keyboard(true)
            keyboard(false)
        }
        assertLeft(there = false, requests = 0)
        letItStay()
        assertLeft(there = true, requests = 1)
    }

    /** Asked for before it came at all, it is asked for again when a late hiding takes it. */
    @Test fun aKeyboardAskedForBeforeItCameIsNotGivenUpWhenItGoes() {
        interruptOneAndTapTheNext()
        deaf = true
        letItStay()
        deaf = false
        keyboard(true)
        keyboard(false)
        letItStay()
        assertLeft(there = true, requests = 2)
    }

    /** No keyboard for a while after the field was left does not say that none is on its way. */
    @Test fun aKeyboardThatTakesLongIsStillExpected() {
        tap("destinationField")
        letGoOfTheField()
        letItStay()
        tap("startField")
        asked = 0
        keyboard(true)
        keyboard(false)
        letItStay()
        assertLeft(there = true, requests = 1)
    }

    @Test fun aKeyboardTheUserClosesStaysClosed() {
        tap("startField")
        asked = 0
        keyboard(true)
        keyboard(false)
        letItStay()
        assertLeft(there = false, requests = 0)
    }

    /** Also after an overlap, once the keyboard has stayed. */
    @Test fun afterAnOverlapAKeyboardThatStayedAndTheUserClosesStaysClosed() {
        interruptOneAndTapTheNext()
        keyboard(true)
        letItStay()
        keyboard(false)
        letItStay()
        assertLeft(there = false, requests = 0)
    }

    /** Closed before it had stayed, it cannot be told from a late hiding, but it does not come back without end. */
    @Test fun aKeyboardClosedAgainAndAgainStaysClosed() {
        interruptOneAndTapTheNext()
        repeat(3) {
            keyboard(true)
            keyboard(false)
            letItStay()
        }
        assertLeft(there = false, requests = 1)
    }

    /** The keyboard can come and go too quickly for the app to see it, also the one it asked for. */
    @Test fun aKeyboardThatStillDoesNotAppearIsAskedForOnceMore() {
        interruptOneAndTapTheNext()
        deaf = true
        letItStay()
        deaf = false
        letItStay()
        assertLeft(there = true, requests = 2)
    }

    /** After a search the field keeps the focus; a tap on it opens the keyboard again. */
    @Test fun aKeyboardTheUserOpensStaysOpen() {
        tap("startField")
        compose.onNodeWithTag("startField").performTextInput("Bonn")
        compose.onNodeWithTag("startField").performImeAction()
        tap("startField")
        keyboard(true)
        asked = 0
        letItStay()
        assertLeft(there = true, requests = 0)
    }

    /** From one field straight to the other the keyboard stays, and nothing overlaps. */
    @Test fun closedAfterAChangeOfFieldItStaysClosed() {
        tap("destinationField")
        keyboard(true)
        tap("startField")
        asked = 0
        keyboard(false)
        letItStay()
        assertLeft(there = false, requests = 0)
    }

    /** The user closes [field]'s keyboard as soon as it is there. */
    private fun assertAKeyboardClosedAtOnceStaysClosed(field: String) {
        tap(field)
        asked = 0
        keyboard(true)
        keyboard(false)
        letItStay()
        assertLeft(there = false, requests = 0)
    }

    /** The keyboard had come. That it is gone when the search is closed does not mean that it is still on its way. */
    @Test fun afterAClosedKeyboardAndAClosedSearchTheNextOneStaysClosedToo() {
        tap("startField")
        keyboard(true)
        keyboard(false)
        letGoOfTheField()
        assertAKeyboardClosedAtOnceStaysClosed("startField")
    }

    @Test fun afterAClosedKeyboardTheOneOfAnotherFieldStaysClosedToo() {
        tap("startField")
        keyboard(true)
        keyboard(false)
        assertAKeyboardClosedAtOnceStaysClosed("destinationField")
    }

    /** In the background the window has no keyboard, and Android brings it back with the app. */
    @Test fun afterATimeInTheBackgroundAClosedKeyboardStaysClosed() {
        tap("startField")
        keyboard(true)
        keyboard(false)
        keyboard(true)
        letGoOfTheField()
        keyboard(false)
        assertAKeyboardClosedAtOnceStaysClosed("startField")
    }

    /** Left and tapped again so soon that the keyboard never went. */
    @Test fun afterAFieldLeftForAMomentAClosedKeyboardStaysClosed() {
        tap("startField")
        keyboard(true)
        letGoOfTheField()
        tap("startField")
        letItStay()
        asked = 0
        keyboard(false)
        letItStay()
        assertLeft(there = false, requests = 0)
    }

    /** Left before its keyboard came, and none came for long after: the next one has nothing to do with it. */
    @Test fun anOverlapEndsByItself() {
        tap("destinationField")
        letGoOfTheField()
        letItStay(LATE_MILLIS)
        assertAKeyboardClosedAtOnceStaysClosed("startField")
    }

    /** Both requests used up on one field, the next one has its own. */
    @Test fun everyTapHasItsOwnRequests() {
        interruptOneAndTapTheNext()
        deaf = true
        repeat(3) { letItStay() }
        assertLeft(there = false, requests = 2)
        deaf = false
        letGoOfTheField()
        tap("startField")
        letItStay()
        assertLeft(there = true, requests = 3)
    }

    @Test fun theScreenIsNotComposedAgainWhenTheKeyboardComesOrGoes() {
        compose.waitForIdle()
        val before = composed
        keyboard(true)
        keyboard(false)
        assertEquals(before, composed)
    }
}
