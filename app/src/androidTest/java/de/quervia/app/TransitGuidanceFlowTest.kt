package de.quervia.app

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.view.PixelCopy
import android.view.Window
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import de.quervia.app.data.LocationOutcome
import de.quervia.app.data.METERS_PER_DEGREE_LATITUDE
import de.quervia.app.data.MapPoint
import de.quervia.app.data.metersPerDegreeLongitude
import de.quervia.app.guidance.Announcement
import de.quervia.app.guidance.Haptic
import de.quervia.app.guidance.LARGE_FONT
import de.quervia.app.guidance.TransitStage
import de.quervia.app.map.BOARDING_PILL
import de.quervia.app.map.CAR_CORE
import de.quervia.app.map.END_STOP_LABELS
import de.quervia.app.map.LABEL_ACTION
import de.quervia.app.map.LABEL_NAME
import de.quervia.app.map.LABEL_OFFSET
import de.quervia.app.map.LABEL_PLATFORM
import de.quervia.app.map.LOOK
import de.quervia.app.map.NEXT_STOP_LABEL
import de.quervia.app.map.ORDER
import de.quervia.app.map.POSITION_HALO_DP
import de.quervia.app.map.PlacedName
import de.quervia.app.map.ROUTE_CASING
import de.quervia.app.map.ROUTE_LABELS
import de.quervia.app.map.ROUTE_LINE
import de.quervia.app.map.ROUTE_PILLS
import de.quervia.app.map.ROUTE_SOURCE
import de.quervia.app.map.SIDES
import de.quervia.app.map.STOP_DISC
import de.quervia.app.map.STOP_DOT
import de.quervia.app.map.Segment
import de.quervia.app.map.VEHICLE
import de.quervia.app.map.WALKED_ROUTE
import de.quervia.app.map.WALK_ROUTE
import de.quervia.app.map.degreesOffNorth
import de.quervia.app.map.distanceTo
import de.quervia.app.map.firstSide
import de.quervia.app.map.labelSize
import de.quervia.app.map.metersBetween
import de.quervia.app.map.pillSizes
import de.quervia.app.map.stopTextSize
import de.quervia.app.map.visibleLength
import de.quervia.app.planner.InsetFrameDrawn
import de.quervia.app.planner.InsetPointer
import de.quervia.app.planner.NameRank
import de.quervia.app.planner.RouteLook
import de.quervia.app.planner.RoutePill
import de.quervia.app.planner.StopLabel
import de.quervia.app.transit.LineColors
import de.quervia.app.transit.LineState
import de.quervia.app.transit.PassedStop
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.TransitLeg
import de.quervia.app.transit.TransitStop
import de.quervia.app.transit.TripRef
import de.quervia.app.transit.cssHex
import de.quervia.app.transit.modeColor
import de.quervia.app.ui.CutRows
import de.quervia.app.ui.Palette
import de.quervia.app.ui.SEP
import de.quervia.app.ui.paletteFor
import java.time.Instant
import java.time.ZonedDateTime
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point

/**
 * Accompanying a connection: walk to the stop, wait, count the stops, get off. A break offers a replacement until it is taken,
 * and the rest of the way can be searched again by hand.
 */
@Suppress("LargeClass") // It shrinks as its layout tests move to TransitGuidanceLayoutTest; what is left are flows on one fixture.
@RunWith(AndroidJUnit4::class)
internal class TransitGuidanceFlowTest : TransitGuidanceTestBase() {
    private val at0817 = MapPoint(50.935222, 6.954118)
    private val close0821 = MapPoint(50.94946, 6.95888)

    /** The tram 16 from the same stop to Friesenplatz, then the tram 5 from there: an offer with a further ride after "dann". */
    private fun laterWithATransfer(): TransitConnection {
        fun i(hour: Int, minute: Int): Instant = at(hour, minute).toInstant()
        val planned = connection()
        val friesen = TransitStop("Friesenplatz", null, "nv:f")
        return TransitConnection(
            i(7, 58),
            i(8, 33),
            listOf(
                planned.legs[0].copy(arrival = i(8, 13)),
                planned.legs[1].copy(
                    line = "16",
                    headsign = "Niehl",
                    to = friesen,
                    departure = i(8, 13),
                    arrival = i(8, 20),
                    points = listOf(stopPoint, friesenplatz),
                    stops = listOf(PassedStop("Gottesweg", gottesweg, i(8, 16))),
                    trip = "nv:t9"
                ),
                planned.legs[1].copy(
                    line = "5",
                    headsign = "Sparkasse Am Butzweilerhof",
                    from = friesen,
                    departure = i(8, 22),
                    arrival = i(8, 32),
                    points = listOf(friesenplatz, end),
                    stops = emptyList(),
                    trip = "nv:t10"
                ),
                planned.legs[2].copy(departure = i(8, 32), arrival = i(8, 33))
            )
        )
    }

    @Before fun setUp() {
        application.clearSavedDestinations()
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        automation.grantRuntimePermission(application.packageName, Manifest.permission.ACCESS_FINE_LOCATION)
        if (Build.VERSION.SDK_INT >= 33) automation.grantRuntimePermission(application.packageName, Manifest.permission.POST_NOTIFICATIONS)
    }

    @Test fun walkWaitRideAndGetOffWithLiveDelays() {
        val scenario = startGuidance()
        try {
            compose.waitUntil(5_000) { asked.isNotEmpty() }
            assertEquals(listOf(TripRef("nv:t1", "2026-11-18", "nv:a", "nv:b")), asked.first())
            fixes.trySend(LocationOutcome.Fix(home, 8f, false))
            waitForText("maneuverText", "Zur Haltestelle Zollstockgürtel")
            compose.onNodeWithTag("maneuverDistance").assertTextEquals("100 m")
            // Below the head the ride walked to as a deadline: its number, the countdown, whether the way there is enough, and the
            // live departure against the timetable with stop and platform, which alone says it leaves later. At the walk's planned
            // pace (111 m in 5 min) the last 100 m take 4.5 min, which leaves 1.5 of the 6 min: less than the 3 min of a sure
            // transfer.
            compose.onNodeWithTag("thenManeuver").assertTextContains("in\u00A06\u00A0Min.", substring = true)
            compose.onAllNodes(hasTestTag("thenManeuver") and hasText("später", substring = true)).assertCountEquals(0)
            compose.onNodeWithTag("thenManeuver").assertTextContains("knapp")
            // The detail line, joined with the direction only where that fits on its line (then it is part of the same text).
            val detail = "08:04 statt 08:03 ab Zollstockgürtel, Gleis\u00A01"
            val texts = compose.onNodeWithTag("thenManeuver").fetchSemanticsNode().config[SemanticsProperties.Text].map { it.text }
            assertTrue(
                "Abfahrtszeile fehlt: $texts",
                texts.any { it == detail || it == "$detail${SEP}Richtung Merkenich" }
            )
            lineNumberIn("thenManeuver", "12").assertIsDisplayed()
            assertDepartureCountdown("in\u00A06\u00A0Min.", "08:04")

            fixes.trySend(LocationOutcome.Fix(stopPoint, 8f, false))
            waitForText("maneuverText", "Richtung Merkenich ·\u00A0Gleis\u00A01")
            lineNumberIn("maneuver", "12").assertIsDisplayed()
            compose.onNodeWithTag("maneuverDistance").assertTextEquals("in\u00A06\u00A0Min.")
            compose.onNodeWithTag("thenManeuver").assertTextContains("Abfahrt 08:04", substring = true)

            now = at(8, 5)
            fixes.trySend(LocationOutcome.Fix(at0805, 8f, false))
            waitForText("maneuverDistance", "Noch 3 Halte")
            assertInFreeMap(scenario)
            // On the last ride the second line names the end of the trip.
            compose.onNodeWithTag("maneuverText").assertTextEquals("Ebertplatz ·\u00A008:23 ·\u00A0dein Ziel")
            // The next stops up to the one to get off at, after the stop left.
            stops().assertContentDescriptionEquals("Nächste Halte: Gottesweg, Friesenplatz. Aussteigen: Ebertplatz")

            // Past Friesenplatz by the position, six minutes before the arrival: one stop left, not yet the moment to get ready.
            now = at(8, 17)
            fixes.trySend(LocationOutcome.Fix(at0817, 8f, false))
            waitForText("maneuverDistance", "Nächster Halt")
            compose.onNodeWithTag("maneuverText").assertTextEquals("Ebertplatz ·\u00A008:23 ·\u00A0dein Ziel")
            assertEquals(0, said.count { it.text.startsWith("Nächste Haltestelle aussteigen") })
            compose.onNodeWithTag("navigationArrival").assertTextEquals("08:24")

            // 260 m before Ebertplatz, two minutes before the arrival: „Gleich aussteigen“, but not yet the moment to get off.
            now = at(8, 21)
            fixes.trySend(LocationOutcome.Fix(at0821, 8f, false))
            waitForText("maneuverDistance", "Gleich aussteigen")
            // From here on the map holds the stop to get off at beside the vehicle.
            assertInFreeMap(scenario, end)
            // Still the last ride: the line names the end of the trip.
            compose.onNodeWithTag("maneuverText").assertTextEquals("Nächster Halt: Ebertplatz ·\u00A008:23 ·\u00A0dein Ziel")
            // Large stands what to do, in one line at normal font size, so the head does not grow and jump; TalkBack hears the sentence.
            assertEquals(1, lineCount("maneuverDistance"))
            compose.onNodeWithTag("maneuverDistance").assertContentDescriptionEquals("Nächster Halt Ebertplatz, dort aussteigen")
            // Nothing to change to: the walk to the destination follows.
            compose.onNodeWithTag("transferNext").assertDoesNotExist()
            assertEquals(1, said.count { it == Announcement("Nächste Haltestelle aussteigen: Ebertplatz.", Haptic.ARRIVE) })
            assertEquals(0, said.count { it == Announcement("Jetzt aussteigen: Ebertplatz.", Haptic.ARRIVE) })

            // Within 200 m: time to get off, said once and shown.
            fixes.trySend(LocationOutcome.Fix(close0821, 8f, false))
            waitForText("maneuverDistance", "Jetzt aussteigen")
            assertInFreeMap(scenario, end)
            compose.onNodeWithTag("maneuverDistance").assertIsDisplayed()
            assertEquals(1, said.count { it == Announcement("Jetzt aussteigen: Ebertplatz.", Haptic.ARRIVE) })
        } finally {
            scenario.close()
        }
    }

    /**
     * Waits until the vehicle and [also] lie in the free map, [FREE_MAP_EDGE_DP] clear of its edges: not under the head, its rows
     * or the foot upright, beside the column across; fails with where they are.
     */
    private fun assertInFreeMap(scenario: ActivityScenario<MainActivity>, vararg also: MapPoint) {
        val map = compose.loadedMap(scenario)
        val across = across()
        val seen = java.util.concurrent.atomic.AtomicReference("")
        val inside = runCatching {
            compose.waitUntil(5_000) {
                // Upright the head and the rows below it lie over the map, as they stand now.
                val head = if (across) null else compose.onNodeWithTag("guidanceOverlay").fetchSemanticsNode().boundsInRoot
                val foot = compose.onNodeWithTag("guidanceFoot").fetchSemanticsNode().boundsInRoot
                var ok = false
                scenario.onActivity { activity ->
                    val view = findMapView(activity.window.decorView)!!
                    val origin = IntArray(2).also(view::getLocationInWindow)
                    val edge = FREE_MAP_EDGE_DP * activity.resources.displayMetrics.density
                    val free = android.graphics.RectF(
                        origin[0] + edge,
                        (head?.bottom ?: origin[1].toFloat()) + edge,
                        origin[0] + view.width - edge,
                        (if (across) origin[1] + view.height.toFloat() else foot.top) - edge
                    )
                    val screen = android.graphics.RectF(0f, 0f, view.width.toFloat(), view.height.toFloat())
                    val vehicles = map.queryRenderedFeatures(screen, VEHICLE).mapNotNull { it.geometry() as? Point }
                        .map { MapPoint(it.latitude(), it.longitude()) }
                    val points = (vehicles + also).map { p ->
                        map.projection.toScreenLocation(LatLng(p.latitude, p.longitude)).let { it.x + origin[0] to it.y + origin[1] }
                    }
                    seen.set("frei $free, Fahrzeug und Halt $points")
                    ok = vehicles.size == 1 && points.all { (x, y) -> free.contains(x, y) }
                }
                ok
            }
        }
        assertTrue("Nicht in der freien Karte: ${seen.get()}", inside.isSuccess)
    }

    /**
     * The tram 12 arrives 5 minutes late and the tram 16 leaves 3 minutes late itself: the transfer holds, but with 2 minutes to
     * spare besides the walk it is "knapp", in the words of the chosen trip, never confirmed with a check mark.
     */
    @Test fun aTransferHeldWithLittleToSpareIsTight() {
        val scenario = transferHeldBy(180L)
        try {
            assertHeldNotice("Anschluss 16 wird knapp.", "16 fährt selbst später: 08:31 statt 08:28. 4\u00A0Min. für 2\u00A0Min. Fußweg.")
            compose.onAllNodes(hasTestTag("transferHolds") and hasText("erreichbar", substring = true)).assertCountEquals(0)
        } finally {
            scenario.close()
        }
    }

    /** The tram 16 leaving 6 minutes late leaves 5 to spare: the transfer "bleibt erreichbar", with the check mark. */
    @Test fun aTransferHeldWithRoomToSpareStaysReachable() {
        val scenario = transferHeldBy(360L)
        try {
            assertHeldNotice(
                "Anschluss 16 bleibt erreichbar.",
                "16 fährt selbst später: 08:34 statt 08:28. An der Haltestelle bleiben dir 5\u00A0Min."
            )
            compose.onAllNodes(hasTestTag("transferHolds") and hasText("knapp", substring = true)).assertCountEquals(0)
        } finally {
            scenario.close()
        }
    }

    /**
     * The held transfer's notice says [headline], and [why] below it. Across from font scale 1.3 on it keeps its first sentence,
     * so the departure with its delay stays in view; at the usual font only where a delay's message would otherwise push the
     * departure out of the column, and then the departure stands in view.
     */
    private fun assertHeldNotice(headline: String, why: String) {
        val notice = compose.onNodeWithTag("transferHolds").inColumn().assertTextContains(headline)
        val whyShown = compose.onAllNodes(hasTestTag("transferHolds") and hasText(why, substring = true)).fetchSemanticsNodes().isNotEmpty()
        when {
            largeFontAcross() -> {
                assertFalse("„$why“ quer ab 1,3", whyShown)
                assertWholeInView("thenManeuver")
                // Below ten minutes the delay is shown in the footer, without a separate replan action.
                assertWholeInView("navigationRemaining")
            }
            whyShown -> notice.assertTextContains(why)
            else -> {
                assertTrue("nur quer kürzt sich der Hinweis", across())
                compose.onNodeWithTag("transitDelay").assertIsDisplayed()
                compose.onNodeWithTag("thenManeuver").assertIsDisplayed()
            }
        }
    }

