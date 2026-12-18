package de.quervia.app

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.DataStatus
import de.quervia.app.data.MAINTENANCE
import de.quervia.app.data.MapPoint
import de.quervia.app.data.NO_CONNECTION
import de.quervia.app.data.NO_ROUTE
import de.quervia.app.data.Place
import de.quervia.app.data.PlanningException
import de.quervia.app.data.PlanningService
import de.quervia.app.data.PreferencesDestinationStore
import de.quervia.app.data.Recovery
import de.quervia.app.data.SavedDestinations
import de.quervia.app.data.notPlannable
import de.quervia.app.data.rateLimited
import de.quervia.app.transit.PlanningZone
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.TransitLeg
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZonedDateTime
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Failures come from the deterministic planning boundary, shaped like the own gateway's answers; the flow is the real app. */
@RunWith(AndroidJUnit4::class)
class FailureFlowTest {
    @get:Rule val compose = createEmptyComposeRule()

    @get:Rule val layout = LayoutGuard()

    @get:Rule val withoutLocation = WithoutLocation()

    private val application = ApplicationProvider.getApplicationContext<QuerviaApplication>()
    private val bonn = Place("Bonn UN Campus", "Gronau, Bonn", "Haltestelle", MapPoint(50.7200, 7.1150))
    private val zoo = Place("Köln Zoo/Flora", "Riehl, Köln", "Haltestelle", MapPoint(50.9580, 6.9730))
    private val munich = Place("Marienplatz", "Altstadt, München", "Platz", MapPoint(48.1374, 11.5755))
    private val connection = TransitConnection(
        LocalDateTime.of(2026, 9, 2, 8, 20).atZone(PlanningZone).toInstant(),
        LocalDateTime.of(2026, 9, 2, 9, 21).atZone(PlanningZone).toInstant(),
        listOf(
            TransitLeg(
                "TRAM", "16", null, null, null, null, null,
                LocalDateTime.of(2026, 9, 2, 8, 20).atZone(PlanningZone).toInstant(),
                LocalDateTime.of(2026, 9, 2, 9, 21).atZone(PlanningZone).toInstant(), 27_000.0, listOf(bonn.point, zoo.point)
            )
        )
    )
    private val routes = Collections.synchronizedList(mutableListOf<Pair<MapPoint, MapPoint>>())

    /** Destinations saved by earlier tests would show beside the map and in the search; these flows start without any. */
    @Before fun withoutSavedDestinations() {
        PreferencesDestinationStore(application).save(SavedDestinations())
    }

    private fun serve(
        places: suspend (
            String
        ) -> List<Place> = { query ->
            listOf(
                if (query.startsWith("Bonn")) {
                    bonn
                } else if (query.startsWith("München")) {
                    munich
                } else {
                    zoo
                }
            )
        },
        connections: suspend (ZonedDateTime) -> List<TransitConnection> = { listOf(connection) },
        status: DataStatus? = null,
        bicycle: suspend (MapPoint, MapPoint) -> BicycleRoute
    ) {
        application.testService = object : PlanningService {
            override val mapStyle = PLAIN_MAP_STYLE
            override suspend fun search(query: String) = places(query)
            override suspend fun bicycleRoute(start: MapPoint, destination: MapPoint): BicycleRoute {
                routes += start to destination
                return bicycle(start, destination)
            }
            override suspend fun transitConnections(start: MapPoint, destination: MapPoint, time: ZonedDateTime, arriveBy: Boolean) =
                connections(time)
            override suspend fun dataStatus() = status
        }
    }

    @After fun reset() {
        application.testService = null
        application.testClock = null
    }

    private fun mapReady() = compose.waitUntil(15_000) {
        compose.onAllNodesWithContentDescription("Karte bereit").fetchSemanticsNodes().isNotEmpty()
    }

    private fun choose(field: String, query: String) {
        compose.onNodeWithTag(field).performTextClearance()
        compose.searchAndPick(field, query)
        // A destination hit opens the place view first.
    }

    private fun planBonnToZoo() {
        mapReady()
        choose("destinationField", "Köln Zoo")
        choose("startField", "Bonn UN Campus")
    }

    private fun bonnToZoo(start: MapPoint, destination: MapPoint) = BicycleRoute(listOf(start, destination), 27_000.0, 5_600.0)

    private fun waitFor(tag: String, timeout: Long = 5_000) = compose.waitUntil(timeout) {
        compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
    }

