package de.quervia.app

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.Rect as AreaRect
import android.graphics.RectF
import android.hardware.display.DisplayManager
import android.media.ImageReader
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.Settings
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import androidx.car.app.CarContext
import androidx.car.app.SurfaceContainer
import androidx.car.app.navigation.model.RoutePreviewNavigationTemplate
import androidx.car.app.testing.SessionController
import androidx.car.app.testing.TestAppManager
import androidx.car.app.testing.TestCarContext
import androidx.car.app.testing.TestScreenManager
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import de.quervia.app.car.CarMap
import de.quervia.app.car.QuerviaCarSession
import de.quervia.app.data.AvoidedClosure
import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.DataStatus
import de.quervia.app.data.Incident
import de.quervia.app.data.Incidents
import de.quervia.app.data.Jam
import de.quervia.app.data.LocationAccess
import de.quervia.app.data.LocationOutcome
import de.quervia.app.data.LocationSource
import de.quervia.app.data.MapPoint
import de.quervia.app.data.NO_CAR_SERVICE
import de.quervia.app.data.Place
import de.quervia.app.data.PlanningService
import de.quervia.app.guidance.Announcement
import de.quervia.app.guidance.Guidance
import de.quervia.app.guidance.Haptic
import de.quervia.app.guidance.LARGE_FONT
import de.quervia.app.guidance.NavigationService
import de.quervia.app.guidance.NavigationSession
import de.quervia.app.guidance.Pace
import de.quervia.app.guidance.RouteStep
import de.quervia.app.guidance.Turn
import de.quervia.app.guidance.Way
import de.quervia.app.map.CAR_BAND_LEAST_DP
import de.quervia.app.map.HEADING
import de.quervia.app.map.LOOK
import de.quervia.app.map.NEXT_TURN
import de.quervia.app.map.RIDER_ARROW
import de.quervia.app.map.ROUTE_LINE
import de.quervia.app.map.TURN_MARK_DP
import de.quervia.app.planner.RouteLook
import de.quervia.app.transit.PlanningZone
import de.quervia.app.ui.MORE_BELOW
import de.quervia.app.ui.SEP
import java.time.Duration
import java.time.LocalDateTime
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap

/** Start, follow and finish a navigation by bicycle, by car or on foot; only the planning boundary and the device location are fixed. */
@RunWith(AndroidJUnit4::class)
class NavigationFlowTest {
    @get:Rule val compose = emptyComposeRule()

    @get:Rule val layout = LayoutGuard()

    private val application = ApplicationProvider.getApplicationContext<QuerviaApplication>()
    private val start = Place("Gottesweg", "Zollstock, Köln", "Straße", GOTTESWEG)
    private val end = Place("Venloer Straße", "Ehrenfeld, Köln", "Straße", MapPoint(50.9345, 6.9343))
    private val corner = MapPoint(50.9345, 6.9300)
    private val jog = MapPoint(50.9345, 6.93085)
    private val route = BicycleRoute(
        listOf(start.point, corner, jog, end.point),
        800.0,
        200.0,
        listOf(
            RouteStep(Turn.DEPART, "Gottesweg", start.point, 500.0),
            RouteStep(Turn.RIGHT, "Venloer Straße", corner, 60.0),
            RouteStep(Turn.SLIGHT_LEFT, null, jog, 240.0)
        )
    )
    private val fixes = Channel<LocationOutcome>(Channel.UNLIMITED)
    private val planned = java.util.concurrent.atomic.AtomicInteger()
    private val said = java.util.Collections.synchronizedList(mutableListOf<Pair<Announcement, Boolean>>())

    @Before fun setUp() {
        application.clearSavedDestinations()
        // The location foreground service and its notification need the grants a user gives on "Begleiten".
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        automation.grantRuntimePermission(application.packageName, Manifest.permission.ACCESS_FINE_LOCATION)
        if (Build.VERSION.SDK_INT >= 33) automation.grantRuntimePermission(application.packageName, Manifest.permission.POST_NOTIFICATIONS)
        application.testService = object : PlanningService {
            override val mapStyle = PLAIN_MAP_STYLE
            override suspend fun search(query: String) = listOf(if (query.startsWith("Gottes")) start else end)
            override suspend fun bicycleRoute(start: MapPoint, destination: MapPoint) =
                if (planned.getAndIncrement() == 0) route else detour(start, destination)
        }
        application.testGuidance = object : Guidance {
            override fun announce(announcement: Announcement, speak: Boolean) {
                said += announcement to speak
            }
        }
        if (application.navigation.muted.value) application.navigation.toggleMute()
        application.testLocation = object : LocationSource {
            override fun access() = LocationAccess.PRECISE
            override suspend fun currentFix() = LocationOutcome.NoFix
            override fun fixes(): Flow<LocationOutcome> = this@NavigationFlowTest.fixes.receiveAsFlow()
        }
    }

    @After fun reset() {
        application.navigation.stop()
        if (application.navigation.muted.value) application.navigation.toggleMute()
        application.testGuidance = null
        application.testService = null
        application.testLocation = null
        application.testClock = null
    }

    /** Plans the way from Gottesweg to Venloer Straße by car, which the service answers with [drive]. */
    private fun planByCar(drive: BicycleRoute): ActivityScenario<MainActivity> {
        val bicycles = application.testService!!
        application.testService = object : PlanningService by bicycles {
            override suspend fun dataStatus() =
                DataStatus(false, "r", null, null, null, null, planningArea = "Deutschland", carArea = "Deutschland")
            override suspend fun carRoute(start: MapPoint, destination: MapPoint) = drive
        }
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        runCatching {
            compose.chooseVenloerFromGottesweg()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("modeCar").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("modeCar").performClick()
        }.onFailure { scenario.close() }.getOrThrow()
        return scenario
    }

    /** Street and town names of the base map that lie on the car's band move beside it or give way while guiding. */
    @Test fun noNameOfTheBaseMapLiesOnTheCarRoute() = compose.guidedClearOfBaseNames(application, fixes, corner) { planByCar(route) }

    @OnlyIn("hoch")
    @Test
    fun onlyACarGuidanceLeadsTheCarsMap() = compose.carGuidancesAmongOthers(application)

    @OnlyIn("hoch")
    @Test
    fun aRoutePlannedBeforeTheCarShowsTheMapIsFramedWhole() = compose.previewBeforeTheMap(application)

    @OnlyIn("hoch")
    @Test
    fun aRoutePreviewedDuringACarGuidanceIsFramedWhole() = compose.previewDuringGuidance(application)

    @OnlyIn("hoch")
    @Test
    fun theCarsMapRestsWhileTheCarsControlsComeAndGo() = compose.controlsOverTheCarsMap(application)

    private fun waitForText(tag: String, text: String) = compose.waitUntil(5_000) {
        compose.onAllNodes(hasTestTag(tag) and hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()
    }

    @Test fun losLeadsTurnByTurnToTheDestinationAndBackToThePlanner() {
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            compose.chooseVenloerFromGottesweg()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("startNavigation").fetchSemanticsNodes().isNotEmpty() }
            // A service that plans no cars still shows the car field, but without a duration and with its reason.
            compose.waitForDuration("modeCar", "entfällt")
            compose.onNodeWithTag("modeBicycleDuration", useUnmergedTree = true).assertTextEquals("4\u00A0Min.")
            compose.onNodeWithTag("modeCar").performClick()
            compose.onNodeWithTag("routeError").assertTextEquals(NO_CAR_SERVICE)
            compose.onNodeWithTag("startNavigation").assertDoesNotExist()
            compose.onNodeWithTag("modeBicycle").performClick()
            compose.assertFirstStepsOnlyAcross(scenario)
            compose.onNodeWithTag("startNavigation").performClick()

            compose.onNodeWithTag("maneuverText").assertTextEquals("Warte auf Standort …")
            compose.onNodeWithTag("navigationRemaining").assertTextEquals("noch 4\u00A0Min.${SEP}800 m")
            compose.onNodeWithTag("startField").assertDoesNotExist()

            fixes.trySend(LocationOutcome.Fix(MapPoint(50.9310, 6.93003), 8f, false))
            waitForText("maneuverText", "Rechts abbiegen auf Venloer Straße")
            compose.onNodeWithTag("maneuverDistance").assertTextEquals("400 m")
            compose.onNodeWithTag("thenManeuver").assertTextContains("in 60 m", substring = true)
            compose.onNodeWithTag("navigationRemaining").assertTextEquals("noch 3\u00A0Min.${SEP}700 m")
            // The same three controls as on a connection, reached by their words.
            listOf("Beenden", "Ton", "Schritte").forEach { compose.onNodeWithText(it, useUnmergedTree = true).assertIsDisplayed() }

            fixes.trySend(LocationOutcome.Fix(MapPoint(50.9345, 6.9341), 6f, false))
            waitForText("maneuverText", "Ziel erreicht")
            compose.onNodeWithTag("stopNavigation").assertTextEquals("Fertig").performClick()

            compose.waitUntil(5_000) { compose.onAllNodesWithTag("routeDuration").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("stopDialog").assertDoesNotExist()
            compose.onNodeWithTag("maneuver").assertDoesNotExist()
        } finally {
            scenario.closeUpright()
        }
    }