    /** Guidance along [withTransfer] on foot to the first stop, the tram 12 arriving 5 minutes late and the 16 [late] seconds late. */
    private fun transferHeldBy(late: Long): ActivityScenario<MainActivity> {
        planned = { withTransfer() }
        delays = mapOf("nv:t1" to 60L, "nv:t9" to late)
        arrivalDelays = mapOf("nv:t1" to 300L)
        return startGuidance().also {
            fixes.trySend(LocationOutcome.Fix(home, 8f, false))
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("transferHolds").fetchSemanticsNodes().isNotEmpty() }
        }
    }

    /**
     * In the tram 12, a quarter of an hour late, the transfer to the 16 at Ebertplatz is lost. The new search finds the 12 itself
     * going on to Zoo/Flora and the 18 from there: the offer names the 18 as the ride to catch and says to stay in the 12, the
     * band holds the 12 once, and the announcement says so too.
     */
    @Test fun anOfferGoingOnInTheTramTheRiderSitsInNamesTheRideToCatch() {
        goingOnToZoo()
        val scenario = startGuidance()
        try {
            fixes.trySend(LocationOutcome.Fix(home, 8f, false))
            fixes.trySend(LocationOutcome.Fix(stopPoint, 8f, false))
            waitForTheTram12AtTheStop()
            // In the tram: the lost transfer is only foreseen, and the offer found on the way already names the ride to catch.
            now = at(8, 5)
            fixes.trySend(LocationOutcome.Fix(at0805, 8f, false))
            waitForTheOffer()
            if (offerKeepsOnlyItsDeparture()) {
                assertOfferLeavesFrom("ab Zoo/Flora")
            } else {
                compose.onNodeWithTag("offerKeep").inColumn().assertTextEquals("Bleib in der 12 bis Zoo/Flora.")
            }
            lineNumberIn("offerDeparture", "18").assertIsDisplayed()
            assertTakes("18")
            assertTheOfferedBoardingNamedBeforeAPassedStop(scenario)

            // The 16 has left: the transfer is lost for sure, and the guidance goes on in the 12 as one ride.
            now = at(8, 35)
            fixes.trySend(LocationOutcome.Fix(at0821, 8f, false))
            waitForText("maneuverDistance", "schaffst du nicht")
            compose.waitUntil(5_000) {
                application.navigation.state.value?.connection?.rides?.map { it.line } == listOf("12", "18")
            }
            if (offerKeepsOnlyItsDeparture()) assertOfferLeavesFrom("ab Zoo/Flora") else assertKeepSays("Bleib in der 12 bis Zoo/Flora.")
            assertTakes("18")
            compose.onAllNodes(hasTestTag("takeOffer") and hasText("12", substring = true)).assertCountEquals(0)
            assertTrue(said.joinToString { it.text }, said.any { "Bleib in der 12 bis Zoo/Flora, dann Linie 18 in" in it.text })
        } finally {
            scenario.close()
        }
    }

    /**
     * On board the map turns to the direction of travel and the north needle stands, turned by minus the map's bearing; a tap
     * turns the map north-up and stops the following, and the needle goes.
     */
    @Test fun onBoardTheTurnedMapShowsTheNorthNeedleWhichTurnsItBack() {
        now = at(7, 58)
        val scenario = startGuidance()
        try {
            val map = compose.loadedMap(scenario)
            fixes.trySend(LocationOutcome.Fix(stopPoint, 8f, false))
            compose.waitUntil(5_000) { application.navigation.state.value?.transit?.stage is TransitStage.Wait }
            assertTheWalkThereIsGone(scenario, map)
            now = at(8, 5)
            fixes.trySend(LocationOutcome.Fix(at0805, 8f, false))
            waitForText("maneuverDistance", "Halte")
            assertTheBoardingStopIsBehind(scenario, map)
            val bearing = java.util.concurrent.atomic.AtomicReference(0.0)
            fun bearing(): Double {
                scenario.onActivity { bearing.set(map.cameraPosition.bearing) }
                return bearing.get()
            }
            fun turnOf(node: SemanticsNode) = node.config[de.quervia.app.map.NeedleTurn]
            val turned = runCatching {
                compose.waitUntil(10_000) {
                    val needle = compose.onAllNodesWithTag("northNeedle").fetchSemanticsNodes().singleOrNull()
                    // The camera may still be turning: the needle follows it within a degree.
                    needle != null && degreesOffNorth(turnOf(needle).toDouble() + bearing()) < 1.0
                }
            }
            assertTrue("Nadel fehlt oder ist nicht um minus ${bearing()}° gedreht", turned.isSuccess)
            compose.onNodeWithTag(
                "northNeedle"
            ).assertIsDisplayed().assertContentDescriptionEquals("Karte nach Norden drehen").performClick()
            compose.waitUntil(5_000) { degreesOffNorth(bearing()) < .5 }
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("northNeedle").fetchSemanticsNodes().isEmpty() }
            // The following stopped: "Zur Position" stands, and the next fix leaves the map north-up.
            compose.onNodeWithTag("centerOnPosition").assertIsDisplayed()
            now = at(8, 6)
            fixes.trySend(LocationOutcome.Fix(at0805, 8f, false))
            compose.waitForIdle()
            assertTrue("Karte dreht sich nach dem Tipp wieder: ${bearing()}°", degreesOffNorth(bearing()) < .5)
        } finally {
            application.navigation.stop()
            scenario.close()
        }
    }

    /**
     * The base map gives way to the route at font scale 1.3: no street or town name lies on the walk to the stop or on the tram's
     * track, the tram's pill keeps 8 dp from the walk's dots, and no stop of the base map shows through the name of the stop to
     * get off at.
     */
    @Test fun theBaseMapGivesWayToTheRouteItsNamesAndItsPills() = atFontScales("1.3") { scale ->
        fun east(of: MapPoint, meters: Double) = MapPoint(of.latitude, of.longitude + meters / metersPerDegreeLongitude(of.latitude))
        fun north(of: MapPoint, meters: Double) = MapPoint(of.latitude + meters / METERS_PER_DEGREE_LATITUDE, of.longitude)
        style = baseMapStyle(
            // The street the walk runs along, on beyond both its ends, and towns on the tram's track and beside the walk.
            baseStreet("Alfterstraße", north(home, 300.0), north(stopPoint, -300.0)),
            baseTown("Raderberg", gottesweg),
            baseTown("Neustadt", friesenplatz),
            baseTown("Zollstock", east(home, 80.0)),
            // Stops of the base map all around the stop to get off at, so one lies where its name stands.
            baseStop("Halt Nord", north(end, 25.0)),
            baseStop("Halt Süd", north(end, -25.0)),
            baseStop("Halt Ost", east(end, 40.0)),
            baseStop("Halt West", east(end, -40.0))
        )
        now = at(7, 58)
        guided { scenario ->
            fixes.trySend(LocationOutcome.Fix(home, 8f, false))
            waitForText("maneuverText", "Zur Haltestelle Zollstockgürtel")
            val map = compose.loadedMap(scenario)
            compose.waitForStillCamera(scenario, map)
            assertBaseMapDrawn(scenario, map, "auf dem Weg bei $scale")
            compose.assertNoBaseNamesOnTheRoute(scenario, map, "auf dem Weg zur Haltestelle bei $scale")
            assertPillsClearOfTheWalks(scenario, map, "auf dem Weg zur Haltestelle bei $scale")
            fixes.trySend(LocationOutcome.Fix(stopPoint, 8f, false))
            compose.waitUntil(5_000) { application.navigation.state.value?.transit?.stage is TransitStage.Wait }
            now = at(8, 5)
            fixes.trySend(LocationOutcome.Fix(at0805, 8f, false))
            waitForText("maneuverDistance", "Halte")
            now = at(8, 21)
            fixes.trySend(LocationOutcome.Fix(at0821, 8f, false))
            waitForText("maneuverDistance", "Gleich aussteigen")
            compose.waitForStillCamera(scenario, map)
            compose.assertNoBaseNamesOnTheRoute(scenario, map, "Gleich aussteigen bei $scale")
            val under = AtomicReference<String>("Name des Ausstiegs nicht gesetzt")
            val clear = runCatching {
                compose.waitUntilHolds(10_000) {
                    scenario.onActivity { activity ->
                        val exit = routeNamesOn(map, activity).firstOrNull { it.next }
                        under.set(
                            if (exit == null) {
                                "Name des Ausstiegs nicht gesetzt"
                            } else {
                                baseNamesIn(map, exit.box).takeIf { it.isNotEmpty() }?.let { "$it unter ${exit.box}" }
                            }
                        )
                    }
                    under.get() == null
                }
            }
            assertTrue("Grundkarte unter dem Namen des Ausstiegs bei $scale: ${under.get()}", clear.isSuccess)
        }
    }

    /**
     * Above the list and for the chosen trip, both maps of the whole trip from the own position: no stop's mark stands within
     * 12 dp of the position's disc, no frame of the inset under 24 dp is drawn, and upright the inset names Zollstockgürtel,
     * where the tram is boarded.
     */
    @Test fun theTripsOverviewKeepsOneMarkAtTheStartAndTheInsetNamesWhereToBoard() {
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription("Karte bereit").fetchSemanticsNodes().isNotEmpty() }
            compose.searchAndPick("destinationField", "Köln Zoo")
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("routeDuration").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("modeTransit").performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("connection").fetchSemanticsNodes().isNotEmpty() }
            val map = compose.loadedMap(scenario)
            assertOneMarkAtThePosition(scenario, map, "über der Liste")
            compose.onNodeWithTag("connection").performScrollTo().performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("tripInset").fetchSemanticsNodes().isNotEmpty() }
            assertOneMarkAtThePosition(scenario, map, "gewählte Fahrt")
            val frame = compose.onAllNodes(SemanticsMatcher.keyIsDefined(de.quervia.app.planner.InsetFrameDrawn)).fetchSemanticsNodes()
                .single().config.getOrNull(de.quervia.app.planner.InsetFrameDrawn)
            val density = InstrumentationRegistry.getInstrumentation().targetContext.resources.displayMetrics.density
            frame?.let { corners ->
                val longer = maxOf(corners.maxOf { it.x } - corners.minOf { it.x }, corners.maxOf { it.y } - corners.minOf { it.y })
                assertTrue("Rahmen des Ausschnitts ${longer / density} dp gezeichnet", longer >= 24 * density)
            }
            val named = AtomicReference<List<String>>(emptyList())
            val seen = AtomicReference("keine Karte im Ausschnitt")
            val boarding = runCatching {
                compose.waitUntil(20_000) {
                    scenario.onActivity { activity ->
                        val view = insetMapIn(activity.window.decorView) ?: return@onActivity
                        view.getMapAsync { inset ->
                            seen.set("Karte ${view.width}x${view.height}, Zoom ${inset.cameraPosition.zoom}")
                            named.set(
                                inset.queryRenderedFeatures(
                                    RectF(0f, 0f, view.width.toFloat(), view.height.toFloat()),
                                    ROUTE_LABELS,
                                    de.quervia.app.map.END_STOP_LABELS,
                                    de.quervia.app.map.NEXT_STOP_LABEL
                                ).map { stopLabelOf(it).text }
                            )
                        }
                    }
                    named.get().any { it.startsWith(board.name) }
                }
            }
            assertTrue("Ausschnitt nennt den Einstieg nicht: ${named.get()} (${seen.get()})", boarding.isSuccess)
        } finally {
            scenario.close()
        }
    }

    /**
     * The tram is cancelled while the rider stands 29 m beside the stop: a dotted walk joins the position and the stop, as light as
     * the offer until it is taken, then dark; once the rider is within 10 m of the stop, nothing joins them.
     */
    @Test fun aReplacementBesideTheStopIsJoinedByAWalkFromThePosition() {
        cancelled = setOf("nv:t1")
        replacement = later()
        val beside = MapPoint(stopPoint.latitude, stopPoint.longitude + 29.0 / metersPerDegreeLongitude(stopPoint.latitude))
        val scenario = startGuidance()
        try {
            fixes.trySend(LocationOutcome.Fix(beside, 8f, false))
            waitForText("maneuverDistance", "fällt aus")
            waitForTheOffer()
            val map = compose.loadedMap(scenario)
            assertJoined(scenario, map, beside, RouteLook.OFFERED_WALK, "angeboten")
            assertTakes("16").inColumn().performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("replanOffer").fetchSemanticsNodes().isEmpty() }
            assertJoined(scenario, map, beside, RouteLook.WALK, "genommen")
            val close = MapPoint(stopPoint.latitude, stopPoint.longitude + 5.0 / metersPerDegreeLongitude(stopPoint.latitude))
            fixes.trySend(LocationOutcome.Fix(close, 8f, false))
            val linked = AtomicReference<List<List<MapPoint>>>(emptyList())
            val gone = runCatching {
                compose.waitUntilHolds(5_000) {
                    scenario.onActivity { linked.set(routeWalksOf(map).filter { walk -> walk.any { metersBetween(it, close) < 1.0 } }) }
                    linked.get().isEmpty()
                }
            }
            assertTrue("Fußweg vom Standort 5 m neben der Haltestelle: ${linked.get()}", gone.isSuccess)
        } finally {
            scenario.close()
        }
    }

    /** Waits until a walk drawn as [look] runs from [from] to the stop, directly or onto a walk that ends there. */
    private fun assertJoined(scenario: ActivityScenario<MainActivity>, map: MapLibreMap, from: MapPoint, look: RouteLook, what: String) {
        val drawn = AtomicReference<String>("")
        val joined = runCatching {
            compose.waitUntil(5_000) {
                var ok = false
                scenario.onActivity {
                    val walks = map.style!!.getSourceAs<GeoJsonSource>(ROUTE_SOURCE)!!.querySourceFeatures(null)
                        .filter { it.getStringProperty(LOOK) in setOf(RouteLook.WALK.name, RouteLook.OFFERED_WALK.name) }
                        .map { feature ->
                            feature.getStringProperty(LOOK) to (feature.geometry() as LineString).coordinates()
                                .map { MapPoint(it.latitude(), it.longitude()) }
                        }
                    drawn.set(walks.joinToString())
                    val link = walks.firstOrNull { (_, points) -> metersBetween(points.first(), from) < 1.0 }
                    val end = link?.second?.last()
                    ok = link?.first == look.name &&
                        end != null &&
                        (
                            metersBetween(end, stopPoint) < 1.0 ||
                                walks.any { (_, points) ->
                                    metersBetween(
                                        points.last(),
                                        stopPoint
                                    ) < 1.0 &&
                                        points.any { metersBetween(it, end) < 1.0 }
                                }
                            )
                }
                ok
            }
        }
        assertTrue("Kein Fußweg ($look) vom Standort zur Haltestelle ($what): ${drawn.get()}", joined.isSuccess)
    }

    /** Fails where no name of the base map is drawn at all: the checks of what keeps off the route would hold for nothing. */
    private fun assertBaseMapDrawn(scenario: ActivityScenario<MainActivity>, map: MapLibreMap, what: String) {
        val drawn = AtomicReference<List<String>>(emptyList())
        runCatching {
            compose.waitUntil(5_000) {
                scenario.onActivity { drawn.set(baseNamesIn(map, androidx.compose.ui.geometry.Rect(0f, 0f, map.width, map.height))) }
                drawn.get().isNotEmpty()
            }
        }
        assertTrue("Grundkarte ohne Namen ($what)", drawn.get().isNotEmpty())
    }

    /** Every pill drawn keeps 8 dp from the dots of every walk drawn. */
    private fun assertPillsClearOfTheWalks(scenario: ActivityScenario<MainActivity>, map: MapLibreMap, what: String) {
        val close = AtomicReference<List<String>>(emptyList())
        val clear = runCatching {
            compose.waitUntilHolds(5_000) {
                scenario.onActivity { activity ->
                    val density = activity.resources.displayMetrics.density
                    fun screen(p: MapPoint) = map.projection.toScreenLocation(LatLng(p.latitude, p.longitude)).let { Offset(it.x, it.y) }
                    val walks = routeWalksOf(map).flatMap { walk -> walk.map(::screen).zipWithNext(::Segment) }
                    val least = (8f + de.quervia.app.map.WALK_DOT_DP / 2) * density - 1f
                    close.set(
                        pillBoxesOn(map, activity).filter { (_, box) -> walks.any { it.distanceTo(box) < least } }
                            .map { (label, box) -> "$label bei $box" }
                    )
                }
                close.get().isEmpty()
            }
        }
        assertTrue("Pille am Fußweg ($what): ${close.get()}", clear.isSuccess)
    }

    /** Waits until no ring or capsule of a route stop stands within 24 dp of the position's centre: 12 dp of its disc. */
    private fun assertOneMarkAtThePosition(scenario: ActivityScenario<MainActivity>, map: MapLibreMap, what: String) {
        val near = AtomicReference<List<String>>(emptyList())
        val clear = runCatching {
            compose.waitUntilHolds(10_000) {
                scenario.onActivity { activity ->
                    val density = activity.resources.displayMetrics.density
                    fun screen(p: Point) = map.projection.toScreenLocation(LatLng(p.latitude(), p.longitude())).let { Offset(it.x, it.y) }
                    val own = map.projection.toScreenLocation(LatLng(home.latitude, home.longitude)).let { Offset(it.x, it.y) }
                    val marks = listOf("ride-stops", "transfers").flatMap { id ->
                        map.style!!.getSourceAs<GeoJsonSource>(id)!!.querySourceFeatures(null)
                    }.flatMap { feature ->
                        when (val shape = feature.geometry()) {
                            is Point -> listOf(screen(shape))
                            is LineString -> shape.coordinates().map(::screen)
                            else -> emptyList()
                        }
                    }
                    near.set(
                        marks.filter { (it - own).getDistance() < 24 * density }.map { "Halt ${(it - own).getDistance() / density} dp" }
                    )
                }
                near.get().isEmpty()
            }
        }
        assertTrue("Haltestelle am Standort ($what): ${near.get()}", clear.isSuccess)
    }

    private fun insetMapIn(view: android.view.View): org.maplibre.android.maps.MapView? =
        (view as? org.maplibre.android.maps.MapView)?.takeIf { it.tag == de.quervia.app.map.FIXED_MAP_TAG }
            ?: (view as? android.view.ViewGroup)?.let { group ->
                (0 until group.childCount).firstNotNullOfOrNull {
                    insetMapIn(
                        group.getChildAt(it)
                    )
                }
            }

    /**
     * At 1.0, 1.3 and 2.0: on the way to the stop, waiting there, at "Gleich aussteigen" with and without a transfer after
     * it, and with an offer after the transfer is lost, the stop acted at next has its name whole on the free map, off the walks,
     * and the chip of the offer at the map's edge covers no name.
     *
     * Each case is guided once and the system font changes while it is guided, which recreates the activity and its map as the
     * rider changing the font would. Each case is also launched fresh at 1.3 or 2.0: the transfer and no connection at 1.3, the
     * offer at 2.0, and the way to the stop once more as its own run at 2.0.
     */
    @Test fun theNextStopKeepsItsNameWholeOnTheMapAtEveryFontSize() {
        // Each case ends at the font the next one is launched at, so only the first launch follows a change.
        restoringFontScale {
            namedOnTheWayAndGettingOff(transfer = false, onTheWay = listOf("1.0", "1.3", "2.0"), gettingOff = listOf("1.0", "2.0", "1.3"))
            namedOnTheWayAndGettingOff(transfer = true, onTheWay = emptyList(), gettingOff = listOf("1.3", "1.0", "2.0"))
            namedWithTheOffer(listOf("2.0", "1.0", "1.3"))
            namedWithoutAConnection(listOf("1.3", "1.0", "2.0"))
            namedOnTheWayAndGettingOff(transfer = false, onTheWay = listOf("2.0"), gettingOff = listOf("2.0"))
        }
    }

    private fun namedOnTheWayAndGettingOff(transfer: Boolean, onTheWay: List<String>, gettingOff: List<String>) {
        now = at(7, 58)
        planned = if (transfer) ({ withTransfer() }) else ({ connection() })
        fontBeforeLaunch((onTheWay + gettingOff).first())
        val scenario = startGuidance()
        try {
            if (onTheWay.isNotEmpty()) {
                fixes.trySend(LocationOutcome.Fix(home, 8f, false))
                waitForText("maneuverText", "Zur Haltestelle Zollstockgürtel")
                atEachFont(scenario, onTheWay) { scale ->
                    waitForText("maneuverText", "Zur Haltestelle Zollstockgürtel")
                    assertNextStopNamed(scenario, "auf dem Weg zur Haltestelle bei $scale", boarding = true)
                }
            }
            fixes.trySend(LocationOutcome.Fix(stopPoint, 8f, false))
            // At the stop: across at large fonts the head keeps only its first line once the offer stands, so no "Richtung".
            compose.waitUntil(5_000) { application.navigation.state.value?.transit?.stage is TransitStage.Wait }
            // Waiting there the position's halo lies on the stop's ring, and its name still stands.
            atEachFont(scenario, onTheWay.reversed()) { scale ->
                compose.waitUntil(5_000) { application.navigation.state.value?.transit?.stage is TransitStage.Wait }
                assertNextStopNamed(scenario, "an der Haltestelle bei $scale", boarding = true)
            }
            now = at(8, 5)
            fixes.trySend(LocationOutcome.Fix(at0805, 8f, false))
            waitForText("maneuverDistance", "Halte")
            now = at(8, 21)
            fixes.trySend(LocationOutcome.Fix(at0821, 8f, false))
            waitForText("maneuverDistance", "Gleich aussteigen")
            atEachFont(scenario, gettingOff) { scale ->
                waitForText("maneuverDistance", "Gleich aussteigen")
                assertNextStopNamed(scenario, "Gleich aussteigen${if (transfer) " mit Umstieg" else ""} bei $scale")
            }
        } finally {
            application.navigation.stop()
            scenario.close()
        }
    }

    private fun namedWithTheOffer(scales: List<String>) {
        now = at(7, 58)
        goingOnToZoo()
        searches.clear()
        fontBeforeLaunch(scales.first())
        val scenario = startGuidance()
        try {
            fixes.trySend(LocationOutcome.Fix(stopPoint, 8f, false))
            // At the stop: across at large fonts the head keeps only its first line once the offer stands, so no "Richtung".
            compose.waitUntil(5_000) { application.navigation.state.value?.transit?.stage is TransitStage.Wait }
            now = at(8, 5)
            fixes.trySend(LocationOutcome.Fix(at0805, 8f, false))
            now = at(8, 35)
            fixes.trySend(LocationOutcome.Fix(at0821, 8f, false))
            waitForText("maneuverDistance", "schaffst du nicht")
            atEachFont(scenario, scales) { scale ->
                compose.waitUntil(5_000) { compose.onAllNodesWithTag("replanOffer").fetchSemanticsNodes().isNotEmpty() }
                assertNextStopNamed(scenario, "Anschluss verpasst mit Angebot bei $scale", offerFrom = ZOO_POINT)
            }
        } finally {
            application.navigation.stop()
            scenario.close()
            delays = emptyMap()
            arrivalDelays = emptyMap()
            replacement = null
        }
    }

    private fun namedWithoutAConnection(scales: List<String>) {
        now = at(7, 58)
        cancelled = setOf("nv:t1")
        fontBeforeLaunch(scales.first())
        val scenario = startGuidance()
        try {
            fixes.trySend(LocationOutcome.Fix(home, 8f, false))
            atEachFont(scenario, scales) { scale ->
                waitForText("replanFailure", "Keine andere Verbindung gefunden.")
                // Without a connection no stop is the next one: its name stands whole or not at all, and never across the walk.
                assertNamesOffTheWalks(scenario, "keine Verbindung bei $scale", mayBeNone = true)
            }
        } finally {
            application.navigation.stop()
            scenario.close()
            cancelled = emptySet()
        }
    }

    /**
     * Waits until the map has set the route's names, none across a walk; fails with the names a walk runs through. [mayBeNone]:
     * where no name fits off the walks, none at all stands, read once the camera rests.
     */
    private fun assertNamesOffTheWalks(scenario: ActivityScenario<MainActivity>, what: String, mayBeNone: Boolean = false) {
        val map = compose.loadedMap(scenario)
        if (mayBeNone) {
            compose.waitForStillCamera(scenario, map)
            // A slow frame can let the camera look still before it rests and the names are set for where it rests: wait for that
            // state, and fail with what a walk still runs through after it.
            var crossed: List<String> = emptyList()
            runCatching {
                compose.waitUntil(10_000) {
                    scenario.onActivity { activity ->
                        val walks = walksOn(map)
                        crossed = routeNamesOn(map, activity).filter { name -> walks.any { it.crosses(name.box) } }.map { it.text }
                    }
                    crossed.isEmpty()
                }
            }
            assertEquals("$what: Fußweg durch Namen", emptyList<String>(), crossed)
            return
        }
        val crossed = java.util.concurrent.atomic.AtomicReference<List<String>?>(null)
        runCatching {
            compose.waitUntil(10_000) {
                scenario.onActivity { activity ->
                    val names = routeNamesOn(map, activity)
                    val walks = walksOn(map)
                    crossed.set(names.filter { name -> walks.any { it.crosses(name.box) } }.map { it.text }.takeIf { names.isNotEmpty() })
                }
                crossed.get()?.isEmpty() == true
            }
        }
        assertEquals("$what: Fußweg durch Namen", emptyList<String>(), crossed.get())
    }

    /** The map's bounds, and upright the head's and the foot's that cover it, in the root. */
    private fun guidanceBounds(): Triple<Rect, Rect?, Rect?> {
        fun bounds(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
        val upright = !across()
        return Triple(bounds("map"), if (upright) bounds("guidanceOverlay") else null, if (upright) bounds("guidanceFoot") else null)
    }

    /**
     * The free map in its own pixels: upright between [head] and [foot], across, where there are neither, inside the system bars.
     */
    private fun freeMap(activity: MainActivity, map: Rect, head: Rect?, foot: Rect?): Rect {
        val bars = ViewCompat.getRootWindowInsets(activity.window.decorView)!!.getInsets(WindowInsetsCompat.Type.systemBars())
        return Rect(
            0f,
            head?.bottom?.minus(map.top) ?: bars.top.toFloat(),
            map.width - if (head == null) bars.right else 0,
            foot?.top?.minus(map.top) ?: (map.height - bars.bottom)
        )
    }

    /**
     * Waits until the map shows the stop acted at next with its name whole on the free map, which upright lies between the head
     * with its rows and the foot, across beside the column below the status bar; no walk runs through the name, and the name is
     * drawn there in ink. On the way to the stop ([boarding]) every pill drawn lies on its own track, off every walk and clear of
     * the position, or is absent. With an offer leaving [offerFrom], that stop and at least 48 dp of the offered track lie on the
     * free map, and the chip at the map's edge, which stands exactly while that stop is off the free map, is absent. Fails with
     * what it saw.
     */
    private fun assertNextStopNamed(
        scenario: ActivityScenario<MainActivity>,
        what: String,
        boarding: Boolean = false,
        offerFrom: MapPoint? = null
    ) {
        val map = compose.loadedMap(scenario)
        val seen = java.util.concurrent.atomic.AtomicReference("")
        val named = runCatching {
            compose.waitUntil(10_000) {
                val mapBounds = compose.onNodeWithTag("map").fetchSemanticsNode().boundsInRoot
                val head = if (across()) null else compose.onNodeWithTag("guidanceOverlay").fetchSemanticsNode().boundsInRoot
                val foot = if (across()) null else compose.onNodeWithTag("guidanceFoot").fetchSemanticsNode().boundsInRoot
                val chip = compose.onAllNodesWithTag("offerChip").fetchSemanticsNodes().singleOrNull()?.boundsInRoot
                    ?.translate(-mapBounds.topLeft)
                var ok = false
                scenario.onActivity { activity ->
                    val free = freeMap(activity, mapBounds, head, foot)
                    val names = routeNamesOn(map, activity)
                    val next = names.filter { it.next }
                    val walks = walksOn(map)
                    val box = next.singleOrNull()?.box
                    val inside = box?.let(free::holds) == true
                    val offWalks = box != null && walks.none { it.crosses(box) }
                    val marks = routeMarksAstray(map, activity, free, boarding, offerFrom)
                    // The chip at the edge stands only where the offer's stop is off the free map.
                    val away = offerFrom?.let { at ->
                        map.projection.toScreenLocation(LatLng(at.latitude, at.longitude)).let { !free.contains(Offset(it.x, it.y)) }
                    }
                    val chipRight = away == null || away == (chip != null)
                    val covered = names.filter { chip != null && it.box.overlaps(chip) }.map { it.text }
                    val nextNames = next.map { "${it.text} ${it.box}" }
                    seen.set(
                        "frei $free, nächster Halt $nextNames, Fußweg quer: ${!offWalks}, Route: $marks, " +
                            "Notiz $chip (Halt des Angebots außerhalb: $away) über $covered"
                    )
                    ok = inside && offWalks && marks.isEmpty() && chipRight && covered.isEmpty()
                }
                ok
            }
        }
        assertTrue("$what: ${seen.get()}", named.isSuccess)
        // The box is read again for each screenshot: a camera still settling would leave a box read before it behind the name.
        assertInkIn(what) {
            val mapBounds = compose.onNodeWithTag("map").fetchSemanticsNode().boundsInRoot
            var box: Rect? = null
            scenario.onActivity { activity ->
                box = routeNamesOn(map, activity).singleOrNull { it.next }?.box?.translate(mapBounds.topLeft)
            }
            box?.let { it to mapBounds }
        }
    }

    /**
     * What the map does wrong with the route's marks while guiding, on the [free] map: a pill off its own track on the way to the
     * stop ([boarding]); a name line starting with the separator, the boarding stop's platform not on a line of its own; the start
     * drawn; with an offer leaving [offerFrom] that stop off the free map or less than 48 dp of the offered track on it.
     */
    private fun routeMarksAstray(
        map: MapLibreMap,
        activity: MainActivity,
        free: Rect,
        boarding: Boolean,
        offerFrom: MapPoint?
    ): List<String> {
        val problems = mutableListOf<String>()
        if (boarding) problems += pillsOffTheirTrack(map, activity)
        val lines = routeLabelLinesOn(map)
        lines.flatten().filter { it.trimStart().startsWith("·") }.forEach { problems += "Zeile mit Punkt vorn: $it" }
        val boardLines = lines.firstOrNull { it.firstOrNull() == board.name }
        if (boarding && boardLines != listOf(board.name, "Gleis\u00A0${board.platform}")) problems += "Einstieg $boardLines"
        // While guiding, the start is not drawn: the position marks "here".
        if (startDrawn(map)) problems += "Start gezeichnet"
        if (offerFrom != null) {
            val stop = map.projection.toScreenLocation(LatLng(offerFrom.latitude, offerFrom.longitude))
            if (!free.contains(Offset(stop.x, stop.y))) problems += "Halt des Angebots außerhalb"
            val shown = visibleLength(offeredOn(map), free)
            if (shown < 48 * activity.resources.displayMetrics.density) problems += "Angebotsstrecke nur $shown px im Bild"
        }
        return problems
    }

    /**
     * Waits until the screen shows ink, the colour of the next stop's name, inside the box [placed] gives with the map's bounds (in
     * the pixels of the screen): the name is drawn where the map was asked to set it, not only planned there. Fails with where
     * ink lies on the map instead.
     */
    private fun assertInkIn(what: String, placed: () -> Pair<Rect, Rect>?) {
        val night = InstrumentationRegistry.getInstrumentation().targetContext.resources.configuration.uiMode and
            Configuration.UI_MODE_NIGHT_MASK
        val ink = paletteFor(dark = night == Configuration.UI_MODE_NIGHT_YES).text.toArgb()
        fun inked(c: Int) = abs(android.graphics.Color.red(c) - android.graphics.Color.red(ink)) <= INK_SLACK &&
            abs(android.graphics.Color.green(c) - android.graphics.Color.green(ink)) <= INK_SLACK &&
            abs(android.graphics.Color.blue(c) - android.graphics.Color.blue(ink)) <= INK_SLACK
        var found = 0
        var box: Rect? = null
        var elsewhere = ""
        runCatching {
            compose.waitUntil(5_000) {
                val (name, map) = placed() ?: return@waitUntil false
                box = name
                val shot = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
                found = (name.left.toInt().coerceAtLeast(0) until name.right.toInt().coerceAtMost(shot.width)).sumOf { x ->
                    (name.top.toInt().coerceAtLeast(0) until name.bottom.toInt().coerceAtMost(shot.height)).count { y ->
                        inked(shot.getPixel(x, y))
                    }
                }
                if (found < MIN_INK_PIXELS) elsewhere = inkOn(shot, map, ::inked)
                shot.recycle()
                found >= MIN_INK_PIXELS
            }
        }
        assertTrue("$what: Name nicht gezeichnet, $found Pixel Tinte in $box; Tinte auf der Karte: $elsewhere", found >= MIN_INK_PIXELS)
    }

    /**
     * The offer says what stays as planned below its departure; across, where the offer has no room for that line in a break, the
     * line is left out and the head keeps its reason.
     */
    private fun assertKeepSays(text: String) {
        if (compose.onAllNodesWithTag("offerKeep").fetchSemanticsNodes().isNotEmpty()) {
            compose.onNodeWithTag("offerKeep").inColumn().assertTextEquals(text)
        } else {
            assertTrue("„$text“ fehlt im Angebot", across())
            compose.onNodeWithTag("maneuverText").assertTextEquals("Die 12 kommt später, 16 wartet nicht.")
        }
    }

    /** Across at a large font the second line drops the line's name, which the pill above gives. */
    private fun assertTheHeadSaysWhichRideIsCancelled() {
        compose.onNodeWithTag("maneuverText")
            .assertTextContains(if (largeFontAcross()) "08:0" else "Stadtbahn 12 ·\u00A008:0", substring = true)
            .assertTextContains("ab Zollstockgürtel", substring = true)
    }

    /**
     * Where room is short the boarding stop of the offered ride keeps its name before a stop the tram only passes: once the map
     * rests, no passed stop is named while the offered boarding stop is not, and it stays so once the app is idle.
     */
    private fun assertTheOfferedBoardingNamedBeforeAPassedStop(scenario: ActivityScenario<MainActivity>) {
        val map = compose.loadedMap(scenario)
        val ranks = java.util.concurrent.atomic.AtomicReference<Set<String?>>(emptySet())
        fun inOrder(): Boolean {
            var ok = false
            scenario.onActivity {
                ranks.set(
                    map.queryRenderedFeatures(
                        RectF(0f, 0f, map.width, map.height),
                        ROUTE_LABELS,
                        de.quervia.app.map.END_STOP_LABELS,
                        de.quervia.app.map.NEXT_STOP_LABEL
                    ).map { it.getStringProperty(de.quervia.app.map.RANK) }.toSet()
                )
                val offerSet = map.style!!.getSourceAs<GeoJsonSource>(ROUTE_LABELS)!!.querySourceFeatures(null)
                    .any { it.getStringProperty(de.quervia.app.map.RANK) == NameRank.OFFER.name }
                ok = !offerSet || NameRank.PASSED.name !in ranks.get() || NameRank.OFFER.name in ranks.get()
            }
            return ok
        }
        val held = runCatching {
            compose.waitUntil(5_000) { inOrder() }
            compose.waitForIdle()
            check(inOrder())
        }
        assertTrue("Haltestelle passiert benannt, Einstieg des Angebots nicht: ${ranks.get()}", held.isSuccess)
    }

    /** Waiting at the stop the walk there is over: no walk of it is drawn, walked or not. */
    private fun assertTheWalkThereIsGone(scenario: ActivityScenario<MainActivity>, map: MapLibreMap) {
        compose.waitUntil(5_000) {
            val walks = java.util.concurrent.atomic.AtomicReference<List<List<MapPoint>>>()
            scenario.onActivity { walks.set(routeWalksOf(map)) }
            walks.get().none { walk -> walk.any { metersBetween(it, home) < 1.0 } }
        }
    }

    /** On board the stop where the tram was boarded lies behind it: its ring is grey and it has no name. */
    private fun assertTheBoardingStopIsBehind(scenario: ActivityScenario<MainActivity>, map: MapLibreMap) {
        val ridden = paletteOf(scenario).ridden.toArgb().cssHex()
        val behind = runCatching {
            compose.waitUntil(5_000) {
                val ok = java.util.concurrent.atomic.AtomicBoolean(false)
                scenario.onActivity { activity ->
                    val rings = map.style!!.getSourceAs<GeoJsonSource>("ride-stops")!!.querySourceFeatures(null).filter {
                        val at = it.geometry() as Point
                        metersBetween(MapPoint(at.latitude(), at.longitude()), stopPoint) < 1.0
                    }
                    val grey = rings.isNotEmpty() && rings.all { it.getStringProperty("color").equals(ridden, ignoreCase = true) }
                    ok.set(grey && routeNamesOn(map, activity).none { it.text == board.name })
                }
                ok.get()
            }
        }
        assertTrue("Einstieg Zollstockgürtel noch farbig oder benannt", behind.isSuccess)
    }

    /**
     * No name of a route stop set on the map and no pill drawn lies on the position's halo, the north needle or "Zur Position",
     * each with 8 dp around it, and every pill keeps 16 dp from the halo. A name moves aside within a second of the position.
     */
    private fun assertRouteMarksClearOfTheControls(scenario: ActivityScenario<MainActivity>) {
        val map = compose.loadedMap(scenario)
        val problems = java.util.concurrent.atomic.AtomicReference<List<String>>(emptyList())
        val clear = runCatching {
            compose.waitUntil(5_000) {
                val controls = listOf("northNeedle", "centerOnPosition").flatMap { tag ->
                    compose.onAllNodesWithTag(tag).fetchSemanticsNodes().map { it.boundsInWindow }
                }
                scenario.onActivity { activity -> problems.set(marksOnControls(map, activity, controls)) }
                problems.get().isEmpty()
            }
        }
        assertTrue(problems.get().joinToString(), clear.isSuccess)
    }

    /**
     * Across above font scale 1.3, where the offer does not fit otherwise, it keeps only its first line and where and when the ride
     * leaves: all its other facts go together.
     */
    private fun offerKeepsOnlyItsDeparture() = aboveLargeFontAcross() &&
        listOf("offerKeep", "offerLeaveBy", "offerCost").all { compose.onAllNodesWithTag(it).fetchSemanticsNodes().isEmpty() }

    /** The offer's other facts may only be gone once the head gave up its second line for it. */
    private fun assertOfferLeavesFrom(stop: String) {
        compose.onNodeWithTag("maneuverText").assertDoesNotExist()
        compose.onNodeWithTag("offerWhere").assertTextContains(stop, substring = true)
        assertWholeInView("offerWhere")
    }

    private fun stop(tag: String, name: String) =
        compose.onNode(hasTestTag(tag) and hasText(name, substring = true), useUnmergedTree = true)

    /**
     * The course of the connection opens during guidance above the bar, stays open while the stage changes, and marks
     * where the rider is: on the walk, at the stop before departure, and on the ride between the passed and the next stops.
     */
    @Test fun theCourseOfTheConnectionShowsWhereTheRiderIs() {
        val scenario = startGuidance {
            // In the planner the stops of a ride are folded behind their number, counted as the guidance counts them: up to the
            // stop to get off at, which counts ("Noch 3 Halte" on board, below).
            compose.onNodeWithTag("stopsToggle").performScrollTo().assertTextContains("3 Halte", substring = true)
            compose.onNodeWithTag("passedStops", useUnmergedTree = true).assertDoesNotExist()
            compose.onNodeWithTag("stopsToggle").performClick()
            stop("stopAhead", "08:06 Gottesweg").performScrollTo().assertIsDisplayed()
            stop("stopAhead", "08:15 Friesenplatz").performScrollTo().assertIsDisplayed()
        }
        try {
            compose.waitUntil(5_000) { asked.isNotEmpty() }
            fixes.trySend(LocationOutcome.Fix(home, 8f, false))
            waitForText("maneuverText", "Zur Haltestelle Zollstockgürtel")
            compose.onNodeWithTag("timelineSheet").assertDoesNotExist()
            compose.onNodeWithTag("showTimeline").performClick()
            compose.onNodeWithTag("timelineSheet").assertIsDisplayed()
            markerSays("Aktuell: zu Fuß zur Haltestelle Zollstockgürtel, noch 100 m")
            marker().assertIsDisplayed()
            // Live times from the guidance, not the planned ones: the tram leaves a minute late.
            compose.onAllNodes(
                hasTestTag("stopTime") and hasText("08:04 ab Zollstockgürtel ·\u00A0Gleis 1 ·\u00A01\u00A0Min. später", substring = true),
                useUnmergedTree = true
            )
                .assertCountEquals(1)
            compose.onNodeWithTag("passedStops", useUnmergedTree = true).assertDoesNotExist()

            fixes.trySend(LocationOutcome.Fix(stopPoint, 8f, false))
            markerSays("Aktuell: an der Haltestelle Zollstockgürtel, Stadtbahn 12 fährt um 08:04, Gleis 1")
            compose.onNodeWithTag("legBehind", useUnmergedTree = true).inColumn().assertIsDisplayed()
            compose.onNodeWithTag("stopsToggle").performScrollTo().performClick()
            stop("stopAhead", "08:07 Gottesweg").performScrollTo().assertIsDisplayed()
            stop("stopAhead", "08:16 Friesenplatz").performScrollTo().assertIsDisplayed()

            now = at(8, 5)
            fixes.trySend(LocationOutcome.Fix(at0805, 8f, false))
            markerSays("Aktuell: Fahrt mit Stadtbahn 12, noch 3 Halte bis Ebertplatz")
            compose.onNodeWithTag("timelineSheet").assertIsDisplayed()
            compose.onAllNodesWithTag("stopAhead", useUnmergedTree = true).assertCountEquals(2)
            compose.onNodeWithTag("stopPassed", useUnmergedTree = true).assertDoesNotExist()
            assertTrue(marker().getUnclippedBoundsInRoot().bottom <= stop("stopAhead", "Gottesweg").getUnclippedBoundsInRoot().top)

            // Past Friesenplatz by the position: both stops are behind, the marker sits between them and Ebertplatz.
            now = at(8, 17)
            fixes.trySend(LocationOutcome.Fix(at0817, 8f, false))
            markerSays("Aktuell: Fahrt mit Stadtbahn 12, nächste Haltestelle aussteigen: Ebertplatz")
            compose.onAllNodesWithTag("stopPassed", useUnmergedTree = true).assertCountEquals(2)
            assertTrue(marker().getUnclippedBoundsInRoot().top >= stop("stopPassed", "Friesenplatz").getUnclippedBoundsInRoot().bottom)
            assertTrue(marker().getUnclippedBoundsInRoot().bottom <= stop("stopTime", "an Ebertplatz").getUnclippedBoundsInRoot().top)
            marker().assertIsDisplayed()

            compose.onNodeWithTag("closeTimeline").performClick()
            compose.onNodeWithTag("timelineSheet").assertDoesNotExist()
            compose.onNodeWithTag("showTimeline").performClick()
            compose.onNodeWithTag("timelineSheet").assertIsDisplayed()
            // The back key closes the course, not the guidance.
            androidx.test.espresso.Espresso.pressBack()
            compose.onNodeWithTag("timelineSheet").assertDoesNotExist()
            compose.onNodeWithTag("maneuver").assertIsDisplayed()
        } finally {
            scenario.close()
        }
    }

    private fun shell(command: String) = String(
        ParcelFileDescriptor.AutoCloseInputStream(
            InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
        ).use { it.readBytes() }
    ).trim()

    /** Across from 1.3 times the font size the departure row gives way to a message, the band and the foot. */
    private fun departureMayGiveWay() = largeFontAcross()

    /** Fails where [tag] is cut by the bottom of the message below the head, which then scrolls within itself. */
    private fun assertWholeInMessage(tag: String) {
        val message = compose.onNodeWithTag("guidanceMessage").fetchSemanticsNode().boundsInRoot
        val node = compose.onNodeWithTag(tag).fetchSemanticsNode()
        val bottom = node.positionInRoot.y + node.size.height
        assertTrue("$tag endet bei $bottom, Meldung bei ${message.bottom}", bottom <= message.bottom + 1)
    }

    /** The stops ahead in the vehicle: upright the short band, across the stops one below the other. */
    private fun stops() = compose.onNodeWithTag(if (across()) "stopColumn" else "nextStops")

    /**
     * At 1.3 times the font size the band of the next stops in the vehicle keeps the stop to get off at and the next stop whole;
     * the stop passed last makes room first, where before it was cut short ("Zollstockgü…").
     */
    @Test fun atLargerFontTheBandKeepsTheStopToGetOffAtWhole() {
        val fontScale = shell("settings get system font_scale").takeIf { it.isNotEmpty() && it != "null" } ?: "1.0"
        setFontScale("1.3", ::shell)
        try {
            val scenario = startGuidance()
            try {
                compose.waitUntil(5_000) { asked.isNotEmpty() }
                now = at(8, 5)
                fixes.trySend(LocationOutcome.Fix(at0805, 8f, false))
                waitForText("maneuverDistance", "Noch 3 Halte")
                stops().assertContentDescriptionEquals("Nächste Halte: Gottesweg, Friesenplatz. Aussteigen: Ebertplatz")
                // Upright the short band, across the stops one below the other: the same names, whole.
                val band = if (across()) "stopColumn" else "nextStops"
                compose.onNodeWithTag("${band}Exit", useUnmergedTree = true).assertTextEquals("Ebertplatz")
                cutShort("${band}Exit")?.let { fail("Ausstieg gekürzt: $it") }
                // In the order they stand: the row holding the vehicle is drawn over its neighbours, which also moves it last among them.
                val down = across()
                val between = compose.onAllNodesWithTag("${band}Stop", useUnmergedTree = true).fetchSemanticsNodes()
                    .sortedBy { if (down) it.positionInRoot.y else it.positionInRoot.x }
                assertEquals("Gottesweg", between.first().config[androidx.compose.ui.semantics.SemanticsProperties.Text].joinToString())
                cutShort(between.first())?.let { fail("Nächster Halt gekürzt: $it") }
                // The passed stop is either gone or whole, never "Zollstockgü…".
                if (compose.onAllNodesWithTag("${band}Passed", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()) {
                    cutShort("${band}Passed")?.let { fail("Gefahrener Halt gekürzt: $it") }
                }
                // Across, the exit is in view without scrolling, and the foot with the arrival and "Beenden" stays below the rows.
                assertWholeInView("${band}Exit")
                if (across()) {
                    val rows = rowsArea()
                    val window = compose.onNodeWithTag("guidanceColumn").fetchSemanticsNode().boundsInRoot
                    listOf("navigationArrival", "stopNavigation").forEach { tag ->
                        val node = compose.onNodeWithTag(tag).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
                        assertTrue(
                            "$tag $node nicht ganz unter den Zeilen $rows in $window",
                            node.top >= rows.second - 1 && node.bottom <= window.bottom + 1
                        )
                    }
                    // At 1.3 times the font size the head still stands whole above the rows, at the upright size where needed.
                    assertWholeOnScreen("maneuverDistance")
                }
            } finally {
                scenario.close()
            }
        } finally {
            setFontScale(fontScale, ::shell)
        }
    }

    /**
     * The current step stays in view with the open course: upright the head above it; across, where the course takes the whole
     * column below the status bar, where the rider is in the course, whole, with its close button fixed above it.
     */
    private fun assertTheStepInViewWithTheCourse(scenario: ActivityScenario<MainActivity>) {
        if (across()) {
            compose.onAllNodesWithTag("maneuver").assertCountEquals(0)
            compose.onAllNodesWithTag("guidanceFoot").assertCountEquals(0)
            val sheet = compose.onNodeWithTag("timelineSheet").fetchSemanticsNode().positionInRoot.y
            assertTrue("Verlauf beginnt bei $sheet unter der Statusleiste", sheet >= statusBarHeight(scenario) - 1)
            assertWholeInView("hereMarker")
            compose.onNode(hasTestTag("closeTimeline") and !hasAnyAncestor(hasTestTag("timeline"))).assertIsDisplayed()
            return
        }
        assertTrue(
            compose.onNodeWithTag("maneuver").getUnclippedBoundsInRoot().bottom <=
                compose.onNodeWithTag("timelineSheet").getUnclippedBoundsInRoot().top
        )
    }

    /**
     * Across, the departure strip stands whole above the foot, its delay included: where it does not fit below the head, the head
     * scrolls with it, while the band stays in the foot.
     */
    private fun assertTheDelayStandsAboveTheFoot() {
        compose.waitForIdle()
        compose.onNodeWithTag("guidanceBand").assertIsDisplayed()
        compose.onNodeWithTag("thenManeuver").inColumn()
        compose.waitForIdle()
        val later = compose.onNodeWithTag("departureCountdown", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val foot = compose.onNodeWithTag("guidanceFoot").getUnclippedBoundsInRoot()
        assertTrue("„später“ $later, Fuß $foot", later.bottom <= foot.top)
        cutShort("departureCountdown")?.let { fail("Verspätung gekürzt: $it") }
    }

    /**
     * At twice the font size the time of arrival stays on one line, and the open course leaves the current step in view: upright
     * below the head, across in the course that takes the column.
     */
    @Test fun atTwiceTheFontSizeTheCourseLeavesTheStepAndTheArrivalReadable() {
        val fontScale = shell("settings get system font_scale").takeIf { it.isNotEmpty() && it != "null" } ?: "1.0"
        setFontScale("2.0", ::shell)
        try {
            val scenario = startGuidance()
            try {
                compose.waitUntil(5_000) { asked.isNotEmpty() }
                fixes.trySend(LocationOutcome.Fix(home, 8f, false))
                waitForText("maneuverText", "Zur Haltestelle Zollstockgürtel")
                if (across()) assertTheDelayStandsAboveTheFoot()
                assertEquals(1, lineCount("navigationArrival"))
                cutShort("navigationArrival")?.let { fail("Ankunft gekürzt: $it") }
                compose.onNodeWithTag("navigationArrival").assertTextEquals("08:24")
                // What remains below the arrival stands whole, wrapped below it where it must.
                compose.onNodeWithTag("navigationRemaining", useUnmergedTree = true).assertTextContains("Min.", substring = true)
                cutShort("navigationRemaining")?.let { fail("Restzeit gekürzt: $it") }
                assertTheFootControlsKeepTheirWords()
                compose.onNodeWithTag("showTimeline").inColumn().performClick()
                compose.onNodeWithTag("timelineSheet").inColumn().assertIsDisplayed()
                assertTheStepInViewWithTheCourse(scenario)
                // Upright the foot stays below the open steps; across they cover it.
                if (!across()) assertTheFootControlsKeepTheirWords()
                // The search by hand stands at the top of the open steps, and the course below it keeps a height of its own.
                compose.onNodeWithTag("replanTransit").inColumn().assertIsDisplayed()
                compose.onNodeWithTag("timeline").inColumn().assertIsDisplayed()
            } finally {
                scenario.close()
            }
        } finally {
            setFontScale(fontScale, ::shell)
        }
    }

    /**
     * The filled button takes the ride of [line] with its verb, whole: "Linie 18 nehmen" at the usual font; where that does not
     * fit beside "Andere" (large fonts across) "18 nehmen".
     */
    private fun assertTakes(line: String): SemanticsNodeInteraction {
        val take = compose.onNodeWithTag("takeOffer")
        val said = take.fetchSemanticsNode().config[SemanticsProperties.Text].joinToString(" ") { it.text }
        val scale = InstrumentationRegistry.getInstrumentation().targetContext.resources.configuration.fontScale
        val allowed = if (scale <= 1f) setOf("Linie $line nehmen") else setOf("Linie $line nehmen", "$line nehmen")
        assertTrue("Knopf sagt „$said“, erwartet eins von $allowed", said in allowed)
        compose.onNode(hasText(said) and hasAnyAncestor(hasTestTag("takeOffer")), useUnmergedTree = true).fetchSemanticsNode()
            .let(::cutShort)?.let { fail("„$said“ gekürzt: $it") }
        return take
    }

    /**
     * At a larger font the rows of facts wrap: in the vehicle, at „Gleich aussteigen“ and in the open steps no line begins or
     * ends with „·“; the dot goes where the line wraps.
     */
    @Test fun atALargerFontNoLineBeginsOrEndsWithTheDot() {
        val fontScale = shell("settings get system font_scale").takeIf { it.isNotEmpty() && it != "null" } ?: "1.0"
        setFontScale("1.3", ::shell)
        try {
            val scenario = startGuidance()
            val wrapped = mutableSetOf<String>()
            try {
                compose.waitUntil(5_000) { asked.isNotEmpty() }
                fixes.trySend(LocationOutcome.Fix(home, 8f, false))
                waitForText("maneuverText", "Zur Haltestelle Zollstockgürtel")
                assertNoDotAtBreakIn(scenario, wrapped)

                now = at(8, 5)
                fixes.trySend(LocationOutcome.Fix(at0805, 8f, false))
                waitForText("maneuverDistance", "Noch 3 Halte")
                assertNoDotAtBreakIn(scenario, wrapped)
                compose.onNodeWithTag("showTimeline").inColumn().performClick()
                compose.onNodeWithTag("timelineSheet").inColumn().assertIsDisplayed()
                assertNoDotAtBreakIn(scenario, wrapped)
                compose.onNodeWithTag("closeTimeline").inColumn().performClick()

                now = at(8, 21)
                fixes.trySend(LocationOutcome.Fix(at0821, 8f, false))
                waitForText("maneuverDistance", "Gleich aussteigen")
                compose.onNodeWithTag("maneuverText").assertTextEquals("Nächster Halt: Ebertplatz ·\u00A008:23 ·\u00A0dein Ziel")
                assertNoDotAtBreakIn(scenario, wrapped)
                // Without a wrapped row of facts the checks above would hold for any joining.
                assertTrue("kein Text mit „·“ bricht um", wrapped.isNotEmpty())
            } finally {
                scenario.close()
            }
        } finally {
            setFontScale(fontScale, ::shell)
        }
    }

    /** No line on screen begins or ends with „·“; texts joined by it that wrap onto more lines are added to [wrapped]. */
    private fun assertNoDotAtBreakIn(scenario: ActivityScenario<MainActivity>, wrapped: MutableSet<String>) {
        compose.waitForIdle()
        lateinit var activity: MainActivity
        scenario.onActivity { activity = it }
        assertNoDotAtBreak(activity)
        compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), useUnmergedTree = true)
            .fetchSemanticsNodes()
            .flatMap { node ->
                mutableListOf<TextLayoutResult>().also {
                    node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(
                        it
                    )
                }
            }
            .filter { layout -> layout.lineCount > 1 && layout.layoutInput.text.text.let { "·" in it || "\n" in it } }
            .forEach { wrapped += it.layoutInput.text.text }
    }

    private fun waitForNotification(title: String) = compose.waitUntil(5_000) {
        application.getSystemService(NotificationManager::class.java).activeNotifications.firstOrNull()?.notification
            ?.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.contains(title) == true
    }

    /**
     * Reaching the stop on foot must not end the foreground service. Without it Android 17 silences the announcements of
     * the wait and the ride while the screen is off. 45 m is precise enough for the walk's navigator, not to leave the walk.
     */
    @Test fun theNavigationServiceStaysFromTheWalkToTheRide() {
        val scenario = startGuidance()
        try {
            waitForNotification("Zur Haltestelle Zollstockgürtel")
            fixes.trySend(LocationOutcome.Fix(stopPoint, 45f, false))
            compose.waitUntil(5_000) {
                (application.navigation.state.value?.transit?.stage as? TransitStage.Walk)?.progress?.arrived == true
            }
            // The service reads the state on the main thread; sent at once, the next fix conflates this state away before it looks.
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            fixes.trySend(LocationOutcome.Fix(stopPoint, 8f, false))
            waitForText("maneuverText", "Richtung Merkenich ·\u00A0Gleis\u00A01")
            waitForNotification("Stadtbahn 12 um 08:04")
        } finally {
            scenario.close()
        }
    }

    /**
     * A cancelled tram is a break: it stands in the head on the banner with its pill and "fällt aus" until the replacement is taken;
     * below it the offer, at the thumb "Linie 16 nehmen". The guidance already leads to the replacement, its arrival named as
     * offered; "nehmen" takes it, and head, offer and foot return to the plain step.
     */
    @Test fun aCancelledRideIsOfferedAReplacementTakenWithNehmen() {
        cancelled = setOf("nv:t1")
        replacement = later()
        val scenario = startGuidance()
        try {
            val palette = paletteOf(scenario)
            fixes.trySend(LocationOutcome.Fix(home, 8f, false))
            waitForText("maneuverDistance", "fällt aus")
            waitForHead(palette.banner.toArgb(), "beim Ausfall")
            lineNumberIn("maneuver", "12").assertIsDisplayed()
            val large = fontScaleOf(scenario) >= LARGE_FONT
            waitForTheOffer()
            if (!headLineGaveWayToTheOffer()) assertTheHeadSaysWhichRideIsCancelled()
            // Searched again from the own position, and said in one go: the break, then the offer.
            assertEquals(home, searches.last())
            assertTrue(
                said.joinToString { it.text },
                said.any { it.text.startsWith("Stadtbahn 12 fällt aus. Stattdessen Linie 16 in 1") && "Minuten ab Gleis 1." in it.text }
            )
            compose.onNodeWithTag("offerLabel").assertTextEquals("Stattdessen")
            lineNumberIn("offerDeparture", "16").assertIsDisplayed()
            compose.onNodeWithTag("offerWhere").assertTextContains("ab Zollstockgürtel, Gleis", substring = true)
            compose.onNodeWithTag("dismissReplan").assertDoesNotExist()
            compose.onNodeWithTag("otherOffers").assertTextEquals("Andere")
            // Until it is taken the arrival is the offered one, named as such; where the line does not fit, and always across and at
            // large fonts, shortened to what the change costs, as the line stands in the button and the offer already. TalkBack
            // hears the whole phrase where the room allows it.
            compose.onNodeWithTag("navigationRemaining").let {
                assertEquals(1, lineCount("navigationRemaining"))
                it.assertTextContains("statt 08:2", substring = true)
                it.assertContentDescriptionContains("mit Linie 16 ·\u00A0statt 08:2", substring = true)
                if (across() || large) {
                    compose.onAllNodes(
                        hasTestTag("navigationRemaining") and hasText("Linie", substring = true)
                    ).assertCountEquals(0)
                }
            }
            assertNoOfferChip(scenario)
            // The offered 16 runs on the cancelled 12's track and covers it: no struck pill there, head and band carry the 12.
            assertEquals("Pillen auf der Karte", setOf("16" to LineState.OFFERED.name), routePills(scenario, 1))
            assertRouteMarksClearOfTheControls(scenario)

            // Offered, not taken: the offer is the 16's only departure on screen, no strip in its line colour above it.
            compose.onAllNodesWithTag("thenManeuver").assertCountEquals(0)
            compose.onAllNodesWithTag("transferNext").assertCountEquals(0)

            assertTakes("16").inColumn().performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("replanOffer").fetchSemanticsNodes().isEmpty() }
            waitForText("maneuverText", "Zur Haltestelle Zollstockgürtel")
            compose.onAllNodes(hasTestTag("maneuverDistance") and hasText("fällt aus", substring = true)).assertCountEquals(0)
            // The live data of the new tram is asked at once: a minute late.
            waitForText("thenManeuver", "08:14 statt 08:13 ab Zollstockgürtel, Gleis\u00A01")
            lineNumberIn("thenManeuver", "16").assertIsDisplayed()
            // Taken: the arrival of the new connection, by the timetable 08:33 and a minute late by the live data, and how long.
            compose.onNodeWithTag("navigationArrival").assertTextEquals("08:34")
            compose.onNodeWithTag("navigationRemaining").assertTextContains("noch", substring = true)
            assertEquals(listOf("16"), application.navigation.state.value!!.connection!!.rides.map { it.line })
            assertEquals(null, application.navigation.state.value!!.replan)
            assertRouteMarksClearOfTheControls(scenario)
        } finally {
            scenario.close()
        }
    }

    /**
     * A tram missed at the stop is a lost connection: "schaffst du nicht" in the head with why, "Stattdessen" above the offer.
     * "Andere" opens the connections found; taking one of them is the same as "nehmen".
     */
    @Test fun aMissedRideOffersAReplacementAndAnotherIsTakenFromAndere() {
        replacement = later()
        // The tram 16 ten minutes after the offered one, which "Andere" lists.
        alternatives = listOf(
            later().let { offered ->
                fun i(hour: Int, minute: Int): Instant = at(hour, minute).toInstant()
                offered.copy(
                    arrival = i(8, 43),
                    legs = listOf(
                        offered.legs[0].copy(arrival = i(8, 23)),
                        offered.legs[1].copy(departure = i(8, 23), arrival = i(8, 42), trip = "nv:t10"),
                        offered.legs[2].copy(departure = i(8, 42), arrival = i(8, 43))
                    )
                )
            }
        )
        val scenario = startGuidance()
        try {
            fixes.trySend(LocationOutcome.Fix(stopPoint, 8f, false))
            waitForText("maneuverText", "Richtung Merkenich ·\u00A0Gleis\u00A01")
            now = at(8, 10)
            fixes.trySend(LocationOutcome.Fix(stopPoint, 8f, false))
            waitForText("maneuverDistance", "schaffst du nicht")
            lineNumberIn("maneuver", "12").assertIsDisplayed()
            // Upright at the usual font the words step down rather than leave one alone on a second line; larger, nothing is cut.
            if (!across() && shownFontScale() <= 1f) assertEquals(1, lineCount("maneuverDistance"))
            assertEquals(null, cutShort("maneuverDistance"))
            // Where the phrase does not fit beside sign and pill it moves whole below them: never one of its words alone on a line.
            assertEquals(null, compose.loneWordOfThePhrase())
            waitForTheOffer()
            if (!headLineGaveWayToTheOffer()) {
                compose.onNodeWithTag("maneuverText").assertTextEquals("Die 12 ist ohne dich abgefahren.")
            }
            assertEquals(stopPoint, searches.last())
            compose.onNodeWithTag("offerLabel").assertTextEquals("Stattdessen")
            assertTakes("16")
            compose.onNodeWithTag("replanOption").assertDoesNotExist()
            compose.onNodeWithTag("otherOffers").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "zu"))
            assertEdgedButtonLooks("otherOffers", enabled = true, paletteOf(scenario))

            compose.onNodeWithTag("otherOffers").inColumn().performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("replanOption").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("otherOffers").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "offen"))
            // The further replacement speaks the offer's language: where it leaves, and the offer's verb on an edge button.
            compose.onNodeWithTag("replanOptionWhere", useUnmergedTree = true).assertTextContains("ab Zollstockgürtel", substring = true)
            // Each in the offer's whole form: the way to its stop, and within half an hour whether that way is enough.
            val options = compose.onAllNodesWithTag("replanOption").fetchSemanticsNodes().size
            compose.onAllNodes(hasTestTag("replanOptionWhere") and hasText("Fußweg", substring = true), useUnmergedTree = true)
                .assertCountEquals(options)
            compose.onAllNodes(hasTestTag("departureState") and hasAnyAncestor(hasTestTag("replanOption")), useUnmergedTree = true)
                .assertCountEquals(options)
            compose.onNodeWithTag("adoptConnection").inColumn().assertTextEquals("Linie 16 nehmen")
            val take = compose.onNodeWithTag("adoptConnection").fetchSemanticsNode()
            assertTrue("button ${take.size.height} px high", take.size.height >= 48 * take.layoutInfo.density.density - 1)
            compose.onAllNodes(hasText("Übernehmen", substring = true), useUnmergedTree = true).assertCountEquals(0)
            compose.onNodeWithTag("adoptConnection").inColumn().performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("replanOffer").fetchSemanticsNodes().isEmpty() }
            waitForText("maneuverText", "Richtung Niehl")
            compose.onAllNodes(hasTestTag("maneuverDistance") and hasText("schaffst du nicht", substring = true)).assertCountEquals(0)
            compose.onNodeWithTag("navigationRemaining").assertTextContains("noch", substring = true)
            assertEquals(listOf("16"), application.navigation.state.value!!.connection!!.rides.map { it.line })
            assertEquals(listOf("nv:t10"), application.navigation.state.value!!.connection!!.rides.map { it.trip })
        } finally {
            scenario.close()
        }
    }

    /**
     * With nothing sooner than in three quarters of an hour the offer says so, gives the clock time instead of minutes and when
     * to set off at the latest; "nehmen" takes it like any other.
     */
    @Test fun aReplacementMuchLaterSaysNothingRunsSoonerAndWhenToSetOff() {
        cancelled = setOf("nv:t1")
        replacement = later().let { offered ->
            fun i(hour: Int, minute: Int): Instant = at(hour, minute).toInstant()
            offered.copy(
                departure = i(8, 40),
                arrival = i(9, 5),
                legs = listOf(
                    offered.legs[0].copy(departure = i(8, 40), arrival = i(8, 45)),
                    offered.legs[1].copy(departure = i(8, 45), arrival = i(9, 4)),
                    offered.legs[2].copy(departure = i(9, 4), arrival = i(9, 5))
                )
            )
        }
        val scenario = startGuidance()
        try {
            fixes.trySend(LocationOutcome.Fix(home, 8f, false))
            waitForText("maneuverDistance", "fällt aus")
            compose.onNodeWithTag("offerLabel").assertTextEquals("Stattdessen ·\u00A0nichts fährt früher")
            compose.onNodeWithTag("offerDeparture").assertTextContains("um 08:4", substring = true)
            if (offerKeepsOnlyItsDeparture()) {
                assertOfferLeavesFrom("ab Zollstockgürtel")
            } else {
                compose.onNodeWithTag("offerLeaveBy").assertTextContains("Losgehen spätestens 08:4", substring = true)
            }
            assertTrue(said.joinToString { it.text }, said.any { "Stattdessen Linie 16 um 08:4" in it.text })

            compose.onNodeWithTag("takeOffer").inColumn().performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("replanOffer").fetchSemanticsNodes().isEmpty() }
            compose.onAllNodes(hasTestTag("maneuverDistance") and hasText("fällt aus", substring = true)).assertCountEquals(0)
            compose.onNodeWithTag("navigationArrival").assertTextContains("09:0", substring = true)
            compose.onNodeWithTag("navigationRemaining").assertTextContains("noch", substring = true)
        } finally {
            scenario.close()
        }
    }

    /**
     * With the tram cancelled and no other connection, nothing on screen says it still runs: its departure is struck through,
     * without minutes to it or punctuality, also for TalkBack; the band says so; and no time of arrival is given.
     */
    @Test fun aCancelledRideWithoutANewConnectionNoLongerStandsAsIfItRan() {
        cancelled = setOf("nv:t1")
        val scenario = startGuidance()
        try {
            fixes.trySend(LocationOutcome.Fix(home, 8f, false))
            waitForText("replanFailure", "Keine andere Verbindung gefunden.")
            compose.onNodeWithTag("maneuverDistance").assertTextEquals("fällt aus")
            // Across at a large font the departure row gives way to the message, the band and the foot.
            if (!departureMayGiveWay() || compose.onAllNodesWithTag("thenManeuver").fetchSemanticsNodes().isNotEmpty()) {
                val departure = compose.onNodeWithTag("thenManeuver").inColumn().assertIsDisplayed()
                departure.assertTextContains("ab Zollstockgürtel 08:04", substring = true)
                val texts = departure.fetchSemanticsNode().config[SemanticsProperties.Text]
                assertTrue("Noch Minuten bis zur Abfahrt: $texts", texts.none { "Min." in it.text })
                assertTrue(
                    "Abfahrt nicht durchgestrichen: $texts",
                    texts.any { text ->
                        text.spanStyles.any {
                            it.item.textDecoration == TextDecoration.LineThrough && it.start == 0 && it.end == text.length
                        }
                    }
                )
                departure.assert(
                    SemanticsMatcher("TalkBack hört „fällt aus“") { node ->
                        node.config.getOrNull(
                            SemanticsProperties.ContentDescription
                        ).orEmpty().any { it.endsWith("Stadtbahn 12 fällt aus.") }
                    }
                )
            }
            compose.onNodeWithTag("departurePunctuality", useUnmergedTree = true).assertDoesNotExist()
            // The head's pill is the cancelled one, struck, not the plain outline of a lost ride.
            assertStruck12In("maneuver").assertIsDisplayed()
            // The band above the controls stands across as upright; only across above font scale 1.3 it may go for the message.
            val bands = compose.onAllNodes(hasTestTag("lineBand") and hasAnyAncestor(hasTestTag("guidanceBand")))
            val bandGone = aboveLargeFontAcross() && bands.fetchSemanticsNodes().isEmpty()
            if (bandGone) {
                compose.onNodeWithTag("maneuverText").assertDoesNotExist()
            } else {
                bands.assertCountEquals(1)
                assertStruck12In("guidanceBand").assertIsDisplayed()
                bands.fetchSemanticsNodes().forEach { node ->
                    assertTrue(
                        "Band sagt nicht „fällt aus“",
                        node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any {
                            it.endsWith("Stadtbahn 12 fällt aus.")
                        }
                    )
                }
            }
            // The message carries the new search; the foot does not offer it a second time.
            compose.onNodeWithTag("replanTransit").assertDoesNotExist()
            compose.onNodeWithTag("navigationArrival").assertContentDescriptionEquals("Ankunft offen")
            // The open arrival is one phrase on one line, not a word above another.
            compose.onNodeWithTag("navigationArrival").assertTextEquals("Ankunft offen")
            assertEquals(1, lineCount("navigationArrival"))
            cutShort("navigationArrival")?.let { fail("Ankunft offen gekürzt: $it") }
            // Beside it the controls keep their row, as beside a time of arrival.
            val arrival = compose.onNodeWithTag("navigationArrival").getUnclippedBoundsInRoot()
            val stop = compose.onNodeWithTag("stopNavigation").getUnclippedBoundsInRoot()
            assertTrue("Knöpfe umgebrochen: Ankunft $arrival, Beenden $stop", stop.top < arrival.bottom && stop.bottom > arrival.top)
            compose.onNodeWithTag("navigationRemaining").assertDoesNotExist()
            compose.onAllNodes(hasText("08:24") or hasText("08:23") or hasText("noch", substring = true)).assertCountEquals(0)
            // On the map the tram is thin and grey with its cancelled pill, as the way after it; the walk to its stop leads nowhere
            // now and is grey dots like it, none in ink. No layer of the route is dashed.
            val map = compose.loadedMap(scenario)
            val drawn = java.util.concurrent.atomic.AtomicReference<Map<String, Set<String?>>>()
            val pills = java.util.concurrent.atomic.AtomicReference<Set<Pair<String?, String?>>>()
            // The cancelled pill stands on its thin track where the free map has room for it; on a map too small for that, as
            // upright at 2.0, the head and the row carry the line and the map has no pill.
            val allowed = java.util.concurrent.atomic.AtomicReference<CancelledPill>()
            val settled = runCatching {
                compose.waitUntil(10_000) {
                    val (mapBounds, head, foot) = guidanceBounds()
                    scenario.onActivity { activity ->
                        val view = findMapView(activity.window.decorView)!!
                        val screen = android.graphics.RectF(0f, 0f, view.width.toFloat(), view.height.toFloat())
                        drawn.set(
                            listOf(ROUTE_LINE, WALKED_ROUTE, WALK_ROUTE).associateWith { layer ->
                                map.queryRenderedFeatures(screen, layer).map { it.getStringProperty(LOOK) }.toSet()
                            }
                        )
                        pills.set(
                            map.queryRenderedFeatures(
                                screen,
                                ROUTE_PILLS,
                                BOARDING_PILL
                            ).map { it.getStringProperty("label") to it.getStringProperty("state") }.toSet()
                        )
                        allowed.set(cancelledPillsAllowed(activity, map, freeMap(activity, mapBounds, head, foot), home))
                    }
                    listOf(ROUTE_LINE, WALKED_ROUTE).all { drawn.get()[it]!!.isNotEmpty() } && allowed.get().allows(pills.get())
                }
            }
            assertEquals("Strecken auf der Karte", setOf(RouteLook.CANCELLED.name), drawn.get()[ROUTE_LINE])
            assertEquals("Fußweg zur ausgefallenen Fahrt", setOf(RouteLook.WALKED.name), drawn.get()[WALKED_ROUTE])
            assertEquals("Fußweg in Tinte", emptySet<String?>(), drawn.get()[WALK_ROUTE])
            assertTrue(
                "Pille auf der Strecke: ${pills.get()}, nötig ${allowed.get()?.required}, möglich ${allowed.get()?.possible}, " +
                    "${allowed.get()?.measured}",
                settled.isSuccess
            )
            scenario.onActivity {
                listOf(ROUTE_CASING, ROUTE_LINE, CAR_CORE, WALK_ROUTE, WALKED_ROUTE).forEach { id ->
                    val dashes = (map.style!!.getLayer(id) as org.maplibre.android.style.layers.LineLayer).lineDasharray.value
                    assertTrue("$id gestrichelt: ${dashes?.toList()}", dashes == null || dashes.isEmpty())
                }
            }
        } finally {
            scenario.close()
        }
    }

    @Test fun inTheTramTheRestOfTheWayIsSearchedByHandFromTheStopToGetOffAt() {
        replacement = fromEbertplatz()
        val scenario = startGuidance()
        try {
            fixes.trySend(LocationOutcome.Fix(stopPoint, 8f, false))
            waitForText("maneuverText", "Richtung Merkenich ·\u00A0Gleis\u00A01")
            now = at(8, 5)
            fixes.trySend(LocationOutcome.Fix(at0805, 8f, false))
            waitForText("maneuverDistance", "Noch 3 Halte")
            // The search by hand sits at the top of the steps, not in the foot.
            compose.onNodeWithTag("replanTransit").assertDoesNotExist()
            compose.onNodeWithText("Schritte", useUnmergedTree = true).performClick()
            // The course opens where the rider is: "Du bist hier" whole between head and foot, upright and across.
            assertWholeInView("hereMarker")
            compose.onNodeWithTag("replanTransit").inColumn().assertIsDisplayed().assertTextEquals("Andere Verbindungen").performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("replanOffer").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("timelineSheet").assertDoesNotExist()
            // From Ebertplatz, where the tram arrives; the planned connection itself is no other one and not offered. Found by hand
            // the tram 12 still runs: no break in the head, the offer can be put aside.
            assertEquals(end, searches.last())
            compose.onNodeWithTag("offerLabel").assertTextEquals("Stattdessen")
            compose.onNodeWithTag("dismissReplan").assertTextEquals("Alte behalten")
            if (across()) assertWholeInMessage("dismissReplan")
            compose.onNodeWithTag("otherOffers").assertIsNotEnabled()
            // With no others it also looks like it cannot be pressed: a faint edge and no label in the ink of one that can.
            assertEdgedButtonLooks("otherOffers", enabled = false, paletteOf(scenario))
            assertTakes("16").inColumn().performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("replanOffer").fetchSemanticsNodes().isEmpty() }
            // The tram 12 stays ahead; the guidance counts its stops on.
            compose.onNodeWithTag("maneuverDistance").assertTextContains("Halte", substring = true)
            assertTrue(said.last().text, said.last().text.startsWith("Neue Verbindung, Ankunft 08:33."))
            assertEquals(listOf("12", "16"), application.navigation.state.value!!.connection!!.rides.map { it.line })
            // The tram 12 arrives at 08:23, before the 16 leaves: nothing to warn about.
            compose.onNodeWithTag("transitProblem").assertDoesNotExist()

            // Before getting off, the departure of the 16 in one row: minutes to it, its time and platform, and whether the
            // transfer is enough by the transfer rule: both rides a minute late, 4 minutes from the 12's arrival to the 16 and
            // no walk between leave more than the rule's 3.
            now = at(8, 21)
            fixes.trySend(LocationOutcome.Fix(at0821, 8f, false))
            waitForText("maneuverDistance", "Gleich aussteigen")
            waitForText("transferNext", "in\u00A06\u00A0Min.")
            compose.onNodeWithTag("transferNext").assertTextContains("08:27", substring = true)
            compose.onNodeWithTag("transferNext").assertTextContains("reicht")
            lineNumberIn("transferNext", "16").assertIsDisplayed()
            // The transfer is in view whole, also across in the short column.
            assertWholeInView("transferNext")
        } finally {
            scenario.close()
        }
    }

    /**
     * With nothing found the break still ends in a next step: "Erneut suchen", the screen's one filled button, searches again;
     * "Andere Wege" beside it ends the guidance and opens the planning to the same destination from here. The ride that is
     * gone keeps its cancelled pill in the row.
     */
    @Test fun withoutAnotherConnectionTheRiderSearchesAgainOrPlansOtherWays() {
        cancelled = setOf("nv:t1")
        val scenario = startGuidance()
        try {
            fixes.trySend(LocationOutcome.Fix(home, 8f, false))
            waitForText("replanFailure", "Keine andere Verbindung gefunden.")
            compose.onNodeWithTag("maneuverDistance").assertTextEquals("fällt aus")
            assertTrue(said.any { it.text == "Stadtbahn 12 fällt aus. Gerade keine neue Verbindung gefunden." })
            compose.onNodeWithTag("dismissReplan").assertDoesNotExist()
            compose.onNodeWithTag("searchAgain").assertDoesNotExist()
            compose.onNodeWithTag("strandedStop").assertDoesNotExist()
            // Both at the thumb, in view without scrolling, also across in the short column: side by side where both labels fit,
            // else stacked with the filled one on top. „Andere Wege“ is wider than the „Beenden“ before it, so across at 1.3 the
            // two no longer fit side by side; either way no label is cut.
            val again = compose.onNodeWithTag("replanConnection").assertTextEquals("Erneut suchen").getUnclippedBoundsInRoot()
            val other = compose.onNodeWithTag("otherWays").assertTextEquals("Andere Wege").getUnclippedBoundsInRoot()
            assertTrue(
                "Knöpfe weder nebeneinander noch übereinander: $again $other",
                (again.top == other.top && again.right <= other.left) || again.bottom <= other.top
            )
            for ((tag, label) in listOf("replanConnection" to "Erneut suchen", "otherWays" to "Andere Wege")) {
                val text = compose.onNode(hasText(label) and hasAnyAncestor(hasTestTag(tag)), useUnmergedTree = true).fetchSemanticsNode()
                assertEquals("$label nicht ganz", null, cutShort(text))
            }
            assertWholeInView("replanConnection")
            assertWholeInView("otherWays")
            // The row of the ride that is gone shows the cancelled pill, struck, not the outline of a ride merely missed. Across
            // with the message the rows may give way as a whole; the band in the foot still shows the ride struck, and above font
            // scale 1.3, where the band may go as well, the head.
            assertStruck12In("maneuver").assertIsDisplayed()
            if (aboveLargeFontAcross() && compose.onAllNodesWithTag("guidanceBand").fetchSemanticsNodes().isEmpty()) {
                compose.onNodeWithTag("thenManeuver").assertDoesNotExist()
                compose.onNodeWithTag("maneuverText").assertDoesNotExist()
            } else if (across() && compose.onAllNodesWithTag("thenManeuver").fetchSemanticsNodes().isEmpty()) {
                compose.onNode(
                    hasTestTag("lineBand") and hasAnyAncestor(hasTestTag("guidanceBand")) and
                        hasContentDescription("Stadtbahn 12 fällt aus", substring = true),
                    useUnmergedTree = true
                ).assertIsDisplayed()
            } else {
                assertStruck12In("thenManeuver").assertIsDisplayed()
            }
            compose.onAllNodes(hasContentDescription("Linie 12, nicht mehr erreichbar"), useUnmergedTree = true).assertCountEquals(0)
            val before = searches.size
            compose.onNodeWithTag("replanConnection").inColumn().performClick()
            compose.waitUntil(5_000) { searches.size > before }
            waitForText("replanFailure", "Keine andere Verbindung gefunden.")
            val planned = searches.size
            compose.onNodeWithTag("otherWays").inColumn().performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("maneuver").fetchSemanticsNodes().isEmpty() }
            assertEquals(null, application.navigation.state.value)
            // The planning is open with its ways to choose from, for the same destination, from the position now.
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("modeSwitch").fetchSemanticsNodes().isNotEmpty() }
            // The header names the destination; its title sits inside the clickable header, which merges it.
            compose.onNodeWithTag("routeTitle", useUnmergedTree = true).assertTextContains("Köln Zoo", substring = true).assertIsDisplayed()
            // Bike and car stand at the thumb beside the transit field, each a way on of its own.
            compose.onNodeWithTag("modeSwitch").assertIsDisplayed()
            compose.onNodeWithTag("modeBicycle").assertIsDisplayed()
            compose.onNodeWithTag("modeCar").assertIsDisplayed()
            compose.waitUntil(10_000) { searches.size > planned }
        } finally {
            scenario.close()
        }
    }

    /** The chip shows while the camera is on its way to the rider; once it rests the stop lies in view and no chip stands. */
    private fun assertNoOfferChip(scenario: ActivityScenario<MainActivity>) {
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("offerChip", useUnmergedTree = true).fetchSemanticsNodes().isEmpty() }
        compose.waitForStillCamera(scenario, compose.loadedMap(scenario))
        compose.onNodeWithTag("offerChip", useUnmergedTree = true).assertDoesNotExist()
    }

    /** The one pill of the cancelled 12 inside the node tagged [tag], struck. */
    private fun assertStruck12In(tag: String) = compose.onAllNodes(
        hasContentDescription("Linie 12, fällt aus") and hasAnyAncestor(hasTestTag(tag)),
        useUnmergedTree = true
    ).assertCountEquals(1).onFirst()

    /** The line number [line] drawn inside the node tagged [tag]. */
    /** The pills the map draws on the route, once at least [count] of them are rendered: each line's label with its state. */
    private fun routePills(scenario: ActivityScenario<MainActivity>, count: Int): Set<Pair<String?, String?>> {
        val map = compose.loadedMap(scenario)
        val pills = java.util.concurrent.atomic.AtomicReference<Set<Pair<String?, String?>>>(emptySet())
        runCatching {
            compose.waitUntil(10_000) {
                scenario.onActivity { activity ->
                    val view = findMapView(activity.window.decorView)!!
                    val screen = android.graphics.RectF(0f, 0f, view.width.toFloat(), view.height.toFloat())
                    pills.set(
                        map.queryRenderedFeatures(screen, ROUTE_PILLS, BOARDING_PILL)
                            .map { it.getStringProperty("label") to it.getStringProperty("state") }
                            .toSet()
                    )
                }
                pills.get().size >= count
            }
        }
        return pills.get()
    }

    /** The colour of the head beside its text, at its right edge halfway down. */
    private fun headColour(): Int = compose.onNodeWithTag("maneuver").captureToImage().asAndroidBitmap().let {
        it.getPixel(it.width - 3, it.height / 2)
    }

    /**
     * The button [tag] with an edge is drawn as one that can be pressed (edge `control`, label in `text`) or as one that cannot
     * (edge `line`, no pixel in `text`). The edge is read at its left end halfway down, where the round end stands upright.
     */
    private fun assertEdgedButtonLooks(tag: String, enabled: Boolean, palette: Palette) {
        val image = compose.onNodeWithTag(tag).inColumn().captureToImage().asAndroidBitmap()
        val density = compose.onRoot().fetchSemanticsNode().layoutInfo.density.density
        val rim = image.getPixel((.5f * density).toInt(), image.height / 2)
        val edge = if (enabled) palette.control else palette.line
        assertTrue("$tag: Rand ${Integer.toHexString(rim)}", sameColour(rim, edge.toArgb()))
        val pixels = IntArray(image.width * image.height).also { image.getPixels(it, 0, image.width, 0, 0, image.width, image.height) }
        val ink = palette.text.toArgb()
        assertEquals("$tag: Beschriftung in Schriftfarbe", enabled, pixels.any { sameColour(it, ink) })
    }

    private fun sameColour(a: Int, b: Int) = listOf(16, 8, 0).all { kotlin.math.abs((a shr it and 0xff) - (b shr it and 0xff)) <= 3 }

    /** Waits until the head is filled with [rgb]. */
    private fun waitForHead(rgb: Int, what: String) {
        var seen = 0
        runCatching { compose.waitUntil(5_000) { headColour().also { seen = it }.let { sameColour(it, rgb) } } }
            .onFailure { throw AssertionError("Kopf $what: ${Integer.toHexString(seen)} statt ${Integer.toHexString(rgb)}", it) }
    }

    /** The low column moves the live time beside the countdown when the detail line gives way, which it may only without room. */
    private fun assertDepartureCountdown(countdown: String, clock: String) {
        val departure = compose.onNodeWithTag("departureCountdown", useUnmergedTree = true)
        val detail = compose.onNode(
            hasAnyAncestor(hasTestTag("thenManeuver")) and hasText(" statt ", substring = true),
            useUnmergedTree = true
        )
        val compact = aboveLargeFontAcross() && !detail.isDisplayed()
        if (compact) {
            // The detail line stands 3 dp below the countdown.
            val needed = detail.fetchSemanticsNode().size.height + with(compose.density) { 3.dp.toPx() }
            val free = roomAboveTheFoot("guidanceRows")
            assertTrue("Abfahrtszeile fehlt trotz Platz: $free frei, $needed nötig", free < needed)
        }
        departure.assertIsDisplayed().assertTextEquals(if (compact) "$countdown$SEP$clock" else countdown)
        cutShort("departureCountdown")?.let { fail(it) }
    }

    /** Across, the free height between [part] of the column and the foot, in pixels. */
    private fun roomAboveTheFoot(part: String) = compose.onNodeWithTag("guidanceFoot").fetchSemanticsNode().boundsInRoot.top -
        compose.onNodeWithTag(part).fetchSemanticsNode().boundsInRoot.bottom

    private fun bandHere() = compose.onNode(hasTestTag("bandHere") and hasAnyAncestor(hasTestTag("guidanceBand")), useUnmergedTree = true)

    /** The middle of the rider's marker above the line band at the bottom, and the bounds of the pill of [line] there. */
    private fun bandDot() = bandHere().getUnclippedBoundsInRoot().let { (it.left + it.right) / 2 }
    private fun bandPill(line: String) = lineNumberIn("guidanceBand", line).getUnclippedBoundsInRoot()

    /**
     * On foot and waiting at the stop the head is the ink banner, in the tram it takes the tram's line colour, and the rider's dot on
     * the line band at the bottom moves on with each stage: on the walk before the tram's pill, at its start while waiting, inside it
     * while riding, and further along it once the stops are passed.
     */
    @Test fun theHeadTakesTheLineColourAndTheDotMovesAlongTheBand() {
        val scenario = startGuidance()
        try {
            val palette = paletteOf(scenario)
            // At night the head is the line colour darkened by a quarter.
            val tram = 0xff000000.toInt() or LineColors(modeColor("TRAM"), 0).asHead(palette.dark).background
            compose.waitUntil(5_000) { asked.isNotEmpty() }
            fixes.trySend(LocationOutcome.Fix(home, 8f, false))
            waitForText("maneuverText", "Zur Haltestelle Zollstockgürtel")
            waitForHead(palette.banner.toArgb(), "zu Fuß")
            // The marker gives way to the departure detail on foot. It returns as soon as the wait begins.
            val walking = if (aboveLargeFontAcross()) {
                lineNumberIn("guidanceBand", "12").assertIsDisplayed()
                bandHere().assertDoesNotExist()
                null
            } else {
                bandDot().also { assertTrue("Punkt zu Fuß $it vor der 12 ${bandPill("12")}", it < bandPill("12").left) }
            }

            fixes.trySend(LocationOutcome.Fix(stopPoint, 8f, false))
            waitForText("maneuverText", "Richtung Merkenich ·\u00A0Gleis\u00A01")
            waitForHead(palette.banner.toArgb(), "an der Haltestelle")
            if (walking != null) compose.waitUntil(5_000) { bandDot() > walking }
            val waiting = bandDot()
            val boarding = bandPill("12").left
            assertTrue("Punkt an der Haltestelle $waiting am Anfang der 12 $boarding", waiting in boarding - 1.dp..boarding + 1.dp)

            now = at(8, 5)
            fixes.trySend(LocationOutcome.Fix(at0805, 8f, false))
            waitForText("maneuverDistance", "Noch 3 Halte")
            waitForHead(tram, "in der Bahn")
            compose.waitUntil(5_000) { bandDot() > waiting }
            val riding = bandDot()
            assertTrue(
                "Punkt in der Bahn $riding in der 12 ${bandPill("12")}",
                riding > bandPill("12").left && riding < bandPill("12").right
            )

            now = at(8, 21)
            fixes.trySend(LocationOutcome.Fix(at0821, 8f, false))
            waitForText("maneuverDistance", "Gleich aussteigen")
            compose.waitUntil(5_000) { bandDot() > riding }
            // Both stops between are behind: the dot stands in the last third of the pill, between Friesenplatz and Ebertplatz.
            val pill = bandPill("12")
            assertTrue(
                "Punkt vor dem Ausstieg ${bandDot()} im letzten Drittel der 12 $pill",
                bandDot() >= pill.left + (pill.right - pill.left) * 2 / 3 - 1.dp
            )
        } finally {
            scenario.close()
        }
    }

    /**
     * A delay at the destination is said once in each place: five minutes late, the footer says it, the departure's first line
     * leaves it to its second ("10:08 statt 10:03"), no row under the head repeats it, and "Andere Verbindungen" waits in
     * "Schritte". From ten minutes on the button stands alone and searches the rest of the way again: upright at the thumb right
     * above the band, at least 48 dp high, across as the column's last row above the foot.
     */
    @Test fun aDelayIsSaidOnceAndFromTenMinutesOnItsButtonStandsAtTheThumb() {
        delays = mapOf("nv:t1" to 300L)
        val five = startGuidance()
        val strip: Int
        try {
            fixes.trySend(LocationOutcome.Fix(home, 8f, false))
            compose.waitUntil(5_000) {
                compose.onAllNodesWithTag("navigationRemaining").fetchSemanticsNodes().any {
                    it.config[SemanticsProperties.Text].joinToString().contains("5\u00A0Min. später")
                }
            }
            compose.onAllNodesWithTag("transitDelay").assertCountEquals(0)
            compose.onAllNodes(hasText("Ankunft", substring = true) and !hasTestTag("navigationArrival")).assertCountEquals(0)
            if (compose.onAllNodes(hasTestTag("thenManeuver") and hasText("statt", substring = true)).fetchSemanticsNodes().isNotEmpty()) {
                assertDepartureCountdown("in\u00A010\u00A0Min.", "08:08")
            }
            strip = compose.onNodeWithTag("thenManeuver").fetchSemanticsNode().size.height
            compose.onNodeWithTag("showTimeline").inColumn().performClick()
            compose.onNodeWithTag("replanTransit").inColumn().assertIsDisplayed()
            compose.onNode(hasTestTag("replanTransit") and hasAnyAncestor(hasTestTag("timelineSheet"))).assertExists()
        } finally {
            application.navigation.stop()
            five.close()
        }

        delays = mapOf("nv:t1" to 720L)
        replacement = later()
        // The planner offers the replacement only from the second search on, the one from the guidance.
        searches.clear()
        val scenario = startGuidance()
        try {
            fixes.trySend(LocationOutcome.Fix(home, 8f, false))
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("replanDelay").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("replanDelay").assertTextEquals("Andere Verbindungen")
            // The row holds the button alone: the footer says the arrival and by how much.
            compose.onAllNodes(hasAnyAncestor(hasTestTag("transitDelay")) and hasText("später", substring = true)).assertCountEquals(0)
            compose.onNodeWithTag("navigationRemaining").assertTextContains("12\u00A0Min. später", substring = true)
            assertWholeInView("replanDelay")
            assertTheDelaySaidOnceAndAtTheThumb(strip)
            compose.onNodeWithTag("maneuverText").assertTextEquals("Zur Haltestelle Zollstockgürtel")
            compose.onNodeWithTag("replanDelay").assertIsDisplayed().performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("replanOffer").fetchSemanticsNodes().isNotEmpty() }
            assertEquals(home, searches.last())
            compose.onNodeWithTag("offerLabel").assertTextEquals("Stattdessen")
            lineNumberIn("offerDeparture", "16").assertIsDisplayed()
            assertTakes("16")
            // While the offer shows, the delay row gives way to it.
            compose.onNodeWithTag("transitDelay").assertDoesNotExist()
        } finally {
            scenario.close()
        }
    }

    /**
     * With the delay's button: the strip never says how much later, its second line says „… statt …“ or its first row ends with
     * the clock; the line under the arrival keeps 16 dp from „Beenden“; upright the button stands at the thumb right above the
     * band, at least 48 dp high, and the notice stays under the head. [strip] is how high the strip stands without the button.
     */
    private fun assertTheDelaySaidOnceAndAtTheThumb(strip: Int) {
        // The button can displace the entire strip in the low column, where the strip has no room between it and the foot. The
        // foot still says the delay exactly once.
        if (aboveLargeFontAcross() && compose.onAllNodesWithTag("thenManeuver").fetchSemanticsNodes().isEmpty()) {
            compose.onNode(hasTestTag("replanDelay") and hasAnyAncestor(hasTestTag("guidanceMessage")), useUnmergedTree = true)
                .assertIsDisplayed()
            val free = roomAboveTheFoot("guidanceMessage")
            assertTrue("Abfahrt fehlt trotz Platz: $free frei, $strip nötig", free < strip)
            compose.onAllNodes(hasText("später", substring = true), useUnmergedTree = true).assertCountEquals(1)
            compose.onNodeWithTag("navigationRemaining").assertIsDisplayed()
        } else {
            val said = compose.onNodeWithTag("thenManeuver").fetchSemanticsNode().config[SemanticsProperties.Text].joinToString(" ")
            assertFalse("Abfahrt sagt „später“: $said", said.contains("später"))
            val countdown = compose.onNodeWithTag("departureCountdown", useUnmergedTree = true).fetchSemanticsNode()
                .config[SemanticsProperties.Text].joinToString(" ")
            val clock = Regex("\\d\\d:\\d\\d$").containsMatchIn(countdown)
            assertTrue("weder „statt“ noch Uhrzeit: $said", said.contains(" statt ") || clock)
        }
        val line = compose.onNodeWithTag("navigationRemaining", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val stop = compose.onNodeWithTag("stopNavigation").fetchSemanticsNode().boundsInRoot
        val gap = with(compose.density) { 16.dp.toPx() }
        assertTrue("Fußzeile $line zu nah an „Beenden“ $stop", line.right + gap <= stop.left + 1)
        if (across()) return
        val button = compose.onNodeWithTag("replanDelay").fetchSemanticsNode().boundsInRoot
        val band = compose.onNodeWithTag("guidanceBand").fetchSemanticsNode().boundsInRoot
        assertTrue(
            "„Andere Verbindungen“ $button nicht direkt über dem Band $band",
            button.bottom <= band.top + 1 && band.top - button.bottom <= gap
        )
        assertTrue("„Andere Verbindungen“ $button niedriger als 48 dp", button.height >= with(compose.density) { 48.dp.toPx() } - 1)
        val head = compose.onNodeWithTag("maneuver").fetchSemanticsNode().boundsInRoot
        compose.onAllNodesWithTag("transferHolds").fetchSemanticsNodes().forEach {
            assertTrue("Hinweis ${it.boundsInRoot} nicht unter dem Kopf $head", it.boundsInRoot.top >= head.bottom - 1)
        }
    }

    @Test fun stepsCoverFollowsARowPlacedAgainWithoutScrolling() {
        val cut = mutableStateOf(false)
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    val scroll = rememberScrollState()
                    val rows = remember { CutRows(whole = true) }
                    with(rows) {
                        Box(
                            Modifier.size(120.dp).testTag("steps").background(Color.White)
                                .moreBelowWholeLines(scroll, Color.White).verticalScroll(scroll)
                        ) {
                            Box(Modifier.size(240.dp)) {
                                Box(
                                    Modifier.offset { IntOffset(0, (if (cut.value) 60.dp else 10.dp).roundToPx()) }
                                        .size(80.dp).cutRow(Unit).background(Color.Black)
                                )
                            }
                        }
                    }
                }
            }
            fun sample(): Int {
                val image = compose.onNodeWithTag("steps").captureToImage().asAndroidBitmap()
                return image.getPixel(image.width / 3, image.height * 3 / 5)
            }
            assertEquals(Color.Black.toArgb(), sample())
            compose.runOnIdle { cut.value = true }
            assertEquals(Color.White.toArgb(), sample())
        }
    }

    /**
     * At twice the font size "Schritte" open in the tram: a line the sheet's lower edge would cut is not drawn until scrolled to,
     * never cut through its letters, upright and across.
     */
    @OnlyIn("hoch")
    @Test
    fun atTwiceTheFontSizeTheStepsCutNoLineThroughItsLetters() = atFontScales("2.0") {
        now = at(7, 58)
        guided { scenario ->
            val surface = paletteOf(scenario).surface.toArgb()
            fixes.trySend(LocationOutcome.Fix(stopPoint, 8f, false))
            waitForText("maneuverText", "Richtung Merkenich ·\u00A0Gleis\u00A01")
            now = at(8, 5)
            fixes.trySend(LocationOutcome.Fix(at0805, 8f, false))
            waitForText("maneuverDistance", "Noch 3 Halte")
            for (across in listOf(false, true)) {
                compose.turnTo(scenario, across)
                if (compose.onAllNodesWithTag("timeline").fetchSemanticsNodes().isEmpty()) {
                    compose.onNodeWithTag("showTimeline").inColumn().performClick()
                }
                compose.waitUntil(5_000) { compose.onAllNodesWithTag("timeline").fetchSemanticsNodes().isNotEmpty() }
                compose.waitForIdle()
                assertNoLineCutThroughItsLetters(scenario, "across=$across", "timeline", surface)
            }
        }
    }

    /**
     * The window's own pixels in a frame drawn after this call, without the map. Where the map's SurfaceView lies under a node,
     * captureToImage takes a screenshot of the display instead, and a committed frame need not have reached the display yet.
     */
    private fun windowPixels(scenario: ActivityScenario<MainActivity>): Bitmap {
        val drawn = CountDownLatch(1)
        val shown = AtomicReference<Window>()
        scenario.onActivity {
            shown.set(it.window)
            val view = it.window.decorView
            if (Build.VERSION.SDK_INT >= 29 && view.isHardwareAccelerated) {
                view.viewTreeObserver.registerFrameCommitCallback { drawn.countDown() }
                view.invalidate()
            } else {
                drawn.countDown()
            }
        }
        assertTrue("Bild gezeichnet", drawn.await(5, TimeUnit.SECONDS))
        val window = shown.get()
        val image = Bitmap.createBitmap(window.decorView.width, window.decorView.height, Bitmap.Config.ARGB_8888)
        val copied = CountDownLatch(1)
        val result = AtomicInteger()
        PixelCopy.request(window, image, {
            result.set(it)
            copied.countDown()
        }, Handler(Looper.getMainLooper()))
        assertTrue("Bild kopiert", copied.await(5, TimeUnit.SECONDS))
        assertEquals("Ergebnis von PixelCopy", PixelCopy.SUCCESS, result.get())
        return image
    }

    /**
     * Every line of text in [container] that its lower edge cuts is covered whole in the [surface] colour: what of it lies inside
     * shows no letter. Pixels, as the cover is drawn, not laid out.
     */
    private fun assertNoLineCutThroughItsLetters(scenario: ActivityScenario<MainActivity>, what: String, container: String, surface: Int) {
        val texts = {
            compose.onAllNodes(hasAnyAncestor(hasTestTag(container)), useUnmergedTree = true).fetchSemanticsNodes()
                .filter { SemanticsActions.GetTextLayoutResult in it.config && it.layoutInfo.isPlaced }
        }
        val bounds = { compose.onNodeWithTag(container).fetchSemanticsNode().boundsInRoot }
        val places = { bounds() to texts().map { Triple(it.id, it.positionInRoot, it.size) } }
        lateinit var image: Bitmap
        // The sheet scrolls again as its sizes settle; picture and places belong together only where nothing moved in between.
        compose.waitUntil(5_000) {
            val before = places()
            image = windowPixels(scenario)
            places() == before
        }
        val view = bounds()
        assertEquals("$what: Inhalt am Ursprung des Fensters", Offset.Zero, compose.onRoot().fetchSemanticsNode().positionInWindow)
        texts().forEach { node ->
            val layouts = mutableListOf<TextLayoutResult>()
            node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
            val layout = layouts.firstOrNull() ?: return@forEach
            val top = node.positionInRoot.y
            val left = node.positionInRoot.x
            for (line in 0 until layout.lineCount) {
                val from = top + layout.getLineTop(line)
                val to = top + layout.getLineBottom(line)
                if (from >= view.bottom - 1 || to <= view.bottom + 1 || to <= view.top) continue
                val xs = (
                    left + layout.getLineLeft(
                        line
                    )
                    ).toInt() until (left + layout.getLineRight(line)).toInt().coerceAtMost(image.width)
                val ys = maxOf(from, view.top).toInt() until view.bottom.toInt().coerceAtMost(image.height)
                val inked = ys.flatMap { y -> xs.filter { x -> !sameColour(image.getPixel(x, y), surface) }.map { x -> x to y } }
                val ink = inked.size
                val seen = (inked.take(1) + inked.takeLast(1)).joinToString { (x, y) -> "($x,$y) #%08X".format(image.getPixel(x, y)) }
                val foot = compose.onAllNodesWithTag("guidanceFoot").fetchSemanticsNodes().firstOrNull()?.boundsInRoot
                var lane = node.parent
                while (lane != null && SemanticsProperties.VerticalScrollAxisRange !in lane.config) lane = lane.parent
                val range = lane?.config?.get(SemanticsProperties.VerticalScrollAxisRange)
                val sheet = compose.onNodeWithTag("timelineSheet").fetchSemanticsNode()
                assertEquals(
                    "$what: Zeile ${line + 1} von „${layout.layoutInput.text}“ ($from–$to) am unteren Rand von $view angeschnitten; " +
                        "Bildlauf ${lane?.boundsInRoot} (${lane?.size}) bei ${range?.value?.invoke()} von ${range?.maxValue?.invoke()}, " +
                        "Blatt ${sheet.boundsInRoot} (${sheet.size}), Fuß $foot; Tinte $seen gegen #%08X".format(surface),
                    0,
                    ink
                )
            }
        }
    }

    /**
     * "an 08:36 · 7 Min. später · dann [18]": the dot before "dann" is the same joint as the dot between the facts, as wide and
     * right after them.
     */
    @Test fun theOffersCostHasOneKindOfDot() = try {
        cancelled = setOf("nv:t1")
        replacement = laterWithATransfer()
        now = at(7, 58)
        guided { scenario ->
            compose.turnTo(scenario, across = false)
            bringAbout(Break.CANCELLED)
            compose.waitUntil(
                5_000
            ) { compose.onAllNodesWithTag("offerThenJoint", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
            compose.waitForIdle()
            compose.onNodeWithTag("offerThenJoint", useUnmergedTree = true).assertIsDisplayed()
            compose.onNodeWithTag("offerThen", useUnmergedTree = true).assertIsDisplayed()
            val (between, before) = compose.offerCostJoints()
            assertEquals("the dot between the facts $between px, the one before „dann“ $before px", between, before, 1f)
        }
    } finally {
        cancelled = emptySet()
    }

    /**
     * At twice the font size "dann" and the pill of the ride after it share a line in the offer's cost, wherever the line wraps.
     */
    @OnlyIn("hoch")
    @Test
    fun atTwiceTheFontSizeDannAndItsPillStayTogether() = try {
        cancelled = setOf("nv:t1")
        replacement = laterWithATransfer()
        now = at(7, 58)
        atFontScales("2.0") {
            guided { scenario ->
                compose.turnTo(scenario, across = false)
                bringAbout(Break.CANCELLED)
                compose.waitUntil(
                    5_000
                ) { compose.onAllNodesWithTag("offerThen", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithTag("offerThen", useUnmergedTree = true).assertIsDisplayed()
                val word = compose.onNode(hasText("dann") and hasAnyAncestor(hasTestTag("offerThen")), useUnmergedTree = true)
                    .fetchSemanticsNode().boundsInRoot
                val pill = compose.onNode(hasTestTag("lineBadge") and hasAnyAncestor(hasTestTag("offerThen")), useUnmergedTree = true)
                    .fetchSemanticsNode().boundsInRoot
                assertTrue("„dann“ $word und Pille $pill nicht in einer Zeile", pill.center.y in word.top..word.bottom)
                assertTrue("Pille $pill nicht rechts von „dann“ $word", pill.left >= word.right)
            }
        }
    } finally {
        cancelled = emptySet()
    }

    /** Chooses the trip to Bonn Hbf ([BonnTrip]) in the planning, the search finding Köln Zoo as ever. */
    private fun chooseTheBonnTrip(): ActivityScenario<MainActivity> {
        planned = { BonnTrip.connection(::at) }
        return ActivityScenario.launch(MainActivity::class.java).also { scenario ->
            planToTheZoo(scenario)
            compose.onNodeWithTag("modeTransit").performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("connection").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("connection").performScrollTo().performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("guideConnection").fetchSemanticsNodes().isNotEmpty() }
        }
    }

    private fun startBonnGuidance(): ActivityScenario<MainActivity> = chooseTheBonnTrip().also {
        compose.onNodeWithTag("guideConnection").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("maneuver").fetchSemanticsNodes().isNotEmpty() }
    }

    /** Rides the trip to Bonn in the guidance up to the IC near Bonn, where the stop to get off at is the destination. */
    private fun rideToBonn() {
        fixes.trySend(LocationOutcome.Fix(BonnTrip.home, 8f, false))
        fixes.trySend(LocationOutcome.Fix(BonnTrip.neumarkt, 8f, false))
        compose.waitUntil(5_000) { stage() is TransitStage.Wait }
        now = at(8, 5)
        fixes.trySend(LocationOutcome.Fix(BonnTrip.tramTrack[2], 8f, false))
        compose.waitUntil(5_000) { (stage() as? TransitStage.Ride)?.leg == 1 }
        now = at(8, 12)
        fixes.trySend(LocationOutcome.Fix(BonnTrip.hbf, 8f, false))
        compose.waitUntil(5_000) { stage().let { it is TransitStage.Wait && it.leg == 3 } }
        now = at(8, 38)
        fixes.trySend(LocationOutcome.Fix(BonnTrip.railTrack[5], 8f, false))
        compose.waitUntil(5_000) { (stage() as? TransitStage.Ride)?.leg == 3 }
    }

    /**
     * Getting off at the destination stop, in the chosen trip and in the guidance: the destination's dot stands at the end of the
     * track, no ring and no dot at the place searched for, and the box of every stop name set lies on no mark of the route.
     */
    @Test fun aTripEndingWithARideHasOneMarkAtItsEndAndNoNameOnAMark() {
        val scenario = chooseTheBonnTrip()
        try {
            val map = compose.loadedMap(scenario)
            compose.waitForStillCamera(scenario, map)
            assertOneMarkAtTheEnd(scenario, map, "gewählte Fahrt")
            assertNoNameOnAMark(scenario, map, "gewählte Fahrt")
        } finally {
            scenario.close()
        }
        val guided = startBonnGuidance()
        try {
            rideToBonn()
            val map = compose.loadedMap(guided)
            compose.waitForStillCamera(guided, map)
            assertOneMarkAtTheEnd(guided, map, "Begleitung vor dem Ziel")
            assertNoNameOnAMark(guided, map, "Begleitung vor dem Ziel")
        } finally {
            application.navigation.stop()
            guided.close()
        }
    }

    private fun assertOneMarkAtTheEnd(scenario: ActivityScenario<MainActivity>, map: MapLibreMap, what: String) {
        val ends = AtomicReference<List<MapPoint>>(emptyList())
        val rings = AtomicReference<List<MapPoint>>(emptyList())
        val one = runCatching {
            compose.waitUntilHolds(10_000) {
                scenario.onActivity {
                    val style = map.style!!
                    ends.set(
                        style.getSourceAs<GeoJsonSource>("points")!!.querySourceFeatures(null)
                            .filter {
                                it.getStringProperty(
                                    "kind"
                                ) == "destination"
                            }.map { (it.geometry() as Point).toMapPoint() }.distinct()
                    )
                    rings.set(
                        listOf("ride-stops", "transfers").flatMap { id ->
                            style.getSourceAs<GeoJsonSource>(
                                id
                            )!!.querySourceFeatures(null).mapNotNull { (it.geometry() as? Point)?.toMapPoint() }
                        }.filter { metersBetween(it, BonnTrip.bonnHbf) < 100.0 }
                    )
                }
                // The source's features come back cut to its tiles, a few metres off; the searched place lies kilometres away.
                ends.get().singleOrNull()?.let { metersBetween(it, BonnTrip.bonnHbf) < 30.0 } == true && rings.get().isEmpty()
            }
        }
        assertTrue("Am Ziel nicht genau ein Zeichen ($what): Zielpunkt ${ends.get()}, Ringe ${rings.get()}", one.isSuccess)
    }

    private fun assertNoNameOnAMark(scenario: ActivityScenario<MainActivity>, map: MapLibreMap, what: String) {
        val on = AtomicReference<List<String>>(emptyList())
        val named = AtomicReference<List<String>>(emptyList())
        val clear = runCatching {
            compose.waitUntilHolds(10_000) {
                scenario.onActivity { activity ->
                    val density = activity.resources.displayMetrics.density
                    fun screen(p: MapPoint) = map.projection.toScreenLocation(LatLng(p.latitude, p.longitude)).let { Offset(it.x, it.y) }
                    val rendered = renderedRouteNames(map)
                    named.set(rendered)
                    val names = routeNamesOn(map, activity).filter { name -> rendered.any { it.startsWith(name.text) } }
                    // The rings where rides are boarded and left, the destination's dot and the vehicle, each with its own size; a
                    // name stands its offset away from its own ring, so it covers none of them either.
                    val rings = listOf(BonnTrip.neumarkt, BonnTrip.dom, BonnTrip.hbf).map {
                        it to BonnTrip.RING_RADIUS_DP
                    } + (BonnTrip.bonnHbf to BonnTrip.DOT_RADIUS_DP)
                    val vehicle = map.style!!.getSourceAs<GeoJsonSource>(de.quervia.app.map.VEHICLE)!!.querySourceFeatures(null)
                        .mapNotNull { (it.geometry() as? Point)?.toMapPoint() }.map { it to BonnTrip.VEHICLE_RADIUS_DP }
                    val marks = (rings + vehicle).map { (point, radius) -> point to Rect(screen(point), radius * density) }
                    on.set(
                        names.flatMap { name ->
                            marks.filter { (_, mark) ->
                                mark.overlaps(
                                    name.box
                                )
                            }.map { (point, _) -> "${name.text} auf dem Zeichen bei $point" }
                        }
                    )
                }
                on.get().isEmpty()
            }
        }
        assertTrue("Name auf einem Zeichen ($what): ${on.get()}, gesetzt ${named.get()}", clear.isSuccess)
    }

    /**
     * The chosen trip's inset shows the way to the first ride: where it stands, its map names Köln Neumarkt and draws the walk to it
     * at least 24 dp long; its frame and its line lie on the map, none over the bar above it.
     */
    @Test fun theInsetNamesWhereToBoardWithAWalkLongEnoughAndStaysOnTheMap() {
        val scenario = chooseTheBonnTrip()
        try {
            val map = compose.loadedMap(scenario)
            compose.waitForStillCamera(scenario, map)
            compose.waitForIdle()
            // The card needs a free corner of the map, often there only once the trip is framed, which can be after the wait above.
            val shown = runCatching {
                compose.waitUntil(5_000) { compose.onAllNodesWithTag("tripInset").fetchSemanticsNodes().isNotEmpty() }
            }.isSuccess
            // Up to 1.3 times the font size the card has room to name the boarding stop; larger it may give up, never misname it.
            val fontScale = InstrumentationRegistry.getInstrumentation().targetContext.resources.configuration.fontScale
            val mustShow = fontScale <= 1.3f
            if (!mustShow && !shown) return
            assertTrue("Kein Ausschnitt bei Schrift $fontScale", shown)
            val density = InstrumentationRegistry.getInstrumentation().targetContext.resources.displayMetrics.density
            val mapBox = compose.onNodeWithTag("map").fetchSemanticsNode().boundsInRoot
            compose.onAllNodes(SemanticsMatcher.keyIsDefined(InsetPointer)).fetchSemanticsNodes().forEach { node ->
                val origin = node.boundsInRoot.topLeft
                val pointer = node.config[InsetPointer]
                val frame = node.config.getOrNull(InsetFrameDrawn).orEmpty()
                (frame + listOf(pointer.from, pointer.to)).map { it + origin }.forEach { at ->
                    assertTrue("Rahmen oder Linie des Ausschnitts bei $at außerhalb der Karte $mapBox", mapBox.inflate(1f).contains(at))
                }
            }
            val named = AtomicReference<List<String>>(emptyList())
            val walk = AtomicReference(0f)
            val read = runCatching {
                compose.waitUntil(20_000) {
                    scenario.onActivity { activity ->
                        val view = insetMapIn(activity.window.decorView) ?: return@onActivity
                        view.getMapAsync { inset ->
                            named.set(renderedRouteNames(inset))
                            fun screen(p: MapPoint) = inset.projection.toScreenLocation(LatLng(p.latitude, p.longitude))
                            walk.set(
                                screen(
                                    BonnTrip.home
                                ).let { a -> screen(BonnTrip.neumarkt).let { b -> Offset(a.x - b.x, a.y - b.y).getDistance() } }
                            )
                        }
                    }
                    named.get().any { it.startsWith(BonnTrip.stopNeumarkt.name) } && walk.get() >= 24 * density
                }
            }
            val stillShown = compose.onAllNodesWithTag("tripInset").fetchSemanticsNodes().isNotEmpty()
            assertTrue(
                "Ausschnitt ohne Einstieg oder mit zu kurzem Fußweg: ${named.get()}, Fußweg ${walk.get() / density} dp",
                read.isSuccess || !mustShow && !stillShown
            )
        } finally {
            scenario.close()
        }
    }

    /**
     * In the tram to Köln Dom/Hbf the stop where the IC is boarded next is named whole, or the stop to get off at has given up
     * „Aussteigen“ first; the stops of the base map are grey while the trip is guided and keep their colours in the planning.
     */
    @Test fun inTheVehicleTheNextBoardingIsNamedAndTheStopsAreGrey() {
        val scenario = startBonnGuidance()
        try {
            fixes.trySend(LocationOutcome.Fix(BonnTrip.home, 8f, false))
            fixes.trySend(LocationOutcome.Fix(BonnTrip.neumarkt, 8f, false))
            compose.waitUntil(5_000) { stage() is TransitStage.Wait }
            now = at(8, 5)
            fixes.trySend(LocationOutcome.Fix(BonnTrip.tramTrack[1], 8f, false))
            compose.waitUntil(5_000) { (stage() as? TransitStage.Ride)?.leg == 1 }
            val map = compose.loadedMap(scenario)
            compose.waitForStillCamera(scenario, map)
            val named = AtomicReference<List<String>>(emptyList())
            val lines = AtomicReference<List<List<String>>>(emptyList())
            val ok = runCatching {
                compose.waitUntilHolds(10_000) {
                    scenario.onActivity {
                        named.set(renderedRouteNames(map))
                        lines.set(routeLabelLinesOn(map))
                    }
                    val exit = lines.get().firstOrNull { it.first() == BonnTrip.stopDom.name }
                    named.get().any { it.startsWith(BonnTrip.stopHbf.name) } || exit?.contains("Aussteigen") == false
                }
            }
            assertTrue("Nächster Einstieg Köln Hbf nicht genannt: ${named.get()}, Zeilen ${lines.get()}", ok.isSuccess)
            val ridden = paletteOf(scenario).ridden.toArgb()
            assertStopDot(scenario, map, ridden, "in der Begleitung")
        } finally {
            application.navigation.stop()
            scenario.close()
        }
        val planning = chooseTheBonnTrip()
        try {
            assertStopDot(planning, compose.loadedMap(planning), android.graphics.Color.parseColor(STOP_DISC), "in der Planung")
        } finally {
            planning.close()
        }
    }

    private fun assertStopDot(scenario: ActivityScenario<MainActivity>, map: MapLibreMap, color: Int, what: String) {
        val middle = AtomicReference<Int?>(null)
        val right = runCatching {
            compose.waitUntil(5_000) {
                scenario.onActivity { middle.set(map.style?.getImage(STOP_DOT)?.let { it.getPixel(it.width / 2, it.height / 2) }) }
                middle.get() == color
            }
        }
        assertTrue(
            "Haltestellenpunkt $what: ${middle.get()?.let(Integer::toHexString)} statt ${Integer.toHexString(color)}",
            right.isSuccess
        )
    }

    /**
     * The 18 is cancelled and the 9 offered from the same stop, running east where the 18 runs north: the two pills keep 24 dp
     * between their boxes, and no pill lies on the other ride's track.
     */
    @Test fun atAForkThePillsKeepApartAndOffTheOtherTrack() {
        cancelled = setOf("nv:t18")
        replacement = BonnTrip.offer(::at)
        val scenario = startBonnGuidance()
        try {
            val beside =
                MapPoint(
                    BonnTrip.neumarkt.latitude,
                    BonnTrip.neumarkt.longitude + 20.0 / metersPerDegreeLongitude(BonnTrip.neumarkt.latitude)
                )
            fixes.trySend(LocationOutcome.Fix(beside, 8f, false))
            compose.waitUntil(10_000) { compose.onAllNodesWithTag("replanOffer").fetchSemanticsNodes().isNotEmpty() }
            val map = compose.loadedMap(scenario)
            compose.waitForStillCamera(scenario, map)
            val problems = AtomicReference<List<String>>(emptyList())
            val clear = runCatching {
                compose.waitUntilHolds(10_000) {
                    scenario.onActivity { activity ->
                        val density = activity.resources.displayMetrics.density
                        val pills = pillBoxesOn(map, activity)
                        val offered = routeLinesOn(map, setOf(RouteLook.OFFERED.name))
                        val struck = routeLinesOn(map, setOf(RouteLook.CANCELLED.name))
                        problems.set(
                            pills.flatMap { (label, box) ->
                                val others = if (label == "9") struck else offered
                                listOfNotNull("$label auf der anderen Fahrt".takeIf { others.any { it.crosses(box) } }) +
                                    pills.filter { it.first != label && it.second.distanceTo(box) < 24 * density - 1f }
                                        .map { "$label ${it.second.distanceTo(box) / density} dp neben ${it.first}" }
                            }
                        )
                    }
                    problems.get().isEmpty()
                }
            }
            assertTrue("Pillen an der Gabelung: ${problems.get()}", clear.isSuccess)
        } finally {
            application.navigation.stop()
            replacement = null
            scenario.close()
        }
    }

    /**
     * Before getting off at Bonn Hbf and in the chosen trip, towns of the base map stand close to the stop's name and along the IC:
     * none is drawn within 8 dp of a route stop's name or a pill.
     */
    @Test fun theBaseMapsNamesKeep8DpFromTheRouteNamesAndPills() {
        fun east(of: MapPoint, meters: Double) = MapPoint(of.latitude, of.longitude + meters / metersPerDegreeLongitude(of.latitude))
        fun north(of: MapPoint, meters: Double) = MapPoint(of.latitude + meters / METERS_PER_DEGREE_LATITUDE, of.longitude)
        style = baseMapStyle(
            baseTown("Bonn", east(BonnTrip.bonnHbf, -400.0)),
            baseTown("Poppelsdorf", north(BonnTrip.bonnHbf, 250.0)),
            baseTown("Brühl", east(BonnTrip.railTrack[3], -1_500.0)),
            baseTown("Wesseling", east(BonnTrip.railTrack[3], 1_500.0)),
            baseTown("Bornheim", east(BonnTrip.railTrack[4], -1_200.0)),
            baseTown("Hürth", east(BonnTrip.railTrack[2], 800.0))
        )
        val scenario = chooseTheBonnTrip()
        try {
            val map = compose.loadedMap(scenario)
            compose.waitForStillCamera(scenario, map)
            assertBaseNamesApart(scenario, map, "gewählte Fahrt")
        } finally {
            scenario.close()
        }
        val guided = startBonnGuidance()
        try {
            rideToBonn()
            val map = compose.loadedMap(guided)
            compose.waitForStillCamera(guided, map)
            assertBaseNamesApart(guided, map, "vor dem Ziel")
        } finally {
            application.navigation.stop()
            guided.close()
        }
    }

    private fun assertBaseNamesApart(scenario: ActivityScenario<MainActivity>, map: MapLibreMap, what: String) {
        val near = AtomicReference<List<String>>(emptyList())
        val drawn = AtomicReference<List<String>>(emptyList())
        val apart = runCatching {
            compose.waitUntilHolds(10_000) {
                scenario.onActivity { activity ->
                    val room = BonnTrip.BASE_NAME_APART_DP * activity.resources.displayMetrics.density
                    drawn.set(baseNamesIn(map, Rect(0f, 0f, map.width, map.height)))
                    val rendered = renderedRouteNames(map)
                    val boxes = routeNamesOn(map, activity).filter { name -> rendered.any { it.startsWith(name.text) } }
                        .map { it.text to it.box } + pillBoxesOn(map, activity)
                    near.set(boxes.flatMap { (text, box) -> baseNamesIn(map, box.inflate(room)).map { "$it an $text" } })
                }
                near.get().isEmpty()
            }
        }
        assertTrue("Ortsname näher als 8 dp ($what): ${near.get()}, gezeichnet ${drawn.get()}", apart.isSuccess)
    }
}

/** On board, how far the vehicle and the stop to get off at keep from the edges of the free map at least. */
private const val FREE_MAP_EDGE_DP = 40f

/** A stop name of the route on the map: its first line, whether it names the stop acted at next, and its box in map pixels. */
internal class MapName(val text: String, val next: Boolean, val box: Rect)

/**
 * The route's stop names as the map sets them, each on the side it was given first. MapLibre reports names placed with variable
 * anchor offsets to queryRenderedFeatures, but not at the box they were drawn in: only a query over the whole map finds them.
 * So each box is worked out from that side and the name's size, as the map measures it. Call on the main thread.
 */
internal fun routeNamesOn(map: MapLibreMap, context: Context): List<MapName> {
    val metrics = context.resources.displayMetrics
    val textPx = stopTextSize(context.resources.configuration.fontScale) * metrics.density
    val regular = Paint().apply { typeface = Typeface.DEFAULT }
    val bold = Paint().apply { typeface = Typeface.DEFAULT_BOLD }
    val source = map.style!!.getSourceAs<GeoJsonSource>(ROUTE_LABELS)!!
    // The source answers per tile: a name near a tile's edge comes once from each tile, at coordinates rounded to that tile, so
    // the copies can lie a fraction of a pixel apart. Each name is set once with its own order (setLabels).
    return source.querySourceFeatures(null).distinctBy { it.getNumberProperty(ORDER) }.map { feature ->
        val label = stopLabelOf(feature)
        val point = feature.geometry() as Point
        val at = map.projection.toScreenLocation(LatLng(point.latitude(), point.longitude()))
        val side = firstSide(feature.getStringProperty(SIDES))!!
        MapName(
            label.text,
            label.next,
            PlacedName(Offset(at.x, at.y), labelSize(label, textPx, regular, bold), LABEL_OFFSET * textPx).box(side)
        )
    }
}

/**
 * What of the route lies on the position's halo or the [controls] over the map (in the window's pixels): every stop name set and
 * every pill drawn there, with 8 dp around halo and controls (the next stop's name only on the controls), and every pill closer
 * than 16 dp to the halo. Call on the main thread.
 */
internal fun marksOnControls(map: MapLibreMap, activity: android.app.Activity, controls: List<Rect>): List<String> {
    val density = activity.resources.displayMetrics.density
    val view = findMapView(activity.window.decorView)!!
    val origin = IntArray(2).also(view::getLocationInWindow).let { Offset(it[0].toFloat(), it[1].toFloat()) }
    fun screen(p: Point) = map.projection.toScreenLocation(LatLng(p.latitude(), p.longitude())).let { Offset(it.x, it.y) }
    val halos = map.style!!.getSourceAs<GeoJsonSource>("rider")!!.querySourceFeatures(null)
        .mapNotNull { (it.geometry() as? Point)?.let(::screen) }.map { Rect(it, POSITION_HALO_DP * density) }
    val buttons = controls.map { it.translate(-origin).inflate(8 * density) }
    val taken = halos.map { it.inflate(8 * density) } + buttons
    val pills = pillBoxesOn(map, activity)
    // Where no side is free of the halo, the stop acted at next keeps its name over it.
    return routeNamesOn(map, activity).filter { name -> (if (name.next) buttons else taken).any { it.overlaps(name.box) } }
        .map { "Name ${it.text} auf ${it.box}" } +
        pills.filter { (_, box) -> taken.any { it.overlaps(box) } }.map { "Pille ${it.first} auf ${it.second}" } +
        pills.filter { (_, box) -> halos.any { it.distanceTo(box) < 16 * density } }.map { "Pille ${it.first} neben dem Halo ${it.second}" }
}

/** Each pill drawn on the route, by its label, with the box it takes on the screen. Call on the main thread. */
internal fun pillBoxesOn(map: MapLibreMap, context: Context): List<Pair<String, Rect>> {
    val sizes = pillSizes(context)
    return map.queryRenderedFeatures(RectF(0f, 0f, map.width, map.height), ROUTE_PILLS, BOARDING_PILL).map { feature ->
        val at = (feature.geometry() as Point).let { p -> map.projection.toScreenLocation(LatLng(p.latitude(), p.longitude())) }
        val label = feature.getStringProperty("label")
        val size = sizes(RoutePill(label, LineColors(0, 0), LineState.valueOf(feature.getStringProperty("state")), MapPoint(0.0, 0.0)))
        label to Rect(at.x - size.width / 2, at.y - size.height / 2, at.x + size.width / 2, at.y + size.height / 2)
    }
}

/**
 * The pills drawn on the route that do not sit on their own track: off every line of their colour, on a walk, or within 16 dp of
 * the position. Call on the main thread.
 */
internal fun pillsOffTheirTrack(map: MapLibreMap, context: Context): List<String> {
    val density = context.resources.displayMetrics.density
    val view = RectF(0f, 0f, map.width, map.height)
    val sizes = pillSizes(context)
    fun screen(p: Point) = map.projection.toScreenLocation(LatLng(p.latitude(), p.longitude())).let { Offset(it.x, it.y) }
    val lines = map.style!!.getSourceAs<GeoJsonSource>(ROUTE_SOURCE)!!.querySourceFeatures(null)
    fun segments(feature: org.maplibre.geojson.Feature) = (feature.geometry() as? LineString)?.coordinates().orEmpty().map(::screen)
        .zipWithNext(::Segment)
    val walks = walksOn(map)
    val position = map.style!!.getSourceAs<GeoJsonSource>("rider")!!.querySourceFeatures(null)
        .mapNotNull { (it.geometry() as? Point)?.let(::screen) }
    return map.queryRenderedFeatures(view, ROUTE_PILLS, BOARDING_PILL).mapNotNull { feature ->
        val at = screen(feature.geometry() as Point)
        val label = feature.getStringProperty("label")
        val size = sizes(RoutePill(label, LineColors(0, 0), LineState.valueOf(feature.getStringProperty("state")), MapPoint(0.0, 0.0)))
        val box = Rect(at.x - size.width / 2, at.y - size.height / 2, at.x + size.width / 2, at.y + size.height / 2)
        val onTrack = lines.filter { it.getStringProperty(LOOK) !in setOf(RouteLook.WALK.name, RouteLook.WALKED.name) }
            .any { line -> segments(line).any { it.distanceTo(at) < 1f } }
        when {
            !onTrack -> "$label neben jeder Strecke bei $at"
            walks.any { it.crosses(box) } -> "$label auf einem Fußweg $box"
            position.any { box.distanceTo(it) < 16 * density } -> "$label neben der Position $box"
            else -> null
        }
    }
}

/** The walks of the route the map draws, walked or not, each as its points. Call on the main thread. */
internal fun routeWalksOf(map: MapLibreMap): List<List<MapPoint>> =
    map.style!!.getSourceAs<GeoJsonSource>(ROUTE_SOURCE)!!.querySourceFeatures(null)
        .filter { it.getStringProperty(LOOK) in setOf(RouteLook.WALK.name, RouteLook.WALKED.name, RouteLook.OFFERED_WALK.name) }
        .map { feature -> (feature.geometry() as? LineString)?.coordinates().orEmpty().map { MapPoint(it.latitude(), it.longitude()) } }

/** The lines of every route stop's name as the map sets them, top to bottom. Call on the main thread. */
internal fun routeLabelLinesOn(map: MapLibreMap): List<List<String>> =
    map.style!!.getSourceAs<GeoJsonSource>(ROUTE_LABELS)!!.querySourceFeatures(null).map { stopLabelOf(it).lines }

/** Whether the map draws the start's ring. Call on the main thread. */
internal fun startDrawn(map: MapLibreMap): Boolean = map.queryRenderedFeatures(RectF(0f, 0f, map.width, map.height), "endpoints").any {
    it.getStringProperty("kind") == "start"
}

/** The offered ride's track on the screen, in map pixels. Call on the main thread. */
internal fun offeredOn(map: MapLibreMap): List<Offset> = map.style!!.getSourceAs<GeoJsonSource>(ROUTE_SOURCE)!!.querySourceFeatures(null)
    .filter { it.getStringProperty(LOOK) == RouteLook.OFFERED.name }
    .flatMap { feature ->
        (feature.geometry() as? LineString)?.coordinates().orEmpty().map { p ->
            map.projection.toScreenLocation(LatLng(p.latitude(), p.longitude())).let { Offset(it.x, it.y) }
        }
    }

/** The stop name a feature of [ROUTE_LABELS] sets, with its platform and action as the map sets them below it. */
internal fun stopLabelOf(feature: org.maplibre.geojson.Feature): StopLabel {
    fun text(key: String) = if (feature.hasProperty(key)) feature.getStringProperty(key) else null
    return StopLabel(
        MapPoint(0.0, 0.0),
        text(LABEL_NAME)!!,
        next = feature.getBooleanProperty("next"),
        action = text(LABEL_ACTION),
        platform = text(LABEL_PLATFORM)
    )
}

/** The dotted walks of the route on the screen, ahead and behind, as straight pieces in map pixels. Call on the main thread. */
internal fun walksOn(map: MapLibreMap): List<Segment> = routeLinesOn(map, setOf(RouteLook.WALK.name, RouteLook.WALKED.name))

/**
 * What may stand of the cancelled pill "12": as the map places pills, only where the free map shows its width and 24 dp more of
 * its thin track, and only where it stands there whole, 8 dp inside the free map and 16 dp from the [position]. The test reads
 * the free map from the layout, the map from its own covers; so a pill is required only with 8 dp to spare on each of these,
 * and ruled out only where it lacks them without any. In between either is right, as long as no other pill stands.
 */
private fun cancelledPillsAllowed(activity: MainActivity, map: MapLibreMap, free: Rect, position: MapPoint): CancelledPill {
    val dp = activity.resources.displayMetrics.density
    val track = routeLinesOn(map, setOf(RouteLook.CANCELLED.name))
    val size = pillSizes(activity)(RoutePill("12", LineColors(0, 0), LineState.CANCELLED, MapPoint(0.0, 0.0)))
    val here = map.projection.toScreenLocation(LatLng(position.latitude, position.longitude)).let { Offset(it.x, it.y) }
    val room = track.sumOf { visibleLength(listOf(it.from, it.to), free).toDouble() }.toFloat() - size.width
    fun standsWhole(spare: Float) = room >= (24 + spare) * dp &&
        track.any { segment ->
            val steps = ((segment.to - segment.from).getDistance() / 4f).toInt().coerceAtLeast(1)
            (0..steps).any { k ->
                val at = segment.from + (segment.to - segment.from) * (k.toFloat() / steps)
                val box = Rect(at - Offset(size.width / 2, size.height / 2), size)
                free.deflate((8 + spare) * dp).let { it.contains(box.topLeft) && it.contains(box.bottomRight) } &&
                    box.inflate((16 + spare) * dp).contains(here).not()
            }
        }
    return CancelledPill(required = standsWhole(8f), possible = standsWhole(0f), "Platz ${room / dp} dp")
}

/** Whether the cancelled pill must stand, may stand, and what was measured. */
private class CancelledPill(val required: Boolean, val possible: Boolean, val measured: String) {
    fun allows(pills: Set<Pair<String?, String?>>): Boolean {
        val pill = "12" to LineState.CANCELLED.name
        return pills == setOf(pill) && possible || pills.isEmpty() && !required
    }
}

/** The route's lines drawn in these [looks] on the screen, in map pixels. Call on the main thread. */
internal fun routeLinesOn(map: MapLibreMap, looks: Set<String>): List<Segment> =
    map.style!!.getSourceAs<GeoJsonSource>(ROUTE_SOURCE)!!.querySourceFeatures(null)
        .filter { it.getStringProperty(LOOK) in looks }
        .flatMap { feature ->
            (feature.geometry() as? LineString)?.coordinates().orEmpty().map { p ->
                map.projection.toScreenLocation(LatLng(p.latitude(), p.longitude())).let { Offset(it.x, it.y) }
            }.zipWithNext(::Segment)
        }

/** Whether [box] lies whole inside this rectangle. */
private fun Rect.holds(box: Rect) = box.left >= left && box.top >= top && box.right <= right && box.bottom <= bottom

/** Where the [shot] shows ink inside [map], every fourth pixel: how many and their bounding box, to say where a name went. */
private fun inkOn(shot: android.graphics.Bitmap, map: Rect, inked: (Int) -> Boolean): String {
    var count = 0
    var bounds: Rect? = null
    for (x in map.left.toInt().coerceAtLeast(0) until map.right.toInt().coerceAtMost(shot.width) step 4) {
        for (y in map.top.toInt().coerceAtLeast(0) until map.bottom.toInt().coerceAtMost(shot.height) step 4) {
            if (!inked(shot.getPixel(x, y))) continue
            count++
            val dot = Rect(x.toFloat(), y.toFloat(), x + 1f, y + 1f)
            bounds = bounds?.let {
                Rect(minOf(it.left, dot.left), minOf(it.top, dot.top), maxOf(it.right, dot.right), maxOf(it.bottom, dot.bottom))
            } ?: dot
        }
    }
    return "$count Proben in $bounds (Bild ${shot.width}×${shot.height})"
}

/** How far a pixel may lie from the ink's colour in each channel and still count as the name's letters. */
private const val INK_SLACK = 24

/** The least pixels of ink that make a name drawn: a few strokes of its letters. */
private const val MIN_INK_PIXELS = 12

/** A line of the break's phrase in the head ("schaffst du nicht", "fällt aus") that holds one word of it alone; null where none. */
private fun SemanticsNodeInteractionsProvider.loneWordOfThePhrase(): String? {
    val layouts = mutableListOf<TextLayoutResult>()
    onNodeWithTag("maneuverDistance", useUnmergedTree = true).fetchSemanticsNode()
        .config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
    val text = layouts.single()
    val lines = (0 until text.lineCount).map { text.layoutInput.text.text.substring(text.getLineStart(it), text.getLineEnd(it)).trim() }
    return lines.takeIf { it.size > 1 }?.firstOrNull { ' ' !in it }?.let { "„$it“ alone in $lines" }
}

/**
 * In the offer's cost beside "dann": the width of the first dot between its facts as drawn, and of the dot before "dann", both
 * from where the text before them ends; px.
 */
private fun SemanticsNodeInteractionsProvider.offerCostJoints(): Pair<Float, Float> {
    val costNode = onNode(hasAnyAncestor(hasTestTag("offerCost")) and hasText("an ", substring = true), useUnmergedTree = true)
        .fetchSemanticsNode()
    val layouts = mutableListOf<TextLayoutResult>()
    costNode.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
    val cost = layouts.single()
    val shown = cost.layoutInput.text.text
    val joint = Regex("""[ \u00A0]·[ \u00A0]""").find(shown) ?: error("no dot in „$shown“")
    val between = cost.getHorizontalPosition(joint.range.last + 1, true) - cost.getHorizontalPosition(joint.range.first, true)
    val end = costNode.positionInRoot.x + cost.getLineRight(cost.lineCount - 1)
    val dot = onNodeWithTag("offerThenJoint", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
    val then = onNodeWithTag("offerThen", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
    assertTrue("the dot before „dann“ $dot right after the cost ending at $end", kotlin.math.abs(dot.left - end) <= 1f)
    return between to (then.left - end)
}

/** A box reaching past every edge of the map view, to ask the map for all it draws. */

/**
 * A trip that ends with a ride, as from Köln Neumarkt to Bonn Hbf: a walk of 200 m to the tram 18, a transfer on foot at Köln
 * Dom/Hbf and the IC 35 to Bonn Hbf, where the trip ends.
 */
private object BonnTrip {
    val home = MapPoint(50.9357, 6.9500)
    val neumarkt = MapPoint(50.9356, 6.9472)
    val dom = MapPoint(50.9425, 6.9575)
    val hbf = MapPoint(50.9432, 6.9588)
    val bonnHbf = MapPoint(50.7320, 7.0970)
    val stopNeumarkt = TransitStop("Köln Neumarkt", "1", "nv:kn")
    val stopDom = TransitStop("Köln Dom/Hbf", "1", "nv:kd")
    val stopHbf = TransitStop("Köln Hbf", "4", "nv:kh")
    val stopBonn = TransitStop("Bonn Hbf", "2", "nv:bh")
    val tramTrack = listOf(neumarkt, MapPoint(50.9385, 6.9480), MapPoint(50.9410, 6.9540), dom)
    val railTrack = listOf(
        hbf,
        MapPoint(50.9460, 6.9500),
        MapPoint(50.9350, 6.9300),
        MapPoint(50.8800, 6.9600),
        MapPoint(50.7800, 7.0400),
        MapPoint(50.7380, 7.0930),
        bonnHbf
    )

    /** A ride's ring: 4.5 dp and its 2.5 dp stroke. */
    const val RING_RADIUS_DP = 7f

    /** The destination's dot: 7 dp and its 2 dp rim. */
    const val DOT_RADIUS_DP = 9f

    /** The vehicle: 12 dp and its 2.5 dp halo. */
    const val VEHICLE_RADIUS_DP = 14.5f

    /** The least room between a name of the base map and a route stop's name or a pill. */
    const val BASE_NAME_APART_DP = 8f

    fun connection(at: (Int, Int) -> ZonedDateTime): TransitConnection {
        fun i(hour: Int, minute: Int) = at(hour, minute).toInstant()
        return TransitConnection(
            i(7, 58),
            i(8, 40),
            listOf(
                TransitLeg("WALK", null, null, null, null, null, stopNeumarkt, i(7, 58), i(8, 2), 200.0, listOf(home, neumarkt)),
                TransitLeg(
                    "TRAM", "18", null, null, "Köln Buchheim", stopNeumarkt, stopDom, i(8, 3), i(8, 8), 1_100.0, tramTrack,
                    trip = "nv:t18", serviceDate = "2026-11-18"
                ),
                TransitLeg("WALK", null, null, null, null, stopDom, stopHbf, i(8, 8), i(8, 11), 120.0, listOf(dom, hbf)),
                TransitLeg(
                    "RAIL", null, null, "IC 35", "Norddeich Mole", stopHbf, stopBonn, i(8, 15), i(8, 40), 28_000.0, railTrack,
                    trip = "nv:ic35", serviceDate = "2026-11-18", service = "LONG_DISTANCE"
                )
            )
        )
    }

    /** The tram 9 from the same stop instead of the 18: east first, where the 18 runs north, then on to Dom/Hbf. */
    fun offer(at: (Int, Int) -> ZonedDateTime): TransitConnection {
        val planned = connection(at)
        val ninth = listOf(neumarkt, MapPoint(50.9352, 6.9520), MapPoint(50.9380, 6.9570), dom)
        return planned.copy(
            legs = planned.legs.mapIndexed { i, leg -> if (i == 1) leg.copy(line = "9", points = ninth, trip = "nv:t9") else leg }
        )
    }
}

/** The first lines of the route's stop names MapLibre has drawn, in its three layers of names. Call on the main thread. */
private fun renderedRouteNames(map: MapLibreMap): List<String> =
    map.queryRenderedFeatures(RectF(0f, 0f, map.width, map.height), ROUTE_LABELS, END_STOP_LABELS, NEXT_STOP_LABEL)
        .map { stopLabelOf(it).text }

private fun Point.toMapPoint() = MapPoint(latitude(), longitude())
