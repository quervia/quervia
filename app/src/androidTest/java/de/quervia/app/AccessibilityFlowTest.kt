package de.quervia.app

import android.os.ParcelFileDescriptor
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** What a screen reader announces and how the flow holds up with large system fonts; only the planning boundary is fixed. */
@RunWith(AndroidJUnit4::class)
internal class AccessibilityFlowTest : AccessibilityTestBase() {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private var fontScale = "1.0"

    private val launchTrace = StringBuffer()
    private var launchedAt = ""
    private val lifecycle = ActivityLifecycleCallback { activity, stage ->
        if (activity is MainActivity && stage != Stage.PRE_ON_CREATE) {
            val configuration = activity.resources.configuration
            trace(
                "${System.identityHashCode(activity)} $stage font=${configuration.fontScale} orientation=${configuration.orientation} " +
                    "changing=${activity.changingConfigurations} finishing=${activity.isFinishing}"
            )
        }
    }

    private fun trace(event: String) {
        launchTrace.append("${System.currentTimeMillis()} $event\n")
    }

    private fun shell(command: String): String {
        if (command.startsWith("settings put")) trace(command)
        return ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use {
            String(it.readBytes()).trim()
        }
    }

    @Before fun setUp() {
        ActivityLifecycleMonitorRegistry.getInstance().addLifecycleCallback(lifecycle)
        fontScale = shell("settings get system font_scale").takeIf { it.isNotEmpty() && it != "null" } ?: "1.0"
    }

    @After fun reset() {
        ActivityLifecycleMonitorRegistry.getInstance().removeLifecycleCallback(lifecycle)
        setFontScale(fontScale, ::shell)
    }

    private fun awaitFocus(scenario: ActivityScenario<MainActivity>, field: String) {
        trace("Waiting for focus before $field")
        var checks = 0
        runCatching {
            compose.waitUntil(5_000) {
                var focused = false
                scenario.onActivity { focused = it.hasWindowFocus() }
                checks++
                focused
            }
        }.onFailure {
            // Each check runs on the main thread, so only a few of them in the whole wait mean that thread was busy.
            trace("No focus after $checks checks")
            throw AssertionError("No window focus before $field: $it\n$launchTrace${windowReport()}", it)
        }
    }

    /** What the system knows about focus and windows, in short for the failure itself; [FailureEvidence] keeps the whole of it. */
    private fun windowReport(): String = listOf(
        Triple("logcat -d -b events -v epoch -t $launchedAt", Regex("input_focus|configuration_changed|am_anr| wm_"), 120),
        Triple("dumpsys window", Regex("^ *Window #|mDrawState|isReadyForDisplay|mCurrentFocus|mFocusedApp"), 60),
        Triple("dumpsys input", Regex("Focus|MainActivity|NO_WINDOW|NOT_VISIBLE"), 60)
    ).joinToString("\n") { (command, wanted, limit) ->
        val found = runCatching { shell(command).lines().filter(wanted::containsMatchIn).takeLast(limit).joinToString("\n") }
        "--- $command\n" + found.getOrElse { "not readable: $it" }
    }