    @Test fun onFootTheFieldLeadsToAGuidedWalkThatEndsAtTheDestination() {
        val walk = walkByTheStairs(start.point, corner, end.point)
        val bicycles = application.testService!!
        application.testService = object : PlanningService by bicycles {
            override suspend fun dataStatus() = DataStatus(false, "r", null, null, null, null, walk = true)
            override suspend fun walkRoute(start: MapPoint, destination: MapPoint) = walk
        }
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            compose.chooseVenloerFromGottesweg()
            compose.waitForDuration("modeWalk", "11\u00A0Min.")
            compose.onNodeWithTag("modeWalk").assertIsDisplayed().performClick()
            compose.onNodeWithTag("modeWalk").assertIsSelected()
            compose.onNodeWithTag("routeDuration").assertIsDisplayed().assertTextEquals("11 Min.")
            compose.onNodeWithTag("startNavigation").scrolledToWhere(scenario.startScrolls()).assertIsDisplayed().performClick()
            waitForText("maneuverText", "Warte auf Standort …")

            // The first position may be anywhere on the way, the next only as far on as someone walks: 32 m, then 14 m before the end.
            fixes.trySend(LocationOutcome.Fix(MapPoint(50.9345, 6.933844), 5f, false))
            waitForText("maneuverText", "Weiter auf die Treppe")
            compose.onNodeWithTag("maneuverText").assertIsDisplayed()

            fixes.trySend(LocationOutcome.Fix(MapPoint(50.9345, 6.9341), 5f, false))
            waitForText("maneuverText", "Ziel erreicht")
            compose.onNodeWithTag("stopNavigation").assertTextEquals("Fertig").performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("routeDuration").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("modeWalk").assertIsSelected()
            assertEquals("the bicycle is asked only for the planning", 1, planned.get())
        } finally {
            scenario.close()
        }
    }

    @Test fun byCarTheFieldShowsItsDurationAndGuidanceNamesTheSigns() {
        val drive = motorwayDrive(start.point, corner, jog, end.point)
        val cars = java.util.concurrent.atomic.AtomicInteger()
        val bicycles = application.testService!!
        application.testService = object : PlanningService by bicycles {
            override suspend fun dataStatus() =
                DataStatus(false, "r", null, null, null, null, planningArea = "Deutschland", carArea = "Deutschland")
            override suspend fun carRoute(start: MapPoint, destination: MapPoint) = drive.also { cars.incrementAndGet() }
        }
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            compose.chooseVenloerFromGottesweg()
            // All modes are asked at once; the car field shows its duration before it is chosen.
            compose.waitForDuration("modeCar", "2:05\u00A0h")
            compose.onNodeWithTag("modeCar").performClick()
            compose.waitUntil(
                5_000
            ) { compose.onAllNodes(hasTestTag("routeDuration") and hasText("2\u00A0Std. 5\u00A0Min.")).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("modeCar").assertIsSelected()
            // With the dot where it shares the line, without where it opens one.
            compose.onNodeWithTag("routeTraffic").assert(hasText("ohne Verkehrslage") or hasText(" ·\u00A0ohne Verkehrslage"))
            // The notes open in place; "Begleiten" stays where it was, above the switch.
            val start = compose.onNodeWithTag("startNavigation").getUnclippedBoundsInRoot()
            compose.onNodeWithTag("routeNotes").performScrollTo().performClick()
            compose.onNodeWithTag("transitAttribution").assertTextContains("ohne aktuelle Verkehrslage", substring = true)
            compose.assertStartStays(scenario, start)
            assertEquals(1, cars.get())
            // Choosing the car asked nothing again.
            val bicycleRoutes = planned.get()
            assertEquals(1, bicycleRoutes)
            compose.onNodeWithTag("startNavigation").scrolledToWhere(scenario.startScrolls()).performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("maneuver").fetchSemanticsNodes().isNotEmpty() }

            fixes.trySend(LocationOutcome.Fix(MapPoint(50.9310, 6.93003), 8f, false))
            compose.assertMotorwayLines(scenario.lowColumn())
            compose.onNodeWithTag("navigationRemaining").assertTextContains("noch 1\u00A0Std. 48\u00A0Min.", substring = true)
            compose.waitUntil(5_000) { said.isNotEmpty() }
            assertEquals(
                "Navigation gestartet. " +
                    "In 400 Metern rechts halten auf die A 3 Richtung Köln und Frankfurt am Main, am Kreuz Bonn/Siegburg.",
                said[0].first.text
            )
            fixes.trySend(LocationOutcome.Fix(MapPoint(50.9340, 6.9300), 5f, false))
            compose.waitUntil(5_000) { said.size == 2 }
            assertEquals(
                Announcement(JETZT_A3_DANN_B55, Haptic.RIGHT),
                said[1].first
            )
            compose.endGuidance()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("routeDuration").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("modeCar").assertIsSelected()
            assertEquals(bicycleRoutes, planned.get())
        } finally {
            scenario.close()
        }
    }

    @Test fun byCarJamsCountInTheDurationAndTrafficReportsAreShownBeforeTheyCome() {
        val drive = BicycleRoute(
            listOf(start.point, corner, jog, end.point),
            800.0,
            600.0,
            listOf(RouteStep(Turn.DEPART, null, start.point, 500.0, ref = "A 3"), RouteStep(Turn.RIGHT, null, corner, 60.0)),
            jams = listOf(Jam(300.0, 450.0, 720.0, "A 3", standing = true)),
            incidents = Incidents(
                listOf(Incident(300.0, 450.0, "A 3", "roadworks", "A3 Baustelle", closed = false)),
                listOf(AvoidedClosure("A 4", "A4 gesperrt"))
            )
        )
        val scenario = planByCar(drive)
        try {
            // Ten minutes on free roads and twelve in the jam.
            compose.waitUntil(
                5_000
            ) { compose.onAllNodes(hasTestTag("routeDuration") and hasText("22 Min.")).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("routeJams").scrolledToWhere(scenario.across()).assertIsDisplayed()
                .assertTextEquals("Mit 12 Min. Stau auf der A 3")
            compose.onNodeWithTag("routeClosures").scrolledToWhere(scenario.across()).assertIsDisplayed()
                .assertTextEquals("Umfährt Vollsperrung auf der A 4")
            // With the jams in the time it no longer says it knows no traffic.
            compose.onNodeWithTag("routeTraffic").assertDoesNotExist()
            compose.onNodeWithTag("routeNotes").performScrollTo().performClick()
            compose.onNodeWithTag("transitAttribution").performScrollTo().assertIsDisplayed()
                .assertTextContains("Die Autobahn GmbH des Bundes", substring = true)
                .assertTextContains("Verkehrsmeldungen für ganz Deutschland", substring = true)
                .assertTextContains("Verkehrsinformationszentrale NRW", substring = true)
                .assertTextContains("Baustellen und Sperrungen der Städte", substring = true)
            // "Begleiten" stays at the foot while the notes are open, also across; above font scale 1.3 there it scrolls with them.
            compose.onNodeWithTag("startNavigation").scrolledToWhere(scenario.startScrolls()).performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("maneuver").fetchSemanticsNodes().isNotEmpty() }

            fixes.trySend(LocationOutcome.Fix(MapPoint(50.9310, 6.93003), 8f, false))
            compose.waitUntil(5_000) {
                compose.onAllNodes(
                    hasTestTag("navigationNotice") and hasText("Stau in 200 m auf der A 3 · 12 Min. länger")
                ).fetchSemanticsNodes()
                    .isNotEmpty()
            }
            compose.assertNotices(scenario, "Stau in 200 m auf der A 3 · 12 Min. länger", "Baustelle in 200 m auf der A 3")
            // The jam is still ahead, so the rest of the way counts its twelve minutes.
            compose.onNodeWithTag("navigationRemaining").assertTextContains("noch 21 Min.", substring = true)

            // Past the jam it is gone with the roadworks, and so is its delay.
            fixes.trySend(LocationOutcome.Fix(MapPoint(50.9345, 6.9302), 6f, false))
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("navigationNotice").fetchSemanticsNodes().isEmpty() }
            compose.onNodeWithTag("navigationRemaining").assertTextContains("noch 4 Min.", substring = true)
            compose.endGuidance()
        } finally {
            scenario.close()
        }
    }

    @Test fun navigationCanBeEndedBeforeArrival() {
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            compose.chooseVenloerFromGottesweg()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("startNavigation").fetchSemanticsNodes().isNotEmpty() }
            compose.assertPanelRestsOnTheSwitch(scenario)
            compose.onNodeWithTag("startNavigation").performClick()
            compose.keepGuidingWhenAsked(scenario, application.navigation)
            compose.endGuidance()
            compose.onNodeWithTag("routeDuration").assertTextEquals("4 Min.")
            compose.onNodeWithTag("routeTitle", useUnmergedTree = true).assertTextContains("Venloer Straße")
            // Back in the planner the panel rests on the switch as before, below the own-position button and the attribution.
            compose.assertPanelRestsOnTheSwitch(scenario)
            compose.onNodeWithTag("routeNotes").performScrollTo().performClick()
            compose.onNodeWithTag("planRoute").performScrollTo().performClick()
            compose.waitUntil(5_000) { planned.get() == 2 && compose.onAllNodesWithTag("routeLoading").fetchSemanticsNodes().isEmpty() }
            compose.assertPanelRestsOnTheSwitch(scenario)
        } finally {
            scenario.close()
        }
    }

    private fun ongoing(): Notification? =
        application.getSystemService(NotificationManager::class.java).activeNotifications.firstOrNull()?.notification

    private fun waitForNotification(title: String) = compose.waitUntil(5_000) {
        ongoing()?.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.contains(title) == true
    }

    private fun startNavigation(): ActivityScenario<MainActivity> = ActivityScenario.launch(MainActivity::class.java).also {
        compose.chooseVenloerFromGottesweg()
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("startNavigation").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("startNavigation").performClick()
        // Until the guidance screen shows, the planner may still be listening for the position dot.
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("maneuver").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun guidanceGoesOnInTheBackgroundAndAcrossARotationWithTheNextTurnInTheNotification() {
        val scenario = startNavigation()
        try {
            waitForNotification("Navigation läuft")
            fixes.trySend(LocationOutcome.Fix(MapPoint(50.9310, 6.93003), 8f, false))
            waitForNotification("400 m · Rechts abbiegen auf Venloer Straße")
            assertEquals("Ankunft ca.", ongoing()!!.extras.getCharSequence(Notification.EXTRA_TEXT).toString().take(11))
            assertShownOnTheLockScreen(ongoing()!!)
            // The whole route as a bar, in meters: 100 of 800 behind the rider.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
                assertEquals(true, ongoing()!!.extras.getBoolean(NavigationService.EXTRA_REQUEST_PROMOTED_ONGOING))
            } else {
                assertEquals(800, ongoing()!!.extras.getInt(Notification.EXTRA_PROGRESS_MAX))
                assertTrue(ongoing()!!.extras.getInt(Notification.EXTRA_PROGRESS) in 50..150)
            }

            scenario.moveToState(Lifecycle.State.CREATED)
            fixes.trySend(LocationOutcome.Fix(MapPoint(50.9345, 6.9302), 8f, false))
            waitForNotification("Leicht links")

            scenario.moveToState(Lifecycle.State.RESUMED)
            scenario.recreate()
            waitForText("maneuverText", "Leicht links")

            fixes.trySend(LocationOutcome.Fix(MapPoint(50.9345, 6.9341), 6f, false))
            waitForText("maneuverText", "Ziel erreicht")
            waitForNotification("Ziel erreicht")
            // The service stays a few seconds after the arrival, so "Ziel erreicht" is still said in the background.
            compose.waitUntil(15_000) { ongoing() == null }
            compose.onNodeWithTag("stopNavigation").performClick()
        } finally {
            scenario.close()
        }
    }

    /** Not silent (a Pixel hides silent ones when locked), and readable with "sensitive content" hidden. */
    private fun assertShownOnTheLockScreen(notification: Notification) {
        val manager = application.getSystemService(NotificationManager::class.java)
        val channel = manager.getNotificationChannel(notification.channelId)
        assertEquals(NotificationManager.IMPORTANCE_DEFAULT, channel.importance)
        assertNull("The app speaks itself; the channel makes no sound", channel.sound)
        assertEquals(false, channel.shouldVibrate())
        assertEquals(Notification.VISIBILITY_PUBLIC, notification.visibility)
        assertNull("The old silent channel is gone", manager.getNotificationChannel("navigation"))
    }

    /**
     * Locked with a PIN, set up like a Pixel: silent notifications hidden and sensitive content hidden. The next turn must
     * still be readable without unlocking; with the old silent channel nothing showed at all. Locked, the card is
     * collapsed to the title and the bar; the arrival line shows once it is pulled open.
     */
    @Test fun theNextTurnIsReadableOnTheLockScreen() {
        val settings = listOf("lock_screen_show_silent_notifications", "lock_screen_allow_private_notifications")
        val saved = settings.associateWith { shell("settings get secure $it").trim() }
        val lockScreen = LockScreen(application)
        val scenario = startNavigation()
        // The cleanup runs even when a step before it fails: a device left locked fails every later test of the run.
        runAll(
            {
                fixes.trySend(LocationOutcome.Fix(MapPoint(50.9310, 6.93003), 8f, false))
                waitForNotification("400 m · Rechts abbiegen auf Venloer Straße")
                settings.forEach { shell("settings put secure $it 0") }
                lockScreen.lockWithPin()
                assertTrue("Next turn on the lock screen", lockScreen.shows("Rechts abbiegen auf Venloer"))
                // Evidence for the pull request; the verify skill pulls and removes it.
                shell("screencap -p /sdcard/Download/quervia-sperrbildschirm.png")
            },
            lockScreen::removePinAndUnlock,
            { saved.forEach { (key, value) -> shell("settings put secure $key ${value.takeUnless { it == "null" } ?: 1}") } },
            { scenario.close() }
        )
    }

    @Test fun beendenInTheNotificationEndsTheNavigation() {
        val scenario = startNavigation()
        try {
            waitForNotification("Navigation läuft")
            ongoing()!!.actions.single { it.title == "Beenden" }.actionIntent.send()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("routeDuration").fetchSemanticsNodes().isNotEmpty() }
            compose.waitUntil("Benachrichtigung nach „Beenden“ weg", 5_000) { ongoing() == null }
            assertNull("Navigation nach „Beenden“ vorbei", application.navigation.state.value)
            compose.onNodeWithTag("routeDuration").assertIsDisplayed()
        } finally {
            scenario.close()
        }
    }

    @Test fun turnsAreAnnouncedWithVibrationAndMutingSilencesOnlyTheVoiceForTheNextRideToo() {
        val scenario = startNavigation()
        try {
            fixes.trySend(LocationOutcome.Fix(MapPoint(50.9310, 6.93003), 8f, false))
            compose.waitUntil(5_000) { said.isNotEmpty() }
            assertEquals(Announcement("Navigation gestartet. In 400 Metern rechts abbiegen auf Venloer Straße.", null) to true, said[0])

            compose.onNodeWithTag("muteNavigation").assertContentDescriptionEquals("Ton, Ansagen stummschalten").performClick()
            compose.onNodeWithTag("muteNavigation").assertContentDescriptionEquals("Ton, Ansagen einschalten")
            assertEquals(
                true,
                application.getSharedPreferences("navigation", android.content.Context.MODE_PRIVATE).getBoolean("muted", false)
            )
            fixes.trySend(LocationOutcome.Fix(MapPoint(50.9344, 6.9300), 5f, false))
            compose.waitUntil(5_000) { said.size == 2 }
            assertEquals(Announcement("Jetzt rechts abbiegen auf Venloer Straße, dann leicht links.", Haptic.RIGHT) to false, said[1])
        } finally {
            scenario.close()
        }
    }

    @Test fun leavingTheRouteReplansFromTheCurrentPositionToTheSameDestination() {
        // The session's own clock, moved on by hand: the replanning waits until the rider has been away for 6 s.
        val now = AtomicReference(LocalDateTime.of(2026, 12, 2, 10, 0).atZone(PlanningZone))
        application.testClock = { now.get() }
        val scenario = startNavigation()
        try {
            fixes.trySend(LocationOutcome.Fix(MapPoint(50.9310, 6.93003), 8f, false))
            waitForText("maneuverText", "Rechts abbiegen auf Venloer Straße")
            fixes.trySend(LocationOutcome.Fix(MapPoint(50.9315, 6.9310), 5f, false))
            waitForText("navigationNotice", "Abseits der Route")
            now.updateAndGet { it.plus(Duration.ofMillis(6_500)) }
            fixes.trySend(LocationOutcome.Fix(MapPoint(50.9318, 6.9312), 5f, false))
            waitForText("maneuverText", "Links abbiegen auf Ehrenfeldgürtel")
            assertEquals(2, planned.get())
            compose.onAllNodes(hasTestTag("navigationNotice") and hasText("Abseits", substring = true)).assertCountEquals(0)
            // The route is there at once, so only its own words are said.
            compose.waitUntil(5_000) { said.last().first.text.startsWith("Neue Route. In ") }
            assertEquals(emptyList<String>(), said.map { it.first.text }.filter { it.startsWith("Abseits") })
        } finally {
            scenario.close()
        }
    }

    private fun map(scenario: ActivityScenario<MainActivity>): MapLibreMap {
        val map = AtomicReference<MapLibreMap>()
        scenario.onActivity { activity -> findMapView(activity.window.decorView)!!.getMapAsync { map.set(it) } }
        compose.waitUntil(5_000) { map.get() != null }
        return map.get()
    }

    /**
     * A finger drag through the system's input, as on the device. Compose's own swipe is not used: its events carry no pressure,
     * and MapLibre's move detector ignores a move whose pressure drops to zero, so the map would never see a gesture.
     */
    private fun swipeMap(scenario: ActivityScenario<MainActivity>) {
        val screen = IntArray(2)
        val size = IntArray(2)
        scenario.onActivity { activity ->
            findMapView(activity.window.decorView)!!.let {
                it.getLocationOnScreen(screen)
                size[0] = it.width
                size[1] = it.height
            }
        }
        val from = Offset(screen[0] + size[0] * .5f, screen[1] + size[1] * .5f)
        val to = Offset(screen[0] + size[0] * .3f, screen[1] + size[1] * .35f)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val down = android.os.SystemClock.uptimeMillis()
        fun send(action: Int, at: Offset, time: Long) {
            val event = android.view.MotionEvent.obtain(down, time, action, at.x, at.y, 0)
            event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
            instrumentation.sendPointerSync(event)
            event.recycle()
        }
        send(android.view.MotionEvent.ACTION_DOWN, from, down)
        val steps = 20
        for (i in 1..steps) send(android.view.MotionEvent.ACTION_MOVE, from + (to - from) * (i / steps.toFloat()), down + i * 16L)
        send(android.view.MotionEvent.ACTION_UP, to, down + (steps + 1) * 16L)
    }

    /**
     * A finger on the map stops the camera from following, a new fix no longer pulls it back, and "Zur Position" brings
     * it to the rider again; a fix too coarse to guide by, as in a train, is shown with its circle and followed as well.
     */
    @Test fun movingTheMapStopsFollowingUntilZurPosition() {
        val scenario = startNavigation()
        try {
            compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription("Karte bereit").fetchSemanticsNodes().isNotEmpty() }
            val map = map(scenario)
            // Moves the camera makes on its own; a finger's moves are gestures. MapLibre reports a start only from rest, so
            // the check below waits for the camera to rest first.
            val ownMoves = AtomicInteger()
            val resting = java.util.concurrent.atomic.AtomicBoolean(false)
            scenario.onActivity {
                map.addOnCameraMoveStartedListener {
                    resting.set(false)
                    if (it == MapLibreMap.OnCameraMoveStartedListener.REASON_API_ANIMATION) ownMoves.incrementAndGet()
                }
                map.addOnCameraIdleListener { resting.set(true) }
            }
            compose.onNodeWithTag("centerOnPosition").assertDoesNotExist()

            // Before any fix the button says so instead of jumping to the start of the route.
            swipeMap(scenario)
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("centerOnPosition").fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(
                hasTestTag("centerOnPosition") and hasContentDescription("Karte auf meinen Standort")
            ).assertHasClickAction().performClick()
            compose.onNodeWithTag("noPositionNotice").assertIsDisplayed().assertTextEquals("Gerade kein Standort.")
            compose.onNodeWithTag("centerOnPosition").assertIsDisplayed()

            val riding = MapPoint(50.9310, 6.93003)
            compose.waitUntil(5_000) { resting.get() }
            ownMoves.set(0)
            fixes.trySend(LocationOutcome.Fix(riding, 8f, false))
            waitForText("maneuverText", "Rechts abbiegen auf Venloer Straße")
            compose.waitForIdle()
            assertEquals("the camera must not follow a new fix after the user moved the map", 0, ownMoves.get())
            assertTrue(!cameraOn(scenario, map, riding))

            // A rotation keeps the map where the user left it.
            scenario.recreate()
            compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription("Karte bereit").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("centerOnPosition").assertIsDisplayed()
            val restored = map(scenario)
            assertTrue(!cameraOn(scenario, restored, riding))

            compose.onNodeWithTag("centerOnPosition").performClick()
            compose.waitUntil(5_000) { cameraOn(scenario, restored, riding) }
            compose.onNodeWithTag("centerOnPosition").assertDoesNotExist()

            // In a train: 150 m is too coarse to guide by, but it is where the device is now.
            val coarse = MapPoint(50.9330, 6.9325)
            fixes.trySend(LocationOutcome.Fix(coarse, 150f, false))
            compose.waitUntil(5_000) { cameraOn(scenario, restored, coarse) }
            compose.waitUntil(5_000) { drawnAt(scenario, restored, coarse, "rider") && drawnAt(scenario, restored, coarse, "accuracy") }
            compose.onNodeWithTag("maneuverDistance").assertTextEquals("400 m")
        } finally {
            scenario.close()
        }
    }

    /** The direction the rider's arrow is drawn in at [point], or null when no arrow is drawn there. */
    private fun arrowAt(scenario: ActivityScenario<MainActivity>, map: MapLibreMap, point: MapPoint): Double? {
        var heading: Double? = null
        scenario.onActivity {
            val screen = map.projection.toScreenLocation(LatLng(point.latitude, point.longitude))
            heading = map.queryRenderedFeatures(RectF(screen.x - 8, screen.y - 8, screen.x + 8, screen.y + 8), RIDER_ARROW)
                .firstOrNull()?.getNumberProperty(HEADING)?.toDouble()
        }
        return heading
    }

    private fun near(heading: Double?, expected: Double) = heading != null && Math.abs(((heading - expected + 540) % 360) - 180) < 2

    /**
     * With a direction of travel the rider is an arrow turned to it, also after the user turned the map away from it;
     * before the first fix, with a fix too coarse to guide by and at the destination a dot.
     */
    @Test fun theRiderIsAnArrowInTheDirectionOfTravelAndADotWithoutOne() {
        val scenario = startNavigation()
        try {
            compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription("Karte bereit").fetchSemanticsNodes().isNotEmpty() }
            val map = map(scenario)
            compose.onNodeWithTag("maneuverText").assertTextEquals("Warte auf Standort …")
            assertNull(arrowAt(scenario, map, start.point))

            // Northwards along the Gottesweg; the rider is drawn on the route, so the fix 2 m beside it shows on it.
            fixes.trySend(LocationOutcome.Fix(MapPoint(50.9310, 6.93003), 8f, false))
            val north = MapPoint(50.9310, 6.9300)
            compose.waitUntil(5_000) { cameraOn(scenario, map, north) && near(arrowAt(scenario, map, north), 0.0) }
            assertTrue("no dot under the arrow", !drawnAt(scenario, map, north, "rider"))

            // Right into the Venloer Straße: eastwards.
            fixes.trySend(LocationOutcome.Fix(MapPoint(50.9345, 6.9302), 6f, false))
            val east = MapPoint(50.9345, 6.9302)
            compose.waitUntil(5_000) { near(arrowAt(scenario, map, east), 90.0) }

            // The user moves the map and turns it away; the arrow keeps pointing east on it. The swipe ends following, and the
            // camera is then put on the rider turned to 200°, without the swipe's fling, so the rider is in view for the check.
            swipeMap(scenario)
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("centerOnPosition").fetchSemanticsNodes().isNotEmpty() }
            scenario.onActivity {
                map.cancelTransitions()
                map.moveCamera(
                    org.maplibre.android.camera.CameraUpdateFactory.newCameraPosition(
                        org.maplibre.android.camera.CameraPosition.Builder()
                            .target(
                                LatLng(east.latitude, east.longitude)
                            ).zoom(17.0).tilt(45.0).bearing(200.0).padding(0.0, 0.0, 0.0, 0.0).build()
                    )
                )
            }
            compose.waitUntil(5_000) { near(arrowAt(scenario, map, east), 90.0) }
            scenario.onActivity { assertEquals(200.0, map.cameraPosition.bearing, 1.0) }

            // In a train: a fix too coarse to guide by has no direction of travel.
            val coarse = MapPoint(50.9346, 6.9310)
            fixes.trySend(LocationOutcome.Fix(coarse, 150f, false))
            compose.onNodeWithTag("centerOnPosition").performClick()
            compose.waitUntil(5_000) { drawnAt(scenario, map, coarse, "rider") }
            assertNull(arrowAt(scenario, map, coarse))

            // At the destination the rider stands: a dot again.
            val there = MapPoint(50.9345, 6.9341)
            fixes.trySend(LocationOutcome.Fix(there, 6f, false))
            waitForText("maneuverText", "Ziel erreicht")
            compose.waitUntil(5_000) { drawnAt(scenario, map, MapPoint(50.9345, 6.9341), "rider") }
            assertNull(arrowAt(scenario, map, there))
        } finally {
            scenario.close()
        }
    }

    /**
     * Across, the guidance stands as a column beside the map, which keeps the full height; the arrow lies in the lower part
     * of the visible map, and turning the phone during the guidance keeps where it stands.
     */
    @Test fun acrossTheGuidanceStandsBesideTheMapAndTurningKeepsIt() {
        val scenario = startNavigation()
        try {
            compose.turnTo(scenario, across = true)
            fixes.trySend(LocationOutcome.Fix(MapPoint(50.9310, 6.93003), 8f, false))
            waitForText("maneuverText", "Venloer")
            val column = compose.onNodeWithTag("guidanceColumn").fetchSemanticsNode().boundsInWindow
            val mapArea = compose.onNodeWithTag("map").fetchSemanticsNode().boundsInWindow
            val window = AtomicReference<IntArray>()
            val bars = AtomicReference<androidx.core.graphics.Insets>()
            scenario.onActivity {
                window.set(intArrayOf(it.window.decorView.width, it.window.decorView.height))
                bars.set(
                    androidx.core.view.ViewCompat.getRootWindowInsets(
                        it.window.decorView
                    )!!.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars())
                )
            }
            val density = InstrumentationRegistry.getInstrumentation().targetContext.resources.displayMetrics.density
            assertTrue("Spalte $column schmaler als 360 dp", column.width >= 360 * density - 1)
            assertTrue(
                "Karte $mapArea nicht neben der Spalte $column",
                mapArea.left >= column.right - 1 && mapArea.right >= window.get()[0] - 1
            )
            assertTrue("Karte $mapArea nicht in voller Höhe ${window.get()[1]}", mapArea.top <= 1 && mapArea.bottom >= window.get()[1] - 1)
            for (tag in listOf("maneuver", "thenManeuver", "navigationArrival", "stopNavigation", "muteNavigation")) {
                val node = compose.onNodeWithTag(tag).assertIsDisplayed().fetchSemanticsNode().boundsInWindow
                assertTrue("$tag $node nicht in der Spalte $column", node.left >= column.left - 1 && node.right <= column.right + 1)
            }
            // The arrow lies on the visible map, in its lower part between the status bar and the navigation bar.
            val map = map(scenario)
            val north = MapPoint(50.9310, 6.9300)
            compose.waitUntil(5_000) { cameraOn(scenario, map, north) && near(arrowAt(scenario, map, north), 0.0) }
            compose.waitForIdle()
            scenario.onActivity {
                val view = findMapView(it.window.decorView)!!
                val at = map.projection.toScreenLocation(LatLng(north.latitude, north.longitude))
                val top = bars.get().top.toFloat()
                val bottom = view.height - bars.get().bottom.toFloat()
                assertTrue(
                    "Pfeil $at nicht in der Karte ${view.width}x${view.height}",
                    at.x in 0f..view.width.toFloat() && at.y in top..bottom
                )
                assertTrue("Pfeil $at nicht im unteren Teil der freien Karte $top..$bottom", at.y >= top + (bottom - top) * .55f)
            }
            // Turned upright and back: the guidance goes on at the same step, the map over the full width again.
            compose.turnTo(scenario, across = false)
            waitForText("maneuverText", "Venloer")
            compose.onNodeWithTag("guidanceColumn").assertDoesNotExist()
            compose.turnTo(scenario, across = true)
            waitForText("maneuverText", "Venloer")
            compose.onNodeWithTag("guidanceColumn").assertIsDisplayed()
            compose.endGuidance()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("maneuver").fetchSemanticsNodes().isEmpty() }
        } finally {
            scenario.closeUpright()
        }
    }

    /** By bicycle, 2 km into a 5 km ride: the way behind the arrow is grey, the way ahead ink, the footer says how long and far. */
    @Test fun byBicycleWhatLiesBehindIsGreyAndTheFooterSaysHowLong() {
        val bicycles = application.testService!!
        application.testService = object : PlanningService by bicycles {
            override suspend fun bicycleRoute(start: MapPoint, destination: MapPoint) = LONG_RIDE
        }
        val scenario = startNavigation()
        try {
            val map = map(scenario)
            fixes.trySend(LocationOutcome.Fix(along(2_000.0), 5f, false))
            waitForText("maneuverText", "Rechts abbiegen auf Rheinufer")
            // 3 of 5 km left: the time first, then the distance, which the line leaves out where it has no room; TalkBack hears both.
            compose.waitUntil(5_000) {
                compose.onAllNodes(hasTestTag("navigationRemaining") and hasContentDescription("Minuten${SEP}3,0 km", substring = true))
                    .fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("navigationRemaining").assertTextContains("noch ", substring = true)
            compose.waitUntil(5_000) { cameraOn(scenario, map, along(2_000.0)) }
            compose.waitUntil(5_000) {
                looksAt(scenario, map, along(1_900.0)) == setOf(RouteLook.RIDDEN.name) &&
                    looksAt(scenario, map, along(2_150.0)) == setOf(RouteLook.BIKE.name)
            }
        } finally {
            scenario.close()
        }
    }

    /**
     * By car 1.2 km before a turn the map zooms out until the turn is in the free map, between the head and the footer, and the
     * turn carries the mark; past it, the mark stands on the next one. What lies behind is the hollow band in grey.
     */
    @Test fun byCarTheMapShowsTheNextTurnAndMarksIt() {
        val scenario = planByCar(LONG_RIDE)
        try {
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("startNavigation").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("startNavigation").performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("maneuver").fetchSemanticsNodes().isNotEmpty() }
            val map = map(scenario)
            fixes.trySend(LocationOutcome.Fix(along(2_000.0), 5f, false))
            waitForText("maneuverText", "Rechts abbiegen auf Rheinufer")
            val turn = along(3_200.0)
            compose.waitUntil(5_000) { cameraOn(scenario, map, along(2_000.0)) && drawnAt(scenario, map, turn, NEXT_TURN) }
            // The turn is projected only once the camera rests: projected while it still moves, the mark is measured off its centre.
            compose.awaitCameraAtRest(scenario, map)
            // Upright head and footer lie over the map; across they stand in the column beside it.
            val area = compose.onNodeWithTag("map").fetchSemanticsNode().boundsInWindow
            val column = compose.onAllNodesWithTag("guidanceColumn").fetchSemanticsNodes().firstOrNull()?.boundsInWindow
            val free = if (column != null) {
                androidx.compose.ui.geometry.Rect(maxOf(area.left, column.right), area.top, area.right, area.bottom)
            } else {
                val head = compose.onNodeWithTag("guidanceOverlay").fetchSemanticsNode().boundsInWindow
                val foot = compose.onNodeWithTag("guidanceFoot").fetchSemanticsNode().boundsInWindow
                androidx.compose.ui.geometry.Rect(area.left, head.bottom, area.right, foot.top)
            }
            val at = compose.onScreen(scenario, map, turn)
            assertTrue("Abbiegung $at nicht in der freien Karte $free", free.contains(at))
            scenario.onActivity { assertTrue("zoom ${map.cameraPosition.zoom}", map.cameraPosition.zoom < 17.0) }
            assertMarkAndBandAt(at, free)
            compose.waitUntil(5_000) {
                looksAt(scenario, map, along(1_900.0)) == setOf(RouteLook.DRIVEN.name) &&
                    looksAt(scenario, map, along(2_150.0)) == setOf(RouteLook.CAR.name)
            }

            // Past the turn the mark moves on to the left turn and leaves the one passed.
            fixes.trySend(LocationOutcome.Fix(along(3_200.0, 300.0), 5f, false))
            waitForText("maneuverText", "Links abbiegen auf Kölner Straße")
            compose.waitUntil(5_000) { drawnAt(scenario, map, along(3_200.0, 800.0), NEXT_TURN) }
            assertTrue("mark left on the turn passed", !drawnAt(scenario, map, turn, NEXT_TURN))
        } finally {
            scenario.close()
        }
    }
}

