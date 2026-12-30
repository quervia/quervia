package de.quervia.app

import android.app.Activity
import android.content.res.Configuration
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import de.quervia.app.ui.paletteFor
import org.junit.AssumptionViolatedException
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement

/**
 * Checks the screen each time an activity of the test goes into the background (the test closes it, turns it, opens another
 * screen) and fails the test when a text there runs out of its room without an ellipsis, wraps next to a „·“, is set in green,
 * is clipped by a box that does not scroll, lies under a status or navigation bar one can tap, or on top of another text.
 * `assertIsDisplayed` passes for all of these.
 *
 * A test thus checks its last screen in whatever orientation and font scale it runs: `verify.sh --device --variant` runs the
 * suite upright, across and at large fonts. A test that means to check a screen in the middle calls [assertLayoutWhole].
 *
 * When the test fails, it has [FailureEvidence] write down what the screen showed.
 *
 * Before each test it waits until the system's configuration has settled: run across, the display turns back to the upright
 * launcher after every test, and an activity launched into that turn can stall its window (no frames, the test hangs).
 */
class LayoutGuard : TestRule {
    private val findings = mutableListOf<String>()
    private val createdAcross = java.util.WeakHashMap<Activity, Boolean>()
    private val onPause = ActivityLifecycleCallback { activity, stage ->
        when (stage) {
            Stage.CREATED -> createdAcross[activity] = activity.resources.configuration.isLandscape()
            Stage.PAUSED -> {
                // Not when it is about to be recreated: the screen stays, and the next instance is already on its way.
                if (!activity.isChangingConfigurations) FailureEvidence.atPause(activity)
                if (!turnedAway(activity)) {
                    // The lifecycle monitor only logs what a callback throws; the test must not pass unchecked.
                    val found = runCatching { layoutFaults(activity) }.getOrElse { listOf("Layout nicht prüfbar: $it") }
                    synchronized(findings) { findings += found }
                }
            }
            else -> Unit
        }
    }

    /**
     * Whether [activity] pauses to be recreated or closed in a window that has already turned, for instance back to the upright
     * launcher: its layout is still the one for the configuration it was created with, which it never redoes. That screen is
     * never shown.
     */
    private fun turnedAway(activity: Activity): Boolean {
        val decor = activity.window.decorView
        val across = createdAcross[activity] ?: return false
        return (activity.isChangingConfigurations || activity.isFinishing) && across != decor.width > decor.height
    }

    override fun apply(base: Statement, description: Description) = object : Statement() {
        override fun evaluate() {
            synchronized(findings) { findings.clear() }
            FailureEvidence.clear()
            awaitSettledConfiguration()
            val registry = ActivityLifecycleMonitorRegistry.getInstance()
            registry.addLifecycleCallback(onPause)
            val outcome = runCatching {
                base.evaluate()
                val found = synchronized(findings) { findings.distinct() }
                if (found.isNotEmpty()) throw AssertionError("Layout nicht ganz:\n" + found.joinToString("\n"))
            }
            registry.removeLifecycleCallback(onPause)
            // A test skipped by an assumption ends with an exception too.
            outcome.onFailure { if (it !is AssumptionViolatedException) FailureEvidence.save(description, it) }.getOrThrow()
        }
    }
}

/** Fails at once when the screen of [activity] shows a text cut short, clipped, under a system bar or on another text. */
internal fun assertLayoutWhole(activity: Activity) {
    var found = emptyList<String>()
    InstrumentationRegistry.getInstrumentation().runOnMainSync { found = layoutFaults(activity) }
    if (found.isNotEmpty()) throw AssertionError("Layout nicht ganz:\n" + found.joinToString("\n"))
}

/** Fails at once when a text on the screen of [activity] wraps next to a „·“. */
internal fun assertNoDotAtBreak(activity: Activity) {
    var found = emptyList<String>()
    InstrumentationRegistry.getInstrumentation().runOnMainSync {
        found = composeRoots(activity.window.decorView).flatMap { root ->
            textsOf(root.semanticsOwner.unmergedRootSemanticsNode).mapNotNull { text ->
                text.layout?.let(::dotAtBreak)?.let { "„${text.text}“: $it" }
            }
        }
    }
    if (found.isNotEmpty()) throw AssertionError("Zeile beginnt oder endet mit „·“:\n" + found.joinToString("\n"))
}

