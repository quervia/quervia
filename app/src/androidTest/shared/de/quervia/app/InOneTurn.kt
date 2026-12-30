package de.quervia.app

import android.os.Looper
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInParent
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.semantics.AccessibilityAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsConfiguration
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.assert as libraryAssert
import androidx.compose.ui.test.assertAll as libraryAssertAll
import androidx.compose.ui.test.assertIsDisplayed as libraryAssertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed as libraryAssertIsNotDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot as libraryGetUnclippedBoundsInRoot
import androidx.compose.ui.test.isDisplayed as libraryIsDisplayed
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.performClick as libraryPerformClick
import androidx.compose.ui.test.performScrollTo as libraryPerformScrollTo
import androidx.compose.ui.test.performSemanticsAction as libraryPerformSemanticsAction
import androidx.compose.ui.test.performTextInput as libraryPerformTextInput
import androidx.compose.ui.test.performTextReplacement as libraryPerformTextReplacement
import androidx.compose.ui.test.performTouchInput as libraryPerformTouchInput
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.toSize
import kotlin.math.abs
import kotlin.math.sign

// The actions and assertions of `ui-test` on a single node, under their own names, each in one turn of the main thread.
//
// The library (1.13.1) finds a node on the main thread, but reads it on the test's thread: to keep a text of it for later messages
// (`fetchSemanticsNode`), to match it and to find its action. When the main thread sorts a layout node's children anew meanwhile,
// the reader meets an emptied list: a NullPointerException in `LayoutNode.isAttached`. Here the library's own code, with all its
// checks, runs on the main thread, where nothing can change in between.
//
// Kotlin takes a function of the same package before one from a star import, so the tests call these without naming them. An explicit
// import of the library's function would go past them, and so would the node's own members; InOneTurnTest finds both. A call that
// fits only the library's parameters goes past them unnoticed, so these take all the library's. On the JVM the test's thread is the
// main thread: nothing changes there.

/** The rule of the running device test, which has its process and its rule for itself; not set on the JVM. */
internal lateinit var composeRule: ComposeTestRule

/** Waits for idle as every call of the library does, then runs [call], which may look nodes up and read them, in one turn. */
internal fun <T> inOneTurn(call: () -> T): T {
    if (Looper.myLooper() == Looper.getMainLooper()) return call()
    composeRule.waitForIdle()
    return composeRule.runOnUiThread { composeRule.runWithoutImplicitWait(call) }
}

private fun <T> onMainThread(read: () -> T): T =
    if (Looper.myLooper() == Looper.getMainLooper()) read() else composeRule.runOnUiThread(read)

/** The node, for its place and size and what the functions below read; the library's `fetchSemanticsNode` prints it as well. */
internal fun SemanticsNodeInteraction.fetchNode(): SemanticsNode = inOneTurn { fetchSemanticsNode() }

// What a node reads from the nodes below it, at the moment of the call, so without waiting, as the library's properties do.

internal fun SemanticsNode.readConfig(): SemanticsConfiguration = onMainThread { config }

internal fun SemanticsNode.readChildren(): List<SemanticsNode> = onMainThread { children }

/** The closest node above this one that is [wanted]. */
internal fun SemanticsNode.ancestor(wanted: (SemanticsNode) -> Boolean): SemanticsNode? =
    onMainThread { generateSequence(parent) { it.parent }.firstOrNull(wanted) }

internal fun SemanticsNodeInteraction.performClick() = inOneTurn { libraryPerformClick() }

internal fun SemanticsNodeInteraction.performTouchInput(block: TouchInjectionScope.() -> Unit) =
    inOneTurn { libraryPerformTouchInput(block) }

internal fun <T : Function<Boolean>> SemanticsNodeInteraction.performSemanticsAction(
    key: SemanticsPropertyKey<AccessibilityAction<T>>,
    invocation: (T) -> Unit
) = inOneTurn { libraryPerformSemanticsAction(key, invocation) }

internal fun SemanticsNodeInteraction.performSemanticsAction(key: SemanticsPropertyKey<AccessibilityAction<() -> Boolean>>) =
    performSemanticsAction(key) { it() }

internal fun SemanticsNodeInteraction.performTextInput(text: String) {
    focusForText()
    inOneTurn { libraryPerformTextInput(text) }
}

internal fun SemanticsNodeInteraction.performTextReplacement(text: String) {
    focusForText()
    inOneTurn { libraryPerformTextReplacement(text) }
}

internal fun SemanticsNodeInteraction.performTextClearance() = performTextReplacement("")

/** The focus in a turn of its own: the library, too, lets the app answer it (the search opens) before the text comes. */
private fun SemanticsNodeInteraction.focusForText() {
    inOneTurn {
        // All before the focus, as in the library: a node that only the focus turns into a text field is refused.
        for (required in listOf(isEnabled(), hasRequestFocusAction(), hasSetTextAction(), hasInsertTextAtCursorAction())) {
            libraryAssert(required) { "Failed to perform text input." }
        }
        if (!isFocused().matches(fetchSemanticsNode())) requestFocus()
    }
}