/** The way of the bicycle on foot, with stairs on the last 20 m. */
private fun walkByTheStairs(start: MapPoint, corner: MapPoint, end: MapPoint): BicycleRoute {
    val stairs = MapPoint(50.9345, 6.934015)
    return BicycleRoute(
        listOf(start, corner, stairs, end),
        800.0,
        660.0,
        listOf(
            RouteStep(Turn.DEPART, "Gottesweg", start, 500.0),
            RouteStep(Turn.RIGHT, "Venloer Straße", corner, 280.0),
            RouteStep(Turn.CONTINUE, null, stairs, 20.0, way = Way.STAIRS)
        )
    )
}

/**
 * The first two steps from the start, the second one 500 m on: only in the column across at the usual font; upright and with
 * large type they are left out. Across they stand with their label and at least one whole step in view above "Begleiten", or not
 * at all, never as a label over a row cut by the fade. Turned upright first, since the suite may run across.
 */
private fun androidx.compose.ui.test.junit4.ComposeTestRule.assertFirstStepsOnlyAcross(scenario: ActivityScenario<MainActivity>) {
    turnTo(scenario, across = false)
    onNodeWithTag("firstSteps").assertDoesNotExist()
    turnTo(scenario, across = true)
    if (onRoot().fetchSemanticsNode().layoutInfo.density.fontScale > de.quervia.app.planner.LARGE_TYPE) {
        onNodeWithTag("startNavigation").assertIsDisplayed()
        onNodeWithTag("firstSteps").assertDoesNotExist()
        turnTo(scenario, across = false)
        return
    }
    onNodeWithTag("startNavigation").assertIsDisplayed()
    // What the panel shows without scrolling, down to where it ends above "Begleiten".
    val panel = onNodeWithTag("routePanel").fetchSemanticsNode().boundsInRoot
    val text = androidx.compose.ui.semantics.SemanticsProperties.Text
    // A step that does not fit stays composed but is not placed: only what is placed is shown.
    val texts = onAllNodes(hasAnyAncestor(hasTestTag("firstSteps")) and SemanticsMatcher.keyIsDefined(text), useUnmergedTree = true)
        .fetchSemanticsNodes().filter { it.placedAll() }
    texts.forEach { node ->
        val top = node.positionInRoot.y
        val bottom = top + node.size.height
        assertTrue(
            "„${node.config[text].joinToString()}“ bei $top..$bottom nicht ganz im Feld $panel",
            top >= panel.top - 1 && bottom <= panel.bottom + 1
        )
    }
    // Shown, then with the label and at least the first step; else nothing of it at all, and then only where the label and the
    // first step, as measured, would not have stood whole above the panel's end.
    if (texts.isEmpty()) {
        val steps = onNodeWithTag("firstSteps", useUnmergedTree = true).fetchSemanticsNode()
        val (label, first) = steps.children.take(2).map { it.size.height }
        assertTrue(
            "„Zuerst, ab Start“ fehlt, obwohl Platz ist: ab ${steps.positionInRoot.y}, $label + $first px, Feld $panel",
            steps.positionInRoot.y + label + first > panel.bottom + 1
        )
    } else {
        onNode(hasAnyAncestor(hasTestTag("firstSteps")) and hasText("Zuerst, ab Start")).assertIsDisplayed()
        onNode(hasAnyAncestor(hasTestTag("firstSteps")) and hasText("Start", substring = false)).assertIsDisplayed()
        val second = onAllNodes(hasAnyAncestor(hasTestTag("firstSteps")) and hasText("500 m")).fetchSemanticsNodes()
        second.filter { it.placedAll() }.forEach { node ->
            assertTrue(node.config[text].joinToString(), node.config[text].joinToString().contains("Venloer Straße"))
        }
    }
    turnTo(scenario, across = false)
}