/** What is wrong with the texts on the screen of [activity]; empty when every text stands whole. Runs on the main thread. */
internal fun layoutFaults(activity: Activity): List<String> {
    val decor = activity.window.decorView
    if (decor.width == 0 || decor.height == 0) return emptyList()
    // The status bar is one of the bars one can tap on every device; Robolectric's says so only as a status bar.
    val bars = ViewCompat.getRootWindowInsets(decor)
        ?.getInsets(WindowInsetsCompat.Type.tappableElement() or WindowInsetsCompat.Type.statusBars())
    val free = Rect(
        bars?.left?.toFloat() ?: 0f,
        bars?.top?.toFloat() ?: 0f,
        decor.width - (bars?.right ?: 0).toFloat(),
        decor.height - (bars?.bottom ?: 0).toFloat()
    )
    val where = "${activity.javaClass.simpleName} ${decor.width}×${decor.height}, " +
        "Schrift ${activity.resources.configuration.fontScale}"
    val dark = activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    val green = paletteFor(dark).liveDot
    return composeRoots(decor).flatMap { root ->
        val texts = textsOf(root.semanticsOwner.unmergedRootSemanticsNode)
        texts.flatMap { faultsOf(it, free) + listOfNotNull(inGreen(it, green)) } + overlaps(texts)
    }.map { "$it ($where)" }
}

private class ShownText(val node: SemanticsNode, val text: String, val shown: Rect, val layout: TextLayoutResult?, val scrolls: Boolean)

private fun composeRoots(view: View): List<ViewRootForTest> = when {
    view is ViewRootForTest -> listOf(view)
    view is ViewGroup -> (0 until view.childCount).flatMap { composeRoots(view.getChildAt(it)) }
    else -> emptyList()
}

private fun textsOf(root: SemanticsNode): List<ShownText> {
    val found = mutableListOf<ShownText>()
    fun visit(node: SemanticsNode, scrolls: Boolean) {
        val semantics = node.readConfig()
        val scroller = scrolls ||
            SemanticsActions.ScrollBy in semantics ||
            SemanticsProperties.VerticalScrollAxisRange in semantics ||
            SemanticsProperties.HorizontalScrollAxisRange in semantics
        val text = semantics.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty()
        val drawn = SemanticsActions.GetTextLayoutResult in semantics && SemanticsProperties.HideFromAccessibility !in semantics
        if (text.isNotBlank() && drawn && node.layoutInfo.isPlaced) {
            val shown = node.boundsInWindow
            if (shown.width > 0f && shown.height > 0f) {
                val layout = mutableListOf<TextLayoutResult>().also { semantics[SemanticsActions.GetTextLayoutResult].action?.invoke(it) }
                found += ShownText(node, text, shown, layout.singleOrNull(), scroller)
            }
        }
        // Below clearAndSetSemantics stand only stand-ins (an invisible text holding a height) and parts read as one.
        if (!semantics.isClearingSemantics) node.readChildren().forEach { visit(it, scroller) }
    }
    visit(root, false)
    return found
}

private fun faultsOf(text: ShownText, free: Rect): List<String> {
    val faults = mutableListOf<String>()
    val name = "„${text.text}“"
    text.layout?.let { runsOut(it) }?.let { faults += "$name läuft aus seinem Feld: $it" }
    text.layout?.let { dotAtBreak(it) }?.let { faults += "$name bricht am „·“: $it" }
    val full = text.node.positionInWindow.let { Rect(it.x, it.y, it.x + text.node.size.width, it.y + text.node.size.height) }
    if (!text.scrolls && (text.shown.width < full.width - 1f || text.shown.height < full.height - 1f)) {
        faults += "$name angeschnitten: sichtbar ${text.shown}, ganz $full, ohne scrollenden Vorfahren"
    }
    val shown = text.shown
    val underNavigation = shown.bottom > free.bottom + .5f ||
        shown.left < free.left - .5f ||
        shown.right > free.right + .5f
    val under = listOfNotNull(
        "Statusleiste".takeIf { shown.top < free.top - .5f },
        "Navigationsleiste".takeIf { underNavigation }
    )
    if (under.isNotEmpty()) faults += "$name unter ${under.joinToString(" und ")}: ${text.shown}, frei $free"
    return faults
}

