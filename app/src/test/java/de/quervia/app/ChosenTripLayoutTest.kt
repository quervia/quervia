package de.quervia.app

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.MapPoint
import de.quervia.app.data.Place
import de.quervia.app.data.PlanningService
import de.quervia.app.transit.PlanningZone
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.TransitLeg
import de.quervia.app.transit.TransitStop
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZonedDateTime
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The chosen trip in the column across, in the app itself with an empty box in the map's place. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [34], application = JvmApplication::class, qualifiers = PHONE_UPRIGHT)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
internal class ChosenTripLayoutTest(private val heldAcross: Boolean) {
    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "held across: {0}")
        fun held() = HELD_BOTH_WAYS
    }

    @Before fun hold() = holdPhone(heldAcross)

    @get:Rule val compose = emptyComposeRule()

    @get:Rule val layout = LayoutGuard()

    @get:Rule val withoutLocation = WithoutLocation()

    private val application = ApplicationProvider.getApplicationContext<QuerviaApplication>()
    private val bonn = Place("Bonn UN Campus", "Gronau, Bonn", "Haltestelle", MapPoint(50.7200, 7.1150))
    private val zoo = Place("Köln Zoo/Flora", "Riehl, Köln", "Haltestelle", MapPoint(50.9580, 6.9730))
    private val unCampus = TransitStop("Bonn UN Campus", "1")
    private val hbf = TransitStop("Köln Hbf", null)
    private val dom = TransitStop("Köln Dom/Hbf (U)", "1")

    private fun at(hour: Int, minute: Int): Instant = LocalDateTime.of(2026, 11, 18, hour, minute).atZone(PlanningZone).toInstant()

    private fun walk(from: TransitStop?, to: TransitStop?, departure: Instant, arrival: Instant) =
        TransitLeg("WALK", null, null, null, null, from, to, departure, arrival, 300.0, listOf(bonn.point, zoo.point))

    // By train to Köln Hbf, on foot to the tram: five rows of the course.
    private val viaHbf = TransitConnection(
        at(8, 2),
        at(9, 5),
        listOf(
            walk(null, unCampus, at(8, 2), at(8, 10)),
            walk(unCampus, hbf, at(8, 10), at(8, 40)).copy(mode = "RAIL", tripName = "RB 26", headsign = "Köln-Mülheim"),
            walk(hbf, dom, at(8, 40), at(8, 45)),
            walk(dom, null, at(8, 49), at(8, 58)).copy(mode = "TRAM", line = "18", headsign = "Thielenbruch")
        )
    )
    private val direct = TransitConnection(
        at(8, 20),
        at(9, 21),
        listOf(walk(null, null, at(8, 20), at(9, 21)).copy(mode = "TRAM", line = "16"))
    )

    @Before fun answer() {
        application.testClock = { LocalDateTime.of(2026, 11, 18, 7, 55).atZone(PlanningZone) }
        application.testService = object : PlanningService {
            override val mapStyle = PLAIN_MAP_STYLE
            override suspend fun search(query: String) = if (query.startsWith("Bonn")) listOf(bonn) else listOf(zoo)
            override suspend fun bicycleRoute(start: MapPoint, destination: MapPoint) =
                BicycleRoute(listOf(start, destination), 27_000.0, 5_600.0)
            override suspend fun transitConnections(start: MapPoint, destination: MapPoint, time: ZonedDateTime, arriveBy: Boolean) =
                listOf(viaHbf, direct)
        }
    }

    @After fun reset() {
        application.testService = null
        application.testClock = null
        application.clearSavedDestinations()
    }

    /**
     * Across at the usual font the chosen trip shows two whole rows of its course between head and "Begleiten": "Los in …" stands
     * at the end of the times' line, which has room for it, and takes no line of its own.
     */
    @Test fun acrossTheChosenTripShowsTwoWholeRowsOfItsCourse() {
        setFontScale("1.0")
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            compose.turnTo(scenario, across = true)
            compose.searchAndPick("destinationField", "Köln Zoo")
            compose.searchAndPick("startField", "Bonn UN Campus")
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("routeDuration").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("modeTransit").performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("connection").fetchSemanticsNodes().isNotEmpty() }
            compose.onAllNodesWithTag("connection")[0].performScrollTo().performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("courseRow", useUnmergedTree = true).fetchSemanticsNodes().size >= 2 }
            compose.waitForIdle()
            val times = compose.onNodeWithTag("tripTimes", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            val leave = compose.onNodeWithTag("tripLeave", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            assertTrue("„Los in …“ $leave nicht in der Zeile der Zeiten $times", leave.top < times.bottom && leave.bottom > times.top)
            var parent = compose.onNodeWithTag("legDetails", useUnmergedTree = true).fetchSemanticsNode().parent
            while (parent != null && SemanticsActions.ScrollBy !in parent.config) parent = parent.parent
            val viewport = parent!!.boundsInRoot
            val rows = compose.onAllNodes(
                (hasTestTag("courseRow") or hasTestTag("stopTime")) and hasAnyAncestor(hasTestTag("legDetails")),
                useUnmergedTree = true
            ).fetchSemanticsNodes().map { Rect(it.positionInRoot, Size(it.size.width.toFloat(), it.size.height.toFloat())) }
                .sortedBy { it.top }
            rows.take(2).forEachIndexed { index, row ->
                assertTrue(
                    "Zeile ${index + 1} $row ganz im Verlauf $viewport",
                    row.top >= viewport.top - 1f && row.bottom <= viewport.bottom + 1f
                )
            }
        } finally {
            scenario.closeUpright()
        }
    }
}