/** Whether this node and every node above it is placed, so that it is drawn where it lies. */
private fun androidx.compose.ui.semantics.SemanticsNode.placedAll(): Boolean {
    var node: androidx.compose.ui.semantics.SemanticsNode? = this
    while (node != null) {
        if (!node.layoutInfo.isPlaced) return false
        node = node.parent
    }
    return true
}

/** Turns the activity across or upright and waits for the recreated map. */
internal fun androidx.compose.ui.test.junit4.ComposeTestRule.turnTo(scenario: ActivityScenario<MainActivity>, across: Boolean) {
    scenario.onActivity {
        it.requestedOrientation = if (across) ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
    }
    waitUntil(10_000) {
        val size = AtomicReference<IntArray>()
        scenario.onActivity { size.set(intArrayOf(it.window.decorView.width, it.window.decorView.height)) }
        size.get()[0] > 0 && (size.get()[0] > size.get()[1]) == across
    }
    waitUntil(15_000) { onAllNodesWithContentDescription("Karte bereit").fetchSemanticsNodes().isNotEmpty() }
    waitForIdle()
}

/**
 * Sets the system font size through [shell] and waits until the system has applied it: an activity launched before that is
 * recreated right after its start, which can stall its window on the emulator.
 */
internal fun setFontScale(scale: String, shell: (String) -> String) {
    shell("settings put system font_scale $scale")
    awaitConfiguration("Schriftgröße $scale") { kotlin.math.abs((it.substringBefore(' ').toFloatOrNull() ?: 0f) - scale.toFloat()) < .01f }
}

