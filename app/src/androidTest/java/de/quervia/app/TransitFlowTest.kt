package de.quervia.app

import android.graphics.RectF
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.unit.IntSize
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.DataStatus
import de.quervia.app.data.MapPoint
import de.quervia.app.data.NO_RENTAL_SERVICE
import de.quervia.app.data.Place
import de.quervia.app.data.PlanningException
import de.quervia.app.data.PlanningService
import de.quervia.app.data.TRANSIT_PREFERENCES
import de.quervia.app.guidance.LARGE_FONT
import de.quervia.app.guidance.NBSP
import de.quervia.app.map.FrameRouteArgs
import de.quervia.app.map.FramingFlight
import de.quervia.app.map.NameCover
import de.quervia.app.map.ROUTE_LINE
import de.quervia.app.map.RouteFrameContext
import de.quervia.app.map.RouteNames
import de.quervia.app.map.WALK_ROUTE
import de.quervia.app.map.applyPlannedRouteFrame
import de.quervia.app.map.planRouteFrame
import de.quervia.app.planner.Endpoint
import de.quervia.app.planner.PlannerState
import de.quervia.app.planner.RouteAnswer
import de.quervia.app.transit.PlanningZone
import de.quervia.app.transit.Rental
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.TransitLeg
import de.quervia.app.transit.TransitStop
import de.quervia.app.transit.TravelMode
import de.quervia.app.transit.cssHex
import de.quervia.app.ui.Palette
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZonedDateTime
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap

/** Only the planning boundary answers deterministically; the visible flow is the real app. */
@RunWith(AndroidJUnit4::class)
class TransitFlowTest {
    @get:Rule val compose = emptyComposeRule()

    @get:Rule val layout = LayoutGuard()

    @get:Rule val withoutLocation = WithoutLocation()

    @Before @After
    fun allConnections() {
        application.clearSavedDestinations()
        ApplicationProvider.getApplicationContext<QuerviaApplication>().getSharedPreferences(
            TRANSIT_PREFERENCES,
            android.content.Context.MODE_PRIVATE
        )
            .edit().clear().commit()
    }

    @After fun locationBack() {
        ApplicationProvider.getApplicationContext<QuerviaApplication>().testLocation = null
    }

    private val application = ApplicationProvider.getApplicationContext<QuerviaApplication>()
    private val bonn = Place("Bonn UN Campus", "Gronau, Bonn", "Haltestelle", MapPoint(50.7200, 7.1150))
    private val zoo = Place("Köln Zoo/Flora", "Riehl, Köln", "Haltestelle", MapPoint(50.9580, 6.9730))
    private val day = LocalDateTime.of(2026, 11, 18, 0, 0).atZone(PlanningZone)
    private fun at(hour: Int, minute: Int): Instant = day.withHour(hour).withMinute(minute).toInstant()
    private fun tomorrow(hour: Int, minute: Int): Instant = day.plusDays(1).withHour(hour).withMinute(minute).toInstant()
    private val unCampus = TransitStop("Bonn UN Campus", "1")
    private val hbf = TransitStop("Köln Hbf", null)
    private val dom = TransitStop("Köln Dom/Hbf (U)", "1")

    // Bonn → Köln Hbf, river crossing geometry far from the second connection, so the map must follow the opened one.
    private val ridePoints = listOf(MapPoint(50.7215, 7.1140), MapPoint(50.8500, 7.0500), MapPoint(50.9430, 6.9590))
    private val tramPoints = listOf(MapPoint(50.9415, 6.9580), MapPoint(50.9580, 6.9730))

    private fun leg(
        mode: String,
        from: TransitStop?,
        to: TransitStop?,
        departure: Instant,
        arrival: Instant,
        points: List<MapPoint>,
        line: String? = null,
        tripName: String? = null,
        headsign: String? = null
    ) = TransitLeg(mode, line, null, tripName, headsign, from, to, departure, arrival, 300.0, points)

    private val viaHbf = TransitConnection(
        at(8, 2),
        at(9, 5),
        listOf(
            leg("WALK", null, unCampus, at(8, 2), at(8, 10), listOf(bonn.point, ridePoints.first())),
            leg("RAIL", unCampus, hbf, at(8, 10), at(8, 40), ridePoints, tripName = "RB 26", headsign = "Köln-Mülheim"),
            leg("WALK", hbf, dom, at(8, 40), at(8, 45), listOf(ridePoints.last(), tramPoints.first())),
            leg("TRAM", dom, null, at(8, 49), at(8, 58), tramPoints, line = "18", headsign = "Thielenbruch")
        )
    )
    private val direct = TransitConnection(
        at(8, 20),
        at(9, 21),
        listOf(
            leg("TRAM", null, null, at(8, 20), at(9, 21), listOf(bonn.point, MapPoint(50.80, 7.20), zoo.point), line = "16")
        )
    )
    private val unnamed = TransitConnection(
        at(8, 30),
        at(9, 30),
        listOf(
            leg("RAIL", null, null, at(8, 30), at(9, 30), listOf(bonn.point, zoo.point))
        )
    )

    // Arrives at Köln Hbf on Thursday morning, before a latest arrival of 07:55.
    private val early = TransitConnection(
        tomorrow(6, 50),
        tomorrow(7, 40),
        listOf(
            leg("RAIL", unCampus, hbf, tomorrow(6, 50), tomorrow(7, 40), ridePoints, tripName = "RB 48", headsign = "Köln Hbf")
        )
    )

    // Bike & Ride as MOTIS plans it: by bicycle straight to the platform at Bonn UN Campus, the bicycle stays there, then by train.
    private val bikeAndRide = TransitConnection(
        at(7, 58),
        at(9, 0),
        listOf(
            leg(
                "BICYCLE",
                null,
                unCampus,
                at(7, 58),
                at(8, 6),
                listOf(MapPoint(50.7350, 7.1000), ridePoints.first())
            ).copy(meters = 3_200.0),
            leg("RAIL", unCampus, hbf, at(8, 10), at(8, 40), ridePoints, tripName = "RB 26", headsign = "Köln-Mülheim"),
            leg("WALK", hbf, null, at(8, 40), at(9, 0), listOf(ridePoints.last(), zoo.point))
        )
    )
    private val bikeRequests = Collections.synchronizedList(mutableListOf<ZonedDateTime>())
    private val rentalRequests = Collections.synchronizedList(mutableListOf<ZonedDateTime>())
    private val requests = Collections.synchronizedList(mutableListOf<ZonedDateTime>())
    private val arriveBys = Collections.synchronizedList(mutableListOf<Boolean>())
    private val slowAnswered = AtomicBoolean(false)

    // "Now" in the app: Wednesday 18.11.2026 07:55 in the region, changeable per test.
    @Volatile private var now: ZonedDateTime = LocalDateTime.of(2026, 11, 18, 7, 55).atZone(PlanningZone)

    /**
     * [arriving] answers latest-arrival requests; [slowDeparture] delays departure answers to race a newer time choice;
     * [pages], if given, answers every request after the first (by its arriveBy).
     */
    private fun answer(
        connections: List<TransitConnection>,
        arriving: List<TransitConnection> = connections,
        slowDeparture: Boolean = false,
        bicycle: List<TransitConnection> = emptyList(),
        rental: List<TransitConnection>? = null,
        bicycleGate: CompletableDeferred<Unit>? = null,
        pages: ((Boolean) -> List<TransitConnection>)? = null
    ) {
        application.testClock = { now }
        application.testService = object : PlanningService {
            override suspend fun dataStatus() = rental?.let {
                DataStatus(false, "r1", null, null, null, null, rental = true, rentalAttribution = "Leihräder: nextbike, CC0 1.0")
            }
            override suspend fun rentalConnections(
                start: Endpoint,
                destination: Endpoint,
                time: ZonedDateTime,
                arriveBy: Boolean,
                regionalOnly: Boolean
            ): List<TransitConnection> {
                rentalRequests += time
                return rental ?: throw PlanningException(NO_RENTAL_SERVICE)
            }
            override val mapStyle = PLACE_NAMES_MAP_STYLE
            override suspend fun search(query: String) = if (query.startsWith("Bonn")) listOf(bonn) else listOf(zoo)
            override suspend fun bicycleRoute(start: MapPoint, destination: MapPoint) =
                BicycleRoute(listOf(start, destination), 27_000.0, 5_600.0)
            override suspend fun transitConnections(
                start: MapPoint,
                destination: MapPoint,
                time: ZonedDateTime,
                arriveBy: Boolean
            ): List<TransitConnection> {
                assertEquals(bonn.point to zoo.point, start to destination)
                requests += time
                arriveBys += arriveBy
                // Marked inside the non-cancellable block: a cancelled caller never resumes after it.
                if (slowDeparture && !arriveBy) {
                    withContext(NonCancellable) {
                        delay(3_000)
                        slowAnswered.set(true)
                    }
                }
                return when {
                    pages != null && requests.size > 1 -> pages(arriveBy)
                    arriveBy -> arriving
                    else -> connections
                }
            }
            override suspend fun bikeAndRideConnections(
                start: MapPoint,
                destination: MapPoint,
                time: ZonedDateTime,
                arriveBy: Boolean
            ): List<TransitConnection> {
                assertEquals(bonn.point to zoo.point, start to destination)
                bikeRequests += time
                bicycleGate?.await()
                return bicycle
            }
        }
    }

    @After fun reset() {
        application.testService = null
        application.testClock = null
    }

