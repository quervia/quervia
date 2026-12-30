package de.quervia.app

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.text.input.ImeAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

/**
 * Presses the keyboard's search key of the [field] (its test tag), with the checks of `performImeAction`, all in one turn of
 * the main thread. `performImeAction` (`ui-test` 1.13.1) reads the live node on the test's thread, while the main thread may
 * be rebuilding its list of children: a NullPointerException.
 */
internal fun ComposeTestRule.sendSearch(field: String) {
    val node = onAllNodesWithTag(field).fetchSemanticsNodes().single()
    runOnUiThread {
        assertTrue("$field: gone", node.layoutInfo.isAttached)
        val semantics = node.readConfig()
        assertEquals("$field: no search key", ImeAction.Search, semantics.getOrNull(SemanticsProperties.ImeAction))
        assertFalse("$field: disabled", SemanticsProperties.Disabled in semantics)
        assertEquals("$field: not focused", true, semantics.getOrNull(SemanticsProperties.Focused))
        val send = checkNotNull(semantics.getOrNull(SemanticsActions.OnImeAction)?.action) { "$field: no IME action" }
        assertTrue("$field: IME action not handled", send())
    }
}