internal fun setFontScale(scale: String) = setFontScale(scale, ::shell)

/** The system's font scale; 1.0 where none was ever set. */
internal fun systemFontScale(): String = shell("settings get system font_scale").takeIf { it.isNotEmpty() && it != "null" } ?: "1.0"

/** Turns the activity upright and closes it once the system has turned, so the next launch starts without a turn pending. */
internal fun ActivityScenario<MainActivity>.closeUpright() {
    try {
        if (state.isAtLeast(Lifecycle.State.STARTED)) {
            onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
            awaitConfiguration("hochkant") { " port " in it }
        }
    } finally {
        close()
    }
}

/**
 * Waits until the system's configuration has stopped changing. After the previous test the display turns back to the upright
 * launcher; an activity launched into that turn is recreated twice right after its start, which can stall its window.
 */
internal fun awaitSettledConfiguration() {
    var last = globalConfiguration()
    var stableSince = SystemClock.uptimeMillis()
    val deadline = stableSince + 10_000
    while (SystemClock.uptimeMillis() - stableSince < 700) {
        check(SystemClock.uptimeMillis() < deadline) { "Konfiguration kam nicht zur Ruhe: $last" }
        SystemClock.sleep(100)
        val now = globalConfiguration()
        if (now != last) {
            last = now
            stableSince = SystemClock.uptimeMillis()
        }
    }
}

internal fun shell(command: String): String = ParcelFileDescriptor.AutoCloseInputStream(
    InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
).use { it.readBytes().decodeToString() }

private fun globalConfiguration(): String = shell("dumpsys window").lineSequence().firstOrNull {
    "mGlobalConfiguration={" in it
}?.substringAfter("mGlobalConfiguration={")
    .let { checkNotNull(it) { "dumpsys window nennt keine mGlobalConfiguration" } }

/**
 * Waits until the system's global configuration, as `dumpsys window` prints it, has [arrived]. The app's own configuration is no
 * measure: without an activity of its own on screen, the system may hand the process a change only at the next launch.
 */
private fun awaitConfiguration(what: String, arrived: (String) -> Boolean) {
    val deadline = SystemClock.uptimeMillis() + 10_000
    while (!arrived(globalConfiguration())) {
        check(SystemClock.uptimeMillis() < deadline) { "$what kam im System nicht an: ${globalConfiguration()}" }
        SystemClock.sleep(100)
    }
}

/** Checks that the route's header offers no [tag], neither beside the destination nor in "⋮", which is closed again after. */
internal fun androidx.compose.ui.test.junit4.ComposeTestRule.assertNoHeaderEntry(tag: String) {
    headerEntry(tag).assertDoesNotExist()
    if (headerHasMenu()) closeHeaderMenu()
}

/**
 * Checks that the star says [label] ("Ziel merken" or "Favorit entfernen"): its content description beside the destination, or
 * the text of its entry in "⋮", which is closed again after.
 */
internal fun androidx.compose.ui.test.junit4.ComposeTestRule.assertFavoriteSays(label: String) {
    val inMenu = headerHasMenu()
    headerEntry("toggleFavorite").assertIsDisplayed()
        .assert(if (inMenu) hasText(label, substring = true) else hasContentDescription(label, substring = true))
    if (inMenu) closeHeaderMenu()
    onNodeWithTag("toggleFavorite").let { if (inMenu) it.assertDoesNotExist() else it.assertIsDisplayed() }
}

/** Across the rows below the head scroll; upright they all stand at once. */
private fun ComposeTestRule.assertNotices(scenario: ActivityScenario<MainActivity>, vararg notices: String) {
    val across = scenario.across()
    for (notice in notices) {
        onNode(hasTestTag("navigationNotice") and hasText(notice)).scrolledToWhere(across).assertIsDisplayed()
    }
}

internal fun ActivityScenario<MainActivity>.across(): Boolean {
    var across = false
    onActivity {
        val screen = it.window.decorView
        across = screen.width > screen.height
    }
    return across
}

/**
 * Across, the list below the field shrinks while the keyboard slides in; what is scrolled into view before it stands can end up
 * below the fold again. Waits until the list ends where the keyboard begins. Only a device that types on a hardware keyboard shows
 * no keyboard on screen; everywhere else one that does not come is a failure.
 */
internal fun ComposeTestRule.awaitKeyboard(scenario: ActivityScenario<MainActivity>) {
    if (!scenario.across() || scenario.typesOnHardwareKeyboard()) return
    var top = 0
    var list: Rect? = null
    try {
        waitUntil(5_000) {
            top = scenario.keyboardTop()
            list = onAllNodesWithTag("searchList").fetchSemanticsNodes().firstOrNull()?.boundsInRoot
            top > 0 && list?.let { it.bottom <= top + 1 } == true
        }
    } catch (timeout: ComposeTimeoutException) {
        var window = ""
        runCatching {
            scenario.onActivity {
                val view = it.window.decorView
                window = "${view.width}x${view.height} focus=${it.hasWindowFocus()}"
            }
        }.onFailure { window = "unavailable: $it" }
        val fields = listOf("startField", "destinationField").joinToString { tag ->
            val state = runCatching {
                onAllNodesWithTag(tag).fetchSemanticsNodes().firstOrNull()
                    ?.let { "${it.boundsInRoot} focused=${isFocused().matches(it)}" } ?: "absent"
            }.getOrElse { "unavailable: $it" }
            "$tag=$state"
        }
        throw AssertionError(
            "Keyboard wait timed out. Last poll: keyboardTop=$top searchList=$list. After it: window=$window $fields",
            timeout
        )
    }
}

/**
 * Across, the list below the field grows back while the keyboard slides out after the search was sent; a hit tapped before
 * it stands can be missed. Waits until no keyboard is shown and the list reaches the window's foot again.
 */
internal fun ComposeTestRule.awaitKeyboardGone(scenario: ActivityScenario<MainActivity>) {
    if (!scenario.across()) return
    waitUntil(5_000) {
        scenario.keyboardTop() == 0 &&
            onAllNodesWithTag("searchList").fetchSemanticsNodes().firstOrNull()?.boundsInRoot
                ?.let { it.bottom >= scenario.windowHeight() - 1 } == true
    }
}

private fun ActivityScenario<MainActivity>.typesOnHardwareKeyboard(): Boolean {
    var hardware = false
    onActivity {
        val config = it.resources.configuration
        val showsSoftAnyway = Settings.Secure.getInt(it.contentResolver, "show_ime_with_hard_keyboard", 0) == 1
        hardware = config.keyboard == Configuration.KEYBOARD_QWERTY &&
            config.hardKeyboardHidden == Configuration.HARDKEYBOARDHIDDEN_NO &&
            !showsSoftAnyway
    }
    return hardware
}

/** Where the keyboard begins in the window, in px; 0 while none is shown. */
internal fun ActivityScenario<MainActivity>.keyboardTop(): Int {
    var top = 0
    onActivity { activity ->
        val view = activity.window.decorView
        val insets = ViewCompat.getRootWindowInsets(view)
        if (insets?.isVisible(WindowInsetsCompat.Type.ime()) == true) {
            top = view.height - insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
        }
    }
    return top
}

internal fun ActivityScenario<MainActivity>.statusBarHeight(): Int {
    var top = 0
    onActivity { top = ViewCompat.getRootWindowInsets(it.window.decorView)!!.getInsets(WindowInsetsCompat.Type.statusBars()).top }
    return top
}

internal fun ActivityScenario<MainActivity>.windowHeight(): Int {
    var height = 0
    onActivity { height = it.window.decorView.height }
    return height
}

internal fun ActivityScenario<MainActivity>.fontScale(): Float {
    var scale = 1f
    onActivity { scale = it.resources.configuration.fontScale }
    return scale
}

/** Across at a large font the column beside the map is so low that panels and lists scroll what stands in view elsewhere. */
internal fun ActivityScenario<MainActivity>.lowColumn(): Boolean = across() && fontScale() > LARGE_FONT

/** Whether "Begleiten" scrolls with the route: in the column beside the map above font scale 1.3. */
internal fun ActivityScenario<MainActivity>.startScrolls(): Boolean = lowColumn()

/** "Beenden" during the ride, then "Beenden" in the question it asks. */
private fun ComposeTestRule.endGuidance() {
    onNodeWithTag("stopNavigation").assertTextEquals("Beenden").performClick()
    onNodeWithTag("confirmStop").assertTextEquals("Beenden").performClick()
    onNodeWithTag("stopDialog").assertDoesNotExist()
}

/**
 * A single tap on "Beenden" during the ride only asks, and the question stays across a rebuild of the screen; "Weiter begleiten"
 * leaves the guidance running as it was.
 */