    private fun chooseEndpointsAndSwitchToTransit(waitForConnections: Boolean = true) {
        compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription("Karte bereit").fetchSemanticsNodes().isNotEmpty() }
        for ((field, query) in listOf("destinationField" to "Köln Zoo", "startField" to "Bonn UN Campus")) {
            compose.searchAndPick(field, query)
        }
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("routeDuration").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("modeTransit").performClick()
        if (waitForConnections) compose.waitUntil(5_000) { compose.onAllNodesWithTag("connection").fetchSemanticsNodes().isNotEmpty() }
    }

    private val slow = TransitConnection(
        at(8, 0),
        at(9, 25),
        listOf(
            leg("WALK", null, unCampus, at(8, 0), at(8, 30), listOf(bonn.point, ridePoints.first())),
            leg("RAIL", unCampus, hbf, at(8, 35), at(9, 5), ridePoints, tripName = "RB 48", headsign = "Köln Hbf"),
            leg("WALK", hbf, null, at(9, 5), at(9, 25), listOf(ridePoints.last(), zoo.point))
        )
    )

    @Test fun aFasterBikeAndRideLeavesFirstAndCyclesToTheStopWhereTheBicycleStays() {
        // 85 minutes on foot and by train against 62 with the bicycle to the first stop.
        answer(listOf(slow), bicycle = listOf(bikeAndRide))
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            chooseEndpointsAndSwitchToTransit()
            compose.onNodeWithTag("modeBikeAndRide").assertDoesNotExist()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("bikeAndRideSuggestion").fetchSemanticsNodes().isNotEmpty() }
            // Asked for the same time as the transit connections; the list itself stays on foot.
            assertEquals(listOf(now), requests)
            assertEquals(listOf(now), bikeRequests)
            compose.onNodeWithTag("modeTransit").assertIsSelected()
            val suggestion = compose.onNodeWithTag("bikeAndRideSuggestion")
            suggestion.performScrollTo()
            suggestion.assertIsDisplayed()
            compose.onNodeWithText("Fahrradständer", substring = true).assertDoesNotExist()
            val cards = compose.onAllNodesWithTag("connection")
            cards.assertCountEquals(2)
            cards[1].assertTextContains("08:00 – 09:25", substring = true)
            val card = cards[0]
            card.assertTextContains("07:58 – 09:00", substring = true)
                .assertTextContains("1\u00A0Std. 2\u00A0Min. ·\u00A0mit dem Rad", substring = false)
                .assertTextContains("Rad", substring = false)
                .assertTextContains("RB 26", substring = true)
            card.performScrollTo().performClick()
            // Bike & Ride opens the same view of the trip; the cycled stretch is a bar in ink before the ride.
            compose.onNodeWithTag("tripView").assertIsDisplayed()
            // The head carries the trip's band, the cycled stretch before the ride.
            lineNumberIn("tripHead", "RB 26").assertIsDisplayed()
            compose.onNodeWithTag("cycleLeg", useUnmergedTree = true).assertTextEquals(CYCLED_TO_THE_STOP)
            compose.onNodeWithTag("bicycleParking", useUnmergedTree = true).assertTextEquals("Rad an der Haltestelle abstellen")
            assertTrue(
                "Radabschnitt in Tinte",
                sameColour(
                    middlePixel(compose.inView(compose.onAllNodesWithTag("streetRail", useUnmergedTree = true)[0])),
                    paletteOf(scenario).text.toArgb()
                )
            )
            compose.onAllNodesWithTag("stopTime", useUnmergedTree = true)[0].assertTextEquals("08:10 ab Bonn UN Campus ·\u00A0Gleis 1")
            compose.onNodeWithTag("rideLine", useUnmergedTree = true).assertTextEquals("Zug RB 26 · Richtung Köln-Mülheim")
            compose.onNodeWithTag("transferTime", useUnmergedTree = true).assertDoesNotExist()
            compose.onNodeWithTag("guideConnection").assertIsDisplayed()
            // The map draws the cycled stretch with the ride and frames all of it.
            assertMapShows(scenario, listOf(MapPoint(50.7350, 7.1000), ridePoints[1], zoo.point))

            // Back in the list, the connection on foot opens in its place.
            compose.onNodeWithTag("closeConnection").performClick()
            compose.onAllNodesWithTag("connection").assertCountEquals(2)
            cards[1].performScrollTo().performClick()
            compose.onNodeWithTag("cycleLeg", useUnmergedTree = true).assertDoesNotExist()
            compose.onAllNodesWithTag("legDetails", useUnmergedTree = true).assertCountEquals(1)
        } finally {
            scenario.close()
        }
    }

    @Test fun pagingWhileTheBikeIsPendingKeepsTheScrolledDepartureInPlace() {
        val gate = CompletableDeferred<Unit>()
        val page = (1..3).map { hour ->
            val start = at(8 + hour, 0)
            val end = at(9 + hour, 20)
            TransitConnection(start, end, listOf(leg("TRAM", null, null, start, end, listOf(bonn.point, zoo.point), line = "$hour")))
        }
        answer(listOf(slow, viaHbf), bicycle = listOf(bikeAndRide), bicycleGate = gate) { page }
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            chooseEndpointsAndSwitchToTransit()
            val cards = compose.onAllNodesWithTag("connection")
            compose.onNodeWithTag("laterConnections").performScrollTo().performClick()
            compose.waitUntil(5_000) { cards.fetchSemanticsNodes().size == 5 }
            compose.onNodeWithTag("planRoute").performScrollTo()
            val top = inOneTurn { whole(cards[4].fetchSemanticsNode()).top }
            gate.complete(Unit)
            compose.waitUntil(5_000) { cards.fetchSemanticsNodes().size == 6 }
            cards[5].assertTextContains("11:00 – 12:20", substring = true)
            assertEquals(top, whole(cards[5].fetchSemanticsNode()).top, 1f)
        } finally {
            scenario.close()
        }
    }

    @Test fun rowsWithLineBandsFitOnOneScreenAndStayUsableWhileTheBikeIsPending() {
        val slower = TransitConnection(
            at(8, 20),
            at(9, 45),
            listOf(
                leg("WALK", null, unCampus, at(8, 20), at(8, 50), listOf(bonn.point, ridePoints.first())),
                leg("RAIL", unCampus, hbf, at(8, 55), at(9, 25), ridePoints, tripName = "RE 5", headsign = "Köln Hbf"),
                leg("WALK", hbf, null, at(9, 25), at(9, 45), listOf(ridePoints.last(), zoo.point))
            )
        )
        val gate = CompletableDeferred<Unit>()
        answer(listOf(slow, viaHbf, slower), bicycle = listOf(bikeAndRide), bicycleGate = gate)
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            chooseEndpointsAndSwitchToTransit()
            compose.waitUntil(5_000) { bikeRequests.isNotEmpty() }
            compose.onNode(hasText("Rad", substring = true) and hasAnyAncestor(hasTestTag("connectionList"))).assertDoesNotExist()
            val rows = { compose.onAllNodesWithTag("connection").fetchSemanticsNodes().map(::whole) }
            val before = rows()
            assertEquals(3, before.size)
            val band = { line: String ->
                compose.onAllNodes(hasTestTag("lineBadge") and hasAnyDescendant(hasText(line)), useUnmergedTree = true)[0]
                    .fetchSemanticsNode().size.width.toFloat()
            }
            assertTrue("RB 26 ${band("RB 26")} breiter als 18 ${band("18")}", band("RB 26") > 2 * band("18"))

            compose.onAllNodesWithTag("connection")[0].performScrollTo().assertIsDisplayed().performClick()
            compose.onNodeWithTag("tripView").assertIsDisplayed()
            compose.onNodeWithTag("closeConnection").performClick()
            compose.onNodeWithTag("transitHeaderLine").performScrollTo()
            gate.complete(Unit)
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("bikeAndRideSuggestion").fetchSemanticsNodes().isNotEmpty() }
            val after = rows()
            assertEquals(4, after.size)
            assertEquals(before.map { it.height }, after.drop(1).map { it.height })
            compose.onAllNodesWithTag("connection")[1].assertTextContains("08:00 – 09:25", substring = true)
            compose.onAllNodesWithTag("connection")[2].assertTextContains("08:02 – 09:05", substring = true)
            compose.onAllNodesWithTag("connection")[3].assertTextContains("08:20 – 09:45", substring = true)
            if (compose.besideColumn() == null) assertBikeHeightUpright(scenario, after[1], after[0])
            compose.onAllNodesWithTag("connection")[0].assertTextContains("1\u00A0Std. 2\u00A0Min. ·\u00A0mit dem Rad", substring = true)
            assertRowsWholeAtFontScale(scenario, after)
        } finally {
            scenario.close()
        }
    }

    /**
     * Upright the bike row is as high as the ordinary rows, up to font scale 1.3. With larger type "1 Std. 2 Min. · mit dem Rad"
     * no longer fits beside the times, and a row's plain "1 Std. 25 Min." may or may not. So the bike row is as high as a row
     * whose head, however it wraps, is replaced by times, duration and "Los in 3 Min." on a line each.
     */
    private fun assertBikeHeightUpright(scenario: ActivityScenario<MainActivity>, row: Rect, bike: Rect) {
        var fontScale = 1f
        scenario.onActivity { fontScale = it.resources.configuration.fontScale }
        if (fontScale <= LARGE_FONT) {
            assertEquals("Radzeile so hoch wie eine Zeile", row.height, bike.height, 2f)
            return
        }
        val part = { tag: String, index: Int ->
            compose.onAllNodesWithTag(tag, useUnmergedTree = true)[index].fetchSemanticsNode().let(::whole)
        }
        val times = part("connectionTimes", 0)
        val duration = part("connectionDuration", 0)
        assertTrue("Dauer $duration unter den Zeiten $times", duration.top >= times.bottom)
        val leave = part("connectionLeave", 0)
        assertTrue("„Los in …“ $leave unter der Dauer $duration", leave.top >= duration.bottom)
        val reference = listOf("connectionTimes", "connectionDuration", "connectionLeave").map { part(it, 1) }
        val referenceHead = reference.maxOf { it.bottom } - reference.minOf { it.top }
        val line = InstrumentationRegistry.getInstrumentation().targetContext.resources.displayMetrics.density
        assertEquals(
            "Radzeile so hoch wie die Vergleichszeile mit dreizeiligem Rad-Kopf",
            row.height - referenceHead + times.height + line + duration.height + line + leave.height,
            bike.height,
            2f
        )
    }

    /** A node measured whole, not cut to what the list shows: across the low column shows fewer rows at once. */
    private fun whole(node: SemanticsNode) = Rect(node.positionInRoot, Size(node.size.width.toFloat(), node.size.height.toFloat()))

    /**
     * Upright at the default font all four rows fit without scrolling. At larger fonts the first rows stand whole (three up to
     * font 1.3, two beyond) and the next may be cut; across the column is as low as the screen. Wherever a row may be cut, the
     * last one scrolls whole into view.
     */
    private fun assertRowsWholeAtFontScale(scenario: ActivityScenario<MainActivity>, rows: List<Rect>) {
        var fontScale = 1f
        scenario.onActivity { fontScale = it.resources.configuration.fontScale }
        val list = { compose.onNodeWithTag("connectionList").fetchSemanticsNode().boundsInRoot }
        val wholeUpright = when {
            compose.besideColumn() != null -> 0
            fontScale <= 1f -> 4
            fontScale <= 1.3f -> 3
            else -> 2
        }
        val bottom = list().bottom
        rows.take(wholeUpright).forEachIndexed { index, row ->
            assertTrue("Zeile ${index + 1} endet bei ${row.bottom}, Liste bei $bottom", row.bottom <= bottom)
        }
        if (wholeUpright < rows.size) {
            val last = compose.onAllNodesWithTag("connection")[rows.size - 1]
            last.performScrollTo()
            compose.waitForIdle()
            val shown = inOneTurn { whole(last.fetchSemanticsNode()) }
            val shownIn = list()
            assertTrue("letzte Zeile $shown ganz in der Liste $shownIn", shown.top >= shownIn.top && shown.bottom <= shownIn.bottom)
        }
    }

    @Test fun aFasterConnectionWithARentalBicycleIsSuggestedWithItsStationsAndTheOperatorsPage() {
        // A rental bicycle as MOTIS plans it: on foot to a KVB-Rad station, by rental bicycle to one at the stop, where it is
        // returned.
        val kvb = Rental("KVB Rad", "UN Campus Nord", "Bonn UN Campus", link = "https://nxtb.it/p/430479")
        val rented = TransitConnection(
            at(8, 0),
            at(9, 0),
            listOf(
                leg("WALK", null, null, at(8, 0), at(8, 2), listOf(bonn.point, MapPoint(50.7230, 7.1120))),
                leg(
                    "BICYCLE",
                    null,
                    null,
                    at(8, 2),
                    at(8, 8),
                    listOf(MapPoint(50.7230, 7.1120), ridePoints.first())
                ).copy(meters = 1_900.0, rental = kvb),
                leg("WALK", null, unCampus, at(8, 8), at(8, 10), listOf(ridePoints.first(), ridePoints.first())),
                leg("RAIL", unCampus, hbf, at(8, 10), at(8, 40), ridePoints, tripName = "RB 26", headsign = "Köln-Mülheim"),
                leg("WALK", hbf, null, at(8, 40), at(9, 0), listOf(ridePoints.last(), zoo.point))
            )
        )
        answer(listOf(slow), rental = listOf(slow, rented))
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            chooseEndpointsAndSwitchToTransit()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("rentalSuggestion").fetchSemanticsNodes().isNotEmpty() }
            assertEquals(listOf(now), rentalRequests)
            compose.onNodeWithTag("bikeAndRideSuggestion").assertDoesNotExist()
            compose.onNodeWithTag("rentalSuggestion").performScrollTo()
            compose.onNodeWithTag("rentalSystems", useUnmergedTree = true).assertTextEquals("Braucht ein Konto bei KVB Rad.")
            val cards = compose.onAllNodesWithTag("connection")
            cards.assertCountEquals(2)
            val card = cards[0]
            card.assertTextContains("08:00 – 09:00", substring = true)
                .assertTextContains("1\u00A0Std. ·\u00A0mit Leihrad", substring = false)
                .assertTextContains("Rad", substring = false)
            card.performScrollTo().performClick()
            compose.onNodeWithText(
                "Fußweg 2${NBSP}Min. ·${NBSP}300${NBSP}m zur Leihradstation UN Campus Nord",
                useUnmergedTree = true
            ).scrolledToWhere(scenario.lowColumn()).assertIsDisplayed()
            compose.onNodeWithTag(
                "rentalWhere",
                useUnmergedTree = true
            ).assertTextEquals("KVB Rad: an UN Campus Nord ausleihen, an Bonn UN Campus zurückgeben")
            compose.onNodeWithText(
                "Leihrad 6 Min. ·\u00A01,9 km zur Station Bonn UN Campus",
                useUnmergedTree = true
            ).performScrollTo().assertIsDisplayed()
            // Across, the band of the trip is low and the link may lie below its edge.
            compose.onNodeWithTag("rentalLink", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
            // The own bicycle stays at the stop; a rental one is returned, so nothing says to leave it there.
            compose.onNodeWithTag("bicycleParking", useUnmergedTree = true).assertDoesNotExist()
            compose.onNodeWithTag("guideConnection").assertIsDisplayed()
            // The sources are named below the list, where back from the trip leads.
            androidx.test.espresso.Espresso.pressBack()
            compose.onNodeWithTag("rentalAttribution").performScrollTo().assertTextEquals("Leihräder: nextbike, CC0 1.0.")
        } finally {
            scenario.close()
        }
    }

    @Test fun theWholeWayByRentalBicycleIsSuggestedWithoutARideAdded() {
        // The service no longer adds a minute by bus to a rental ride past the destination; the rental bicycle alone comes instead.
        val welo = Rental("welo", null, null)
        val alone = TransitConnection(
            at(8, 0),
            at(8, 19),
            listOf(
                leg("WALK", null, null, at(8, 0), at(8, 1), listOf(bonn.point, MapPoint(50.7230, 7.1120))),
                leg(
                    "BICYCLE",
                    null,
                    null,
                    at(8, 1),
                    at(8, 18),
                    listOf(MapPoint(50.7230, 7.1120), zoo.point)
                ).copy(meters = 4_400.0, rental = welo),
                leg("WALK", null, null, at(8, 18), at(8, 19), listOf(zoo.point, zoo.point))
            )
        )
        answer(listOf(slow), rental = listOf(alone))
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            chooseEndpointsAndSwitchToTransit()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("rentalSuggestion").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("rentalSuggestion").performScrollTo()
            compose.onNodeWithTag("rentalSystems", useUnmergedTree = true).assertTextEquals("Braucht ein Konto bei welo.")
            val cards = compose.onAllNodesWithTag("connection")
            cards.assertCountEquals(2)
            val card = cards[0]
            card.assertTextContains("08:00 – 08:19", substring = true)
                .assertTextContains("19 Min. ·\u00A0mit Leihrad", substring = false)
                .assertTextContains("Rad", substring = false)
            card.performScrollTo().performClick()
            // The facts below the band are texts of their own; the last says how the way goes.
            assertEquals("mit Leihrad", textsIn("tripSummary").last())
            compose.onNodeWithTag(
                "rentalWhere",
                useUnmergedTree = true
            ).assertTextEquals("welo: ausleihen, abstellen, wo es das System erlaubt")
            compose.onNodeWithText("Leihrad 17 Min. ·\u00A04,4 km", useUnmergedTree = true).scrolledToWhere(scenario.lowColumn())
                .assertIsDisplayed()
            compose.onNodeWithTag("guideConnection").assertIsDisplayed()
        } finally {
            scenario.close()
        }
    }

    @Test fun regionalOnlyLeavesOutLongDistanceTrainsAlsoForBikeAndRideAndIsKeptAcrossAppStarts() {
        val asked = Collections.synchronizedList(mutableListOf<Pair<String, Boolean>>())
        val ice = TransitConnection(
            at(8, 5),
            at(8, 45),
            listOf(
                leg("RAIL", unCampus, hbf, at(8, 5), at(8, 45), ridePoints, tripName = "ICE 512", headsign = "Köln Hbf")
            )
        )
        application.testClock = { now }
        application.testService = object : PlanningService {
            override val mapStyle = PLAIN_MAP_STYLE
            override suspend fun search(query: String) = if (query.startsWith("Bonn")) listOf(bonn) else listOf(zoo)
            override suspend fun bicycleRoute(start: MapPoint, destination: MapPoint) =
                BicycleRoute(listOf(start, destination), 27_000.0, 5_600.0)
            override suspend fun dataStatus() = DataStatus(false, "r1", null, null, null, null, regionalOnly = true)
            override suspend fun transitConnections(
                start: Endpoint,
                destination: Endpoint,
                time: ZonedDateTime,
                arriveBy: Boolean,
                regionalOnly: Boolean
            ): List<TransitConnection> {
                asked += "transit" to regionalOnly
                return listOf(if (regionalOnly) viaHbf else ice)
            }
            override suspend fun bikeAndRideConnections(
                start: Endpoint,
                destination: Endpoint,
                time: ZonedDateTime,
                arriveBy: Boolean,
                regionalOnly: Boolean
            ): List<TransitConnection> {
                asked += "bikeAndRide" to regionalOnly
                return emptyList()
            }
        }
        var scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            chooseEndpointsAndSwitchToTransit()
            compose.onNodeWithTag("connection").assertTextContains("ICE 512", substring = true)
            assertRegionalOnly(on = false)
            compose.onNodeWithTag("regionalOnlyNote").assertDoesNotExist()
            compose.waitUntil(5_000) { asked.size == 2 }
            regionalOnly().performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithText("RB 26", substring = true).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("ICE 512", substring = true).assertDoesNotExist()
            assertRegionalOnly(on = true)
            compose.onNodeWithTag(
                "regionalOnlyNote"
            ).assertTextEquals("Ohne Fernverkehr wie ICE, EC, FlixTrain und Nachtzüge – für das Deutschlandticket.")
            compose.waitUntil(5_000) { asked.size == 4 }
            assertEquals(listOf("transit" to false, "bikeAndRide" to false, "transit" to true, "bikeAndRide" to true), asked.toList())
            scenario.close()

            asked.clear()
            scenario = ActivityScenario.launch(MainActivity::class.java)
            chooseEndpointsAndSwitchToTransit()
            assertRegionalOnly(on = true)
            compose.onNodeWithTag("connection").assertTextContains("RB 26", substring = true)
            assertEquals("transit" to true, asked.first())
        } finally {
            scenario.close()
        }
    }

    @Test fun bikeAndRideThatIsNotFasterIsNotSuggested() {
        // 62 minutes with the bicycle against 61 by tram.
        answer(listOf(direct), bicycle = listOf(bikeAndRide))
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            chooseEndpointsAndSwitchToTransit()
            compose.waitUntil(5_000) { bikeRequests.isNotEmpty() }
            compose.waitForIdle()
            compose.onAllNodesWithTag("connection").assertCountEquals(1)
            compose.onNodeWithTag("bikeAndRideSuggestion").assertDoesNotExist()
            // The help text sits below the connections, next to the sources.
            val status = compose.onNodeWithTag("connectionStatus").assertIsDisplayed()
                .assertTextEquals("Nach Fahrplan, ohne Live-Daten")
            val list = compose.onNodeWithTag("connection").fetchSemanticsNode().positionInRoot.y
            assertTrue(whole(status.fetchSemanticsNode()).bottom <= list)
            val notice = compose.onNodeWithTag("scheduleNotice").fetchSemanticsNode().positionInRoot.y
            val sources = compose.onNodeWithTag("transitAttribution").fetchSemanticsNode().positionInRoot.y
            assertTrue("help text $notice below the list $list and above the sources $sources", notice > list && notice < sources)
        } finally {
            scenario.close()
        }
    }

    /**
     * "Nur Nahverkehr": a chip beside the time, or with large type in the column an entry of the header's "⋮", which this
     * opens.
     */
    private fun regionalOnly(): SemanticsNodeInteraction = compose.headerEntry("regionalOnly")

    /** The chip is selected; the entry in "⋮" is a switch, and the menu is closed again after reading it. */
    private fun assertRegionalOnly(on: Boolean) {
        val inMenu = compose.headerHasMenu()
        val node = regionalOnly().assertIsDisplayed().assertTextEquals("Nur Nahverkehr")
        if (inMenu) {
            if (on) node.assertIsOn() else node.assertIsOff()
            compose.closeHeaderMenu()
            compose.onNodeWithTag("regionalOnly").assertDoesNotExist()
        } else if (on) {
            node.assertIsSelected()
        } else {
            node.assertIsNotSelected()
        }
    }

    // Across with large type the dialog is higher than the screen and its content scrolls: each choice is scrolled to first.
    private fun chooseTime(kind: String, day: String?) {
        compose.transitTimeInView().performClick()
        compose.onNodeWithTag("timeDialog").assertExists()
        compose.chooseInTimeDialog(kind)
        day?.let { compose.chooseInTimeDialog(it) }
        compose.onNodeWithTag(kind).assertIsSelected()
        day?.let { compose.onNodeWithTag(it).assertIsSelected() }
        compose.confirmTime()
    }

    /**
     * Waits until the time button names [description]; the same tap cleared the previous time's connections. On timeout it fails
     * with the button's semantics, so the message shows the time it named instead.
     */
    private fun awaitTime(description: String) {
        val named = hasContentDescription(description, substring = true)
        try {
            compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag("transitTime") and named).fetchSemanticsNodes().isNotEmpty() }
        } catch (timeout: ComposeTimeoutException) {
            compose.onNodeWithTag("transitTime").assert(named)
            throw timeout
        }
    }

    /**
     * Runs [step], which opens or closes a trip, and waits until the main map has settled on what it then shows, whether or not the
     * camera has to move for it. Compose is idle only once the app has framed that or found it well in view already, so a move it
     * needs has begun by then.
     */
    private fun settleMap(scenario: ActivityScenario<MainActivity>, step: () -> Unit) {
        val map = compose.loadedMap(scenario)
        val moving = AtomicBoolean(false)
        val started = MapLibreMap.OnCameraMoveStartedListener { moving.set(true) }
        val rested = MapLibreMap.OnCameraIdleListener { moving.set(false) }
        compose.waitForIdle()
        scenario.onActivity {
            // MapLibre reports a move's start only from rest: a move still running for what was shown before would hide the next.
            map.cancelTransitions()
            map.addOnCameraMoveStartedListener(started)
            map.addOnCameraIdleListener(rested)
        }
        try {
            step()
            compose.waitForIdle()
            compose.waitUntil(5_000) {
                // Read on the main thread, behind the start that MapLibre posts there.
                val still = AtomicBoolean(false)
                scenario.onActivity { still.set(!moving.get()) }
                still.get()
            }
        } finally {
            scenario.onActivity {
                map.removeOnCameraMoveStartedListener(started)
                map.removeOnCameraIdleListener(rested)
            }
        }
        // What the app places where the map has come to rest.
        compose.waitForIdle()
    }

    @Test fun compareThreeConnectionsAndOpenOneInlineWithItsMapCourse() {
        answer(listOf(viaHbf, direct, unnamed))
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            chooseEndpointsAndSwitchToTransit()
            compose.onNodeWithTag("modeTransit").assertIsSelected()
            compose.onNodeWithTag("routeFrom", useUnmergedTree = true).assertTextContains("Bonn UN Campus", substring = true)
            compose.onNodeWithTag("routeTitle", useUnmergedTree = true).assertTextContains("Köln Zoo/Flora")
            val departure = requests.single()
            assertEquals(PlanningZone, departure.zone)
            assertEquals(now, departure)
            assertEquals(listOf(false), arriveBys)
            compose.onNodeWithTag("transitTime").assert(hasContentDescription("Abfahrt jetzt", substring = true))
            compose.onNodeWithTag("connectionStatus").assertIsDisplayed().assertTextContains("Fahrplan", substring = true)
            compose.onNodeWithTag("scheduleNotice")
                .assertTextEquals("Gerade keine Live-Daten – nach Fahrplan, Verspätungen sind nicht berücksichtigt.")

            val cards = compose.onAllNodesWithTag("connection")
            cards.assertCountEquals(3)
            cards[0].assertTextContains("08:02 – 09:05", substring = true)
                .assertTextContains("1\u00A0Std. 3\u00A0Min.", substring = true)
                .assertTextContains("RB 26", substring = true).assertTextContains("18", substring = true)
            val durations = compose.onAllNodesWithTag("connectionDuration", useUnmergedTree = true)
            durations[0].assert(hasContentDescription("1 Stunde 3 Minuten"))
            durations[1].assert(hasContentDescription("1 Stunde eine Minute ·\u00A0direkt"))
            // Transfers and walks are drawn in the band and read out from it.
            compose.onAllNodesWithTag("lineBand", useUnmergedTree = true)[0]
                .assert(hasContentDescription("1 Umstieg · 600 m Fußweg (13 Minuten)"))
            compose.onAllNodesWithTag("bandWalk", useUnmergedTree = true).assertCountEquals(2)
            cards[1].assertTextContains("1\u00A0Std. 1\u00A0Min. ·\u00A0direkt", substring = true)
            compose.onNodeWithTag("legDetails", useUnmergedTree = true).assertDoesNotExist()
            // The transit field stands for the quickest, the train at 08:30: its row is marked, the map draws it.
            assertMarked("08:30 – 09:30", "1:00\u00A0h")
            // "Los in 7 Min." at 07:55 for the first; the transfer of 9 minutes with 5 of them walked is not tight.
            cards[0].assertTextContains("Los in 7 Min.", substring = true)
            compose.onNodeWithTag("connectionTight", useUnmergedTree = true).assertDoesNotExist()

            // A tapped row opens the chosen trip in place of the list and the mode switch; back returns to the list where it was.
            compose.onNodeWithTag("planRoute").performScrollTo()
            compose.onNodeWithTag("mapConnection").assertIsDisplayed().assertTextContains("08:30 – 09:30", substring = true)
            val listed = inOneTurn { cards[2].fetchSemanticsNode().boundsInRoot }
            cards[2].performClick()
            compose.onNodeWithTag("tripView").assertIsDisplayed()
            compose.onNodeWithTag("connection").assertDoesNotExist()
            compose.onNodeWithTag("modeTransit").assertDoesNotExist()
            compose.onNodeWithTag("tripTitle", useUnmergedTree = true).assertTextContains("Köln Zoo/Flora")
            settleMap(scenario) { compose.onNodeWithTag("closeConnection").performClick() }
            compose.onAllNodesWithTag("connection").assertCountEquals(3)
            assertEquals(listed, inOneTurn { cards[2].fetchSemanticsNode().boundsInRoot })
            settleMap(scenario) {
                cards[1].performScrollTo().performClick()
                compose.onNodeWithTag("tripTimes", useUnmergedTree = true).assertTextEquals("08:20 – 09:21")
            }
            // One ride from end to end: nothing too small to read, no inset.
            compose.onNodeWithTag("tripInset").assertDoesNotExist()
            androidx.test.espresso.Espresso.pressBack()
            compose.onNodeWithTag("legDetails", useUnmergedTree = true).assertDoesNotExist()
            compose.onNodeWithTag("routeTitle", useUnmergedTree = true).assertTextContains("Köln Zoo/Flora")

            cards[0].performScrollTo().performClick()
            compose.onAllNodesWithTag("legDetails", useUnmergedTree = true).assertCountEquals(1)
            // The head on the surface, no line colour as a surface: times, duration, the trip's band and when to set off; the
            // transfer of 9 minutes is not tight, so no mark.
            compose.onNodeWithTag("tripTimes", useUnmergedTree = true).assertTextEquals("08:02 – 09:05")
            compose.onNodeWithTag("tripDuration", useUnmergedTree = true).assertTextEquals("1\u00A0Std. 3\u00A0Min.")
                .assert(hasContentDescription("1 Stunde 3 Minuten"))
            lineNumberIn("tripHead", "RB 26").assertIsDisplayed()
            lineNumberIn("tripHead", "18").assertIsDisplayed()
            // "Los in …" once: below the band, or across after the times where their line has room.
            val leave = compose.onNodeWithTag("tripLeave", useUnmergedTree = true).fetchSemanticsNode()
                .config[SemanticsProperties.Text].joinToString()
            assertTrue("Los in: $leave", Regex("Los in \\d+ Min\\.").matches(leave))
            val facts = textsIn("tripSummary")
            // Planned without live data, the trip says so after it.
            val unknown = "ohne Live-Daten"
            assertTrue("Unter dem Band: $facts", facts == listOf(leave, unknown) || scenario.across() && facts == listOf(unknown))
            compose.onNodeWithTag("tripTight", useUnmergedTree = true).assertDoesNotExist()
            assertTrue(
                "Kopf auf der Fläche",
                sameColour(cornerPixel(compose.onNodeWithTag("tripHead", useUnmergedTree = true)), paletteOf(scenario).surface.toArgb())
            )
            // The band names every stop with its time, each ride with its line and the transfer between them, as the details did.
            val times = compose.onAllNodesWithTag("stopTime", useUnmergedTree = true)
            times.assertCountEquals(4)
            times[0].assertTextEquals("08:10 ab Bonn UN Campus ·\u00A0Gleis 1")
            times[1].assertTextEquals("08:40 an Köln Hbf")
            times[2].assertTextEquals("08:49 ab Köln Dom/Hbf (U) ·\u00A0Gleis 1")
            val lines = compose.onAllNodesWithTag("rideLine", useUnmergedTree = true)
            lines[0].assertTextEquals("Zug RB 26 · Richtung Köln-Mülheim")
            lines[1].assertTextEquals("Stadtbahn 18 · Richtung Thielenbruch")
            compose.onNodeWithTag("transferTime", useUnmergedTree = true).assertTextEquals("Umstieg 9\u00A0Min.")
                .assert(
                    SemanticsMatcher.expectValue(
                        SemanticsProperties.ContentDescription,
                        listOf("Umstieg in Köln Hbf: 9 Minuten, davon 5 Minuten Fußweg")
                    )
                )
            // "Begleiten" stays at the bottom edge, without scrolling.
            compose.onNodeWithTag("guideConnection").assertIsDisplayed()
            assertMapShows(scenario, listOf(ridePoints[1], tramPoints.last()))
            // Over the opened connection the start stays a hollow ring and the destination a filled dot, as in the fields.
            compose.assertEndpointsLikeTheFields(scenario, compose.loadedMap(scenario), bonn.point, zoo.point)
            // Where the rides are boarded white dots ringed in their line colours, the transfer a capsule; the trip ends with the
            // tram, so where it is left the destination's dot stands in place of a ring.
            compose.assertTransferAndStopsDrawn(scenario, rings = 1, transfers = 1)
            assertInsetLeavesTheDestinationFree(scenario, "Ausschnitt: In Bonn", viaHbf.legs.flatMap { it.points })
            // Zoomed in to the streets the transfer's two stops, about 180 m apart, are two dots and no bar; back out, one capsule.
            // Zoom 16 keeps both on the free map also in landscape, where it is lowest. With large type upright the inset may take
            // the top of the map instead of its side; the zoom then steps down until both stand on the free map, still apart.
            val tripMap = compose.loadedMap(scenario)
            val overview = AtomicReference<org.maplibre.android.camera.CameraPosition>()
            scenario.onActivity { activity ->
                overview.set(tripMap.cameraPosition)
                val view = findMapView(activity.window.decorView)!!
                // Padding is left, top, right, bottom.
                val free = tripMap.cameraPosition.padding!!.map { it.toFloat() }
                val dot = 8 * activity.resources.displayMetrics.density
                val onFreeMap = { point: MapPoint ->
                    tripMap.projection.toScreenLocation(LatLng(point.latitude, point.longitude)).let {
                        it.x in free[0] + dot..view.width - free[2] - dot && it.y in free[1] + dot..view.height - free[3] - dot
                    }
                }
                var zoom = 16.0
                do {
                    tripMap.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(50.94225, 6.9585), zoom))
                    zoom -= .25
                } while (!(onFreeMap(ridePoints.last()) && onFreeMap(tramPoints.first())) && zoom >= 14.0)
                assertTrue("Köln Hbf auf der freien Karte bei Zoom ${zoom + .25}", onFreeMap(ridePoints.last()))
                assertTrue("Köln Dom/Hbf (U) auf der freien Karte bei Zoom ${zoom + .25}", onFreeMap(tramPoints.first()))
            }
            compose.assertTransferAndStopsDrawn(scenario, rings = 2, transfers = 0)
            // Close to the streets there is room: the transfer's names are drawn, still whole and clear of the card and its line.
            assertRouteNamesWhole(scenario, tripMap, compose.onNodeWithTag("map").fetchSemanticsNode().boundsInRoot, atLeastOne = true)
            scenario.onActivity { tripMap.moveCamera(CameraUpdateFactory.newCameraPosition(overview.get())) }
            compose.assertTransferAndStopsDrawn(scenario, rings = 1, transfers = 1)

            // Back in the list the mark has not moved, and the map draws the marked connection again.
            compose.onNodeWithTag("closeConnection").performClick()
            compose.onNodeWithTag("legDetails", useUnmergedTree = true).assertDoesNotExist()
            assertMarked("08:30 – 09:30", "1:00\u00A0h")
            assertMapShows(scenario, unnamed.legs.flatMap { it.points })

            // Switching back keeps the points and shows the bicycle route asked beside the connections, without asking again.
            compose.onNodeWithTag("modeBicycle").performClick()
            compose.onNodeWithTag("routeDuration").assertIsDisplayed()
            compose.onNodeWithTag("connection").assertDoesNotExist()
            compose.onNodeWithTag("routeFrom", useUnmergedTree = true).assertTextContains("Bonn UN Campus", substring = true)
            assertEquals(1, requests.size)
        } finally {
            scenario.close()
        }
    }

    /**
     * At every font size, upright and across, the chosen trip frames the names of where its rides begin and end whole in the map
     * beside its inset, the inset's title keeps off the start's position and its halo, and across the status bar has a ground.
     */
    @OnlyIn("hoch")
    @Test
    fun theChosenTripKeepsTheNamesOfItsEndsBesideItsInsetAndItsTitleOffTheStart() {
        val fontScale = shell("settings get system font_scale").takeIf { it.isNotEmpty() && it != "null" } ?: "1.0"
        answer(listOf(viaHbf, direct, unnamed))
        try {
            for (scale in listOf("1.0", "1.3")) {
                setFontScale(scale, ::shell)
                chosenTripUprightAndAcross(scale)
            }
        } finally {
            setFontScale(fontScale, ::shell)
        }
    }

    private fun chosenTripUprightAndAcross(scale: String) {
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            chooseEndpointsAndSwitchToTransit()
            compose.onAllNodesWithTag("connection")[0].performScrollTo().performClick()
            for (across in listOf(false, true)) {
                compose.turnTo(scenario, across)
                val where = "${if (across) "quer" else "hochkant"} bei $scale"
                assertEndsNamedBesideTheInset(scenario, where)
                assertInsetTitleOffTheStart(scenario, where)
                assertInsetWithoutPlaceNames(scenario, where)
                // The planning map stands north-up: no needle.
                compose.onAllNodesWithTag("northNeedle").assertCountEquals(0)
                assertStatusBarGround(scenario, across, where)
            }
        } finally {
            scenario.closeUpright()
        }
    }

    /**
     * The names of the stops the trip's rides begin and end at are drawn, whole inside the map and clear of the inset's card;
     * where the inset shows a stop, the main map names it not, and no route stop's name lies in or within 24 dp of the frame.
     */
    private fun assertEndsNamedBesideTheInset(scenario: ActivityScenario<MainActivity>, where: String) {
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("tripInset").fetchSemanticsNodes().isNotEmpty() }
        val shown = compose.loadedMap(scenario)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val ends = listOf(unCampus.name, dom.name)
        // Where those rides begin and end: the first ride at its first point, the last at the tram's.
        val endPoints = mapOf(unCampus.name to ridePoints.first(), dom.name to tramPoints.first())
        val astray = AtomicReference<List<String>>(emptyList())
        val rested = runCatching {
            compose.waitUntil(5_000) {
                val map = compose.onNodeWithTag("map").fetchSemanticsNode().boundsInRoot
                val card = compose.onNodeWithTag("tripInset").fetchSemanticsNode().boundsInRoot.translate(-map.topLeft)
                val hidden = compose.onAllNodes(SemanticsMatcher.keyIsDefined(de.quervia.app.planner.InsetHidden))
                    .fetchSemanticsNodes().singleOrNull()?.let { node ->
                        node.config[de.quervia.app.planner.InsetHidden].translate(node.boundsInRoot.topLeft - map.topLeft)
                    } ?: return@waitUntil false
                scenario.onActivity {
                    val names = routeNamesOn(shown, context)
                    val inFrame = names.filter { it.box.overlaps(hidden) }.map { "${it.text} bei ${it.box} im Rahmen $hidden" }
                    fun shownInInset(end: String): Boolean {
                        val at = endPoints.getValue(end)
                        val ring = shown.projection.toScreenLocation(LatLng(at.latitude, at.longitude))
                        return hidden.contains(androidx.compose.ui.geometry.Offset(ring.x, ring.y))
                    }
                    // What MapLibre drew: a name it set may still give way to another symbol. Asked over the whole map,
                    // as routeNamesOn says.
                    val drawn = shown.queryRenderedFeatures(
                        RectF(0f, 0f, map.width, map.height),
                        de.quervia.app.map.END_STOP_LABELS
                    ).map { stopLabelOf(it).text }
                    astray.set(
                        inFrame + ends.mapNotNull { end ->
                            val box = names.firstOrNull { it.text.startsWith(end) }?.box
                            when {
                                shownInInset(end) -> box?.let { "$end bei $it, obwohl der Ausschnitt den Halt zeigt" }
                                box == null -> "$end nicht gesetzt"
                                drawn.none { it.startsWith(end) } -> "$end gesetzt, aber nicht gezeichnet (gezeichnet: $drawn)"
                                box.left < 0f || box.top < 0f || box.right > map.width || box.bottom > map.height ->
                                    "$end bei $box außerhalb der Karte ${map.size}"
                                box.overlaps(card) -> "$end bei $box unter dem Ausschnitt $card"
                                else -> null
                            }
                        }
                    )
                }
                astray.get().isEmpty()
            }
        }
        assertTrue("Namen der Enden fehlen, angeschnitten oder unter dem Ausschnitt ($where): ${astray.get()}", rested.isSuccess)
    }

    /** In the inset's card the title and the start's position with its halo do not meet, and the card holds the halo whole. */
    private fun assertInsetTitleOffTheStart(scenario: ActivityScenario<MainActivity>, where: String) {
        val title = compose.onNodeWithTag("tripInsetLabel", useUnmergedTree = true).fetchSemanticsNode().boundsInWindow
        val card = compose.onNodeWithTag("tripInset").fetchSemanticsNode().boundsInWindow
        val halo = AtomicReference<Rect?>()
        fun clear() = halo.get()?.let { !title.overlaps(it) && card.intersect(it) == it } == true
        // The card's map frames its area once its style has loaded: until then the start may stand anywhere.
        val framed = runCatching {
            compose.waitUntil(5_000) {
                scenario.onActivity { activity ->
                    val view = fixedMapIn(activity.window.decorView) ?: return@onActivity
                    val origin = IntArray(2).also(view::getLocationInWindow)
                    view.getMapAsync { map ->
                        val at = map.projection.toScreenLocation(LatLng(bonn.point.latitude, bonn.point.longitude))
                        val radius = HALO_DP * activity.resources.displayMetrics.density
                        halo.set(Rect(Offset(origin[0] + at.x, origin[1] + at.y), radius))
                    }
                }
                clear()
            }
        }
        assertTrue("Titel $title auf dem Start ${halo.get()} oder dessen Halo vom Rand von $card angeschnitten ($where)", framed.isSuccess)
        val covered = AtomicReference<List<Rect>>(emptyList())
        val kept = runCatching {
            compose.waitUntil(5_000) {
                val names = compose.onNodeWithTag("tripInset").fetchSemanticsNode().config[de.quervia.app.planner.InsetNames]
                    ?: return@waitUntil false
                // Names are clear of the title or left out; an empty list is fine.
                covered.set(names.filter { title.overlaps(it.translate(card.topLeft)) })
                covered.get().isEmpty()
            }
        }
        assertTrue("Namen im Ausschnitt unter dem Titel $title: ${covered.get()} ($where)", kept.isSuccess)
    }

    /**
     * The inset's map draws no names of cities, towns or suburbs: its title names the place, and its edge would cut them. The
     * main map, planning, still draws the start.
     */
    private fun assertInsetWithoutPlaceNames(scenario: ActivityScenario<MainActivity>, where: String) {
        val main = compose.loadedMap(scenario)
        val found = AtomicReference<String?>("Karte des Ausschnitts nicht geladen")
        val checked = runCatching {
            compose.waitUntil(5_000) {
                scenario.onActivity { activity ->
                    val view = fixedMapIn(activity.window.decorView) ?: return@onActivity
                    view.getMapAsync { inset ->
                        val style = inset.style?.takeIf { it.isFullyLoaded } ?: return@getMapAsync
                        val layers = de.quervia.app.map.PLACE_NAME_LAYERS
                        // The test style has the layers, empty: a layer missing from the style would pass for hidden.
                        val shown = layers.filter { style.getLayer(it)?.visibility?.value != "none" }
                        val drawn = inset.queryRenderedFeatures(
                            RectF(0f, 0f, view.width.toFloat(), view.height.toFloat()),
                            *layers.toTypedArray()
                        )
                            .map { it.getStringProperty("name") }
                        found.set("Ebenen sichtbar: $shown, Ortsnamen: $drawn, Start auf der Hauptkarte: ${startDrawn(main)}")
                        if (shown.isEmpty() && drawn.isEmpty() && startDrawn(main)) found.set(null)
                    }
                }
                found.get() == null
            }
        }
        assertTrue("Ausschnitt mit Ortsnamen oder Hauptkarte ohne Start ($where): ${found.get()}", checked.isSuccess)
    }

    /** Across, the strip over the map under the status bar has the surface colour where its icons stand; upright there is none. */
    private fun assertStatusBarGround(scenario: ActivityScenario<MainActivity>, across: Boolean, where: String) {
        if (!across) {
            compose.onNodeWithTag("statusBarGround").assertDoesNotExist()
            return
        }
        var bar = 0
        scenario.onActivity { activity ->
            bar = ViewCompat.getRootWindowInsets(activity.window.decorView)!!
                .getInsets(WindowInsetsCompat.Type.statusBars()).top
        }
        assertTrue("Keine Statusleiste quer", bar > 0)
        val ground = compose.onNodeWithTag("statusBarGround").captureToImage().asAndroidBitmap()
        val surface = paletteOf(scenario).surface.toArgb()
        val icons = listOf(ground.width / 4, ground.width / 2, ground.width * 3 / 4).map { ground.getPixel(it, bar / 2) }
        assertTrue("Statusleiste ohne Grund ($where): ${icons.map(Integer::toHexString)}", icons.all { sameColour(it, surface) })
    }

    private fun shell(command: String) = String(
        android.os.ParcelFileDescriptor.AutoCloseInputStream(
            InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
        ).use { it.readBytes() }
    ).trim()

    /**
     * The walk to the first stop is too small to read beside 25 km of rail: it stands enlarged in a card named by its town,
     * which leaves the destination free, and the overview of the whole [route] is framed in the map beside it.
     */
    private fun assertInsetLeavesTheDestinationFree(scenario: ActivityScenario<MainActivity>, named: String, route: List<MapPoint>) {
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("tripInset").fetchSemanticsNodes().isNotEmpty() }
        val inset = compose.onNodeWithTag("tripInset").assertIsDisplayed().assertContentDescriptionEquals(named)
            .fetchSemanticsNode().boundsInRoot
        val mapBounds = compose.onNodeWithTag("map").fetchSemanticsNode().boundsInRoot
        val shown = compose.loadedMap(scenario)
        val destination = java.util.concurrent.atomic.AtomicReference<android.graphics.PointF>()
        scenario.onActivity { destination.set(shown.projection.toScreenLocation(LatLng(zoo.point.latitude, zoo.point.longitude))) }
        val pin = androidx.compose.ui.geometry.Offset(mapBounds.left + destination.get().x, mapBounds.top + destination.get().y)
        assertTrue("Ausschnitt $inset deckt das Ziel $pin", !inset.contains(pin))
        // Once the camera has come to rest beside the card, no point of the route lies under it or off the map.
        val astray = AtomicReference<List<androidx.compose.ui.geometry.Offset>>()
        val rested = runCatching {
            compose.waitUntil(5_000) {
                scenario.onActivity {
                    astray.set(
                        route.map { point ->
                            val at = shown.projection.toScreenLocation(LatLng(point.latitude, point.longitude))
                            androidx.compose.ui.geometry.Offset(mapBounds.left + at.x, mapBounds.top + at.y)
                        }.filter { inset.contains(it) || !mapBounds.contains(it) }
                    )
                }
                astray.get().isEmpty()
            }
        }
        assertTrue("Route unter dem Ausschnitt $inset oder neben der Karte: ${astray.get()}", rested.isSuccess)
        // MapLibre took the sides the stop names try: a property it cannot read it drops, and the names would sit on their rings.
        scenario.onActivity {
            for (id in listOf(de.quervia.app.map.ROUTE_LABELS, de.quervia.app.map.END_STOP_LABELS)) {
                val names = shown.style!!.getLayer(id) as org.maplibre.android.style.layers.SymbolLayer
                assertTrue(
                    "Seiten der Haltestellennamen in $id: ${names.textVariableAnchorOffset}",
                    names.textVariableAnchorOffset.isExpression
                )
            }
        }
        assertRouteNamesWhole(scenario, shown, mapBounds)
        // The card's own map shows where the trip begins.
        val region = java.util.concurrent.atomic.AtomicReference<org.maplibre.android.geometry.LatLngBounds?>()
        compose.waitUntil(5_000) {
            scenario.onActivity { activity ->
                fixedMapIn(activity.window.decorView)?.getMapAsync { region.set(it.projection.visibleRegion.latLngBounds) }
            }
            region.get()?.contains(LatLng(bonn.point.latitude, bonn.point.longitude)) == true
        }
    }

    /**
     * The route's stop names stand whole on the map, none under the inset's card or across its hairline: beside them, or left
     * out. MapLibre reports names placed with variable anchor offsets to queryRenderedFeatures, but not at the box they were
     * drawn in, so each name's box is worked out from the side it was given first and its size, as the map measures it.
     */
    private fun assertRouteNamesWhole(
        scenario: ActivityScenario<MainActivity>,
        shown: org.maplibre.android.maps.MapLibreMap,
        mapBounds: Rect,
        atLeastOne: Boolean = false
    ) {
        // The card and the hairline from it to the area it shows, over the map; both are placed anew when the map rests.
        fun card() = compose.onAllNodesWithTag("tripInset").fetchSemanticsNodes().singleOrNull()?.boundsInRoot
            ?.translate(-mapBounds.topLeft)

        fun pointer() = compose.onAllNodes(SemanticsMatcher.keyIsDefined(de.quervia.app.planner.InsetPointer))
            .fetchSemanticsNodes().singleOrNull()?.let { node ->
                val line = node.config[de.quervia.app.planner.InsetPointer]
                val shift = node.boundsInRoot.topLeft - mapBounds.topLeft
                de.quervia.app.map.Segment(line.from + shift, line.to + shift)
            }
        assertTrue("Hinweislinie des Ausschnitts fehlt", card() == null || pointer() != null)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val metrics = context.resources.displayMetrics
        val textPx = de.quervia.app.map.stopTextSize(context.resources.configuration.fontScale) * metrics.density
        val regular = android.graphics.Paint().apply { typeface = android.graphics.Typeface.DEFAULT }
        val bold = android.graphics.Paint().apply { typeface = android.graphics.Typeface.DEFAULT_BOLD }
        val astrayNames = AtomicReference<List<String>>()
        val placed = runCatching {
            compose.waitUntil(5_000) {
                val pointer = pointer()
                val card = card()
                var count = 0
                scenario.onActivity {
                    val features = shown.style!!.getSourceAs<org.maplibre.android.style.sources.GeoJsonSource>(
                        de.quervia.app.map.ROUTE_LABELS
                    )!!
                        .querySourceFeatures(null)
                    count = features.size
                    astrayNames.set(
                        features.mapNotNull { feature ->
                            val label = stopLabelOf(feature)
                            val point = feature.geometry() as org.maplibre.geojson.Point
                            val at = shown.projection.toScreenLocation(LatLng(point.latitude(), point.longitude()))
                            val side = de.quervia.app.map.firstSide(feature.getStringProperty(de.quervia.app.map.SIDES))!!
                            val box = de.quervia.app.map.PlacedName(
                                androidx.compose.ui.geometry.Offset(at.x, at.y),
                                de.quervia.app.map.labelSize(label, textPx, regular, bold),
                                de.quervia.app.map.LABEL_OFFSET * textPx
                            ).box(side)
                            val whole = box.left >= 0f && box.top >= 0f && box.right <= mapBounds.width && box.bottom <= mapBounds.height
                            label.text.takeIf { !whole || card?.overlaps(box) == true || pointer?.crosses(box) == true }
                        }
                    )
                }
                astrayNames.get().isEmpty() && (!atLeastOne || count > 0)
            }
        }
        assertTrue("Haltestellennamen fehlen, angeschnitten oder unter dem Ausschnitt: ${astrayNames.get()}", placed.isSuccess)
    }

    private fun fixedMapIn(view: android.view.View): org.maplibre.android.maps.MapView? =
        (view as? org.maplibre.android.maps.MapView)?.takeIf { it.tag == de.quervia.app.map.FIXED_MAP_TAG }
            ?: (view as? android.view.ViewGroup)?.let { group ->
                (0 until group.childCount).firstNotNullOfOrNull {
                    fixedMapIn(
                        group.getChildAt(it)
                    )
                }
            }

    /**
     * Above the list the map shows the whole trip, so the stops right at the start crowd it: a tram boarded a few metres from the
     * start, left 60 m on, and a train boarded beside it. Only names whose stops lie 24 dp from the start and from each other
     * stand, the destination's always; the stop at the start has no dot of its own.
     */
    @Test fun theListsMapNamesOnlyStopsWithRoomAroundTheStart() {
        val a = TransitStop("Bonn Gronau", "1")
        val b = TransitStop("Bonn Gronau Mitte", null)
        val c = TransitStop("Bonn UN Campus", "2")
        val destination = TransitStop("Köln Zoo/Flora", null)
        val atA = MapPoint(50.72004, 7.11504)
        val atB = MapPoint(50.72050, 7.11550)
        val atC = MapPoint(50.72060, 7.11580)
        val crowded = TransitConnection(
            at(8, 2),
            at(9, 5),
            listOf(
                leg("WALK", null, a, at(8, 2), at(8, 3), listOf(bonn.point, atA)),
                leg("TRAM", a, b, at(8, 4), at(8, 6), listOf(atA, atB), line = "66"),
                leg("WALK", b, c, at(8, 6), at(8, 8), listOf(atB, atC)),
                leg("RAIL", c, destination, at(8, 10), at(9, 5), listOf(atC) + ridePoints.drop(1) + zoo.point, tripName = "RB 26")
            )
        )
        answer(listOf(crowded))
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            chooseEndpointsAndSwitchToTransit()
            val map = compose.loadedMap(scenario)
            val problems = AtomicReference<List<String>>(emptyList())
            val settled = runCatching {
                compose.waitUntil(10_000) {
                    scenario.onActivity { activity ->
                        problems.set(
                            crowdedStart(map, activity.resources.displayMetrics.density, destination.name)
                        )
                    }
                    problems.get().isEmpty()
                }
            }
            assertTrue(problems.get().joinToString(), settled.isSuccess)
        } finally {
            scenario.close()
        }
    }

    /**
     * What crowds the start on the list's map: a stop named closer than 24 dp to the start or to another named one, a mark of a
     * stop within 8 dp of the start, or the [destination] without its name. Call on the main thread.
     */
    private fun crowdedStart(map: MapLibreMap, density: Float, destination: String): List<String> {
        fun screen(point: org.maplibre.geojson.Point) =
            map.projection.toScreenLocation(LatLng(point.latitude(), point.longitude())).let { Offset(it.x, it.y) }
        val start = map.projection.toScreenLocation(LatLng(bonn.point.latitude, bonn.point.longitude)).let { Offset(it.x, it.y) }
        fun source(id: String) = map.style!!.getSourceAs<org.maplibre.android.style.sources.GeoJsonSource>(id)!!.querySourceFeatures(null)
        val names = source(de.quervia.app.map.ROUTE_LABELS)
            .map { stopLabelOf(it).text to screen(it.geometry() as org.maplibre.geojson.Point) }
            .distinctBy { it.first }
        // A dot where it stands; a capsule by its end farther from the start.
        val marks = listOf("ride-stops", "transfers").flatMap(::source).mapNotNull { feature ->
            when (val shape = feature.geometry()) {
                is org.maplibre.geojson.Point -> screen(shape)
                is org.maplibre.geojson.LineString -> shape.coordinates().map(::screen).maxBy { (it - start).getDistance() }
                else -> null
            }
        }
        val least = 24 * density - 1
        val unnamed = listOfNotNull("Ziel ohne Namen: ${names.map { it.first }}".takeIf { names.none { it.first == destination } })
        val nearStart = names.filter { it.first != destination && (it.second - start).getDistance() < least }
            .map { "${it.first} ${(it.second - start).getDistance() / density} dp vom Start" }
        val nearEachOther = names.flatMapIndexed { i, one ->
            names.drop(i + 1).filter { (it.second - one.second).getDistance() < least }.map { "${one.first} und ${it.first} zu nah" }
        }
        val atStart = marks.filter { (it - start).getDistance() < 8 * density }.map { "Haltestelle $it am Start $start" }
        return unnamed + nearStart + nearEachOther + atStart
    }

    /** Two minutes left besides the walk at Köln Hbf: the row says "knapp" after when to set off, and TalkBack reads it with the row. */
    @Test fun aTightTransferIsMarkedInItsRow() {
        val tight = viaHbf.copy(
            arrival = at(9, 3),
            legs = viaHbf.legs.mapIndexed { index, leg ->
                if (index == 3) leg.copy(departure = at(8, 47), arrival = at(9, 3)) else leg
            }
        )
        answer(listOf(tight, direct))
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            chooseEndpointsAndSwitchToTransit()
            val cards = compose.onAllNodesWithTag("connection")
            cards.assertCountEquals(2)
            cards[0].assertTextContains("Los in 7 Min.", substring = true).assertTextContains("knapp", substring = true)
            compose.onAllNodesWithTag("connectionTight", useUnmergedTree = true).assertCountEquals(1)
            compose.onNode(hasTestTag("connectionTight") and hasAnyAncestor(hasTestTag("connection")), useUnmergedTree = true)
                .assertIsDisplayed()
            cards[1].assert(hasText("knapp", substring = true).not())
        } finally {
            scenario.close()
        }
    }

    @Test fun aMapZoomedOutToTheWholeCountryZoomsInToTheRouteAndToTheOpenedConnection() {
        answer(listOf(viaHbf, direct, unnamed))
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            val map = compose.loadedMap(scenario)
            // The whole of Germany, as a fresh start can show it: Bonn and Köln lie on free map, a few pixels apart.
            val germany = CameraUpdateFactory.newLatLngZoom(LatLng(51.16, 10.45), 5.0)
            compose.runOnIdle { map.moveCamera(germany) }
            chooseEndpointsAndSwitchToTransit()
            assertShownLarge(scenario, map, listOf(bonn.point, zoo.point))

            // Zoomed out again, the connection opened in the list is shown large in the strip above the list.
            compose.runOnIdle { map.moveCamera(germany) }
            // Closed, the map draws the marked connection; the second one opened changes what it draws.
            compose.onAllNodesWithTag("connection")[1].performScrollTo().performClick()
            compose.onNodeWithTag("legDetails", useUnmergedTree = true).scrolledToWhere(scenario.lowColumn()).assertIsDisplayed()
            assertMapShows(scenario, direct.legs.flatMap { it.points })
            assertShownLarge(scenario, map, direct.legs.flatMap { it.points })
        } finally {
            scenario.close()
        }
    }

    @Test fun aRouteThatArrivesDuringAFlightIsShownAsLargeAsAnyOther() {
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            // The start screen has no route, so the app itself leaves the camera alone.
            val map = compose.loadedMap(scenario)
            val state = PlannerState(
                start = Endpoint(bonn.point, "Bonn"),
                destination = Endpoint(zoo.point, "Köln"),
                mode = TravelMode.BICYCLE,
                bicycle = RouteAnswer(route = BicycleRoute(listOf(bonn.point, zoo.point), meters = 30_000.0, seconds = 6_000.0))
            )
            fun routeArrives(activity: MainActivity, flight: FramingFlight) {
                val view = findMapView(activity.window.decorView)!!
                val plan = planRouteFrame(state, IntSize(view.width, view.height), RouteFrameContext(0, 0, strip = false, frameKey = 0))!!
                val args = FrameRouteArgs(state, null, NameCover(null), 1f, trip = false, RouteNames())
                val size = Size(view.width.toFloat(), view.height.toFloat())
                applyPlannedRouteFrame(flight, size, activity.resources.displayMetrics.density, plan, args)
            }
            fun landed(flight: FramingFlight): CameraPosition {
                val camera = AtomicReference<CameraPosition>()
                compose.waitUntil(15_000) {
                    scenario.onActivity { if (!flight.underWay) camera.set(map.cameraPosition) }
                    camera.get() != null
                }
                return camera.get()
            }
            val germany = CameraUpdateFactory.newLatLngZoom(LatLng(51.16, 10.45), 5.0)
            val undisturbed = FramingFlight(map)
            scenario.onActivity { activity ->
                map.moveCamera(germany)
                routeArrives(activity, undisturbed)
                assertTrue("Flug zur Route", undisturbed.underWay)
            }
            val whole = landed(undisturbed)

            val halfway = CameraPosition.Builder(whole).zoom(whole.zoom - 1).build()
            val cutShort = FramingFlight(map)
            // All in one go on the main thread, where MapLibre moves the camera too: the flight cannot end before the route arrives.
            scenario.onActivity { activity ->
                map.moveCamera(CameraUpdateFactory.newCameraPosition(halfway))
                val chosen = FramingFlight(map)
                routeArrives(activity, chosen)
                assertFalse("Eine selbst gewählte Ansicht dieser Größe bleibt", chosen.underWay)

                cutShort.start(germany)
                assertTrue("Flug, den die Route unterbricht", cutShort.underWay)
                assertEquals("Zoom beim Eintreffen der Route", halfway.zoom, map.cameraPosition.zoom, .01)
                routeArrives(activity, cutShort)
            }
            assertEquals("Zoom nach dem unterbrochenen Flug", whole.zoom, landed(cutShort).zoom, .01)
        } finally {
            scenario.close()
        }
    }

    /**
     * Once the camera stands still, [points] lie in the map and span at least 120 dp, far more than on a map of Germany (about 15 dp);
     * in the strip above the connections, which is lower, at least half its height.
     */
    private fun assertShownLarge(scenario: ActivityScenario<MainActivity>, map: MapLibreMap, points: List<MapPoint>) {
        // The camera may stand still for a while in the middle of its flight when a frame stalls on a slow emulator, so
        // standing still alone does not say it has arrived: wait for the framing itself, then for the camera to rest on it.
        runCatching {
            compose.waitUntil(15_000) {
                val framed = AtomicBoolean(false)
                scenario.onActivity { activity -> framed.set(framing(activity, map, points).ok) }
                framed.get()
            }
        }
        compose.waitForStillCamera(scenario, map)
        scenario.onActivity { activity -> framing(activity, map, points).let { assertTrue(it.message, it.ok) } }
    }

    private class Framing(val ok: Boolean, val message: String)

    private fun framing(activity: MainActivity, map: MapLibreMap, points: List<MapPoint>): Framing {
        val view = findMapView(activity.window.decorView)!!
        val density = activity.resources.displayMetrics.density
        val screen = points.map { map.projection.toScreenLocation(LatLng(it.latitude, it.longitude)) }
        val outside = screen.filter { it.x !in 0f..view.width.toFloat() || it.y !in 0f..view.height.toFloat() }
        val span = maxOf(screen.maxOf { it.x } - screen.minOf { it.x }, screen.maxOf { it.y } - screen.minOf { it.y }) / density
        val needed = minOf(120f, view.height / density / 2)
        val message = if (outside.isNotEmpty()) {
            "Punkte außerhalb der Karte ${view.width}x${view.height}: $outside"
        } else {
            "Route nur $span dp groß (nötig $needed) bei Zoom ${map.cameraPosition.zoom}"
        }
        return Framing(outside.isEmpty() && span >= needed, message)
    }

    @Test fun liveDelaysShowTheTimetableTimeStruckThroughAndLegsWithoutLiveDataSaySo() {
        val legs = viaHbf.legs.toMutableList()
        legs[1] = legs[1].copy(departure = at(8, 14), arrival = at(8, 43), departureDelay = 240, arrivalDelay = 180)
        legs[2] = legs[2].copy(departure = at(8, 43), arrival = at(8, 48))
        answer(listOf(viaHbf.copy(departure = at(8, 6), legs = legs, live = true)))
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            chooseEndpointsAndSwitchToTransit()
            compose.onNodeWithTag("connectionStatus").assertIsDisplayed()
                .assertTextEquals("Mit Live-Daten, wo Verkehrsbetriebe sie liefern")
            compose.onNodeWithTag("scheduleNotice").assertTextEquals("Ausgefallene Fahrten sind als solche markiert.")
            val card = compose.onNodeWithTag("connection")
            // The right column names the largest delay, read out with what it covers.
            compose.onNodeWithTag("punctuality", useUnmergedTree = true).assertTextEquals("4\u00A0Min. später")
                .assert(
                    SemanticsMatcher.expectValue(
                        SemanticsProperties.ContentDescription,
                        listOf("Live: bis 4\u00A0Min. später (nicht für alle Fahrten)")
                    )
                )
            card.performScrollTo().performClick()
            val times = compose.onAllNodesWithTag("stopTime", useUnmergedTree = true)
            times[0].assertTextEquals("08:10 08:14 ab Bonn UN Campus ·\u00A0Gleis 1 ·\u00A04\u00A0Min. später")
                .assert(
                    SemanticsMatcher.expectValue(
                        SemanticsProperties.ContentDescription,
                        listOf("08:14 ab Bonn UN Campus ·\u00A0Gleis 1, 4\u00A0Min. später, laut Fahrplan 08:10")
                    )
                )
            times[1].assertTextEquals("08:40 08:43 an Köln Hbf ·\u00A03\u00A0Min. später")
            times[2].assertTextEquals("08:49 ab Köln Dom/Hbf (U) ·\u00A0Gleis 1 ·\u00A0ohne Live-Daten")
            // One minute left besides the walk: the transfer is tight and says why, with the sign, in the transfer colour.
            compose.onNodeWithTag(
                "transferTime",
                useUnmergedTree = true
            ).assertTextEquals("Umstieg knapp: 6\u00A0Min. für 5\u00A0Min. Fußweg")
                .assert(
                    SemanticsMatcher.expectValue(
                        SemanticsProperties.ContentDescription,
                        listOf("Umstieg in Köln Hbf: 6 Minuten, davon 5 Minuten Fußweg, knapp")
                    )
                )
            assertEquals(listOf("1\u00A0Umstieg, knapp"), textsIn("tripTight"))
            assertEquals("4\u00A0Min. später (nicht für alle Fahrten)", textsIn("tripSummary").last())
        } finally {
            scenario.close()
        }
    }

    @Test fun aCancelledConnectionIsMarkedBetweenTheRunningOnesWithItsTimesStruckThrough() {
        val cancelled = viaHbf.copy(
            departure = at(8, 12),
            legs = viaHbf.legs.mapIndexed { index, leg -> if (index == 1) leg.copy(cancelled = true, trip = "nv:gone") else leg },
            live = true
        )
        answer(listOf(viaHbf.copy(live = true), cancelled, direct.copy(live = true), unnamed.copy(live = true)))
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            chooseEndpointsAndSwitchToTransit()
            compose.onAllNodesWithTag("connection").assertCountEquals(4)
            val card = compose.onAllNodesWithTag("connection")[1]
            card.assertTextContains("Fällt aus: RB 26", substring = true)
            compose.onAllNodesWithTag("connection")[3].assertTextContains("08:30", substring = true)
            card.performScrollTo().performClick()
            val times = compose.onAllNodesWithTag("stopTime", useUnmergedTree = true)
            times[0].assertTextEquals("08:10 ab Bonn UN Campus ·\u00A0Gleis 1 ·\u00A0fällt aus")
                .assert(
                    SemanticsMatcher.expectValue(
                        SemanticsProperties.ContentDescription,
                        listOf("ab Bonn UN Campus ·\u00A0Gleis 1, fällt aus, laut Fahrplan 08:10")
                    )
                )
            times[1].assertTextEquals("08:40 an Köln Hbf ·\u00A0fällt aus")
            // The trip says what is cancelled and offers no guidance.
            compose.onNodeWithTag("cancelledRides", useUnmergedTree = true).assertTextEquals("Fällt aus: RB 26")
            compose.onNodeWithTag("guideConnection").assertDoesNotExist()
        } finally {
            scenario.close()
        }
    }

    @Test fun singleConnectionWithoutLineNameShowsOnlyRealData() {
        answer(listOf(unnamed))
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            chooseEndpointsAndSwitchToTransit()
            compose.onAllNodesWithTag("connection").assertCountEquals(1)
            compose.onNodeWithTag("connection").performScrollTo().assertIsDisplayed().performClick()
            val times = compose.onAllNodesWithTag("stopTime", useUnmergedTree = true)
            times[0].assertTextEquals("08:30 ab Start")
            times[1].assertTextEquals("09:30 an Ziel")
            compose.onNodeWithTag("rideLine", useUnmergedTree = true).assertTextEquals("Zug")
            compose.onNodeWithTag("transferTime", useUnmergedTree = true).assertDoesNotExist()
            compose.onNodeWithText("Richtung", substring = true).assertDoesNotExist()
        } finally {
            scenario.close()
        }
    }

    @Test fun theCourseOfTheChosenTripShowsTwoWholeRowsAndTheMapGivesWayForThem() {
        answer(listOf(viaHbf, direct))
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            chooseEndpointsAndSwitchToTransit()
            compose.onAllNodesWithTag("connection")[0].performScrollTo().performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("courseRow", useUnmergedTree = true).fetchSemanticsNodes().size >= 2 }
            compose.waitForIdle()
            var fontScale = 1f
            var density = 1f
            var windowHeight = 0f
            scenario.onActivity {
                fontScale = it.resources.configuration.fontScale
                density = it.resources.displayMetrics.density
                windowHeight = it.resources.configuration.screenHeightDp * density
            }
            if (compose.besideColumn() != null) return
            var parent = compose.onNodeWithTag("legDetails", useUnmergedTree = true).fetchSemanticsNode().parent
            while (parent != null && androidx.compose.ui.semantics.SemanticsActions.ScrollBy !in parent.config) parent = parent.parent
            val viewport = parent!!.boundsInRoot
            // A stop row clears its semantics down to "stopTime", so its "courseRow" tag is gone; the list's own course is not this one.
            val rows = compose.onAllNodes(
                (hasTestTag("courseRow") or hasTestTag("stopTime")) and hasAnyAncestor(hasTestTag("legDetails")),
                useUnmergedTree = true
            ).fetchSemanticsNodes()
                // Unclipped: boundsInRoot of a row the viewport hides entirely is Rect.Zero and would sort first.
                .map {
                    androidx.compose.ui.geometry.Rect(
                        it.positionInRoot,
                        androidx.compose.ui.geometry.Size(it.size.width.toFloat(), it.size.height.toFloat())
                    )
                }.sortedBy { it.top }
            rows.take(2).forEachIndexed { index, row ->
                assertTrue(
                    "Zeile ${index + 1} $row ganz im Verlauf $viewport",
                    row.top >= viewport.top - 1f && row.bottom <= viewport.bottom + 1f
                )
            }
            val map = compose.onNodeWithTag("map").fetchSemanticsNode().boundsInRoot
            val full = windowHeight * .4f
            assertTrue("Karte ${map.height} nicht unter 160 dp", map.height >= 160 * density - 1f)
            assertTrue("Karte ${map.height} höher als 40 %", map.height <= full + 1f)
            if (fontScale <= 1f) assertEquals("Karte behält ihre 40 %", full, map.height, 2f)
            // Nothing is left empty under the whole rows beyond the fade: what the course lacks is scrolled, not padded.
            if (map.height > 160 * density + 1f && map.height < full - 1f) {
                assertTrue(
                    "Platz unter der zweiten Zeile ${viewport.bottom - rows[1].bottom}",
                    viewport.bottom - rows[1].bottom < 2 * density
                )
            }
        } finally {
            scenario.close()
        }
    }

    @Test fun linesAreDrawnInTheirOwnColourOrElseInTheColourOfTheirVehicleType() {
        // RB 26 brings its operator's yellow with black text; tram 18 has no colour in the data and takes the tram colour.
        val coloured = viaHbf.copy(
            legs = viaHbf.legs.map {
                if (it.mode == "RAIL") it.copy(color = 0xffc82e, textColor = 0x000000, service = "REGIONAL") else it
            }
        )
        // A night bus in black, which needs an edge in the dark design only.
        val black = direct.copy(legs = direct.legs.map { it.copy(mode = "BUS", line = "N40", color = 0x000000) })
        answer(listOf(coloured, black))
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            chooseEndpointsAndSwitchToTransit()
            val palette = paletteOf(scenario)
            assertBadge("RB 26", 0xffc82e, 0x000000, edged = !palette.dark, palette)
            assertBadge("18", 0xd4007a, 0xffffff, edged = false, palette)
            assertBadge("N40", 0x000000, 0xffffff, edged = palette.dark, palette)

            // Opened, the rails of the timeline and the rides on the map take the same colours; the walks stay as they were.
            compose.onAllNodesWithTag("connection")[0].performScrollTo().performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("rideRail", useUnmergedTree = true).fetchSemanticsNodes().size == 2 }
            val rails = compose.onAllNodesWithTag("rideRail", useUnmergedTree = true)
            // The band scrolls between the trip's head and "Begleiten"; each rail is captured where it is in view.
            assertTrue("Schiene RB 26", railDrawnIn(atTopOfItsList(rails[0]), 0xffc82e.opaque()))
            assertTrue("Schiene 18", railDrawnIn(atTopOfItsList(rails[1]), 0xd4007a.opaque()))
            assertMapShows(scenario, listOf(ridePoints[1], tramPoints.last()))
            val map = compose.loadedMap(scenario)
            val casing = { colour: androidx.compose.ui.graphics.Color -> colour.toArgb().cssHex() }
            val expected = setOf(
                "#ffc82e" to casing(if (palette.dark) palette.surface else palette.edge),
                "#d4007a" to casing(palette.surface)
            )
            // The map redraws the opened connection a frame after its points are in view; until then it still shows the other one.
            val drawn = AtomicReference<Set<Pair<String, String>>>()
            runCatching {
                compose.waitUntil(10_000) {
                    scenario.onActivity { activity ->
                        val view = findMapView(activity.window.decorView)!!
                        drawn.set(
                            map.queryRenderedFeatures(RectF(0f, 0f, view.width.toFloat(), view.height.toFloat()), ROUTE_LINE)
                                .map { it.getStringProperty("color") to it.getStringProperty("casing") }.toSet()
                        )
                    }
                    drawn.get() == expected
                }
            }
            assertEquals(expected, drawn.get())
        } finally {
            scenario.close()
        }
    }

    private fun Int.opaque() = this or 0xff000000.toInt()

    // Scrolled into view first where it lies in a scrolling list: across the column is low, and a node below its edge has no
    // picture. A fixed node, such as the trip's head upright, is captured where it stands.
    /** The texts below the node tagged [tag], in order: a row of texts has none of its own. */
    private fun textsIn(tag: String) = compose.onAllNodes(
        hasAnyAncestor(hasTestTag(tag)) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Text),
        useUnmergedTree = true
    ).fetchSemanticsNodes().flatMap { node -> node.config[SemanticsProperties.Text].map { it.text } }

    private fun lineNumberIn(tag: String, line: String) = compose.onNode(
        hasTestTag("lineBadge") and hasAnyDescendant(hasText(line)) and hasAnyAncestor(hasTestTag(tag)),
        useUnmergedTree = true
    )

    private fun cornerPixel(node: SemanticsNodeInteraction): Int = compose.inView(node).captureToImage().asAndroidBitmap().getPixel(3, 3)

    /**
     * Scrolled to the top of its list, as far as the list goes: with large type only a row or two of the course stand whole
     * between the trip's head and "Begleiten", and below the last whole row the list shows only the surface.
     */
    private fun atTopOfItsList(node: SemanticsNodeInteraction): SemanticsNodeInteraction =
        compose.scrolledBy(node) { scroller -> node.fetchSemanticsNode().boundsInRoot.top - scroller.boundsInRoot.top }

    /** Waits until the map draws [rings] stops where rides are boarded or left and [transfers] transfer capsules or rings. */
    private fun ComposeTestRule.assertTransferAndStopsDrawn(scenario: ActivityScenario<MainActivity>, rings: Int, transfers: Int) {
        val map = loadedMap(scenario)
        var seen = "nichts"
        val drawn = {
            val counts = AtomicReference<Pair<Int, Int>>()
            scenario.onActivity { activity ->
                val view = findMapView(activity.window.decorView)!!
                val screen = RectF(0f, 0f, view.width.toFloat(), view.height.toFloat())
                // Tiles may cut a feature in pieces; each stop counts once by its number.
                val stops = map.queryRenderedFeatures(screen, "ride-stops").map { it.getNumberProperty("n")?.toInt() }.distinct().size
                val capsules = map.queryRenderedFeatures(
                    screen,
                    "transfer",
                    "transfer-stop"
                ).map { it.getNumberProperty("n")?.toInt() }.distinct().size
                counts.set(stops to capsules)
            }
            counts.get().also { seen = "${it.first} Haltepunkte, ${it.second} Umstiege" }
        }
        try {
            waitUntil(10_000) { drawn() == (rings to transfers) }
        } catch (_: ComposeTimeoutException) { }
        assertEquals("Karte zeigt $seen", rings to transfers, drawn())
    }

    /**
     * Whether the rail of [node] is drawn in [colour] down its middle. Scrolled into view, a long rail may run under the end of the
     * course, which covers the part below its last whole row; so it counts where at least a third of its height shows the colour.
     */
    private fun railDrawnIn(node: SemanticsNodeInteraction, colour: Int): Boolean {
        val image = node.captureToImage().asAndroidBitmap()
        val drawn = (0 until image.height).count { sameColour(image.getPixel(image.width / 2, it), colour) }
        return drawn * 3 >= image.height
    }

    private fun middlePixel(node: SemanticsNodeInteraction): Int {
        val image = node.captureToImage().asAndroidBitmap()
        return image.getPixel(image.width / 2, image.height / 2)
    }

    /** The badge of [line] is filled with [background] (read beside the number, inside an edge) and carries an edge only where expected. */
    private fun assertBadge(line: String, background: Int, content: Int, edged: Boolean, palette: Palette) {
        val badge = compose.onAllNodes(hasTestTag("lineBadge") and hasAnyDescendant(hasText(line)), useUnmergedTree = true)[0]
        // Scrolled into view first: across the column is low, and a badge below its edge has no picture.
        val image = compose.inView(badge).captureToImage().asAndroidBitmap()
        val density = InstrumentationRegistry.getInstrumentation().targetContext.resources.displayMetrics.density
        val inside = (3 * density).toInt()
        val fill = image.getPixel(inside, image.height / 2)
        assertTrue("Liniennummer $line: Fläche ${Integer.toHexString(fill)}", sameColour(fill, background.opaque()))
        val rim = image.getPixel((.5f * density).toInt(), image.height / 2)
        assertTrue(
            "Liniennummer $line: Rand ${Integer.toHexString(rim)}",
            sameColour(rim, if (edged) palette.edge.toArgb() else background.opaque())
        )
        // The number itself is drawn in its text colour: some pixel of the badge has it.
        val pixels = IntArray(image.width * image.height).also { image.getPixels(it, 0, image.width, 0, 0, image.width, image.height) }
        assertTrue("Liniennummer $line: Schrift", pixels.any { sameColour(it, content.opaque()) })
    }

    @Test fun noConnectionIsShownAsSuchWithoutAnOldResult() {
        answer(emptyList())
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription("Karte bereit").fetchSemanticsNodes().isNotEmpty() }
            for ((field, query) in listOf("destinationField" to "Köln Zoo", "startField" to "Bonn UN Campus")) {
                compose.searchAndPick(field, query)
                if (field == "destinationField") compose.onNodeWithTag("modeTransit").performClick()
            }
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("routeError").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("routeError").assertTextContains("Keine ÖPNV-Verbindung", substring = true)
            compose.onNodeWithTag("connection").assertDoesNotExist()
        } finally {
            scenario.close()
        }
    }

    @Test fun plannedTimeLeavesTheDialogReachableUntilTheTimeIsTapped() {
        answer(listOf(viaHbf, direct), arriving = listOf(early))
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            chooseEndpointsAndSwitchToTransit()
            compose.transitTimeInView().performClick()
            compose.chooseInTimeDialog("timeDepart")
            assertTimeChoicesReachable()
            compose.chooseInTimeDialog("timeArrive")
            compose.chooseInTimeDialog("dayTomorrow")
            compose.confirmTime()
            awaitTime("Ankunft bis Do 19.11. 07:55")

            compose.transitTimeInView().performClick()
            compose.onNodeWithTag("timeArrive").assertIsSelected()
            assertTimeChoicesReachable()
            val fields = compose.onAllNodes(hasSetTextAction() and hasAnyAncestor(hasTestTag("timeInput")))
            val anyFocused = { inOneTurn { fields.fetchSemanticsNodes().any { it.config[SemanticsProperties.Focused] } } }
            val hour = fields[0].performScrollTo().assertIsDisplayed()
            compose.tapWhereItStands(hour, "hour", anyFocused)
            compose.waitForIdle()
            hour.assertIsFocused()
            // The other way round the taps still switch: to the minutes and back.
            compose.tapWhereItStands(compose.onNodeWithContentDescription("Select minutes"), "minutes") {
                inOneTurn { fields[1].fetchSemanticsNode().config[SemanticsProperties.Focused] }
            }
            compose.tapWhereItStands(compose.onNodeWithContentDescription("Select hour"), "hour chip") {
                inOneTurn { fields[0].fetchSemanticsNode().config[SemanticsProperties.Focused] }
            }
        } finally {
            scenario.close()
        }
    }

    // A touch sent to the dialog's root can reach a button even behind the keyboard.
    private fun assertTimeChoicesReachable() {
        compose.onAllNodes(hasSetTextAction() and hasAnyAncestor(hasTestTag("timeInput"))).assertAll(!isFocused())
        for (tag in listOf("timeNow", "timeDepart", "timeArrive", "dayTomorrow", "confirmTime")) {
            val choice = compose.onNodeWithTag(tag)
            if (tag != "confirmTime") choice.performScrollTo()
            val node = inOneTurn { choice.assertIsDisplayed().fetchSemanticsNode() }
            val view = (node.root as ViewRootForTest).view
            compose.runOnIdle {
                val frame = android.graphics.Rect().also(view::getWindowVisibleDisplayFrame)
                val origin = IntArray(2).also(view::getLocationOnScreen)
                val bounds = node.boundsInRoot.translate(origin[0].toFloat(), origin[1].toFloat())
                assertTrue("$tag at $bounds outside $frame", bounds.top >= frame.top && bounds.bottom <= frame.bottom)
                assertEquals(false, ViewCompat.getRootWindowInsets(view)?.isVisible(WindowInsetsCompat.Type.ime()))
            }
        }
    }

    @Test fun plannedLatestArrivalAndDepartureReachTheServiceAndTheResults() {
        answer(listOf(viaHbf, direct), arriving = listOf(early))
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            chooseEndpointsAndSwitchToTransit()
            compose.onAllNodesWithTag("connection").assertCountEquals(2)

            chooseTime("timeArrive", "dayTomorrow")
            compose.onNodeWithTag("timeDialog").assertDoesNotExist()
            compose.waitUntil(5_000) { compose.onAllNodesWithText("06:50 – 07:40", substring = true).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("transitTime").assert(hasContentDescription("Ankunft bis Do 19.11. 07:55", substring = true))
                .assertTextContains("An morgen 07:55", substring = true)
            assertEquals(LocalDateTime.of(2026, 11, 19, 7, 55).atZone(PlanningZone), requests.last())
            assertEquals(true, arriveBys.last())
            // Only the answer for the new time is shown; start and destination stay.
            compose.onAllNodesWithTag("connection").assertCountEquals(1)
            compose.onNodeWithTag("connection").assertTextContains("RB 48", substring = true)
            compose.onNodeWithTag("routeFrom", useUnmergedTree = true).assertTextContains("Bonn UN Campus", substring = true)
            compose.onNodeWithTag("routeTitle", useUnmergedTree = true).assertTextContains("Köln Zoo/Flora")

            // The dialog opens on the chosen day; a planned departure today replaces the arrival choice.
            chooseTime("timeDepart", "dayToday")
            awaitTime("Abfahrt Mi 18.11. 07:55")
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("connection").fetchSemanticsNodes().size == 2 }
            // Today the button names only the time.
            compose.onNodeWithTag("transitTime").assert(hasContentDescription("Abfahrt Mi 18.11. 07:55", substring = true))
                .assertTextContains("Ab 07:55", substring = true)
            assertEquals(LocalDateTime.of(2026, 11, 18, 7, 55).atZone(PlanningZone), requests.last())
            assertEquals(false, arriveBys.last())
            compose.onAllNodesWithTag("connection")[0].assertTextContains("08:02 – 09:05", substring = true)

            // Back to "Abfahrt jetzt": planned from the current time again.
            chooseTime("timeNow", null)
            awaitTime("Abfahrt jetzt")
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("connection").fetchSemanticsNodes().size == 2 }
            compose.onNodeWithTag(
                "transitTime"
            ).assert(hasContentDescription("Abfahrt jetzt", substring = true)).assertTextContains("Ab jetzt", substring = true)
            assertEquals(listOf(false, true, false, false), arriveBys)
        } finally {
            scenario.close()
        }
    }

    /** Switching to the dark design recreates the activity; the open dialog keeps what was chosen in it. */
    @Test fun theOpenTimeDialogKeepsItsChoiceWhenTheScreenIsRecreated() {
        answer(listOf(viaHbf, direct), arriving = listOf(early))
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            chooseEndpointsAndSwitchToTransit()
            val before = requests.size
            compose.transitTimeInView().performClick()
            compose.chooseInTimeDialog("timeArrive")
            compose.chooseInTimeDialog("dayTomorrow")
            val hour = compose.onAllNodes(hasSetTextAction() and hasAnyAncestor(hasTestTag("timeInput")))[0]
            hour.performScrollTo().assertIsDisplayed().performClick().performTextReplacement("09")

            scenario.recreate()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("timeDialog").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("timeArrive").assertIsSelected()
            compose.onNodeWithTag("timeNow").assertIsNotSelected()
            compose.onNodeWithTag("pickDate").assertTextContains("19.11.2026", substring = true)
            assertEquals(before, requests.size)

            compose.confirmTime()
            compose.onNodeWithTag("timeDialog").assertDoesNotExist()
            compose.waitUntil(5_000) { requests.size == before + 1 }
            assertEquals(LocalDateTime.of(2026, 11, 19, 9, 55).atZone(PlanningZone), requests.last())
            assertEquals(true, arriveBys.last())
            compose.onNodeWithTag("transitTime").assert(hasContentDescription("Ankunft bis Do 19.11. 09:55", substring = true))
        } finally {
            scenario.close()
        }
    }

    @Test fun nonexistentAndRepeatedLocalTimesAreExplainedAndNotRequested() {
        now = LocalDateTime.of(2027, 3, 27, 2, 30).atZone(PlanningZone)
        answer(listOf(direct))
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            chooseEndpointsAndSwitchToTransit()
            val before = requests.size
            // Saturday 02:30 is fine, but on Sunday the clocks jump from 02:00 to 03:00.
            chooseTime("timeDepart", "dayTomorrow")
            compose.onNodeWithTag("timeError").assertTextContains("Sommerzeit nicht", substring = true)
            compose.onNodeWithTag("timeDialog").assertExists()
            assertEquals(before, requests.size)
            compose.chooseInTimeDialog("dayToday")
            compose.onNodeWithTag("timeError").assertDoesNotExist()
            compose.confirmTime()
            compose.onNodeWithTag("timeDialog").assertDoesNotExist()
            compose.waitUntil(5_000) { requests.size == before + 1 }
            assertEquals(LocalDateTime.of(2027, 3, 27, 2, 30).atZone(PlanningZone), requests.last())
            compose.onNodeWithTag("transitTime").assert(hasContentDescription("Abfahrt Sa 27.03. 02:30", substring = true))

            // In autumn 02:30 happens twice; the app does not guess which one is meant.
            now = LocalDateTime.of(2026, 10, 24, 2, 30).atZone(PlanningZone)
            chooseTime("timeArrive", "dayToday")
            compose.waitUntil(5_000) { requests.size == before + 2 }
            chooseTime("timeArrive", "dayTomorrow")
            compose.onNodeWithTag("timeError").assertTextContains("Winterzeit zweimal", substring = true)
            assertEquals(before + 2, requests.size)
            compose.onNodeWithText("Abbrechen").performClick()
            compose.onNodeWithTag("timeDialog").assertDoesNotExist()
            compose.onNodeWithTag("transitTime").assert(hasContentDescription("Ankunft bis Sa 24.10. 02:30", substring = true))
        } finally {
            scenario.close()
        }
    }

    @Test fun lateAnswerForThePreviousTimeDoesNotReplaceTheNewResults() {
        answer(listOf(viaHbf, direct), arriving = listOf(early), slowDeparture = true)
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            chooseEndpointsAndSwitchToTransit(waitForConnections = false)
            compose.onNodeWithTag("routeLoading").assertExists()
            chooseTime("timeArrive", "dayTomorrow")
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("connection").fetchSemanticsNodes().isNotEmpty() }
            // Wait until the slow "Abfahrt jetzt" answer has really come back, then check it was dropped.
            compose.waitUntil(10_000) { slowAnswered.get() }
            compose.waitForIdle()
            compose.onAllNodesWithTag("connection").assertCountEquals(1)
            compose.onNodeWithTag("connection").assertTextContains("06:50 – 07:40", substring = true)
            compose.onNodeWithTag("transitTime").assert(hasContentDescription("Ankunft bis Do 19.11. 07:55", substring = true))
        } finally {
            scenario.close()
        }
    }

    @Test fun earlierAndLaterAddConnectionsAroundTheShownOnes() {
        val before =
            TransitConnection(
                at(7, 30),
                at(8, 20),
                listOf(leg("TRAM", null, null, at(7, 30), at(8, 20), listOf(bonn.point, zoo.point), line = "16"))
            )
        val after =
            TransitConnection(
                at(9, 10),
                at(10, 0),
                listOf(leg("TRAM", null, null, at(9, 10), at(10, 0), listOf(bonn.point, zoo.point), line = "7"))
            )
        answer(listOf(viaHbf, direct, unnamed)) { arriveBy -> listOf(if (arriveBy) before else after) }
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            chooseEndpointsAndSwitchToTransit()
            val cards = compose.onAllNodesWithTag("connection")
            cards.assertCountEquals(3)

            // "Später" leaves a minute after the last shown departure (08:30) and adds the 09:10 at the end.
            compose.onNodeWithTag("laterConnections").performScrollTo().assertTextContains("Später").performClick()
            compose.waitUntil(5_000) { cards.fetchSemanticsNodes().size == 4 }
            assertEquals(day.withHour(8).withMinute(31), requests[1])
            assertEquals(false, arriveBys[1])
            cards[3].assertTextContains("09:10 – 10:00", substring = true).assertTextContains("7", substring = true)
            // Quicker than the marked one, the new row leaves the mark and the field where they were.
            assertMarked("08:30 – 09:30", "1:00\u00A0h")

            // "Früher" arrives by a minute before the first shown arrival (09:05) and adds the 07:30 at the top.
            compose.onNodeWithTag("earlierConnections").performScrollTo().assertTextContains("Früher").performClick()
            compose.waitUntil(5_000) { cards.fetchSemanticsNodes().size == 5 }
            assertEquals(day.withHour(9).withMinute(4), requests[2])
            assertEquals(true, arriveBys[2])
            cards[0].assertTextContains("07:30 – 08:20", substring = true)
            cards[1].assertTextContains("08:02 – 09:05", substring = true)
            assertMarked("08:30 – 09:30", "1:00\u00A0h")
            // A row that moved down the list opens its own trip.
            cards[2].assertTextContains("08:20 – 09:21", substring = true).performScrollTo().performClick()
            compose.onNodeWithTag("tripTimes", useUnmergedTree = true).assertTextEquals("08:20 – 09:21")
            compose.onNodeWithTag("closeConnection").performClick()

            // Nothing new: said at the button, the list stays.
            compose.onNodeWithTag("laterConnections").performScrollTo().performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("pageNotice").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("pageNotice").assertTextEquals("Keine späteren Verbindungen gefunden.")
            cards.assertCountEquals(5)

            // A recreated screen keeps the longer list.
            scenario.recreate()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("connection").fetchSemanticsNodes().size == 5 }
            compose.onAllNodesWithTag("connection")[0].assertTextContains("07:30 – 08:20", substring = true)

            // A new time starts a new list.
            chooseTime("timeDepart", "dayToday")
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("connection").fetchSemanticsNodes().size == 1 }
            compose.onNodeWithTag("connection").assertTextContains("09:10 – 10:00", substring = true)
            compose.onNodeWithTag("pageNotice").assertDoesNotExist()
            assertMarked("09:10 – 10:00", "50\u00A0Min.")
        } finally {
            scenario.close()
        }
    }

    /** Exactly one row is marked, the one with [times], and the transit field shows its duration as [field]. */
    private fun assertMarked(times: String, field: String) {
        compose.onAllNodesWithTag("markedConnection").assertCountEquals(1)
        compose.onNode(hasTestTag("connection") and hasAnyAncestor(hasTestTag("markedConnection")))
            .assertTextContains(times, substring = true)
            .assertTextContains("Auf der Karte")
        compose.onNodeWithTag("mapConnection").assertIsDisplayed().assertTextContains(times, substring = true)
        compose.onNodeWithTag("modeTransit").assertTextContains(field, substring = true)
    }

    /** Waits until exactly the opened connection's course is drawn: every given point visible, lines present or absent. */
    private fun assertMapShows(scenario: ActivityScenario<MainActivity>, points: List<MapPoint>) {
        val map = AtomicReference<MapLibreMap>()
        scenario.onActivity { activity -> findMapView(activity.window.decorView)!!.getMapAsync { map.set(it) } }
        compose.waitUntil(5_000) { map.get() != null }
        compose.waitUntil(10_000) {
            val shown = AtomicBoolean(false)
            scenario.onActivity { activity ->
                val view = findMapView(activity.window.decorView)!!
                val screen = RectF(0f, 0f, view.width.toFloat(), view.height.toFloat())
                val drawn = map.get().queryRenderedFeatures(screen, ROUTE_LINE, WALK_ROUTE)
                val bounds = map.get().projection.visibleRegion.latLngBounds
                shown.set(
                    if (points.isEmpty()) {
                        drawn.isEmpty()
                    } else {
                        drawn.isNotEmpty() && points.all { bounds.contains(LatLng(it.latitude, it.longitude)) }
                    }
                )
            }
            shown.get()
        }
    }
}

/** The cycled stretch of the Bike & Ride trip: numbers kept with their units. */
private const val CYCLED_TO_THE_STOP = "Rad 8${NBSP}Min. ·${NBSP}3,2${NBSP}km zu Bonn UN Campus ·${NBSP}Gleis 1"

/** The radius of the own position's halo on the map. */
private const val HALO_DP = 20f

/**
 * The plain map with the base map's layers of place names, empty, so the inset can be seen to hide them: on the plain map alone
 * they do not exist.
 */
private val PLACE_NAMES_MAP_STYLE = PLAIN_MAP_STYLE.removeSuffix("]}").replace(
    "\"sources\":{}",
    "\"sources\":{\"world\":{\"type\":\"geojson\",\"data\":{\"type\":\"FeatureCollection\",\"features\":[]}}}"
) + de.quervia.app.map.PLACE_NAME_LAYERS.joinToString("") { ",{\"id\":\"$it\",\"type\":\"symbol\",\"source\":\"world\"}" } + "]}"
