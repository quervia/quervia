package de.quervia.app

import android.content.res.Configuration
import androidx.compose.foundation.layout.size
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.text.TextLayoutResult
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ActivityScenario
import de.quervia.app.guidance.LARGE_FONT
import de.quervia.app.ui.Palette
import de.quervia.app.ui.paletteFor
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule

/** Finds and measures the parts of the guidance screen, upright and across. */
internal abstract class GuidanceMeasures {
    @get:Rule val compose = emptyComposeRule()

    @get:Rule val layout = LayoutGuard()

    protected fun marker() = compose.onNodeWithTag("hereMarker", useUnmergedTree = true)
    protected fun markerSays(text: String) = compose.waitUntil(5_000) {
        compose.onAllNodes(
            hasTestTag("hereMarker") and hasContentDescription(text, substring = true),
            useUnmergedTree = true
        ).fetchSemanticsNodes().isNotEmpty()
    }

    protected fun lineCount(tag: String) = mutableListOf<TextLayoutResult>().also {
        compose.onNodeWithTag(tag).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(it)
    }.single().lineCount

    /**
     * How the text tagged [tag] inside a merged row is cut short, ellipsized or running out of its box, for the failure message;
     * null when it stands whole.
     */
    protected fun cutShort(tag: String) = cutShort(compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode())
    protected fun cutShort(node: androidx.compose.ui.semantics.SemanticsNode) = mutableListOf<TextLayoutResult>().also {
        node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(it)
    }.single().let(::cutShort)

    protected fun fontScaleOf(scenario: ActivityScenario<MainActivity>): Float {
        var scale = 1f
        scenario.onActivity { scale = it.resources.configuration.fontScale }
        return scale
    }

    /** Across, the guidance stands as a column beside the map. */
    protected fun across() = compose.onAllNodesWithTag("guidanceColumn").fetchSemanticsNodes().isNotEmpty()

    /** Across, at 1.3 times the font size or more. */
    protected fun largeFontAcross() = across() && shownFontScale() >= LARGE_FONT

    /** Across, above 1.3 times the font size, where the column gives way in the order the design set for it. */
    protected fun aboveLargeFontAcross() = across() && shownFontScale() > LARGE_FONT

    /** The stops ahead in the vehicle: upright the short band, across the stops one below the other. */
    protected fun stops() = compose.onNodeWithTag(if (across()) "stopColumn" else "nextStops")

    protected fun shownFontScale() = compose.onRoot().fetchSemanticsNode().layoutInfo.density.fontScale

    /** Across, the rows between head and foot scroll in the column: the node is scrolled into view there; upright nothing scrolls. */
    protected fun SemanticsNodeInteraction.inColumn(): SemanticsNodeInteraction {
        if (!across()) return this
        val scrolls = inOneTurn {
            generateSequence(fetchSemanticsNode().parent) { it.parent }.any { SemanticsActions.ScrollBy in it.config }
        }
        return if (scrolls) performScrollTo() else this
    }

    /**
     * The part of the screen, top to bottom, where the rows between head and foot show: from below the head (across with a large font,
     * where the head scrolls with the rows, from the top of the column; across with the course open, which takes the whole column,
     * from its top) to the top of the foot, which begins with the line band, or across to the top of the message below the rows,
     * or with the course open to its lower edge. Measured at the
     * fixed parts, not at the scrolling rows, whose bounds may be those of their whole content.
     */
    protected fun rowsArea(): Pair<Float, Float> {
        val head = compose.onAllNodesWithTag("maneuver").fetchSemanticsNodes().firstOrNull()
        var parent = head?.parent
        while (parent != null && parent.config.getOrNull(SemanticsProperties.TestTag) != "guidanceRows") parent = parent.parent
        val from = if (head == null) {
            compose.onNodeWithTag("timelineSheet").fetchSemanticsNode().boundsInRoot.top
        } else if (parent != null) {
            compose.onNodeWithTag(
                "guidanceColumn"
            ).fetchSemanticsNode().boundsInRoot.top
        } else {
            head.boundsInRoot.bottom
        }
        // Across the open course covers the foot as well: it reaches down to the column's lower edge.
        val foot = compose.onAllNodesWithTag("guidanceBand").fetchSemanticsNodes().firstOrNull()?.boundsInRoot?.top
            ?: compose.onAllNodesWithTag("navigationArrival").fetchSemanticsNodes().firstOrNull()?.boundsInRoot?.top
            ?: compose.onNodeWithTag("timelineSheet").fetchSemanticsNode().boundsInRoot.bottom
        val message = compose.onAllNodesWithTag("guidanceMessage").fetchSemanticsNodes().firstOrNull()?.boundsInRoot?.top
        return from to listOfNotNull(foot, message).min()
    }

    /**
     * Where [tag] lies whole in what the rider sees without scrolling, the bounds of what is cut off; null where nothing is: between
     * head and foot.
     */
    protected fun cutOff(tag: String, index: Int = 0): String? {
        val node = compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes()[index]
        val top = node.positionInRoot.y
        val bottom = top + node.size.height
        // What the message below the rows says shows in the message, not in the rows above it; the buttons of an offer or of
        // a break without a connection stand in the foot, above the band.
        val (from, to) = messageArea(node) ?: footArea(node) ?: rowsArea()
        return "$tag[$index] $top..$bottom, zu sehen $from..$to".takeIf { top < from - 1 || bottom > to + 1 }
    }