private fun ComposeTestRule.keepGuidingWhenAsked(scenario: ActivityScenario<MainActivity>, session: NavigationSession) {
    onNodeWithTag("stopNavigation").assertTextEquals("Beenden").performClick()
    onNodeWithTag("stopDialog").assertIsDisplayed()
    scenario.recreate()
    waitUntil(10_000) { onAllNodesWithTag("stopDialog").fetchSemanticsNodes().isNotEmpty() }
    onNodeWithTag("stopDialog").assertIsDisplayed()
    onNodeWithText("Begleitung beenden?").assertIsDisplayed()
    onNodeWithTag("keepGuiding").assertTextEquals("Weiter begleiten").performClick()
    onNodeWithTag("stopDialog").assertDoesNotExist()
    onNodeWithTag("stopNavigation").assertIsDisplayed()
    onNodeWithTag("routeDuration").assertDoesNotExist()
    assertNotNull(session.state.value)
}

/** Once the map is ready, picks both ends in the search. */
private fun ComposeTestRule.chooseVenloerFromGottesweg() {
    waitUntil(15_000) { onAllNodesWithContentDescription("Karte bereit").fetchSemanticsNodes().isNotEmpty() }
    searchAndPick("destinationField", "Venloer")
    searchAndPick("startField", "Gottesweg")
}

/**
 * Plans by car with [plan] on a base map whose street and town names lie on the way from Gottesweg round [corner] to Venloer
 * Straße, guides with the rider on the first street, and checks that no base-map name lies on the band.
 */
private fun ComposeTestRule.guidedClearOfBaseNames(
    application: QuerviaApplication,
    fixes: Channel<LocationOutcome>,
    corner: MapPoint,
    plan: () -> ActivityScenario<MainActivity>
) {
    val service = application.testService!!
    application.testService = object : PlanningService by service {
        override val mapStyle = namesOnTheWay(MapPoint(50.9260, 6.9300), corner, MapPoint(50.9345, 6.9400))
    }
    val scenario = plan()
    try {
        waitUntil(5_000) { onAllNodesWithTag("startNavigation").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("startNavigation").scrolledToWhere(scenario.startScrolls()).performClick()
        waitUntil(5_000) { onAllNodesWithTag("maneuver").fetchSemanticsNodes().isNotEmpty() }
        fixes.trySend(LocationOutcome.Fix(MapPoint(50.9310, 6.93003), 8f, false))
        waitUntil(5_000) {
            onAllNodes(hasTestTag("maneuverText") and hasText("Venloer Straße", substring = true)).fetchSemanticsNodes().isNotEmpty()
        }
        val map = loadedMap(scenario)
        waitForStillCamera(scenario, map)
        assertNoBaseNamesOnTheRoute(scenario, map, "Auto in der Begleitung")
    } finally {
        scenario.closeUpright()
    }
}

/** A fixed "Begleiten" stays at [start]; one that scrolls with the route is reached there instead. */
private fun ComposeTestRule.assertStartStays(scenario: ActivityScenario<MainActivity>, start: DpRect) {
    val shown = onNodeWithTag("startNavigation").scrolledToWhere(scenario.startScrolls()).assertIsDisplayed().getUnclippedBoundsInRoot()
    if (!scenario.startScrolls()) assertEquals(start, shown)
}

/** Scrolls to the node only where its column [scrolls] it out of view; elsewhere it has to stand in view as it is. */
internal fun SemanticsNodeInteraction.scrolledToWhere(scrolls: Boolean): SemanticsNodeInteraction = if (scrolls) performScrollTo() else this

/** Scrolls [node] into view and clear of the fade that says more is below: performScrollTo alone ends under it. */
internal fun ComposeTestRule.inView(node: SemanticsNodeInteraction): SemanticsNodeInteraction {
    val fade = with(density) { MORE_BELOW.toPx() }
    return scrolledBy(node) { scroller -> node.fetchSemanticsNode().boundsInRoot.bottom - (scroller.boundsInRoot.bottom - fade) }
}

/**
 * Scrolls [node] into view in the list that holds it, then on by [distance] from that list where it is positive; a node in
 * no list stays as it is.
 */
internal fun ComposeTestRule.scrolledBy(node: SemanticsNodeInteraction, distance: (SemanticsNode) -> Float): SemanticsNodeInteraction {
    var parent = node.fetchSemanticsNode().parent
    while (parent != null && SemanticsActions.ScrollBy !in parent.config) parent = parent.parent
    val scroller = parent ?: return node
    node.performScrollTo()
    val by = distance(scroller)
    if (by > 0) {
        runOnUiThread { scroller.config[SemanticsActions.ScrollBy].action?.invoke(0f, by) }
        waitForIdle()
    }
    return node
}

/**
 * The emulator's lock screen for a test: locks it with a PIN, reads what System UI shows on it, and takes the PIN away
 * again. Every step waits for the device's own state instead of a fixed time: on a slow emulator the screen takes seconds
 * to go off and the lock screen seconds to fade out.
 */
internal class LockScreen(context: Context) {
    private val keyguard = context.getSystemService(KeyguardManager::class.java)
    private val display = context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
    private val automation = InstrumentationRegistry.getInstrumentation().uiAutomation

    private fun poll(intervalMs: Long, timeoutMs: Long = TIMEOUT_MS, condition: () -> Boolean): Boolean {
        val end = SystemClock.uptimeMillis() + timeoutMs
        while (!condition() && SystemClock.uptimeMillis() < end) SystemClock.sleep(intervalMs)
        return condition()
    }

    private fun waitFor(what: String, intervalMs: Long = 100, condition: () -> Boolean) =
        assertTrue(what, poll(intervalMs, condition = condition))

    private fun wakeUp() {
        shell("input keyevent KEYCODE_WAKEUP")
        waitFor("Screen on") { display.state == Display.STATE_ON }
    }

    /** Sets the PIN and turns the screen off and on, as a phone taken out of a pocket: the lock screen is up. */
    fun lockWithPin() {
        shell("locksettings set-pin $PIN")
        assertTrue("Locked with a PIN", keyguard.isDeviceSecure)
        shell("input keyevent KEYCODE_SLEEP")
        // The end state, not the display's first step towards off: woken before the lock is applied, it stays unlocked.
        waitFor("Lock screen shown") { keyguard.isKeyguardLocked }
        wakeUp()
    }

    /** Whether System UI shows [text] on the lock screen, walked by hand: its own text search misses the notification list. */
    fun shows(text: String): Boolean {
        // Without this flag the instrumentation sees no window but its own, not the lock screen of System UI.
        automation.serviceInfo =
            automation.serviceInfo.apply { flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS }
        return poll(200, timeoutMs = 10_000) {
            val roots = automation.windows.mapNotNull { it.root } + listOfNotNull(automation.rootInActiveWindow)
            roots.any { shows(it, text) }
        }
    }

    private fun shows(node: AccessibilityNodeInfo?, text: String): Boolean {
        if (node == null) return false
        val visibleHere = node.isVisibleToUser && node.text?.contains(text) == true
        return visibleHere || (0 until node.childCount).any { shows(node.getChild(it), text) }
    }

    /**
     * Takes the PIN away and leaves the device unlocked, or fails here rather than in every later test, which would find no
     * app window. Without the PIN, Android 16 still shows the PIN pad until the screen goes off once. The screen goes off
     * once only: turning it off again while the lock screen still fades out locks it anew. Each step runs even when one
     * before it timed out, so the screen is always woken and the lock screen always dismissed.
     */
    fun removePinAndUnlock() = runAll(
        { shell("locksettings clear --old $PIN") },
        {
            shell("input keyevent KEYCODE_SLEEP")
            waitFor("Screen off") { display.state != Display.STATE_ON }
        },
        ::wakeUp,
        {
            // Dismissed again while it waits: a dismiss sent before System UI has the lock screen back up is lost.
            waitFor("Lock screen gone after the test", intervalMs = 500) {
                shell("wm dismiss-keyguard")
                !keyguard.isKeyguardLocked
            }
        }
    )

    private companion object {
        const val PIN = "1357"
        const val TIMEOUT_MS = 15_000L
    }
}

internal fun runAll(vararg steps: () -> Unit) {
    val failures = steps.mapNotNull { runCatching(it).exceptionOrNull() }
    failures.firstOrNull()?.let { first ->
        failures.drop(1).forEach(first::addSuppressed)
        throw first
    }
}

/** Where the Gottesweg starts. */
private fun detour(from: MapPoint, to: MapPoint) = BicycleRoute(
    listOf(from, MapPoint(from.latitude, to.longitude), to),
    600.0,
    150.0,
    listOf(
        RouteStep(Turn.DEPART, "Umweg", from, 300.0),
        RouteStep(Turn.LEFT, "Ehrenfeldgürtel", MapPoint(from.latitude, to.longitude), 300.0)
    )
)

private val GOTTESWEG = MapPoint(50.9300, 6.9300)

/** [meters] north of the Gottesweg's start, then [east] metres east. */
private fun along(meters: Double, east: Double = 0.0) = MapPoint(
    GOTTESWEG.latitude + meters / de.quervia.app.data.METERS_PER_DEGREE_LATITUDE,
    GOTTESWEG.longitude + east / de.quervia.app.data.metersPerDegreeLongitude(GOTTESWEG.latitude)
)

// 3.2 km north, right for 800 m, left for 1 km: 5 km with two turns.
private val LONG_RIDE = BicycleRoute(
    listOf(GOTTESWEG, along(1_000.0), along(2_000.0), along(3_200.0), along(3_200.0, 800.0), along(4_200.0, 800.0)),
    5_000.0,
    1_200.0,
    listOf(
        RouteStep(Turn.DEPART, "Gottesweg", GOTTESWEG, 3_200.0),
        RouteStep(Turn.RIGHT, "Rheinufer", along(3_200.0), 800.0),
        RouteStep(Turn.LEFT, "Kölner Straße", along(3_200.0, 800.0), 1_000.0)
    )
)

/** Kreuz Köln-Ost onto the B 55, at [at]: a sign with a town and its district and a junction. */
private fun b55Exit(at: MapPoint) = RouteStep(
    Turn.KEEP_RIGHT,
    null,
    at,
    240.0,
    towards = "Bergisch Gladbach - Refrath",
    towardsRef = "B 55",
    junction = "Bergisch Gladbach-Refrath"
)

/** Spoken, the signs keep two places and the junction. */
private const val JETZT_A3_DANN_B55 = "Jetzt rechts halten auf die A 3 Richtung Köln und Frankfurt am Main, am Kreuz Bonn/Siegburg, " +
    "dann rechts halten auf die B 55 Richtung Bergisch Gladbach - Refrath, Ausfahrt Bergisch Gladbach-Refrath."

private fun motorwayDrive(start: MapPoint, corner: MapPoint, jog: MapPoint, end: MapPoint) = BicycleRoute(
    listOf(start, corner, jog, end),
    800.0,
    7_500.0,
    listOf(
        RouteStep(Turn.DEPART, null, start, 500.0, ref = "A 59"),
        RouteStep(
            Turn.KEEP_RIGHT,
            null,
            corner,
            60.0,
            towards = "Köln, Frankfurt am Main, Siegburg",
            towardsRef = "A 3",
            junction = "Kreuz Bonn/Siegburg"
        ),
        b55Exit(jog)
    )
)

/**
 * On the A 3 before [b55Exit]: the manoeuvre with the first place and the junction whole on a row below; the row after it
 * without the junction. At the normal text size the head is two lines and the row after it at most two; larger text wraps them
 * further, so there they only have to be drawn whole.
 */
private fun ComposeTestRule.assertMotorwayLines(lowColumn: Boolean) {
    waitUntil(5_000) {
        onAllNodes(hasTestTag("maneuverText") and hasText("Rechts halten auf die A 3 Richtung Köln")).fetchSemanticsNodes().isNotEmpty()
    }
    onNodeWithTag("maneuverText").assertTextEquals("Rechts halten auf die A 3 Richtung Köln")
    onNodeWithTag("maneuverJunction", useUnmergedTree = true).assertIsDisplayed().assertTextEquals("Kreuz Bonn/Siegburg")
    // The junction is a row of its own at every size; only at the normal size must the manoeuvre fit one line, larger text wraps it.
    val manoeuvre = onNodeWithTag("maneuverText").getUnclippedBoundsInRoot()
    val junction = onNodeWithTag("maneuverJunction", useUnmergedTree = true).getUnclippedBoundsInRoot()
    assertTrue("Knoten unter der Anweisung", junction.top >= manoeuvre.bottom - 1.dp)
    if (onRoot().fetchSemanticsNode().layoutInfo.density.fontScale <= 1f) {
        assertEquals("Kopfzeilen", 2, linesOf("maneuverText") + linesOf("maneuverJunction"))
    } else {
        assertTrue("Anweisung höchstens zwei Zeilen", linesOf("maneuverText") <= 2)
        assertWholeText("maneuverText")
        assertWholeText("maneuverJunction")
    }
    val then = onAllNodesWithTag("thenText", useUnmergedTree = true)[0]
    then.assertIsDisplayed().assertTextEquals("rechts halten auf die B 55 Richtung Bergisch Gladbach")
    // Like the head, the row wraps further at larger text: two lines at the normal size, whole at every size.
    if (onRoot().fetchSemanticsNode().layoutInfo.density.fontScale <= 1f) {
        assertTrue("„Dann“ über zwei Zeilen", linesOf("thenText") <= 2)
    }
    if (lowColumn) assertScrollableLines(then) else assertWholeText("thenText")
}

/** The next turn can exceed the viewport. Bring each line to the top, or as far as the end of the rows allows, clear of the fade. */
private fun ComposeTestRule.assertScrollableLines(text: SemanticsNodeInteraction) {
    val layout = text.fetchSemanticsNode().textLayout()
    assertNull("thenText", cutShort(layout))
    val rows = onNodeWithTag("guidanceRows")
    val top = rows.fetchSemanticsNode().boundsInWindow.top
    val fade = with(density) { MORE_BELOW.toPx() }
    for (line in 0 until layout.lineCount) {
        val by = text.fetchSemanticsNode().positionInWindow.y + layout.getLineTop(line) - top
        rows.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, by) }
        val node = text.fetchSemanticsNode()
        val visible = node.boundsInWindow
        val list = rows.fetchSemanticsNode()
        val scroll = list.config[SemanticsProperties.VerticalScrollAxisRange]
        val end = list.boundsInWindow.bottom - if (scroll.value() < scroll.maxValue()) fade else 0f
        assertEquals("thenText width", node.size.width.toFloat(), visible.width, .5f)
        assertTrue("line $line starts above $visible", node.positionInWindow.y + layout.getLineTop(line) >= visible.top - 1)
        assertTrue(
            "line $line ends below $visible or $end",
            node.positionInWindow.y + layout.getLineBottom(line) <= minOf(visible.bottom, end) + 1
        )
    }
}

