package de.quervia.app

import android.graphics.PointF
import android.graphics.RectF
import android.os.ParcelFileDescriptor
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.LocationAccess
import de.quervia.app.data.LocationOutcome
import de.quervia.app.data.LocationSource
import de.quervia.app.data.MapPoint
import de.quervia.app.data.Place
import de.quervia.app.data.PlanningService
import de.quervia.app.map.STOPS_SOURCE
import de.quervia.app.map.WALK_METERS
import de.quervia.app.map.worldStyle
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.TransitLeg
import de.quervia.app.transit.TransitStop
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Point

/** The own position as a dot with its accuracy while the app is in front, and the button that centers the map on it. */
@RunWith(AndroidJUnit4::class)
class OwnPositionFlowTest {
    @get:Rule val compose = createEmptyComposeRule()

    @get:Rule val layout = LayoutGuard()

    private val application = ApplicationProvider.getApplicationContext<QuerviaApplication>()
    private val neumarkt = MapPoint(50.9359, 6.9476)
    private val fixes = Channel<LocationOutcome>(Channel.UNLIMITED)
    private val listening = AtomicInteger()

    @Before fun setUp() {
        // Saved destinations add the row at the thumb to the start screen, which makes the map shorter; a route planned
        // by an earlier test must not move the start map's edge.
        application.clearSavedDestinations()
        application.testService = searchAndCycle(emptyList())
    }

    @After fun reset() {
        application.testService = null
        application.testLocation = null
        application.testPermissionDialog = null
    }

    /** Answers [fix] when asked once, then passes on what the test sends through [fixes]. */
    private fun granted(access: LocationAccess, fix: LocationOutcome = LocationOutcome.NoFix) = object : LocationSource {
        override fun access() = access
        override suspend fun currentFix() = fix
        override fun fixes(): Flow<LocationOutcome> = this@OwnPositionFlowTest.fixes.receiveAsFlow().also { listening.incrementAndGet() }
    }