/**
 * On the device not the library's, which scrolls and looks again until the node is in view: the scrolling needs frames, so turns, in
 * between.
 */
internal fun SemanticsNodeInteraction.performScrollTo(): SemanticsNodeInteraction {
    if (!::composeRule.isInitialized) return libraryPerformScrollTo()
    do {
        val scrolled = inOneTurn { fetchSemanticsNode("Action performScrollTo() failed.").scrollTowardsView() }
        if (scrolled && !composeRule.mainClock.autoAdvance) throw AssertionError("performScrollTo() needs mainClock.autoAdvance")
    } while (scrolled)
    return this
}

/** One step of the library's `performScrollTo`; false when there is nothing to scroll. */
private fun SemanticsNode.scrollTowardsView(): Boolean {
    val list = ancestor { hasScrollAction().matches(it) }
        ?: throw AssertionError("Semantic Node has no parent layout with a Scroll SemanticsAction")
    val place = list.layoutInfo.coordinates
    val view = place.boundsInParent().translate(place.parentLayoutCoordinates?.positionInRoot() ?: Offset.Zero)
    val target = Rect(positionInRoot, size.toSize())
    val across = list.config.getOrNull(SemanticsProperties.HorizontalScrollAxisRange)
    val down = list.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)
    var x = if (across == null) 0f else shorterWay(target.left - view.left, target.right - view.right)
    if (across?.reverseScrolling == true) x = -x
    if (list.layoutInfo.layoutDirection == LayoutDirection.Rtl) x = -x
    var y = if (down == null) 0f else shorterWay(target.top - view.top, target.bottom - view.bottom)
    if (down?.reverseScrolling == true) y = -y
    if (x == 0f && y == 0f) return false
    list.config[SemanticsActions.ScrollBy].action?.invoke(x, y)
    return true
}

/** How far to scroll so that one of the two edges meets the view's; not at all where they would have to go opposite ways. */
private fun shorterWay(a: Float, b: Float) = if (sign(a) != sign(b)) {
    0f
} else if (abs(a) < abs(b)) {
    a
} else {
    b
}

internal fun SemanticsNodeInteraction.getUnclippedBoundsInRoot(): DpRect = inOneTurn { libraryGetUnclippedBoundsInRoot() }

internal fun SemanticsNodeInteraction.isDisplayed() = inOneTurn { libraryIsDisplayed() }

internal fun SemanticsNodeInteraction.assertIsDisplayed() = inOneTurn { libraryAssertIsDisplayed() }

internal fun SemanticsNodeInteraction.assertIsNotDisplayed() = inOneTurn { libraryAssertIsNotDisplayed() }

internal fun SemanticsNodeInteractionCollection.assertAll(matcher: SemanticsMatcher) = inOneTurn { libraryAssertAll(matcher) }

internal fun SemanticsNodeInteraction.assert(matcher: SemanticsMatcher, messagePrefixOnError: (() -> String)? = null) =
    inOneTurn { libraryAssert(matcher, messagePrefixOnError) }

// The rest is, in the library as well, only a name for `assert` with this matcher.

internal fun SemanticsNodeInteraction.assertIsEnabled() = assert(isEnabled())

internal fun SemanticsNodeInteraction.assertIsNotEnabled() = assert(isNotEnabled())

internal fun SemanticsNodeInteraction.assertIsOn() = assert(isOn())

internal fun SemanticsNodeInteraction.assertIsOff() = assert(isOff())

internal fun SemanticsNodeInteraction.assertIsSelected() = assert(isSelected())

internal fun SemanticsNodeInteraction.assertIsNotSelected() = assert(isNotSelected())

internal fun SemanticsNodeInteraction.assertIsFocused() = assert(isFocused())

internal fun SemanticsNodeInteraction.assertIsNotFocused() = assert(isNotFocused())

internal fun SemanticsNodeInteraction.assertHasClickAction() = assert(hasClickAction())

internal fun SemanticsNodeInteraction.assertHasNoClickAction() = assert(hasNoClickAction())

internal fun SemanticsNodeInteraction.assertTextEquals(
    vararg values: String,
    includeEditableText: Boolean = true,
    includeInputText: Boolean = false
) = assert(hasTextExactly(*values, includeEditableText = includeEditableText, includeInputText = includeInputText))

internal fun SemanticsNodeInteraction.assertTextContains(value: String, substring: Boolean = false, ignoreCase: Boolean = false) =
    assert(hasText(value, substring = substring, ignoreCase = ignoreCase))

internal fun SemanticsNodeInteraction.assertContentDescriptionEquals(vararg values: String) = assert(hasContentDescriptionExactly(*values))

internal fun SemanticsNodeInteraction.assertContentDescriptionContains(
    value: String,
    substring: Boolean = false,
    ignoreCase: Boolean = false
) = assert(hasContentDescription(value, substring = substring, ignoreCase = ignoreCase))
