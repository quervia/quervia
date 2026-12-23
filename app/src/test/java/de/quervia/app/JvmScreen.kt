package de.quervia.app

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import de.quervia.app.data.BicycleRoute
import java.lang.reflect.Method
import org.junit.runner.Description
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.TestLifecycleApplication

/**
 * The screen of the emulator CI runs the device tests on, upright and across. In pixels, and in full at every turn: from whole
 * dp, or from the last size with "+land" alone, Robolectric rounds the pixels down, a few more with each turn.
 */
internal const val PHONE_UPRIGHT = "port-420dpi-1080x2400"
internal const val PHONE_ACROSS = "land-420dpi-2400x1080"

private fun turnDisplay(across: Boolean) = RuntimeEnvironment.setQualifiers("+" + if (across) PHONE_ACROSS else PHONE_UPRIGHT)

private fun Context.isAcross() = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

/** Fails where the display, as the app is told of it, has not exactly the emulator's size, upright or across. */
private fun assertDisplay(across: Boolean) = RuntimeEnvironment.getApplication().run {
    assertSize("The display", resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels, across)
}

private fun Activity.assertWindow(across: Boolean) = assertSize("The window", window.decorView.width, window.decorView.height, across)

private fun Context.assertSize(what: String, width: Int, height: Int, across: Boolean) {
    val size = resources.configuration.run { "${width}x$height px, ${screenWidthDp}x$screenHeightDp dp" }
    val intended = if (across) "2400x1080 px, 914x411 dp" else "1080x2400 px, 411x914 dp"
    check(size == intended) { "$what is $size instead of $intended" }
}

/**
 * The app for JVM tests of whole screens: an empty box says "Karte bereit" in the place of every map, location and
 * notifications are granted, and the status and navigation bars take the room they take on the emulator.
 */
internal class JvmApplication :
    QuerviaApplication(),
    TestLifecycleApplication {
    private val barsBefore = SystemBars.behaviors()

    /** How the phone is held when the app opens, as the device variants "hoch" and "quer" hold it. */
    var heldAcross = false

    override fun startMaps() = Unit

    override fun keepMapAlong(route: BicycleRoute) = Unit

    override fun onCreate() {
        super.onCreate()
        testMap = { modifier -> Box(modifier.semantics { contentDescription = "Karte bereit" }) }
        shadowOf(this).grantPermissions(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.POST_NOTIFICATIONS
        )
        SystemBars.show("STANDARD_STATUS_BAR", "GESTURAL_NAVIGATION")
    }

    override fun beforeTest(method: Method?) = assertDisplay(isAcross())

    override fun prepareTest(test: Any?) = Unit

    // Robolectric resets the display between tests but not its bars, which would take height from every later test class.
    override fun afterTest(method: Method?) = SystemBars.set(barsBefore)
}

/** Robolectric's status and navigation bar, which it does not show unless told, by a class it keeps to itself. */
private object SystemBars {
    private val type = Class.forName("org.robolectric.shadows.SystemUi")
    private val ofDisplay = type.getDeclaredMethod("systemUiForDefaultDisplay").apply { isAccessible = true }

    private fun call(name: String, vararg arguments: Any): Any? =
        type.declaredMethods.single { it.name == name }.apply { isAccessible = true }.invoke(ofDisplay.invoke(null), *arguments)

    /** How the two bars stand now. */
    fun behaviors() = listOf("getStatusBarBehavior", "getNavigationBarBehavior").map { checkNotNull(call(it)) }

    fun set(behaviors: List<Any>) {
        call("setBehavior", *behaviors.toTypedArray())
    }

    fun show(vararg names: String) = set(names.map { type.getDeclaredField(it).apply { isAccessible = true }.get(null) })
}

internal fun emptyComposeRule(): ComposeTestRule = createEmptyComposeRule()

/** On the device this keeps the screen of a failed test; on the JVM the failure itself says what stood where. */
internal object FailureEvidence {
    fun clear() = Unit
    fun atPause(@Suppress("UNUSED_PARAMETER") activity: Activity) = Unit
    fun save(@Suppress("UNUSED_PARAMETER") test: Description, @Suppress("UNUSED_PARAMETER") cause: Throwable) = Unit
}

/** Waits for the box that stands in for the map. */
internal fun ComposeTestRule.awaitMap() {
    waitUntil(15_000) { onAllNodesWithContentDescription("Karte bereit").fetchSemanticsNodes().isNotEmpty() }
}

/** Turns the activity across or upright and waits for the recreated map. */
internal fun ComposeTestRule.turnTo(scenario: ActivityScenario<MainActivity>, across: Boolean) {
    waitForIdle()
    turnDisplay(across)
    awaitMap()
    waitForIdle()
    assertDisplay(across)
    scenario.onActivity { it.assertWindow(across) }
}

internal fun setFontScale(scale: String) {
    awaitSettledConfiguration()
    RuntimeEnvironment.setFontScale(scale.toFloat())
    awaitSettledConfiguration()
    val across = RuntimeEnvironment.getApplication().isAcross()
    assertDisplay(across)
    ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).forEach { it.assertWindow(across) }
}

internal fun systemFontScale(): String = RuntimeEnvironment.getFontScale().toString()

internal fun awaitSettledConfiguration() = InstrumentationRegistry.getInstrumentation().waitForIdleSync()

/** Closes the activity. The phone is then held as before the test turned the app, so the next launch starts that way, as on the device. */
internal fun ActivityScenario<MainActivity>.closeUpright() {
    close()
    holdPhone((RuntimeEnvironment.getApplication() as JvmApplication).heldAcross)
}

/** Holds the phone upright or across for every launch of the test. */
internal fun holdPhone(across: Boolean) {
    (RuntimeEnvironment.getApplication() as JvmApplication).heldAcross = across
    turnDisplay(across)
    assertDisplay(across)
}

/** The parameter of the tests that open the app both ways: whether the phone is held across at every launch. */
internal val HELD_BOTH_WAYS = listOf(arrayOf<Any>(false), arrayOf<Any>(true))

/** Types [query] into [field], sends it and picks the first hit. */
internal fun ComposeTestRule.searchAndPick(field: String, query: String) {
    onNodeWithTag(field).performTextInput(query)
    onNodeWithTag(field).performImeAction()
    waitUntil(5_000) { onAllNodesWithTag("searchResult").fetchSemanticsNodes().isNotEmpty() }
    onAllNodesWithTag("searchResult").onFirst().performScrollTo().performClick()
    waitUntil(5_000) { onAllNodesWithTag("searchList").fetchSemanticsNodes().isEmpty() }
}

/** The time chip above the connections, scrolled into view: first the list to its row, then the row, which scrolls sideways, to it. */
internal fun ComposeTestRule.transitTimeInView(): SemanticsNodeInteraction {
    onNodeWithTag("transitHeaderLine").performScrollTo()
    return onNodeWithTag("transitTime").performScrollTo()
}