    private fun map(scenario: ActivityScenario<MainActivity>): MapLibreMap {
        compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription("Karte bereit").fetchSemanticsNodes().isNotEmpty() }
        val map = AtomicReference<MapLibreMap>()
        scenario.onActivity { activity -> findMapView(activity.window.decorView)!!.getMapAsync { map.set(it) } }
        compose.waitUntil(5_000) { map.get() != null }
        return map.get()
    }

    private fun drawn(scenario: ActivityScenario<MainActivity>, map: MapLibreMap, layer: String): Boolean {
        var found = false
        scenario.onActivity { activity ->
            val view = findMapView(activity.window.decorView)!!
            found = map.queryRenderedFeatures(RectF(0f, 0f, view.width.toFloat(), view.height.toFloat()), layer).isNotEmpty()
        }
        return found
    }

    @Test fun aPreciseFixIsADotWithItsAccuracyAndTheButtonCentersOnIt() {
        application.testLocation = granted(LocationAccess.PRECISE)
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            val map = map(scenario)
            compose.waitUntil(5_000) { listening.get() > 0 }
            fixes.trySend(LocationOutcome.Fix(neumarkt, 25f, false))
            compose.waitUntil(5_000) { drawn(scenario, map, "rider") }
            // Moved away first, so the button has something to do.
            compose.runOnIdle {
                map.moveCamera(
                    org.maplibre.android.camera.CameraUpdateFactory.newLatLngZoom(org.maplibre.android.geometry.LatLng(50.73, 7.1), 12.0)
                )
            }
            compose.onNodeWithTag("centerOnPosition").performClick()
            compose.waitUntil(10_000) { drawn(scenario, map, "rider") && drawn(scenario, map, "accuracy") }
            assertWalkOnFreeMap(scenario, map, neumarkt)
        } finally {
            scenario.close()
        }
    }

    private val roughAsked = AtomicInteger()

    private fun roughly(place: MapPoint?, answer: kotlinx.coroutines.CompletableDeferred<Unit>? = null) = object : PlanningService {
        override val mapStyle = PLAIN_MAP_STYLE
        override suspend fun search(query: String) = emptyList<Place>()
        override suspend fun bicycleRoute(start: MapPoint, destination: MapPoint) = BicycleRoute(listOf(start, destination), 1_000.0, 300.0)
        override suspend fun roughLocation(): MapPoint? {
            roughAsked.incrementAndGet()
            answer?.await()
            return place
        }
    }

    /** Turns the phone to the other side, as a hand would; the activity comes back with a new map. */
    private fun turn(scenario: ActivityScenario<MainActivity>) {
        fun across(): Boolean {
            val size = AtomicReference<IntArray>()
            scenario.onActivity { size.set(intArrayOf(it.window.decorView.width, it.window.decorView.height)) }
            return size.get()[0] > size.get()[1]
        }
        val wasAcross = across()
        scenario.onActivity {
            it.requestedOrientation = if (wasAcross) {
                android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            } else {
                android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            }
        }
        compose.waitUntil(10_000) { runCatching { across() != wasAcross }.getOrDefault(false) }
        compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription("Karte bereit").fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
    }

    private fun cameraAt(scenario: ActivityScenario<MainActivity>, map: MapLibreMap, point: MapPoint, zoom: Double) =
        camera(scenario, map).let {
            it.target!!.distanceTo(
                org.maplibre.android.geometry.LatLng(point.latitude, point.longitude)
            ) < 20 &&
                Math.abs(it.zoom - zoom) < .01
        }

    // The map opens where the user is, without a dialog; public places only, no personal position.
    @Test fun withoutAGrantTheMapOpensOnTheCityOfTheConnection() {
        val bonn = MapPoint(50.7339, 7.0997)
        application.testService = roughly(bonn)
        application.testLocation = NoLocation
        val asked = AtomicInteger()
        application.testPermissionDialog = { asked.incrementAndGet() }
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            val map = map(scenario)
            compose.waitUntil(10_000) { cameraAt(scenario, map, bonn, 11.0) }
            assertEquals(0, asked.get())
            // DB-IP is named on the map while its city is shown (CC BY 4.0).
            compose.onNodeWithTag("roughStartMapAttribution").assertIsDisplayed()
            assertTrue(!drawn(scenario, map, "rider") && !drawn(scenario, map, "accuracy"))
            // A rotation keeps the map where it is and does not ask again.
            compose.runOnIdle {
                map.moveCamera(
                    org.maplibre.android.camera.CameraUpdateFactory.newLatLngZoom(org.maplibre.android.geometry.LatLng(50.94, 6.96), 12.0)
                )
            }
            scenario.recreate()
            val restored = compose.loadedMap(scenario)
            compose.waitForStillCamera(scenario, restored)
            assertTrue(cameraAt(scenario, restored, MapPoint(50.94, 6.96), 12.0))
        } finally {
            scenario.close()
        }
    }

    @Test fun withAGrantTheLastKnownPositionComesFirstAndTheFirstFixReplacesIt() {
        val dom = MapPoint(50.9413, 6.9583)
        application.testService = roughly(MapPoint(50.7339, 7.0997))
        application.testLocation = object : LocationSource {
            override fun access() = LocationAccess.PRECISE
            override suspend fun currentFix() = LocationOutcome.NoFix
            override fun lastPosition(maxAgeMs: Long) = dom
            override fun fixes(): Flow<LocationOutcome> =
                this@OwnPositionFlowTest.fixes.receiveAsFlow().also { listening.incrementAndGet() }
        }
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            val map = map(scenario)
            assertWalkOnFreeMap(scenario, map, dom)
            compose.waitUntil(5_000) { listening.get() > 0 }
            fixes.trySend(LocationOutcome.Fix(neumarkt, 25f, false))
            compose.waitUntil(10_000) { drawn(scenario, map, "rider") }
            assertWalkOnFreeMap(scenario, map, neumarkt)
            // Turned while nobody moved the map: five minutes on foot fit the map's new shape as well.
            turn(scenario)
            val turned = compose.loadedMap(scenario)
            assertWalkOnFreeMap(scenario, turned, neumarkt)
        } finally {
            scenario.closeUpright()
        }
    }

    @Test fun aMapTheUserAlreadyMovedStaysWhenTheCityComesLate() {
        val answer = kotlinx.coroutines.CompletableDeferred<Unit>()
        application.testService = roughly(MapPoint(50.7339, 7.0997), answer)
        application.testLocation = NoLocation
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            val map = map(scenario)
            // The city is still being looked up when the finger moves the map.
            compose.waitUntil(5_000) { roughAsked.get() == 1 }
            compose.onNodeWithTag("map").performTouchInput { swipeLeft(startX = centerX + width / 4, endX = centerX - width / 4) }
            // The swipe lets the map fling on, which a stalled frame can make look as if it had stopped.
            compose.waitForStillCamera(scenario, map, stillMillis = 2_000)
            val moved = camera(scenario, map)
            // The answer would be handed to the screen on the main thread right after it came; the finger has dropped it.
            answer.complete(Unit)
            compose.waitForIdle()
            compose.waitForStillCamera(scenario, map)
            compose.onNodeWithTag("roughStartMapAttribution").assertDoesNotExist()
            assertEquals(moved.target, camera(scenario, map).target)
            assertEquals(moved.zoom, camera(scenario, map).zoom, .001)
        } finally {
            scenario.close()
        }
    }

    @Test fun anApproximateFixIsOnlyAnArea() {
        application.testLocation = granted(LocationAccess.APPROXIMATE)
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            val map = map(scenario)
            compose.waitUntil(5_000) { listening.get() > 0 }
            fixes.trySend(LocationOutcome.Fix(neumarkt, 1_500f, true))
            compose.waitUntil(10_000) { drawn(scenario, map, "accuracy") }
            assertTrue(!drawn(scenario, map, "rider"))
        } finally {
            scenario.close()
        }
    }

    @Test fun withoutAGrantNothingIsTrackedAndTheButtonAsksFirst() {
        application.testLocation = NoLocation
        val asked = AtomicInteger()
        application.testPermissionDialog = { asked.incrementAndGet() }
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            val map = map(scenario)
            assertEquals(0, asked.get())
            compose.onNodeWithTag("centerOnPosition").performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("locationNotice").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("locationNotice").assertTextContains("Standort nicht freigegeben", substring = true)
            assertEquals(1, asked.get())
            assertTrue(!drawn(scenario, map, "rider") && !drawn(scenario, map, "accuracy"))
        } finally {
            scenario.close()
        }
    }

    @Test fun theOwnPositionAsStartStaysApartFromTheDestination() {
        // Public square, no personal position.
        val rudolfplatz = Place("Rudolfplatz", "Innenstadt, Köln", "Platz", MapPoint(50.9364, 6.9397))
        application.testService = searchAndCycle(listOf(rudolfplatz))
        val fix = LocationOutcome.Fix(neumarkt, 8f, false)
        application.testLocation = granted(LocationAccess.PRECISE, fix)
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            val map = map(scenario)
            compose.waitUntil(5_000) { listening.get() > 0 }
            fixes.trySend(fix)
            compose.searchAndPick("destinationField", "Rudolfplatz")
            // With location granted the route starts at the own position by itself.
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("routeDuration").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("routeFrom", useUnmergedTree = true).assertTextContains("Mein Standort", substring = true)
            // The own position covers the start; the destination stays a separate, filled dot without the position's halo.
            compose.assertEndpointsLikeTheFields(scenario, map, neumarkt, rudolfplatz.point, checkStartMiddle = false)
            compose.waitUntil(5_000) { drawnAt(scenario, map, neumarkt, "rider-halo") }
            assertTrue(!drawnAt(scenario, map, rudolfplatz.point, "rider-halo", "rider"))
        } finally {
            scenario.close()
        }
    }

    @Test fun aDesignChangeKeepsTheFramedRouteInsteadOfJumpingToThePosition() {
        // Public places, no personal position.
        val bonn = Place("Bonn Hauptbahnhof", "Bonn", "Bahnhof", MapPoint(50.7320, 7.0972))
        application.testService = searchAndCycle(listOf(bonn), 31_000.0, 6_900.0)
        val fix = LocationOutcome.Fix(neumarkt, 8f, false)
        application.testLocation = granted(LocationAccess.PRECISE, fix)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        fun shell(command: String): String =
            ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command))
                .bufferedReader().use { it.readText() }
        // "Night mode: no|yes|auto|custom", restored afterwards whatever the test did in between.
        val designBefore = shell("cmd uimode night").substringAfter(":").trim()
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            val map = map(scenario)
            compose.waitUntil(5_000) { listening.get() > 0 }
            fixes.trySend(fix)
            // First centered on the own position, then a route far from it: the map frames the route.
            compose.waitUntil(5_000) { drawn(scenario, map, "rider") }
            compose.onNodeWithTag("centerOnPosition").performClick()
            assertWalkOnFreeMap(scenario, map, neumarkt)
            compose.searchAndPick("destinationField", "Bonn Hauptbahnhof")
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("routeDuration").fetchSemanticsNodes().isNotEmpty() }
            compose.assertEndpointsLikeTheFields(scenario, map, neumarkt, bonn.point, checkStartMiddle = false)
            compose.waitForStillCamera(scenario, map)
            compose.assertEndpointsClearOfTheControls(scenario, map, listOf(neumarkt, bonn.point), own = fix)
            val framed = camera(scenario, map)
            val shown = onScreen(scenario, map, neumarkt, bonn.point)
            val duration = compose.onNodeWithTag("routeDuration").fetchSemanticsNode().config[SemanticsProperties.Text].joinToString()
            // Both directions: into the other design and back.
            for (round in 1..2) {
                val dark = paletteOf(scenario).dark
                shell("cmd uimode night ${if (dark) "no" else "yes"}")
                // The activity is recreated with the other design and a new map.
                compose.waitUntil(10_000) { runCatching { paletteOf(scenario).dark != dark }.getOrDefault(false) }
                // The new activity draws its map only once it is in front; a snapshot before that never comes.
                compose.waitUntil(15_000) { scenario.state == Lifecycle.State.RESUMED }
                val restored = compose.loadedMap(scenario)
                compose.assertEndpointsLikeTheFields(scenario, restored, neumarkt, bonn.point, checkStartMiddle = false)
                compose.waitForStillCamera(scenario, restored)
                val now = camera(scenario, restored)
                assertEquals("Zoom nach Designwechsel $round", framed.zoom, now.zoom, .001)
                // The same section on screen: start and destination where they were, not shifted by the framing's padding.
                onScreen(scenario, restored, neumarkt, bonn.point).zip(shown).forEach { (after, before) ->
                    assertEquals("x nach Designwechsel $round", before.x, after.x, 3f)
                    assertEquals("y nach Designwechsel $round", before.y, after.y, 3f)
                }
                compose.assertEndpointsClearOfTheControls(scenario, restored, listOf(neumarkt, bonn.point), own = fix)
                compose.onNodeWithTag("routeFrom", useUnmergedTree = true).assertTextContains("Mein Standort", substring = true)
                compose.onNodeWithTag("routeTitle", useUnmergedTree = true).assertTextContains("Bonn Hauptbahnhof", substring = true)
                compose.onNodeWithTag("routeDuration").assertTextEquals(duration)
            }
        } finally {
            scenario.close()
            shell("cmd uimode night $designBefore")
        }
    }

    /**
     * The own position as the start, with its halo and the circle of its accuracy, lies whole on free map, in the strip above the
     * connections, in the chosen trip and on the large map of the bicycle, upright and across.
     */
    @Test fun theOwnPositionAsStartLiesWholeOnTheMapWithItsHaloAndItsAccuracy() {
        // Public places, no personal position.
        val bonn = Place("Bonn Hauptbahnhof", "Bonn", "Bahnhof", MapPoint(50.7320, 7.0972))
        val zone = java.time.ZoneId.of("Europe/Berlin")
        val fix = LocationOutcome.Fix(neumarkt, 10f, false)
        application.testClock = { java.time.LocalDateTime.of(2026, 11, 18, 8, 0).atZone(zone) }
        application.testService = searchCycleAndRide(listOf(bonn), listOf(walkAndRideTo(bonn.point, zone)))
        application.testLocation = granted(LocationAccess.PRECISE, fix)
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            var map = map(scenario)
            compose.waitUntil(5_000) { listening.get() > 0 }
            fixes.trySend(fix)
            compose.waitUntil(5_000) { drawn(scenario, map, "rider") }
            compose.searchAndPick("destinationField", "Bonn Hauptbahnhof")
            compose.waitUntil(
                5_000
            ) { compose.onAllNodesWithTag("modeTransitDuration", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("routeFrom", useUnmergedTree = true).assertTextContains("Mein Standort", substring = true)
            for (across in listOf(false, true)) {
                if (across) {
                    turn(scenario)
                    map = compose.loadedMap(scenario)
                }
                // The strip above the connections, the chosen trip, and the large map of the bicycle.
                compose.onNodeWithTag("modeTransit").performClick()
                compose.waitUntil(5_000) { compose.onAllNodesWithTag("connection").fetchSemanticsNodes().isNotEmpty() }
                compose.waitUntil(5_000) { drawnAt(scenario, map, neumarkt, "rider-halo") }
                compose.assertEndpointsClearOfTheControls(scenario, map, listOf(neumarkt, bonn.point), own = fix)
                compose.onAllNodesWithTag("connection")[0].performScrollTo().performClick()
                compose.onNodeWithTag("tripView").assertIsDisplayed()
                compose.assertEndpointsClearOfTheControls(scenario, map, listOf(neumarkt, bonn.point), own = fix)
                compose.onNodeWithTag("closeConnection").performClick()
                compose.onNodeWithTag("modeBicycle").performClick()
                compose.waitUntil(5_000) { compose.onAllNodesWithTag("routeDuration").fetchSemanticsNodes().isNotEmpty() }
                compose.assertEndpointsClearOfTheControls(scenario, map, listOf(neumarkt, bonn.point), own = fix)
            }
        } finally {
            application.testClock = null
            scenario.closeUpright()
        }
    }

    /** Like [searchAndCycle] with a 31 km ride to Bonn, and every transit search finds [rides]. */
    private fun searchCycleAndRide(hits: List<Place>, rides: List<TransitConnection>) = object : PlanningService {
        override val mapStyle = PLAIN_MAP_STYLE
        override suspend fun search(query: String) = hits
        override suspend fun bicycleRoute(start: MapPoint, destination: MapPoint) =
            BicycleRoute(listOf(start, destination), 31_000.0, 6_900.0)
        override suspend fun transitConnections(start: MapPoint, destination: MapPoint, time: java.time.ZonedDateTime, arriveBy: Boolean) =
            rides
    }

    /** On 18 November 2026 from the Neumarkt on foot to Köln Hbf, then by RE 5 to [bonn]. */
    private fun walkAndRideTo(bonn: MapPoint, zone: java.time.ZoneId): TransitConnection {
        fun at(hour: Int, minute: Int) = java.time.LocalDateTime.of(2026, 11, 18, hour, minute).atZone(zone).toInstant()
        val hbf = MapPoint(50.9430, 6.9585)
        return TransitConnection(
            at(8, 10),
            at(8, 48),
            listOf(
                TransitLeg(
                    "WALK", null, null, null, null, null,
                    TransitStop("Köln Hbf", null),
                    at(8, 10), at(8, 20), 1_200.0, listOf(neumarkt, hbf)
                ),
                TransitLeg(
                    "RAIL", "RE5", null, null, "Koblenz Hbf", TransitStop("Köln Hbf", null), TransitStop("Bonn Hbf", null),
                    at(8, 20), at(8, 48), 30_000.0, listOf(hbf, MapPoint(50.8300, 7.0400), bonn)
                )
            )
        )
    }

    /** On a short way the circle of a rough fix reaches further than the room at the side of the route; it is framed whole too. */
    @Test fun onAShortWayTheCircleOfARoughFixIsFramedWhole() {
        // Public square, no personal position: about 600 m west of the own position.
        val rudolfplatz = Place("Rudolfplatz", "Innenstadt, Köln", "Platz", MapPoint(50.9364, 6.9397))
        application.testService = searchAndCycle(listOf(rudolfplatz), 600.0, 150.0)
        val fix = LocationOutcome.Fix(neumarkt, 60f, false)
        application.testLocation = granted(LocationAccess.PRECISE, fix)
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            val map = map(scenario)
            compose.waitUntil(5_000) { listening.get() > 0 }
            fixes.trySend(fix)
            compose.searchAndPick("destinationField", "Rudolfplatz")
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("routeDuration").fetchSemanticsNodes().isNotEmpty() }
            compose.assertStartSaidWhole("von Mein Standort · Radius 60\u00A0m")
            compose.waitUntil(5_000) { drawnAt(scenario, map, neumarkt, "accuracy") }
            compose.assertEndpointsClearOfTheControls(scenario, map, listOf(neumarkt, rudolfplatz.point), own = fix)
        } finally {
            scenario.close()
        }
    }

    // The start map shows the stops within five minutes on foot of the own position as H with their name; the stops beyond are
    // dots. Once a destination is chosen every stop is a dot.
    @Test fun theStartMapHighlightsTheStopsInWalkingDistanceUntilADestinationIsChosen() {
        // Made-up stops around the public square, no personal position. The far one lies beyond walking distance (about 500 m) but still
        // on screen at zoom 14 to 15, with room to spare above the bottom edge.
        val near = MapPoint(neumarkt.latitude + .0018, neumarkt.longitude)
        // A second mast of the same stop across the street: the stop is still named once.
        val nearMast = MapPoint(near.latitude + .0003, near.longitude + .0003)
        val far = MapPoint(neumarkt.latitude - .0045, neumarkt.longitude)
        val rudolfplatz = Place("Rudolfplatz", "Innenstadt, Köln", "Platz", MapPoint(50.9364, 6.9397))
        application.testService = object : PlanningService {
            override val mapStyle = stopStyle(
                "Nahe Haltestelle" to near,
                "Nahe Haltestelle" to nearMast,
                "Ferne Haltestelle" to far,
                // A sightseeing bus stop, tagged like a bus stop but in no timetable.
                "Kölner CityTour Haltestelle 4" to MapPoint(neumarkt.latitude - .0012, neumarkt.longitude + .001)
            )
            override suspend fun search(query: String) = listOf(rudolfplatz)
            override suspend fun bicycleRoute(start: MapPoint, destination: MapPoint) =
                BicycleRoute(listOf(start, destination), 1_000.0, 300.0)
        }
        val fix = LocationOutcome.Fix(neumarkt, 10f, false)
        // The route to the destination asks for a current fix of its own.
        application.testLocation = granted(LocationAccess.PRECISE, fix)
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            val map = map(scenario)
            compose.waitUntil(5_000) { listening.get() > 0 }
            fixes.trySend(fix)
            assertWalkOnFreeMap(scenario, map, neumarkt)
            compose.waitUntil(10_000) { "Nahe Haltestelle" in names(scenario, map, "stops-near") }
            compose.waitForStillCamera(scenario, map)
            assertEquals(listOf("Nahe Haltestelle"), names(scenario, map, "stops-near"))
            assertTrue(names(scenario, map, "stops-dot").none { "CityTour" in it })
            // The H stands for both masts; no dot peeks out beside it.
            assertTrue("Nahe Haltestelle" !in names(scenario, map, "stops-dot"))
            // Beyond walking distance only a dot below zoom 16, no H and no name.
            assertTrue("Ferne Haltestelle als Punkt", "Ferne Haltestelle" in names(scenario, map, "stops-dot"))
            assertTrue(names(scenario, map, "stops").isEmpty())
            // No circle around the position and no "5 Min." label.
            scenario.onActivity {
                val style = map.style!!
                val ring = listOf("walk-ring", "walk-ring-label").filter { style.getLayer(it) != null || style.getSource(it) != null }
                assertEquals("Ring auf der Karte", emptyList<String>(), ring)
            }

            compose.searchAndPick("destinationField", "Rudolfplatz")
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("routeDuration").fetchSemanticsNodes().isNotEmpty() }
            compose.waitForStillCamera(scenario, map)
            // Hiding the H layer can precede MapLibre placing the replacement dot.
            try {
                compose.waitUntil(5_000) {
                    names(scenario, map, "stops-near").isEmpty() && "Nahe Haltestelle" in names(scenario, map, "stops-dot")
                }
            } catch (timeout: ComposeTimeoutException) {
                assertNearbyDot(scenario, map, listOf(near, nearMast))
                throw timeout
            }
            assertTrue(names(scenario, map, "stops-near").isEmpty())
            assertTrue(names(scenario, map, "stops").isEmpty())
            assertNearbyDot(scenario, map, listOf(near, nearMast))
        } finally {
            scenario.close()
        }
    }

    private fun assertNearbyDot(scenario: ActivityScenario<MainActivity>, map: MapLibreMap, masts: List<MapPoint>) {
        scenario.onActivity { activity ->
            val view = findMapView(activity.window.decorView)!!
            val bounds = RectF(0f, 0f, view.width.toFloat(), view.height.toFloat())
            val dots = map.queryRenderedFeatures(bounds, "stops-dot")
                .mapNotNull { runCatching { it.getStringProperty("name") }.getOrNull() }
            val found = "Nahe Haltestelle" in dots
            // Reading the state must not replace the failure it explains.
            val state = if (found) null else runCatching { stopState(map, bounds, masts) }.getOrElse { "State unreadable: $it" }
            assertTrue("Missing Nahe Haltestelle in stops-dot=$dots. $state", found)
        }
    }

    private fun stopState(map: MapLibreMap, bounds: RectF, masts: List<MapPoint>): String {
        fun project(latitude: Double, longitude: Double): String {
            val pixel = map.projection.toScreenLocation(LatLng(latitude, longitude))
            return "$pixel inView=${bounds.contains(pixel.x, pixel.y)}"
        }

        val style = map.style ?: return "Style unavailable"
        val layer = style.getLayer("stops-dot")
        // The dot gives way to other symbols: with none drawn at its mast, it was not crowded out.
        val margin = 16 * InstrumentationRegistry.getInstrumentation().targetContext.resources.displayMetrics.density
        val symbols = masts.map { mast ->
            val pixel = map.projection.toScreenLocation(LatLng(mast.latitude, mast.longitude))
            val spot = RectF(pixel.x - margin, pixel.y - margin, pixel.x + margin, pixel.y + margin)
            style.layers.filterIsInstance<SymbolLayer>().map { it.id }.filter { map.queryRenderedFeatures(spot, it).isNotEmpty() }
        }
        val sources = listOf("world", STOPS_SOURCE).associateWith { id ->
            style.getSourceAs<GeoJsonSource>(id)?.querySourceFeatures(null)?.map { feature ->
                val point = feature.geometry() as? Point
                val position = point?.let { project(it.latitude(), it.longitude()) }
                "${feature.getStringProperty("name")} near=${feature.getBooleanProperty("near")} at $position"
            }?.distinct()
        }
        return "zoom=${map.cameraPosition.zoom} dotZoom=[${layer?.minZoom}, ${layer?.maxZoom}) " +
            "visibility=${layer?.visibility?.value} viewport=$bounds masts=${masts.map { project(it.latitude, it.longitude) }} " +
            "symbolsAtMasts=$symbols sources=$sources"
    }

    /** The app's own world style, with its tiles replaced by these bus stops, so the test draws the real stop layers. */
    private fun stopStyle(vararg stops: Pair<String, MapPoint>): String {
        val style = org.json.JSONObject(worldStyle("http://127.0.0.1:9"))
        val features = org.json.JSONArray()
        stops.forEach { (name, point) ->
            features.put(
                org.json.JSONObject().put("type", "Feature")
                    .put(
                        "geometry",
                        org.json.JSONObject().put(
                            "type",
                            "Point"
                        ).put("coordinates", org.json.JSONArray().put(point.longitude).put(point.latitude))
                    )
                    .put(
                        "properties",
                        org.json.JSONObject().put("class", "bus").put("subclass", "bus_stop").put("rank", 1)
                            .put("name", name).put("name:latin", name)
                    )
            )
        }
        style.getJSONObject("sources").put(
            "world",
            org.json.JSONObject().put("type", "geojson")
                .put("data", org.json.JSONObject().put("type", "FeatureCollection").put("features", features))
        )
        // A GeoJSON source has a single layer; every layer of the style reads it.
        val layers = style.getJSONArray("layers")
        for (i in 0 until layers.length()) layers.getJSONObject(i).remove("source-layer")
        return style.toString()
    }

    private fun names(scenario: ActivityScenario<MainActivity>, map: MapLibreMap, layer: String): List<String> {
        val found = mutableListOf<String>()
        scenario.onActivity { activity ->
            val view = findMapView(activity.window.decorView)!!
            map.queryRenderedFeatures(RectF(0f, 0f, view.width.toFloat(), view.height.toFloat()), layer)
                .mapNotNullTo(found) { runCatching { it.getStringProperty("name") }.getOrNull() }
        }
        return found
    }

    private fun camera(scenario: ActivityScenario<MainActivity>, map: MapLibreMap): CameraPosition {
        val position = AtomicReference<CameraPosition>()
        scenario.onActivity { position.set(map.cameraPosition) }
        return position.get()
    }

    private fun onScreen(scenario: ActivityScenario<MainActivity>, map: MapLibreMap, vararg points: MapPoint): List<PointF> {
        val screen = AtomicReference<List<PointF>>()
        scenario.onActivity {
            screen.set(points.map { map.projection.toScreenLocation(org.maplibre.android.geometry.LatLng(it.latitude, it.longitude)) })
        }
        return screen.get()
    }

    /**
     * The map shows five minutes on foot around [point] in the middle of the free map: beside the column, below
     * the status bar, above the button at the bottom and clear of the system bar at the side, between zoom 14 and 15. Above zoom 14
     * whole with about 16 dp to spare and as large as its shorter side allows unless the map is at street level already; at zoom
     * 14 the room may shrink or the circle be cut off, only where the shorter side is too short. Measured from the projection.
     */
    private fun assertWalkOnFreeMap(scenario: ActivityScenario<MainActivity>, map: MapLibreMap, point: MapPoint) {
        runCatching { compose.waitUntil(10_000) { walkMisfit(scenario, map, point) == null } }
        compose.waitForStillCamera(scenario, map)
        assertEquals("5 Minuten zu Fuß auf der freien Karte", null, walkMisfit(scenario, map, point))
    }

    private fun walkMisfit(scenario: ActivityScenario<MainActivity>, map: MapLibreMap, point: MapPoint): String? {
        val button = compose.onNodeWithTag("centerOnPosition").fetchSemanticsNode().boundsInWindow
        val misfit = AtomicReference<String?>()
        scenario.onActivity { activity ->
            val decor = activity.window.decorView
            val view = findMapView(decor)!!
            val at = IntArray(2).also(view::getLocationInWindow)
            val dp = activity.resources.displayMetrics.density
            val bars = ViewCompat.getRootWindowInsets(decor)!!.getInsets(WindowInsetsCompat.Type.systemBars())
            val left = 0f
            val top = maxOf(0f, bars.top - at[1].toFloat())
            val right = minOf(view.width.toFloat(), decor.width - bars.right - at[0].toFloat())
            val bottom = button.top - at[1]
            val projection = map.projection
            val middle = projection.toScreenLocation(org.maplibre.android.geometry.LatLng(point.latitude, point.longitude))
            val north = projection.toScreenLocation(
                org.maplibre.android.geometry.LatLng(point.latitude + WALK_METERS / 110_574.0, point.longitude)
            )
            val east = projection.toScreenLocation(
                org.maplibre.android.geometry.LatLng(
                    point.latitude,
                    point.longitude + WALK_METERS / (111_320.0 * Math.cos(Math.toRadians(point.latitude)))
                )
            )
            val radiusY = middle.y - north.y
            val radiusX = east.x - middle.x
            val room = mapOf(
                "links" to middle.x - radiusX - left,
                "oben" to middle.y - radiusY - top,
                "rechts" to right - middle.x - radiusX,
                "unten" to bottom - middle.y - radiusY
            )
            val shorter = minOf(right - left, bottom - top)
            val zoom = map.cameraPosition.zoom
            val tight = room.filterValues { it < 14 * dp }
            // Off the middle of the free map; across the app keeps 16 dp more air below the status bar, half of it shifts the circle.
            val offX = middle.x - (left + right) / 2
            val offY = middle.y - (top + bottom) / 2
            misfit.set(
                when {
                    zoom < 14.0 - .01 || zoom > 15.0 + .01 -> "Zoom $zoom außerhalb von 14 bis 15"
                    Math.abs(
                        offX
                    ) > 12 * dp ||
                        Math.abs(offY) > 12 * dp -> "Fußweg nicht mittig: ${(offX / dp).toInt()}/${(offY / dp).toInt()} dp"
                    // At the floor of zoom 14 the room may shrink or the circle be cut off, but only because the shorter side asked for it.
                    zoom <= 14.0 + .01 -> if (room.values.min() < 18 * dp) {
                        null
                    } else {
                        "Zoom 14, obwohl der Fußweg näher passen würde: Rand ${room.mapValues { (it.value / dp).toInt() }} dp"
                    }
                    tight.isNotEmpty() ->
                        "Rand zu knapp: ${tight.mapValues { (it.value / dp).toInt() }} dp, Radius ${(radiusY / dp).toInt()} dp"
                    zoom < 15.0 - .01 && radiusY < shorter / 2 - 48 * dp ->
                        "Fußweg zu klein: Radius ${(radiusY / dp).toInt()} dp bei kürzerer Seite ${(shorter / dp).toInt()} dp"
                    else -> null
                }
            )
        }
        return misfit.get()
    }

    private fun drawnAt(scenario: ActivityScenario<MainActivity>, map: MapLibreMap, point: MapPoint, vararg layers: String): Boolean {
        var found = false
        scenario.onActivity {
            val screen = map.projection.toScreenLocation(org.maplibre.android.geometry.LatLng(point.latitude, point.longitude))
            found = map.queryRenderedFeatures(screen, *layers).isNotEmpty()
        }
        return found
    }
}
