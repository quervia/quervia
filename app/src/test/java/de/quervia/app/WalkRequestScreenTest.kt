package de.quervia.app

import android.content.Intent
import android.net.Uri
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.DataStatus
import de.quervia.app.data.MapPoint
import de.quervia.app.data.NO_WALK_SERVICE
import de.quervia.app.data.Place
import de.quervia.app.data.PlanningException
import de.quervia.app.data.PlanningService
import de.quervia.app.data.Recovery
import de.quervia.app.planner.CAR_NAVIGATE
import de.quervia.app.planner.Endpoint
import de.quervia.app.planner.NavigationRequest
import de.quervia.app.planner.PHONE_NAVIGATE
import de.quervia.app.planner.WALK_REFUSED
import de.quervia.app.transit.TravelMode
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Links and navigation requests that name a mode, from the intent to the switch, and what of them goes on to the car. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [34], application = JvmApplication::class, qualifiers = PHONE_UPRIGHT)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
internal class WalkRequestScreenTest(private val across: Boolean) {
    @get:Rule val compose = emptyComposeRule()

    private val app = ApplicationProvider.getApplicationContext<QuerviaApplication>()
    private val dom = MapPoint(50.9413, 6.9583)
    private val walkLink = "https://quervia.de/route#from=50.9584%2C6.9739&fromName=K%C3%B6lner+Zoo" +
        "&to=50.9413%2C6.9583&toName=K%C3%B6lner+Dom&mode=walk"

    private class Service(private val walks: Boolean) : PlanningService {
        override val mapStyle = "{}"
        override suspend fun search(query: String) = listOf(Place(query, "Köln", null, MapPoint(50.94, 6.96)))
        override suspend fun dataStatus() = DataStatus(false, "r", null, null, null, null, walk = walks)
        override suspend fun bicycleRoute(start: MapPoint, destination: MapPoint) = BicycleRoute(listOf(start, destination), 3_000.0, 700.0)
        override suspend fun walkRoute(start: MapPoint, destination: MapPoint) = if (walks) {
            BicycleRoute(
                listOf(start, destination),
                2_400.0,
                2_000.0
            )
        } else {
            throw PlanningException(NO_WALK_SERVICE, Recovery.CHANGE_MODE)
        }
    }

    private fun open(action: String, uri: String, walks: Boolean = true, scale: String = "1.0", check: () -> Unit) {
        app.testService = Service(walks)
        holdPhone(across)
        setFontScale(scale)
        val intent = Intent(action, Uri.parse(uri)).setClass(app, MainActivity::class.java)
        val scenario = ActivityScenario.launch<MainActivity>(intent)
        try {
            compose.awaitMap()
            compose.waitForIdle()
            check()
        } finally {
            scenario.closeUpright()
            setFontScale("1.0")
        }
    }

    @After fun tearDown() {
        app.testService = null
        app.carRequests.take()
    }

    @Test fun aLinkOnFootOpensTheWalk() = open(Intent.ACTION_VIEW, walkLink) {
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("routeDuration").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("modeWalk").assertIsSelected()
        compose.onNodeWithTag("routeDuration").assertTextEquals("34 Min.")
        compose.onNodeWithTag("walkNotice").assertDoesNotExist()
    }

    @Test fun withoutWalksTheLinkOpensTheBicycleAndSaysWhy() = open(Intent.ACTION_VIEW, walkLink, walks = false) {
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("walkNotice").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("modeBicycle").assertIsSelected()
        compose.onNodeWithTag("modeWalk").assertDoesNotExist()
        compose.onNodeWithTag("routeDuration").assertIsDisplayed()
        compose.onNodeWithTag("walkNotice").assertIsDisplayed().assertTextEquals(WALK_REFUSED)
        compose.onNodeWithTag("dismiss-walkNotice").performClick()
        compose.onNodeWithTag("walkNotice").assertDoesNotExist()
        compose.onNodeWithTag("routeDuration").assertIsDisplayed()
    }

    /** Stands whole on the screen; what lies in a panel that scrolls is brought into view first. */
    private fun assertWhole(tag: String, scrolls: Boolean = false) {
        val node = compose.onNodeWithTag(tag)
        if (scrolls) node.performScrollTo()
        val shown = node.assertIsDisplayed().fetchSemanticsNode()
        val screen = compose.onRoot().fetchSemanticsNode().boundsInRoot
        assertEquals("$tag is cut", shown.size.height.toFloat(), shown.boundsInRoot.height, 1f)
        assertTrue("$tag at ${shown.boundsInRoot} of $screen", shown.boundsInRoot.bottom <= screen.bottom)
    }

    @Test fun withLargeTypeTheNoticeLeavesThePlanningItsRoom() {
        val views = mapOf(
            walkLink to listOf("routeDuration"),
            walkLink.replace(Regex("from=.*&to="), "to=") to listOf("selectionHint"),
            "google.navigation:q=50.9413,6.9583&mode=w" to listOf("selectionHint")
        )
        for ((uri, contents) in views) {
            for (scale in listOf("1.0", "1.3", "2.0")) {
                open(Intent.ACTION_VIEW, uri, walks = false, scale = scale) {
                    compose.waitUntil(5_000) { compose.onAllNodesWithTag("walkNotice").fetchSemanticsNodes().isNotEmpty() }
                    assertWhole("modeSwitch")
                    // Upright the notice lies over the map, across it scrolls with the panel, which the open fields can make lower than it.
                    if (!across) assertWhole("walkNotice")
                    assertWhole("dismiss-walkNotice", scrolls = across)
                    for (content in contents) assertWhole(content, scrolls = true)
                    assertWhole("modeSwitch")
                }
            }
        }
    }

    @Test fun aScreenReaderSaysTheNoticeByItself() = open(Intent.ACTION_VIEW, walkLink, walks = false) {
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("walkNotice").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("walkNotice").assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    @Test fun aRequestChoosesItsModeOnThePhoneAndOnlyAWalkStaysOutOfTheCar() {
        val modes = mapOf("w" to TravelMode.WALK, "b" to TravelMode.BICYCLE, "d" to TravelMode.CAR, "r" to TravelMode.TRANSIT)
        val fields = mapOf(
            TravelMode.WALK to "modeWalk",
            TravelMode.BICYCLE to "modeBicycle",
            TravelMode.CAR to "modeCar",
            TravelMode.TRANSIT to "modeTransit"
        )
        val forms = listOf(
            Intent.ACTION_VIEW to "google.navigation:q=50.9413,6.9583",
            CAR_NAVIGATE to "geo:0,0?q=50.9413,6.9583",
            PHONE_NAVIGATE to "geo:50.9413,6.9583?intent=navigation"
        )
        for ((action, uri) in forms) {
            for ((letter, mode) in modes) {
                open(action, "$uri&mode=$letter") {
                    compose.onNodeWithTag(fields.getValue(mode)).assertIsSelected()
                    val handedOn = app.carRequests.take()
                    if (mode == TravelMode.WALK) {
                        assertNull("$action $uri", handedOn)
                    } else {
                        assertEquals(NavigationRequest.Point(Endpoint(dom), mode), handedOn)
                    }
                }
            }
        }
        open(PHONE_NAVIGATE, "geo:0,0?q=K%C3%B6lner+Dom") {
            compose.onNodeWithTag("destinationField").assertIsDisplayed()
            assertEquals("said without a mode", NavigationRequest.Search("Kölner Dom"), app.carRequests.take())
        }
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "across={0}")
        fun held() = HELD_BOTH_WAYS
    }
}