/** Waits until the camera has stood still for a while, so what is projected onto the screen is where it is drawn. */
private fun ComposeTestRule.awaitCameraAtRest(scenario: ActivityScenario<MainActivity>, map: MapLibreMap) {
    var last: org.maplibre.android.camera.CameraPosition? = null
    var since = SystemClock.uptimeMillis()
    waitUntil(10_000) {
        var now: org.maplibre.android.camera.CameraPosition? = null
        scenario.onActivity { now = map.cameraPosition }
        if (now != last) {
            last = now
            since = SystemClock.uptimeMillis()
        }
        SystemClock.uptimeMillis() - since >= CAMERA_REST_MS
    }
    waitForIdle()
}

/**
 * Far up the tilted map, in the upper half of the [free] map, the mark on the turn at [at] keeps its 14 dp, and the car's
 * band just below its ring is at least 6 dp wide. [at] is projected once the camera rests, so the frame shows its last width.
 */
private fun assertMarkAndBandAt(at: Offset, free: androidx.compose.ui.geometry.Rect) {
    assertTrue("Abbiegung $at nicht oben in der freien Karte $free", at.y < free.center.y)
    val density = InstrumentationRegistry.getInstrumentation().targetContext.resources.displayMetrics.density
    val inked = inkOf()
    val shot = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
    try {
        // Measured on its left half: to the right the route turns east, and its band leaves the ring there.
        val mark = 2 * inkLeftOf(shot, at, density, inked)
        assertEquals("Marke ${mark / density} dp", TURN_MARK_DP, mark / density, 1f)
        val band = inkAcross(shot, Offset(at.x, at.y + (TURN_MARK_DP / 2 + 1.5f) * density), density, inked, rows = 0f)
        assertTrue("Band an der Marke ${band / density} dp", band / density >= CAR_BAND_LEAST_DP)
    } finally {
        shot.recycle()
    }
}

/** How far ink reaches left of [at], in pixels: the widest of the rows up to 10 dp above and below, within 12 dp. */
private fun inkLeftOf(shot: android.graphics.Bitmap, at: Offset, density: Float, inked: (Int) -> Boolean): Float {
    val x = at.x.toInt()
    return ((at.y - 10f * density).toInt()..(at.y + 10f * density).toInt()).maxOf { y ->
        val left = (x - (12f * density).toInt()..x).firstOrNull {
            it in 0 until shot.width && y in 0 until shot.height && inked(shot.getPixel(it, y))
        }
        if (left == null) 0f else at.x - left
    }
}

/**
 * Whether a pixel is the ink of the theme the device shows: nearer to it than to the surface, so an edge pixel the line covers at
 * least half counts, as the eye reads the line's width.
 */
private fun inkOf(): (Int) -> Boolean {
    val night = InstrumentationRegistry.getInstrumentation().targetContext.resources.configuration.uiMode and
        Configuration.UI_MODE_NIGHT_MASK
    val palette = de.quervia.app.ui.paletteFor(dark = night == Configuration.UI_MODE_NIGHT_YES)
    val ink = palette.text.toArgb()
    val surface = palette.surface.toArgb()
    val channels = listOf(android.graphics.Color::red, android.graphics.Color::green, android.graphics.Color::blue)
    fun distance(a: Int, b: Int) = channels.sumOf { channel -> (channel(a) - channel(b)).let { it * it } }
    return { c -> distance(c, ink) < distance(c, surface) }
}

/** How long the camera has to stand still to count as at rest. */
private const val CAMERA_REST_MS = 300L

/**
 * The widest run of ink across the screen around [at], in pixels: from the leftmost to the rightmost inked pixel within 12 dp to
 * either side, on each row up to [rows] dp above and below.
 */
private fun inkAcross(shot: android.graphics.Bitmap, at: Offset, density: Float, inked: (Int) -> Boolean, rows: Float): Float {
    val reach = (12f * density).toInt()
    val x = at.x.toInt()
    return ((at.y - rows * density).toInt()..(at.y + rows * density).toInt()).maxOf { y ->
        val inks = (x - reach..x + reach).filter { it in 0 until shot.width && y in 0 until shot.height && inked(shot.getPixel(it, y)) }
        if (inks.isEmpty()) 0f else (inks.last() - inks.first() + 1).toFloat()
    }
}

/** The text tagged [tag] is drawn whole: laid out without cut-off lines and not clipped by a parent. */
private fun ComposeTestRule.assertWholeText(tag: String) {
    val node = onAllNodesWithTag(tag, useUnmergedTree = true)[0].assertIsDisplayed().fetchSemanticsNode()
    assertNull(tag, cutShort(node.textLayout()))
    assertEquals("$tag Breite", node.size.width.toFloat(), node.boundsInWindow.width, 0.5f)
    assertEquals("$tag Höhe", node.size.height.toFloat(), node.boundsInWindow.height, 0.5f)
}

/** How many lines the first text tagged [tag] is laid out in. */
private fun ComposeTestRule.linesOf(tag: String): Int =
    onAllNodesWithTag(tag, useUnmergedTree = true)[0].fetchSemanticsNode().textLayout().lineCount

private fun SemanticsNode.textLayout(): TextLayoutResult {
    val results = mutableListOf<TextLayoutResult>()
    config[SemanticsActions.GetTextLayoutResult].action?.invoke(results)
    return results.first()
}

/** How the route is drawn at [point]: the looks of its stretches there. */
private fun looksAt(scenario: ActivityScenario<MainActivity>, map: MapLibreMap, point: MapPoint): Set<String> {
    var looks = emptySet<String>()
    scenario.onActivity {
        val screen = map.projection.toScreenLocation(LatLng(point.latitude, point.longitude))
        looks = map.queryRenderedFeatures(RectF(screen.x - 3, screen.y - 3, screen.x + 3, screen.y + 3), ROUTE_LINE)
            .mapNotNull { it.getStringProperty(LOOK) }.toSet()
    }
    return looks
}

/** Where [point] is on the screen, in the window's pixels. */
private fun ComposeTestRule.onScreen(scenario: ActivityScenario<MainActivity>, map: MapLibreMap, point: MapPoint): Offset {
    val area = onNodeWithTag("map").fetchSemanticsNode().boundsInWindow
    var at = Offset.Zero
    scenario.onActivity {
        val screen = map.projection.toScreenLocation(LatLng(point.latitude, point.longitude))
        at = Offset(area.left + screen.x, area.top + screen.y)
    }
    return at
}

/**
 * The navigation camera keeps the rider in the middle of its padded area, so its target is the rider, between street level
 * and as far out as the next turn needs, at most 3 km ahead by car.
 */
private fun cameraOn(scenario: ActivityScenario<MainActivity>, map: MapLibreMap, point: MapPoint): Boolean {
    var near = false
    scenario.onActivity {
        near = map.cameraPosition.target!!.distanceTo(LatLng(point.latitude, point.longitude)) < 15 && map.cameraPosition.zoom > 13.0
    }
    return near
}

private fun drawnAt(scenario: ActivityScenario<MainActivity>, map: MapLibreMap, point: MapPoint, layer: String): Boolean {
    var found = false
    scenario.onActivity {
        val screen = map.projection.toScreenLocation(LatLng(point.latitude, point.longitude))
        found = map.queryRenderedFeatures(RectF(screen.x - 4, screen.y - 4, screen.x + 4, screen.y + 4), layer).isNotEmpty()
    }
    return found
}

private const val CAR_WIDTH = 1280
private const val CAR_HEIGHT = 720
private const val MAP_MILLIS = 15_000L
private val CAR_START = MapPoint(50.9600, 6.9000)

/** What the car's cards leave free of its display. */
private val FREE_MAP = AreaRect(520, 20, 1260, 700)

/** The same while the car's buttons show at its edges. */
private val BESIDE_CONTROLS = AreaRect(520, 90, 1180, 630)

/** The same beside a wider card. */
private val BESIDE_CARD = AreaRect(700, 90, 1180, 630)

/** East, so that the following map is turned. */
private val ACROSS = BicycleRoute(
    listOf(GOTTESWEG, along(0.0, 1_600.0)),
    1_600.0,
    200.0,
    listOf(RouteStep(Turn.DEPART, "Gottesweg", GOTTESWEG, 1_600.0))
)