/**
 * A text set in the green of [green] (the palette's `liveDot`): the design has no state colour for text, a state is said by sign
 * and word. The green marks only the dot of live data.
 */
private fun inGreen(text: ShownText, green: Color): String? {
    val input = text.layout?.layoutInput ?: return null
    val colours = listOf(input.style.color) + input.text.spanStyles.map { it.item.color }
    return "„${text.text}“ ist grün gesetzt".takeIf { colours.any { it == green } }
}

/** Texts that share more than a sliver: one is drawn over the other. */
private fun overlaps(texts: List<ShownText>): List<String> {
    val faults = mutableListOf<String>()
    for (i in texts.indices) {
        for (j in i + 1 until texts.size) {
            val a = texts[i]
            val b = texts[j]
            val common = a.shown.intersect(b.shown)
            if (common.width > 2f && common.height > 2f && !related(a.node, b.node)) {
                faults += "„${a.text}“ ${a.shown} liegt auf „${b.text}“ ${b.shown}"
            }
        }
    }
    return faults
}

private fun related(a: SemanticsNode, b: SemanticsNode): Boolean {
    fun SemanticsNode.ancestors() = generateSequence(parent) { it.parent }
    return a.ancestors().any { it.id == b.id } || b.ancestors().any { it.id == a.id }
}

/**
 * How [layout] is cut short, for the failure message; null when it stands whole. Cut short is: ellipsized, too high, a line
 * wider than the room the text was given, or a word broken in two.
 */
internal fun cutShort(layout: TextLayoutResult): String? =
    if (layout.lineEllipsized().isNotEmpty() || layout.didOverflowHeight) describe(layout) else runsOut(layout)

/**
 * How [layout] runs out of the room it was given, for the failure message; null when it fits. Unlike [cutShort] an ellipsis is
 * no fault here: the app chose it for names of any length (places, stops), while a time or unit cut without one ("08:2") is.
 */
private fun runsOut(layout: TextLayoutResult): String? {
    val lines = 0 until layout.lineCount
    val lastBottom = if (layout.lineCount == 0) 0f else layout.getLineBottom(layout.lineCount - 1)
    // Not hasVisualOverflow: centred text is laid out over the full width, so its paragraph is always wider than its box. Nor
    // a line against the text's own width, which is its intrinsic width rounded and may be a pixel under the line's glyphs.
    // Nor didOverflowHeight alone: it is also set when maxLines cut lines that an ellipsis already stands for.
    val out = lastBottom > layout.size.height + .5f ||
        lines.any { layout.lineWidth(it) > layout.layoutInput.constraints.maxWidth + .5f } ||
        (0 until layout.lineCount - 1).any { line -> !breaksAfter(layout.layoutInput.text.text[layout.getLineEnd(line) - 1]) }
    return if (out) describe(layout) else null
}

/** The lines of [layout] that wrap next to a „·“: no line may begin or end with it. Null when there are none. */
internal fun dotAtBreak(layout: TextLayoutResult): String? {
    val text = layout.layoutInput.text.text
    fun line(at: Int) = text.substring(layout.getLineStart(at), layout.getLineEnd(at)).trim()
    val lines = (0 until layout.lineCount).map(::line)
    val broken = (0 until lines.size - 1).any { lines[it].endsWith('·') || lines[it + 1].startsWith('·') }
    return if (broken) lines.joinToString(" | ") else null
}

private fun TextLayoutResult.lineEllipsized() = (0 until lineCount).filter { isLineEllipsized(it) }

private fun TextLayoutResult.lineWidth(line: Int) = getLineRight(line) - getLineLeft(line)

private fun describe(layout: TextLayoutResult) =
    "„${layout.layoutInput.text}“ in ${layout.layoutInput.constraints}: ${layout.size}, ${layout.lineCount} Zeilen, " +
        "gekürzt in ${layout.lineEllipsized()}, zu hoch ${layout.didOverflowHeight}, " +
        "Zeilenbreiten ${(0 until layout.lineCount).map { layout.lineWidth(it) }}"

/** A line may end after a space (but not a no-break space), a line break or a hyphen, dash or slash; elsewhere a word was broken. */
private fun breaksAfter(char: Char) = (char.isWhitespace() && char != '\u00A0' && char != '\u202F') || char in "-/–\u00AD"

private fun android.content.res.Configuration.isLandscape() = orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