    protected fun SemanticsNode.scrolls() = (config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)?.maxValue() ?: 0f) > 0f

    /** Where [node] lies in the foot: the foot, which always stands whole at the bottom. */
    protected fun footArea(node: SemanticsNode): Pair<Float, Float>? {
        var parent = node.parent
        while (parent != null && parent.config.getOrNull(SemanticsProperties.TestTag) != "guidanceFoot") parent = parent.parent
        val foot = parent?.boundsInRoot ?: return null
        return foot.top to foot.bottom
    }

    /** Across, where [node] lies in the message below the rows: the part of the screen the message shows, down to the foot. */
    protected fun messageArea(node: SemanticsNode): Pair<Float, Float>? {
        var parent = node.parent
        while (parent != null && parent.config.getOrNull(SemanticsProperties.TestTag) != "guidanceMessage") parent = parent.parent
        val message = parent?.boundsInRoot ?: return null
        val foot = compose.onAllNodesWithTag("guidanceBand").fetchSemanticsNodes().firstOrNull()?.boundsInRoot?.top ?: message.bottom
        return message.top to minOf(message.bottom, foot)
    }

    /** The parts of the column across and what the message holds, in pixels, for a failure to say how the height was shared. */
    protected fun columnSizes(): String {
        fun bounds(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().firstOrNull()?.let {
            "$tag ${it.positionInRoot.y.toInt()}+${it.size.height}"
        } ?: "$tag –"
        val shown = listOf("offerWhere", "offerCost", "offerKeep", "offerLeaveBy", "dismissReplan")
            .filter { compose.onAllNodesWithTag(it).fetchSemanticsNodes().isNotEmpty() }
        val scroll = compose.onAllNodesWithTag("guidanceMessage").fetchSemanticsNodes().firstOrNull()
            ?.config?.getOrNull(SemanticsProperties.VerticalScrollAxisRange)?.maxValue()
        return listOf("guidanceColumn", "maneuver", "guidanceRows", "guidanceMessage", "guidanceFoot", "guidanceBand")
            .joinToString { bounds(it) } + ", Meldung scrollt um $scroll, Zeilen $shown"
    }

    /** Fails where [tag] does not lie whole between the top of the column, below the status bar, and the bottom of the window. */
    protected fun assertWholeOnScreen(tag: String, what: String = "") {
        val node = compose.onNodeWithTag(tag).fetchSemanticsNode()
        val column = compose.onNodeWithTag("guidanceColumn").fetchSemanticsNode().boundsInRoot
        // A head that scrolls by nothing stands whole, though in a scroll container.
        val bar = compose.onNodeWithTag("maneuver").fetchSemanticsNode().let { head ->
            var parent = head.parent
            while (parent != null && !parent.scrolls()) parent = parent.parent
            parent
        }
        val top = node.positionInRoot.y
        assertTrue(
            "$what$tag bei $top..${top + node.size.height} nicht ganz in der Spalte $column " +
                "(Kopf scrollt: ${bar != null}; ${columnSizes()})",
            bar == null && top >= column.top - 1 && top + node.size.height <= column.bottom + 1
        )
    }

    protected fun statusBarHeight(scenario: ActivityScenario<MainActivity>): Int {
        var top = 0
        scenario.onActivity {
            top = ViewCompat.getRootWindowInsets(it.window.decorView)!!.getInsets(WindowInsetsCompat.Type.statusBars()).top
        }
        return top
    }

    /** Waits until [tag] lies whole in view, e.g. once scrolled there, and fails with what is cut off where it does not. */
    protected fun assertWholeInView(tag: String, index: Int = 0) {
        runCatching { compose.waitUntil(3_000) { cutOff(tag, index) == null } }
        cutOff(tag, index)?.let { fail("Nicht ganz zu sehen: $it") }
    }

    /** "Beenden", "Ton" and "Schritte" each show their word below the sign, whole, at any font size. */
    protected fun assertTheFootControlsKeepTheirWords() {
        mapOf("stopNavigation" to "Beenden", "muteNavigation" to "Ton", "showTimeline" to "Schritte").forEach { (tag, word) ->
            compose.onNodeWithTag(tag).inColumn().assertIsDisplayed()
            val label = compose.onNode(hasText(word) and hasAnyAncestor(hasTestTag(tag)), useUnmergedTree = true)
            label.assertIsDisplayed()
            cutShort(label.fetchSemanticsNode())?.let { fail("$word gekürzt: $it") }
        }
    }

    protected fun sameColour(a: Int, b: Int) = listOf(16, 8, 0).all { kotlin.math.abs((a shr it and 0xff) - (b shr it and 0xff)) <= 3 }

    protected fun lineNumberIn(tag: String, line: String) = compose.onNode(
        hasTestTag("lineBadge") and hasAnyDescendant(hasText(line)) and hasAnyAncestor(hasTestTag(tag)),
        useUnmergedTree = true
    )
}

/** The palette of the design the activity shows, light or dark, as the app picks it. */
internal fun paletteOf(scenario: ActivityScenario<MainActivity>): Palette {
    var dark = false
    scenario.onActivity { dark = it.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES }
    return paletteFor(dark)
}