/** Where the phone is; unlike a channel it tells every new guidance, whatever the one before it still took. */
private class CarPosition : LocationSource {
    val now = MutableStateFlow<LocationOutcome>(LocationOutcome.NoFix)
    override fun access() = LocationAccess.PRECISE
    override fun lastPosition(maxAgeMs: Long) = CAR_START
    override suspend fun currentFix() = LocationOutcome.Fix(CAR_START, 8f, false)
    override fun fixes(): Flow<LocationOutcome> = now
}

/** Runs [check] beside the phone's app, which holds the guidance; the car plans [LONG_RIDE] to wherever it is asked to go. */
private fun withCar(application: QuerviaApplication, check: (CarDisplay, CarPosition) -> Unit) {
    val position = CarPosition()
    application.testLocation = position
    val bicycles = application.testService!!
    application.testService = object : PlanningService by bicycles {
        override suspend fun carRoute(start: MapPoint, destination: MapPoint) = LONG_RIDE
    }
    ActivityScenario.launch(MainActivity::class.java).use { CarDisplay(application).use { check(it, position) } }
}

/** A bicycle or walking guidance stays on the phone and the car's map plain; a car guidance before or after it leads the map. */
private fun ComposeTestRule.carGuidancesAmongOthers(application: QuerviaApplication) = withCar(application) { car, position ->
    fun guide(route: BicycleRoute, pace: Pace, at: MapPoint) = car.onMain {
        position.now.value = LocationOutcome.Fix(at, 5f, false)
        application.navigation.start(route, "Venloer Straße", position, pace)
    }
    guide(ACROSS, Pace.BICYCLE, GOTTESWEG)
    car.connect(Intent())
    car.show(FREE_MAP)
    waitUntil(MAP_MILLIS) { car.at(CAR_START) }
    assertTrue("no route of a bicycle guidance", car.route().isEmpty())
    car.onMain { car.surface.onScroll(200f, 100f) }

    guide(LONG_RIDE, Pace.CAR, along(1_000.0))
    waitUntil(MAP_MILLIS) { car.at(along(1_000.0)) && car.route().isNotEmpty() }

    guide(ACROSS, Pace.WALK, GOTTESWEG)
    waitUntil(MAP_MILLIS) { car.route().isEmpty() }
    assertTrue("the map stays where the drive left it", car.at(along(1_000.0)))

    guide(LONG_RIDE, Pace.CAR, along(2_000.0))
    waitUntil(MAP_MILLIS) { car.at(along(2_000.0)) && car.route().isNotEmpty() }
    car.onMain { application.navigation.stop() }
    waitUntil(MAP_MILLIS) { car.route().isEmpty() }
}

/** A request planned while the car shows another app: Quervia's map comes later, and its free part changes after that. */
private fun ComposeTestRule.previewBeforeTheMap(application: QuerviaApplication) = withCar(application) { car, _ ->
    val whole = AreaRect(0, 0, CAR_WIDTH, CAR_HEIGHT)
    car.connect(car.request(LONG_RIDE))
    waitUntil(MAP_MILLIS) { car.previews() }
    car.show(whole)
    waitUntil(MAP_MILLIS) { car.frames(LONG_RIDE, whole) }
    car.onMain { car.surface.onVisibleAreaChanged(FREE_MAP) }
    waitUntil(MAP_MILLIS) { car.frames(LONG_RIDE, FREE_MAP) }

    car.onMain { car.surface.onScroll(200f, 100f) }
    val own = car.camera().target
    car.onMain { car.surface.onVisibleAreaChanged(whole) }
    assertEquals("a map moved by hand stays there", own, car.camera().target)
}

/** The following map is tilted, turned and set off its middle; the preview over it shows the whole route all the same. */
private fun ComposeTestRule.previewDuringGuidance(application: QuerviaApplication) = withCar(application) { car, position ->
    val here = along(0.0, 400.0)
    car.connect(Intent())
    car.show(FREE_MAP)
    position.now.value = LocationOutcome.Fix(here, 5f, false)
    car.onMain { application.navigation.start(ACROSS, "Rheinufer", position, Pace.CAR) }
    waitUntil(MAP_MILLIS) { car.at(here) && car.camera().bearing > 80 && car.camera().tilt > 40 }

    car.onMain { car.session.onNewIntent(car.request(LONG_RIDE)) }
    waitUntil(MAP_MILLIS) { car.frames(LONG_RIDE, FREE_MAP) }

    car.onMain { car.surface.onScroll(200f, 100f) }
    car.onMain { car.screens.popToRoot() }
    waitUntil(MAP_MILLIS) { car.at(here) && car.camera().tilt > 40 }
}

/** What Android Auto tells of the free map moves neither the following map nor a preview unless they have to give way. */
private fun ComposeTestRule.controlsOverTheCarsMap(application: QuerviaApplication) = withCar(application) { car, position ->
    val here = along(0.0, 400.0)
    car.connect(Intent())
    car.show(FREE_MAP)
    car.onMain { car.surface.onStableAreaChanged(BESIDE_CONTROLS) }
    position.now.value = LocationOutcome.Fix(here, 5f, false)
    car.onMain { application.navigation.start(ACROSS, "Rheinufer", position, Pace.CAR) }
    waitUntil(MAP_MILLIS) { car.at(here) && car.camera().tilt > 44.9 && car.resting() }

    // Half a metre on, the map rests where it is.
    position.now.value = LocationOutcome.Fix(along(0.0, 400.5), 5f, false)
    waitUntil(MAP_MILLIS) { car.onMain { application.navigation.state.value!!.rider != here } }
    assertEquals("the same area again, following", 0, car.moves { onVisibleAreaChanged(FREE_MAP) })
    assertEquals("a changed area, following", 1, car.moves { onVisibleAreaChanged(BESIDE_CONTROLS) })
    waitUntil(MAP_MILLIS) { car.resting() }
    val padding = car.camera().padding!!.toList()
    car.moves {
        onVisibleAreaChanged(FREE_MAP)
        onVisibleAreaChanged(BESIDE_CONTROLS)
    }
    waitUntil(MAP_MILLIS) { car.resting() }
    car.camera().padding!!.zip(padding).forEach { (now, before) -> assertEquals("an area back at once", before, now, 1.0) }

    car.onMain { car.surface.preview(LONG_RIDE) }
    waitUntil(MAP_MILLIS) { car.resting() && car.frames(LONG_RIDE, BESIDE_CONTROLS) }
    val gone = car.moves { repeat(3) { listOf(FREE_MAP, BESIDE_CONTROLS).forEach(::onVisibleAreaChanged) } }
    assertEquals("controls coming and going over a preview", 0, gone)

    // While the camera is still on its way to the next preview.
    car.onMain {
        car.surface.preview(ACROSS)
        val before = car.surface.map!!.cameraPosition
        car.surface.onVisibleAreaChanged(BESIDE_CONTROLS)
        car.surface.onVisibleAreaChanged(BESIDE_CARD)
        car.surface.onStableAreaChanged(BESIDE_CARD)
        val after = car.surface.map!!.cameraPosition
        assertEquals("no jump on the way, in metres", 0.0, before.target!!.distanceTo(after.target!!), 1.0)
        assertEquals("no jump on the way, in zoom", before.zoom, after.zoom, .01)
    }
    waitUntil(MAP_MILLIS) { car.resting() && car.frames(ACROSS, BESIDE_CARD) }
}

/** Android Auto with an off-screen surface as its display: the session, its screens and the map are the real ones. */
private class CarDisplay(application: QuerviaApplication) : AutoCloseable {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val frames = HandlerThread("car display").apply { start() }
    private val reader = ImageReader.newInstance(CAR_WIDTH, CAR_HEIGHT, PixelFormat.RGBA_8888, 3).apply {
        // Without someone taking the frames the map could not draw the next one.
        setOnImageAvailableListener({ it.acquireLatestImage()?.close() }, Handler(frames.looper))
    }
    private val container = SurfaceContainer(reader.surface, CAR_WIDTH, CAR_HEIGHT, 160)
    private val context by lazy { TestCarContext.createCarContext(application) }
    private var controller: SessionController? = null
    val session by lazy { QuerviaCarSession() }
    val screens: TestScreenManager get() = context.getCarService(TestScreenManager::class.java)
    val surface get() = context.getCarService(TestAppManager::class.java).surfaceCallback as CarMap

    fun <T> onMain(action: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(action) }
        return result!!.getOrThrow()
    }

    fun request(route: BicycleRoute): Intent {
        val to = route.points.last()
        return Intent(CarContext.ACTION_NAVIGATE, Uri.parse("google.navigation:q=${to.latitude},${to.longitude}"))
    }

    fun connect(intent: Intent) = onMain {
        context.lifecycleOwner.registry.currentState = Lifecycle.State.RESUMED
        controller = SessionController(session, context, intent).moveToState(Lifecycle.State.RESUMED)
    }

    fun show(free: AreaRect) = onMain {
        surface.onSurfaceAvailable(container)
        surface.onVisibleAreaChanged(free)
    }

    /** Whether the planned route stands on the car's screen. */
    fun previews() = onMain { (screens.top.onGetTemplate() as? RoutePreviewNavigationTemplate)?.itemList != null }

    private var watched: MapLibreMap? = null
    private var underWay = false

    /** Whether the camera has arrived. */
    fun resting() = onMain {
        val map = surface.map
        if (map != null && map !== watched) {
            watched = map
            map.addOnCameraMoveStartedListener { underWay = true }
            map.addOnCameraIdleListener { underWay = false }
        }
        map != null && !underWay
    }

    /** How often the camera sets out because of [told]; MapLibre tells of it in a message of its own right after. */
    fun moves(told: CarMap.() -> Unit): Int {
        var moves = 0
        val count = MapLibreMap.OnCameraMoveStartedListener { moves++ }
        onMain {
            surface.map!!.addOnCameraMoveStartedListener(count)
            surface.told()
        }
        onMain { surface.map!!.removeOnCameraMoveStartedListener(count) }
        return moves
    }

    fun camera(): CameraPosition = onMain { surface.map!!.cameraPosition }

    fun at(point: MapPoint) = onMain {
        surface.map?.cameraPosition?.target?.let { it.distanceTo(LatLng(point.latitude, point.longitude)) < 5 } == true
    }

    /** What is drawn of a route anywhere on the display. */
    fun route() = onMain {
        surface.map?.queryRenderedFeatures(RectF(0f, 0f, CAR_WIDTH.toFloat(), CAR_HEIGHT.toFloat()), "car-route").orEmpty()
    }

    /** Whether all of [route] lies in the middle of the [free] map and fills most of its height or width. */
    fun frames(route: BicycleRoute, free: AreaRect) = onMain {
        val map = surface.map ?: return@onMain false
        val on = route.points.map { map.projection.toScreenLocation(LatLng(it.latitude, it.longitude)) }
        val box = RectF(on.minOf { it.x }, on.minOf { it.y }, on.maxOf { it.x }, on.maxOf { it.y })
        RectF(free).contains(box) &&
            abs(box.centerX() - free.exactCenterX()) < 5 &&
            abs(box.centerY() - free.exactCenterY()) < 5 &&
            (box.height() > free.height() * .7 || box.width() > free.width() * .7)
    }

    override fun close() {
        onMain { controller?.moveToState(Lifecycle.State.DESTROYED) }
        reader.close()
        frames.quitSafely()
    }
}