    @Test fun serverFailureKeepsTheInputsAndARetryPlansTheRoute() {
        val calls = AtomicInteger()
        serve { start, destination ->
            if (calls.incrementAndGet() == 1) {
                throw PlanningException(
                    "Die Route lässt sich gerade nicht berechnen.",
                    Recovery.RETRY
                )
            }
            delay(1_500)
            bonnToZoo(start, destination)
        }
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            planBonnToZoo()
            waitFor("routeError")
            compose.onNodeWithTag(
                "routeError"
            ).assertTextContains("Mit dem Rad: Die Route lässt sich gerade nicht berechnen.", substring = true)
            compose.onNodeWithTag("routeError").assert(!hasText("Gebiet", substring = true))
            compose.onNodeWithTag("modeBicycleDuration", useUnmergedTree = true)
                .assertTextEquals("nicht verfügbar").assert(hasContentDescription("nicht verfügbar"))
            compose.onNodeWithTag("routeDuration").assertDoesNotExist()
            compose.onNodeWithTag("planRoute").assertDoesNotExist()
            compose.onNodeWithTag("routeFrom", useUnmergedTree = true).assertTextContains("Bonn UN Campus", substring = true)
            compose.onNodeWithTag("routeTitle", useUnmergedTree = true).assertTextContains("Köln Zoo/Flora")

            waitFor("useTransit")
            compose.onNodeWithTag("useTransit").performScrollTo().performClick()
            waitFor("connection")
            compose.onNodeWithTag("modeTransit").assertIsSelected()
            compose.onNodeWithTag("modeBicycle").performClick()
            compose.onNodeWithTag("retryPlan").performScrollTo().performClick()
            compose.onNodeWithTag("routeLoading").assertTextContains("Route wird berechnet", substring = true)
            compose.onNodeWithTag("routeError").assertDoesNotExist()
            waitFor("routeDuration")
            compose.onNodeWithTag("routeDistance").assertTextEquals("27,0 km")
            assertEquals(listOf(bonn.point to zoo.point, bonn.point to zoo.point), routes.toList())
        } finally {
            scenario.close()
        }
    }

    @Test fun timeOutsideTheLoadedTimetableNamesItsPeriodAndAnotherTimeSucceeds() {
        // "Jetzt" is the day before the loaded timetable starts; tomorrow lies inside it.
        application.testClock = { LocalDateTime.of(2026, 9, 1, 8, 0).atZone(PlanningZone) }
        val outside = JSONObject("""{"error":"outside_schedule","serviceDays":["2026-09-02","2026-12-12"]}""")
        serve(connections = { time ->
            if (time.toLocalDate() < LocalDate.of(
                    2026,
                    9,
                    2
                )
            ) {
                throw notPlannable(outside, PlanningException(NO_CONNECTION, Recovery.CHANGE_TIME))
            }
            listOf(connection)
        }) { start, destination -> bonnToZoo(start, destination) }
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            mapReady()
            choose("destinationField", "Köln Zoo")
            compose.onNodeWithTag("modeTransit").performClick()
            choose("startField", "Bonn UN Campus")
            waitFor("routeError")
            compose.onNodeWithTag("routeError").assertIsDisplayed().assertTextContains("kein Fahrplan", substring = true)
            compose.onNodeWithTag("routeError").assertTextContains("Mi 02.09.2026 bis Sa 12.12.2026", substring = true)
            compose.onNodeWithTag("connection").assertDoesNotExist()

            compose.onNodeWithTag("changeTime").scrolledToWhere(scenario.lowColumn()).assertIsDisplayed().performClick()
            compose.onNodeWithTag("timeDialog").assertExists()
            compose.onNodeWithTag("timeDepart").performScrollTo().performClick()
            compose.onNodeWithTag("dayTomorrow").performScrollTo().performClick()
            compose.onNodeWithTag("confirmTime").performClick()
            waitFor("connection")
            compose.onNodeWithTag("routeError").assertDoesNotExist()
            compose.onNodeWithTag("transitTime").assert(hasContentDescription("Abfahrt Mi 02.09. 08:00", substring = true))
            compose.onNodeWithTag("modeTransit").assertIsSelected()
            compose.onNodeWithTag("routeFrom", useUnmergedTree = true).assertTextContains("Bonn UN Campus", substring = true)
            compose.onNodeWithTag("routeTitle", useUnmergedTree = true).assertTextContains("Köln Zoo/Flora")
        } finally {
            scenario.close()
        }
    }

    @Test fun startOutsideTheAreaIsPreselectedSoAMapTapReplacesOnlyTheStart() {
        val outside = JSONObject("""{"error":"outside_area","points":["start"]}""")
        serve { start, destination ->
            if (start == munich.point) throw notPlannable(outside, PlanningException(NO_ROUTE))
            BicycleRoute(listOf(start, destination), 3_200.0, 720.0)
        }
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            mapReady()
            choose("destinationField", "Köln Zoo")
            choose("startField", "München Marienplatz")
            waitFor("routeError")
            compose.onNodeWithTag("routeError").assertTextContains("Der Start liegt außerhalb des Gebiets", substring = true)
            compose.onNodeWithTag("routeDuration").assertDoesNotExist()

            compose.onNodeWithTag("changeStart").scrolledToWhere(scenario.lowColumn()).assertIsDisplayed()
            compose.onNodeWithTag("map").performTouchInput { click(Offset(width * .5f, height * .3f)) }
            compose.waitUntil(5_000) {
                compose.onAllNodes(
                    hasTestTag("routeFrom") and hasText("Kartenpunkt", substring = true),
                    useUnmergedTree = true
                ).fetchSemanticsNodes().isNotEmpty()
            }
            waitFor("routeDuration")
            compose.onNodeWithTag("routeTitle", useUnmergedTree = true).assertTextContains("Köln Zoo/Flora")
            assertEquals(zoo.point, routes.last().second)
        } finally {
            scenario.close()
        }
    }

    @Test fun emptyAndOverlappingSearchesShowOnlyTheLatestText() {
        val slowAnswered = AtomicBoolean(false)
        serve(places = { query ->
            when {
                query == "Xyzzy" -> emptyList()
                // The first text answers last; its hits must never replace the newer search.
                query == "Bonn" -> {
                    withContext(NonCancellable) {
                        delay(2_500)
                        slowAnswered.set(true)
                    }
                    listOf(bonn)
                }
                else -> listOf(zoo)
            }
        }) { start, destination -> BicycleRoute(listOf(start, destination), 3_200.0, 720.0) }
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            mapReady()
            compose.onNodeWithTag("destinationField").performTextInput("Xyzzy")
            compose.onNodeWithTag("destinationField").performImeAction()
            waitFor("searchEmpty")
            compose.onNodeWithTag("searchEmpty").assertTextContains("Keine Treffer für „Xyzzy“", substring = true)
            compose.onNodeWithTag("destinationField").assertTextContains("Xyzzy")

            compose.onNodeWithTag("destinationField").performTextClearance()
            compose.onNodeWithTag("destinationField").performTextInput("Bonn")
            compose.onNodeWithTag("destinationField").performImeAction()
            compose.onNodeWithTag("searchLoading").assertTextContains("Suche nach „Bonn“", substring = true)
            compose.onNodeWithTag("destinationField").performTextClearance()
            compose.onNodeWithTag("destinationField").performTextInput("Köln Zoo")
            compose.onNodeWithTag("destinationField").performImeAction()
            waitFor("searchResult")
            compose.waitUntil(10_000) { slowAnswered.get() }
            compose.waitForIdle()
            compose.onAllNodesWithTag("searchResult").assertCountEquals(1)
            compose.onNodeWithText("Köln Zoo/Flora").assertIsDisplayed()
            compose.onNodeWithText("Bonn UN Campus").assertDoesNotExist()
        } finally {
            scenario.close()
        }
    }

    @Test fun switchingBackBeforeTheSlowTransitAnswerKeepsTheBicycleRouteAndTheAnswerStillArrives() {
        val transitAnswered = AtomicBoolean(false)
        val transitCalls = AtomicInteger()
        serve(connections = {
            transitCalls.incrementAndGet()
            withContext(NonCancellable) {
                delay(2_500)
                transitAnswered.set(true)
            }
            listOf(connection)
        }) { start, destination ->
            bonnToZoo(start, destination)
        }
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            planBonnToZoo()
            waitFor("routeDuration")
            compose.onNodeWithTag("modeTransit").performClick()
            compose.onNodeWithTag("routeLoading").assertTextContains("Verbindungen werden gesucht", substring = true)
            compose.onNodeWithTag("routeDuration").assertDoesNotExist()
            compose.onNodeWithTag("modeBicycle").performClick()
            waitFor("routeDuration")
            compose.waitUntil(10_000) { transitAnswered.get() }
            compose.waitForIdle()
            compose.onNodeWithTag("connection").assertDoesNotExist()
            compose.onNodeWithTag("routeDuration").assertIsDisplayed()
            compose.onNodeWithTag("modeBicycle").assertIsSelected()
            // All modes are asked at once: the transit answer was kept, so switching again asks nothing.
            compose.onNodeWithTag("modeTransit").performClick()
            waitFor("connection")
            assertEquals(1, transitCalls.get())
            assertEquals(1, routes.size)
        } finally {
            scenario.close()
        }
    }

    @Test fun maintenanceDuringADataSwitchKeepsTheInputsAndARetrySucceeds() {
        val calls = AtomicInteger()
        serve { start, destination ->
            if (calls.incrementAndGet() == 1) throw PlanningException(MAINTENANCE, Recovery.RETRY)
            bonnToZoo(start, destination)
        }
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            planBonnToZoo()
            waitFor("routeError")
            compose.onNodeWithTag(
                "routeError"
            ).assertIsDisplayed().assertTextContains("auf neue Karten- und Fahrplandaten umgestellt", substring = true)
            compose.onNodeWithTag("routeFrom", useUnmergedTree = true).assertTextContains("Bonn UN Campus", substring = true)
            compose.onNodeWithTag("retryPlan").scrolledToWhere(scenario.lowColumn()).performClick()
            waitFor("routeDuration")
        } finally {
            scenario.close()
        }
    }

    @Test fun aSlowedDownSenderKeepsTheInputsAndARetryPlansTheRoute() {
        val calls = AtomicInteger()
        serve { start, destination ->
            if (calls.incrementAndGet() == 1) throw PlanningException(rateLimited("5"), Recovery.RETRY)
            bonnToZoo(start, destination)
        }
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            planBonnToZoo()
            waitFor("routeError")
            compose.onNodeWithTag("routeError").assertIsDisplayed().assertTextContains("in 5 Sekunden erneut versuchen", substring = true)
            compose.onNodeWithTag("routeFrom", useUnmergedTree = true).assertTextContains("Bonn UN Campus", substring = true)
            compose.onNodeWithTag("routeTitle", useUnmergedTree = true).assertTextContains("Köln Zoo", substring = true)
            compose.onNodeWithTag("retryPlan").scrolledToWhere(scenario.lowColumn()).performClick()
            waitFor("routeDuration")
        } finally {
            scenario.close()
        }
    }

    @Test fun anExpiredTimetableIsShownAsSuchAndNotAsCurrent() {
        application.testClock = { LocalDateTime.of(2026, 12, 20, 9, 0).atZone(PlanningZone) }
        val expired =
            DataStatus(
                false,
                "r1",
                LocalDate.of(2026, 9, 2),
                LocalDate.of(2026, 12, 12),
                "VERSION_1",
                java.time.Instant.parse("2026-11-15T21:22:28Z")
            )
        serve(status = expired) { start, destination -> bonnToZoo(start, destination) }
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            mapReady()
            choose("destinationField", "Köln Zoo")
            compose.onNodeWithTag("modeTransit").performClick()
            // Without a start yet, the transit warning already stands above the hint; the rest is under "Hinweise".
            compose.onNodeWithTag("timetableStatus").assertTextContains("am Sa 12.12.2026 abgelaufen", substring = true)
            // Scrolled to first: across, the panel in the column is low and the hint, "Hinweise" or the end of what it
            // folds out may lie below its edge.
            compose.onNodeWithTag("selectionHint").performScrollTo().assertIsDisplayed()
            compose.onNodeWithTag("routeNotes").performScrollTo().performClick()
            // Opened by a tap, the notes come into view below "Hinweise" without scrolling, instead of folding out below the edge.
            // Where "Hinweise" would take more than half of the panel (across at a large font), the notes come first instead.
            val toggle = compose.onNodeWithTag("routeNotes")
            if (2 * toggle.fetchSemanticsNode().size.height <= compose.onNodeWithTag(
                    "routePanel"
                ).fetchSemanticsNode().boundsInWindow.height
            ) {
                toggle.assertIsDisplayed()
            }
            // Measured unclipped: the whole first note within the panel's window.
            val notice = compose.onNodeWithTag("scheduleNotice").assertIsDisplayed().fetchSemanticsNode().let {
                it.positionInRoot.y to it.positionInRoot.y + it.size.height
            }
            val panel = compose.onNodeWithTag(
                "routePanel"
            ).fetchSemanticsNode().let { it.positionInRoot.y to it.positionInRoot.y + it.size.height }
            // A note taller than the panel (across at a large font, below the open fields) fills it from its start: the note begins
            // in the panel's upper half and runs past its foot.
            if (notice.second - notice.first > panel.second - panel.first) {
                assertTrue(
                    "first note $notice fills the panel $panel from its start",
                    notice.first >= panel.first && notice.first <= (panel.first + panel.second) / 2 && notice.second >= panel.second
                )
            } else {
                assertTrue("first note $notice whole in the panel $panel", notice.first >= panel.first && notice.second <= panel.second)
            }
            compose.onNodeWithText("VERSION_1", substring = true).performScrollTo().assertIsDisplayed()
            compose.onNodeWithTag("mapDataStatus").performScrollTo().assertTextContains("Stand So 15.11.2026", substring = true)
        } finally {
            scenario.close()
        }
    }
}
