package de.quervia.app

import android.os.ParcelFileDescriptor
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.MapPoint
import de.quervia.app.data.Place
import de.quervia.app.data.PlanningService
import de.quervia.app.map.MAP_ATTRIBUTION
import de.quervia.app.transit.PlanningZone
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.TransitLeg
import de.quervia.app.transit.TransitStop
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZonedDateTime
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** What a screen reader announces and how the flow holds up with large system fonts; only the planning boundary is fixed. */
@RunWith(AndroidJUnit4::class)
class AccessibilityFlowTest {
    @get:Rule val compose = createEmptyComposeRule()

    @get:Rule val layout = LayoutGuard()

    @get:Rule val withoutLocation = WithoutLocation()

    private val application = ApplicationProvider.getApplicationContext<QuerviaApplication>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val bonn = Place("Bonn UN Campus", "Gronau, Bonn", "Haltestelle", MapPoint(50.7200, 7.1150))
    private val zoo = Place("Köln Zoo/Flora", "Riehl, Köln", "Haltestelle", MapPoint(50.9580, 6.9730))
    private fun at(hour: Int, minute: Int): Instant = LocalDateTime.of(2026, 11, 18, hour, minute).atZone(PlanningZone).toInstant()
    private val campus = TransitStop("Bonn UN Campus", "1")
    private val hbf = TransitStop("Köln Hbf", "4")
    private val connections = listOf(
        TransitConnection(
            at(8, 2),
            at(9, 5),
            listOf(
                TransitLeg(
                    "RAIL", null, null, "RB 26", "Köln-Mülheim", campus, hbf,
                    at(
                        8,
                        10
                    ),
                    at(8, 40), 25_000.0, listOf(bonn.point, zoo.point)
                ),
                TransitLeg("TRAM", "18", null, null, "Thielenbruch", hbf, null, at(8, 49), at(9, 5), 3_000.0, listOf(zoo.point, bonn.point))
            )
        ),
        TransitConnection(
            at(8, 20),
            at(9, 21),
            listOf(
                TransitLeg("TRAM", "16", null, null, null, null, null, at(8, 20), at(9, 21), 27_000.0, listOf(bonn.point, zoo.point))
            )
        )
    )
    private var fontScale = "1.0"

    private val launchTrace = StringBuffer()
    private var launchedAt = ""
    private val lifecycle = ActivityLifecycleCallback { activity, stage ->
        if (activity is MainActivity && stage != Stage.PRE_ON_CREATE) {
            val config = activity.resources.configuration
            trace(
                "${System.identityHashCode(activity)} $stage font=${config.fontScale} orientation=${config.orientation} " +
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
        application.clearSavedDestinations()
        fontScale = shell("settings get system font_scale").takeIf { it.isNotEmpty() && it != "null" } ?: "1.0"
        application.testClock = { LocalDateTime.of(2026, 11, 18, 7, 55).atZone(PlanningZone) }
        application.testService = object : PlanningService {
            override val mapStyle = PLAIN_MAP_STYLE
            override suspend fun search(query: String) = listOf(if (query.startsWith("Bonn")) bonn else zoo)
            override suspend fun bicycleRoute(start: MapPoint, destination: MapPoint) =
                BicycleRoute(listOf(start, destination), 27_000.0, 5_600.0)
            override suspend fun transitConnections(start: MapPoint, destination: MapPoint, time: ZonedDateTime, arriveBy: Boolean) =
                connections
        }
    }

    @After fun reset() {
        ActivityLifecycleMonitorRegistry.getInstance().removeLifecycleCallback(lifecycle)
        setFontScale(fontScale, ::shell)
        application.testService = null
        application.testClock = null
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

    /** What the system knows about focus and windows. CI keeps the JUnit failure, but not the emulator and its event buffer. */
    private fun windowReport(): String = listOf(
        Triple("logcat -d -b events -v epoch -t $launchedAt", Regex("input_focus|configuration_changed|am_anr| wm_"), 120),
        Triple("dumpsys window", Regex("^ *Window #|mDrawState|isReadyForDisplay|mCurrentFocus|mFocusedApp"), 60),
        Triple("dumpsys input", Regex("Focus|MainActivity|NO_WINDOW|NOT_VISIBLE"), 60)
    ).joinToString("\n") { (command, wanted, limit) ->
        val found = runCatching { shell(command).lines().filter(wanted::containsMatchIn).takeLast(limit).joinToString("\n") }
        "--- $command\n" + found.getOrElse { "not readable: $it" }
    }

    private fun launchAndPlan(): ActivityScenario<MainActivity> {
        val config = application.resources.configuration
        trace("Launch originalFont=$fontScale appFont=${config.fontScale} orientation=${config.orientation}")
        launchedAt = "%.3f".format(java.util.Locale.ROOT, System.currentTimeMillis() / 1000.0)
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription("Karte bereit").fetchSemanticsNodes().isNotEmpty() }
        for ((field, query) in listOf("destinationField" to "Köln Zoo", "startField" to "Bonn UN Campus")) {
            // After a font change the map can be ready before Android gives the window input focus.
            awaitFocus(scenario, field)
            compose.onNodeWithTag(field).performClick().performTextInput(query)
            compose.awaitKeyboard(scenario)
            compose.onNodeWithTag(field).performImeAction()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("searchResult").fetchSemanticsNodes().isNotEmpty() }
            compose.awaitKeyboardGone(scenario)
            compose.onAllNodesWithTag("searchResult")[0].performScrollTo().performClick()
        }
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("routeDuration").fetchSemanticsNodes().isNotEmpty() }
        return scenario
    }