    private fun launchAndPlan(): ActivityScenario<MainActivity> {
        val configuration = application.resources.configuration
        trace("Launch originalFont=$fontScale appFont=${configuration.fontScale} orientation=${configuration.orientation}")
        launchedAt = "%.3f".format(java.util.Locale.ROOT, System.currentTimeMillis() / 1000.0)
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription("Karte bereit").fetchSemanticsNodes().isNotEmpty() }
        for ((field, query) in listOf("destinationField" to "Köln Zoo", "startField" to "Bonn UN Campus")) {
            // After a font change the map can be ready before Android gives the window input focus.
            awaitFocus(scenario, field)
            compose.onNodeWithTag(field).performClick().performTextInput(query)
            compose.awaitKeyboard(scenario)
            compose.sendSearch(field)
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("searchResult").fetchSemanticsNodes().isNotEmpty() }
            compose.awaitKeyboardGone(scenario)
            compose.tapHit()
        }
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("routeDuration").fetchSemanticsNodes().isNotEmpty() }
        return scenario
    }

    @Test fun everyControlIsNamedAndSelectionIsAnnounced() {
        val scenario = launchAndPlan()
        try {
            assertEquals(emptyList<String>(), unnamedControls())
            compose.onNodeWithTag("modeBicycle").assertIsSelected()
            compose.onNodeWithTag("modeTransit").assertIsNotSelected().performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("connection").fetchSemanticsNodes().size == 2 }
            val first = compose.onAllNodesWithTag("connection")[0]
            first.assert(
                SemanticsMatcher("names its action") { it.readConfig().getOrNull(SemanticsActions.OnClick)?.label == "Fahrt ansehen" }
            )
            first.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, androidx.compose.ui.semantics.Role.Button))
            first.performScrollTo().performClick()
            // The chosen trip: its head is a heading, the way back and every control are named.
            compose.onNodeWithTag("tripHead").assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
            compose.onNodeWithTag("closeConnection").assertContentDescriptionEquals("Zurück zu den Verbindungen")
            assertEquals(emptyList<String>(), unnamedControls())
            compose.onNodeWithTag("closeConnection").performClick()
            // Beside the destination the star says its state; at large type across it is an entry in "⋮" that names it.
            if (compose.headerHasMenu()) {
                compose.assertFavoriteSays("Ziel merken")
            } else {
                compose.onNodeWithTag(
                    "toggleFavorite"
                ).assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "kein Favorit"))
            }
            // The saved destinations are part of editing start and destination, which the header opens.
            compose.onNodeWithTag("routeHeader").performClick()
            assertEquals(emptyList<String>(), unnamedControls())
            compose.onNodeWithTag("destinationField").performClick()
            compose.awaitKeyboard(scenario)
            compose.onNodeWithTag("savedList").assertIsDisplayed()
            assertEquals(emptyList<String>(), unnamedControls())
            compose.onNodeWithTag("closeSearch").performClick()
            compose.onNodeWithTag("closeEditing").performClick()
            compose.transitTimeInView().performClick()
            compose.onNodeWithTag(
                "timeArrive"
            ).assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, androidx.compose.ui.semantics.Role.RadioButton))
            assertEquals(emptyList<String>(), unnamedControls())
        } finally {
            scenario.close()
        }
    }

    @Test fun twiceTheSystemFontSizeKeepsEveryStepReachable() {
        setFontScale("2.0", ::shell)
        val scenario = launchAndPlan()
        try {
            compose.onNodeWithTag("routeDuration").assertIsDisplayed().assert(hasContentDescription("1 Stunde 34 Minuten"))
            compose.onNodeWithTag("modeTransit").performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("connection").fetchSemanticsNodes().isNotEmpty() }
            compose.onAllNodesWithTag("connection")[1].performScrollTo().assertIsDisplayed().performClick()
            // The trip's band scrolls between its head and "Begleiten", which stays reachable at the bottom edge.
            compose.onNodeWithTag(
                "rideLine",
                useUnmergedTree = true
            ).performScrollTo().assertIsDisplayed().assertTextContains("Stadtbahn 16", substring = true)
            compose.onNodeWithTag("guideConnection").assertIsDisplayed()
            compose.onNodeWithTag("closeConnection").assertIsDisplayed().performClick()
            compose.transitTimeInView().assertIsDisplayed().performClick()
            compose.chooseInTimeDialog("timeDepart")
            compose.chooseInTimeDialog("dayTomorrow")
            compose.onNodeWithTag("confirmTime").assertIsDisplayed()
            compose.confirmTime()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("connection").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("transitTime").performScrollTo().assert(hasContentDescription("Abfahrt Do 19.11.", substring = true))
            compose.assertFavoriteSays("Ziel merken")
            compose.onNodeWithTag("swapEndpoints").assertIsDisplayed()
            // The switch cuts no duration.
            for (tag in listOf("modeTransit", "modeBicycle", "modeCar")) compose.onNodeWithTag(tag).assertIsDisplayed()
            compose.onNodeWithTag(
                "modeBicycleDuration",
                useUnmergedTree = true
            ).assertTextEquals("1:34\u00A0h").assert(hasContentDescription("1 Stunde 34 Minuten"))
            assertStartNotCut()
            compose.onNodeWithTag("modeBicycle").performClick()
            compose.onNodeWithTag("startNavigation").assertIsDisplayed()
        } finally {
            scenario.close()
        }
    }

    @Test fun theHeaderAndTheSwitchSayWhatTheyDo() {
        val scenario = launchAndPlan()
        try {
            compose.onNodeWithTag("closeRoute").assertContentDescriptionEquals("Route schließen")
            compose.onNodeWithTag("swapEndpoints").assertContentDescriptionEquals("Start und Ziel tauschen")
            compose.onNodeWithTag("routeHeader")
                .assert(
                    SemanticsMatcher("names its action") {
                        it.readConfig().getOrNull(SemanticsActions.OnClick)?.label == "Start und Ziel ändern"
                    }
                )
            // The switch is a group of tabs; "Öffis" is read out as bus and train, a duration still loading or missing says so.
            for (tag in listOf("modeTransit", "modeBicycle", "modeCar")) {
                compose.onNodeWithTag(
                    tag
                ).assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, androidx.compose.ui.semantics.Role.Tab))
            }
            compose.onNodeWithTag("modeTransit").assertContentDescriptionContains("Bus und Bahn", substring = true)
            // The test service plans no cars: the car field stays, without a duration.
            compose.waitUntil(5_000) {
                compose.onAllNodes(
                    hasTestTag("modeCarDuration") and hasContentDescription("entfällt"),
                    useUnmergedTree = true
                ).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("modeCar").assertContentDescriptionContains("entfällt", substring = true)
            compose.onNodeWithTag("modeBicycle").assertIsSelected().assertTextContains("1:34\u00A0h", substring = true)
            val notes = compose.onNodeWithTag("routeNotes")
            notes.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "zugeklappt"))
            if (scenario.lowColumn()) compose.inView(notes)
            notes.assertIsDisplayed().performClick()
            compose.onNodeWithTag("routeNotes").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "aufgeklappt"))
            assertEquals(emptyList<String>(), unnamedControls())
        } finally {
            scenario.close()
        }
    }
}
