package de.quervia.app

import android.graphics.Color
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso
import androidx.test.platform.app.InstrumentationRegistry
import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.MapPoint
import de.quervia.app.data.Place
import de.quervia.app.data.PlanningService
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import org.junit.Assert.fail

/** A planning service on the plain map that finds [hits] for every query and rides straight there by bicycle. */
internal fun searchAndCycle(hits: List<Place>, meters: Double = 1_000.0, seconds: Double = 300.0) = object : PlanningService {
    override val mapStyle = PLAIN_MAP_STYLE
    override suspend fun search(query: String) = hits
    override suspend fun bicycleRoute(start: MapPoint, destination: MapPoint) = BicycleRoute(listOf(start, destination), meters, seconds)
}

/**
 * Whether the route's header keeps the "i", the star and "Nur Nahverkehr" in "⋮": in the column beside the map (a window of
 * 600 dp and wider) at large type. Read from the window and the font, so a menu shown or left out at the wrong time fails.
 */
internal fun androidx.compose.ui.test.junit4.ComposeTestRule.headerHasMenu(): Boolean {
    waitForIdle()
    val menu = java.util.concurrent.atomic.AtomicBoolean()
    InstrumentationRegistry.getInstrumentation().runOnMainSync {
        val activity = androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
            .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED).single()
        val configuration = activity.resources.configuration
        menu.set(configuration.screenWidthDp >= 600 && configuration.fontScale > de.quervia.app.planner.LARGE_TYPE)
    }
    return menu.get()
}

/** [tag] in the route's header: beside the destination, or as an entry of "⋮", which this then opens. */
internal fun androidx.compose.ui.test.junit4.ComposeTestRule.headerEntry(tag: String): SemanticsNodeInteraction {
    if (headerHasMenu() &&
        onAllNodesWithTag(
            tag
        ).fetchSemanticsNodes().isEmpty()
    ) {
        onNodeWithTag("headerMore").assertIsDisplayed().performClick()
    }
    return onNodeWithTag(tag)
}

/**
 * Closes the open header menu ("⋮") with Back and waits until its popup has left the tree. Any lingering soft keyboard (for
 * example from the time dialog's input) is closed first so Back dismisses the popup rather than the keyboard.
 */
internal fun ComposeTestRule.closeHeaderMenu() {
    androidx.test.espresso.Espresso.closeSoftKeyboard()
    androidx.test.espresso.Espresso.pressBack()
    waitUntil(5_000) { onAllNodesWithTag("toggleFavorite").fetchSemanticsNodes().isEmpty() }
}

/**
 * Across the column stands at the left edge, 360 dp wide plus a cut-out or the navigation buttons at that side, with the
 * map beside it from the top to the bottom edge of the window, not under it.
 */
internal fun ComposeTestRule.assertColumnBesideTheMap(scenario: ActivityScenario<MainActivity>) {
    waitForIdle()
    val window = AtomicReference<IntArray>()
    val start = AtomicReference<Float>()
    val density = AtomicReference<Float>()
    scenario.onActivity { activity ->
        val root = activity.window.decorView
        window.set(intArrayOf(root.width, root.height))
        val insets = ViewCompat.getRootWindowInsets(root)!!
            .getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
        start.set(insets.left.toFloat())
        density.set(activity.resources.displayMetrics.density)
    }
    val column = onNodeWithTag("planColumn").fetchSemanticsNode().boundsInWindow
    val map = onNodeWithTag("map").fetchSemanticsNode().boundsInWindow
    val problems = listOfNotNull(
        "Spalte beginnt bei ${column.left}".takeIf { column.left > 1f },
        "Spalte ${column.width} px breit statt 360 dp (${360 * density.get() + start.get()} px)"
            .takeIf { kotlin.math.abs(column.width - (360 * density.get() + start.get())) > 2f },
        "Karte beginnt bei ${map.left}, Spalte endet bei ${column.right}".takeIf { map.left < column.right - 1f },
        "Karte reicht von ${map.top} bis ${map.bottom}, Fenster ${window.get()[1]} px hoch".takeIf {
            map.top > 1f || map.bottom < window.get()[1] - 1f
        },
        "Karte endet bei ${map.right}, Fenster ${window.get()[0]} px breit".takeIf { map.right < window.get()[0] - 1f }
    )
    if (problems.isNotEmpty()) fail("Spalte und Karte stehen nicht nebeneinander: " + problems.joinToString("; "))
}

/** The column beside the map, when the window is wide enough for it; null upright. */
internal fun ComposeTestRule.besideColumn(): Rect? = onAllNodesWithTag("planColumn").fetchSemanticsNodes().firstOrNull()?.boundsInWindow

internal fun sameColour(actual: Int, expected: Int) = abs(Color.red(actual) - Color.red(expected)) <= 6 &&
    abs(Color.green(actual) - Color.green(expected)) <= 6 &&
    abs(Color.blue(actual) - Color.blue(expected)) <= 6

/**
 * The time chip above the connections, scrolled into view. In the column beside the map it sits in a row that scrolls
 * sideways, and performScrollTo only scrolls the nearest scrolling ancestor, that row: the list is scrolled to the row first.
 */
internal fun ComposeTestRule.transitTimeInView(): SemanticsNodeInteraction {
    onNodeWithTag("transitHeaderLine").performScrollTo()
    return onNodeWithTag("transitTime").performScrollTo()
}