    private fun unnamedControls(): List<String> = compose.onAllNodes(hasClickAction()).fetchSemanticsNodes().filter { node ->
        val config = node.config
        val spoken = listOfNotNull(
            config.getOrNull(SemanticsProperties.Text)?.joinToString { it.text },
            config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(),
            config.getOrNull(SemanticsProperties.EditableText)?.text,
            config.getOrNull(SemanticsActions.OnClick)?.label
        ) + node.children.mapNotNull { child -> child.config.getOrNull(SemanticsProperties.Text)?.joinToString { it.text } }
        spoken.all { it.isBlank() }
    }.map(SemanticsNode::toString)

    @Test fun everyControlIsNamedAndSelectionIsAnnounced() {
        val scenario = launchAndPlan()
        try {
            assertEquals(emptyList<String>(), unnamedControls())
            compose.onNodeWithTag("modeBicycle").assertIsSelected()
            compose.onNodeWithTag("modeTransit").assertIsNotSelected().performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("connection").fetchSemanticsNodes().size == 2 }
            val first = compose.onAllNodesWithTag("connection")[0]
            first.assert(SemanticsMatcher("names its action") { it.config.getOrNull(SemanticsActions.OnClick)?.label == "Fahrt ansehen" })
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

    /**
     * Across at 1.3 times the font size the panel below the fields is hardly higher than "Hinweise". A tap on it brings the
     * notes into view, the first of them whole, instead of folding them out below the panel's edge with only the arrow turning.
     */
    @Test fun acrossWithALargeFontTheOpenedNotesComeIntoView() {
        setFontScale("1.3", ::shell)
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            scenario.onActivity { it.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
            compose.waitUntil(10_000) {
                val size = java.util.concurrent.atomic.AtomicReference<IntArray>()
                scenario.onActivity { size.set(intArrayOf(it.window.decorView.width, it.window.decorView.height)) }
                size.get()[0] > size.get()[1]
            }
            compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription("Karte bereit").fetchSemanticsNodes().isNotEmpty() }
            // Only the destination: the fields stay open above the panel, which leaves it low.
            compose.onNodeWithTag("destinationField").performTextInput("Köln Zoo")
            compose.awaitKeyboard(scenario)
            compose.onNodeWithTag("destinationField").performImeAction()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("searchResult").fetchSemanticsNodes().isNotEmpty() }
            compose.awaitKeyboardGone(scenario)
            compose.onAllNodesWithTag("searchResult")[0].performScrollTo().performClick()
            compose.onNodeWithTag("modeTransit").performClick()
            compose.onNodeWithTag("planColumn").assertIsDisplayed()
            compose.onNodeWithTag("routeNotes").performScrollTo().performClick()
            compose.waitForIdle()
            // Measured unclipped: the whole first note within the panel's window.
            val notice = compose.onNodeWithTag("scheduleNotice").assertIsDisplayed().fetchSemanticsNode().let {
                it.positionInRoot.y to it.positionInRoot.y + it.size.height
            }
            val panel = compose.onNodeWithTag(
                "routePanel"
            ).fetchSemanticsNode().let { it.positionInRoot.y to it.positionInRoot.y + it.size.height }
            assertTrue("first note $notice whole in the panel $panel", notice.first >= panel.first && notice.second <= panel.second)
        } finally {
            scenario.closeUpright()
        }
    }

    /**
     * Across at 1.3 times the font size the page about Quervia covers the whole screen, its bar stays whole and every row can be
     * scrolled to and tapped at its full height; back returns to the column.
     */
    @Test fun acrossWithALargeFontTheAboutPageKeepsEveryRowReachable() {
        setFontScale("1.3", ::shell)
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            compose.turnTo(scenario, across = true)
            compose.onNodeWithTag("planColumn").assertIsDisplayed()
            compose.onNodeWithTag("destinationField").performClick()
            compose.awaitKeyboard(scenario)
            compose.onNodeWithTag("aboutQuervia").performScrollTo().performClick()
            val root = compose.onRoot().fetchSemanticsNode().size
            val page = compose.onNodeWithTag("aboutScreen").assertIsDisplayed().fetchSemanticsNode().size
            assertEquals("the page covers column and map", root, page)
            val density = compose.onRoot().fetchSemanticsNode().layoutInfo.density.density
            for (tag in listOf("aboutSource", "aboutImprint", "aboutPrivacy")) {
                val row = compose.onNodeWithTag(tag).performScrollTo().assertIsDisplayed().assertHasClickAction().fetchSemanticsNode()
                assertTrue("$tag is lower than 44 dp", row.size.height >= 44 * density - 1)
            }
            compose.onAllNodesWithTag("aboutDataSource").onLast().performScrollTo().assertIsDisplayed()
            compose.onNodeWithTag("closeAbout").assertIsDisplayed()
            compose.onNodeWithText("Über Quervia").assertIsDisplayed()
            assertEquals(emptyList<String>(), unnamedControls())
            compose.onNodeWithTag("closeAbout").performClick()
            compose.onNodeWithTag("aboutScreen").assertDoesNotExist()
            compose.onNodeWithTag("searchList").assertIsDisplayed()
        } finally {
            scenario.closeUpright()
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
            compose.onNodeWithTag("timeDepart").performScrollTo().performClick()
            compose.onNodeWithTag("dayTomorrow").performScrollTo().performClick()
            compose.onNodeWithTag("confirmTime").assertIsDisplayed().performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("connection").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("transitTime").performScrollTo().assert(hasContentDescription("Abfahrt Do 19.11.", substring = true))
            compose.assertFavoriteSays("Ziel merken")
            compose.onNodeWithTag("swapEndpoints").assertIsDisplayed()
            // The switch grows with the font instead of cutting the durations.
            for (tag in listOf("modeTransit", "modeBicycle", "modeCar")) compose.onNodeWithTag(tag).assertIsDisplayed()
            compose.onNodeWithTag(
                "modeBicycleDuration",
                useUnmergedTree = true
            ).assertTextEquals("1\u00A0Std. 34\u00A0Min.").assert(hasContentDescription("1 Stunde 34 Minuten"))
            assertStartNotCut()
            compose.onNodeWithTag("modeBicycle").performClick()
            compose.onNodeWithTag("startNavigation").assertIsDisplayed()
        } finally {
            scenario.close()
        }
    }

    @Test fun acrossAtLargeTypeTwoConnectionsStandWholeAboveTheSwitch() {
        setFontScale("1.3", ::shell)
        val scenario = launchAndPlan()
        try {
            compose.turnTo(scenario, across = true)
            compose.onNodeWithTag("modeTransit").performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("connection").fetchSemanticsNodes().size == 2 }
            compose.waitForIdle()
            val list = compose.onNodeWithTag("connectionList").fetchSemanticsNode().boundsInRoot
            for (row in compose.onAllNodesWithTag("connection").fetchSemanticsNodes()) {
                val top = row.positionInRoot.y
                val bottom = top + row.size.height
                assertTrue("Connection $top..$bottom outside $list", top >= list.top - 1 && bottom <= list.bottom + 1)
            }
            assertLaterButtonWholeOrHidden(list.bottom)
            compose.transitTimeInView().assertIsDisplayed()
            compose.onNodeWithTag("earlierConnections").assertIsDisplayed()
        } finally {
            scenario.closeUpright()
        }
    }

    private fun assertLaterButtonWholeOrHidden(bottom: Float) {
        val button = compose.onNodeWithTag("laterConnections").fetchSemanticsNode()
        val top = button.positionInRoot.y
        val fade = with(button.layoutInfo.density) { de.quervia.app.ui.MORE_BELOW.toPx() }
        if (top >= bottom || top + button.size.height <= bottom - fade) return

        // Semantics still expose covered content, so check the pixels where the label and chevron would be.
        val image = compose.onRoot().captureToImage().asAndroidBitmap()
        val left = button.positionInRoot.x.toInt()
        for (y in top.toInt() until bottom.toInt()) {
            val ground = image.getPixel(left, y)
            assertTrue("Partly visible later button at y=$y", (left until left + button.size.width).all { image.getPixel(it, y) == ground })
        }
    }

    /**
     * Across at twice the font size the column still shows one whole connection between its head and the switch, and no field
     * of the switch breaks its duration: the fields stay at 1.3 there.
     */
    @Test fun acrossAtTwiceTheFontSizeTheListKeepsAWholeConnectionAndTheDurationsWhole() {
        setFontScale("2.0", ::shell)
        val scenario = launchAndPlan()
        try {
            compose.turnTo(scenario, across = true)
            compose.onNodeWithTag("modeTransit").performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("connection").fetchSemanticsNodes().isNotEmpty() }
            compose.waitForIdle()
            val list = compose.onNodeWithTag("connectionList").fetchSemanticsNode().boundsInRoot
            val switch = compose.onNodeWithTag("modeSwitch").fetchSemanticsNode().boundsInRoot
            val first = compose.onAllNodesWithTag("connection").fetchSemanticsNodes().first()
            val top = first.positionInRoot.y
            val bottom = top + first.size.height
            assertTrue(
                "erste Verbindung $top..$bottom, Liste ${list.top}..${list.bottom}, Umschalter ab ${switch.top}",
                top >= list.top - 1 && bottom <= switch.top + 1
            )
            for (tag in listOf("modeTransit", "modeBicycle", "modeCar")) {
                val lines = mutableListOf<androidx.compose.ui.text.TextLayoutResult>().also {
                    compose.onNodeWithTag("${tag}Duration", useUnmergedTree = true).fetchSemanticsNode()
                        .config[SemanticsActions.GetTextLayoutResult].action?.invoke(it)
                }.single().lineCount
                assertEquals("$tag: Dauer in einer Zeile", 1, lines)
            }
            compose.onNodeWithTag("modeBicycleDuration", useUnmergedTree = true).assertTextEquals("1\u00A0Std. 34\u00A0Min.")
            assertStartNotCut()
            // The destination in the head wraps rather than being cut.
            val title = mutableListOf<androidx.compose.ui.text.TextLayoutResult>().also {
                compose.onNodeWithTag("routeTitle", useUnmergedTree = true).fetchSemanticsNode()
                    .config[SemanticsActions.GetTextLayoutResult].action?.invoke(it)
            }.single()
            cutShort(title)?.let { fail("Ziel im Kopf gekürzt: $it") }
        } finally {
            scenario.closeUpright()
        }
    }

    /**
     * Across at twice the font size, the marked connection scrolled so that only a sliver of it stands above the switch, less than
     * half its first line: that sliver is covered with the list's ground, its bar with it, so no bar stands at full strength
     * where its row's words are faded out. Before, the bar stood as a stray mark above the faded row.
     */
    @Test fun acrossAtTwiceTheFontSizeTheMarkedRowsBarGoesWithItsRow() {
        setFontScale("2.0", ::shell)
        val scenario = launchAndPlan()
        try {
            compose.turnTo(scenario, across = true)
            compose.onNodeWithTag("modeTransit").performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("markedConnection").fetchSemanticsNodes().isNotEmpty() }
            compose.waitForIdle()
            val density = InstrumentationRegistry.getInstrumentation().targetContext.resources.displayMetrics.density
            val list = compose.onNodeWithTag("connectionList")
            val viewport = list.fetchSemanticsNode().boundsInRoot
            // The marked row's top a few pixels above where the fade over the list's end begins.
            val target = viewport.bottom - 24 * density - 4 * density
            val top = compose.onNodeWithTag("markedConnection").fetchSemanticsNode().positionInRoot.y
            list.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, top - target) }
            compose.waitForIdle()
            val marked = compose.onNodeWithTag("markedConnection").fetchSemanticsNode()
            val times = compose.onAllNodes(hasTestTag("connectionTimes") and hasAnyAncestor(hasTestTag("markedConnection")), true)
                .fetchSemanticsNodes().single()
            val middle = times.positionInRoot.y + times.size.height / 2f
            val rowTop = marked.positionInRoot.y
            assertTrue(
                "Zeile nicht als Streifen über dem Ende: Zeile ab $rowTop, erste Zeile Mitte $middle, Liste bis ${viewport.bottom}",
                rowTop < viewport.bottom && middle > viewport.bottom - 12 * density
            )
            val image = compose.onRoot().captureToImage().asAndroidBitmap()
            val x = (marked.positionInRoot.x + 2 * density).toInt()
            val dark = (rowTop.toInt().coerceAtLeast(viewport.top.toInt()) until viewport.bottom.toInt()).filter { y ->
                val pixel = image.getPixel(x, y)
                android.graphics.Color.red(pixel) < 200
            }
            assertEquals("Balken der markierten Zeile sichtbar bei y", emptyList<Int>(), dark)
        } finally {
            scenario.closeUpright()
        }
    }

    /**
     * At twice the font size the sources line of the map above the connections, or the "i" in its place, covers less than a
     * tenth of the map, upright and across; the "i" opens the full text.
     */
    @Test fun atTwiceTheFontSizeTheSourcesCoverLittleOfTheListsMap() {
        setFontScale("2.0", ::shell)
        val scenario = launchAndPlan()
        try {
            compose.onNodeWithTag("modeTransit").performClick()
            for (across in listOf(false, true)) {
                compose.turnTo(scenario, across)
                compose.waitUntil(5_000) { compose.onAllNodesWithTag("connection").fetchSemanticsNodes().isNotEmpty() }
                compose.waitForIdle()
                val map = compose.onNodeWithTag("map").fetchSemanticsNode().boundsInRoot
                val sources = compose.onNodeWithTag("mapAttribution").fetchSemanticsNode()
                val covered = sources.size.width.toFloat() * sources.size.height
                assertTrue(
                    "across=$across: Quellen ${sources.boundsInRoot} außerhalb der Karte $map",
                    map.contains(sources.boundsInRoot.center)
                )
                assertTrue("across=$across: Quellen decken $covered von ${map.width * map.height}", covered * 10 < map.width * map.height)
                val sign = sources.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().contains("Quellen der Karte")
                if (sign) {
                    compose.onNodeWithTag("mapAttribution").performClick()
                    compose.onNode(hasText(MAP_ATTRIBUTION) and hasAnyAncestor(hasTestTag("mapAttributionText"))).assertIsDisplayed()
                    compose.onNodeWithText("Schließen").performClick()
                    compose.onNodeWithTag("mapAttributionText").assertDoesNotExist()
                } else {
                    compose.onNodeWithText(MAP_ATTRIBUTION).assertIsDisplayed()
                }
            }
        } finally {
            scenario.closeUpright()
        }
    }

    @Test fun theHeaderAndTheSwitchSayWhatTheyDo() {
        val scenario = launchAndPlan()
        try {
            compose.onNodeWithTag("closeRoute").assertContentDescriptionEquals("Route schließen")
            compose.onNodeWithTag("swapEndpoints").assertContentDescriptionEquals("Start und Ziel tauschen")
            compose.onNodeWithTag("routeHeader")
                .assert(
                    SemanticsMatcher("names its action") { it.config.getOrNull(SemanticsActions.OnClick)?.label == "Start und Ziel ändern" }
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
            compose.onNodeWithTag("modeBicycle").assertIsSelected().assertTextContains("1\u00A0Std. 34\u00A0Min.", substring = true)
            compose.onNodeWithTag(
                "routeNotes"
            ).assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "zugeklappt"))
                .scrolledToWhere(scenario.lowColumn())
            if (scenario.lowColumn()) compose.scrollPastRouteFade()
            compose.onNodeWithTag("routeNotes").assertIsDisplayed().performClick()
            compose.onNodeWithTag("routeNotes").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "aufgeklappt"))
            assertEquals(emptyList<String>(), unnamedControls())
        } finally {
            scenario.close()
        }
    }

    /** „von …“ under the destination: the accuracy goes whole and the start wraps before any line ends in „…“. */
    private fun assertStartNotCut() {
        compose.onNodeWithTag("routeFrom", useUnmergedTree = true).assertIsDisplayed()
        val from = mutableListOf<androidx.compose.ui.text.TextLayoutResult>().also {
            compose.onNodeWithTag("routeFrom", useUnmergedTree = true).fetchSemanticsNode()
                .config[SemanticsActions.GetTextLayoutResult].action?.invoke(it)
        }.single()
        val shown = from.layoutInput.text.text
        assertTrue("„$shown“ cut", (0 until from.lineCount).none(from::isLineEllipsized))
        assertTrue(
            "„$shown“ cuts its accuracy",
            "Radius" !in shown || Regex("Radius[ \u00A0][0-9,]+[ \u00A0]k?m$").containsMatchIn(shown)
        )
    }
}
