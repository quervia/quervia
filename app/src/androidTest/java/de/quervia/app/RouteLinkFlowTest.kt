package de.quervia.app

import android.content.Intent
import android.net.Uri
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.MapPoint
import de.quervia.app.data.Place
import de.quervia.app.data.PlanningService
import de.quervia.app.planner.CAR_NAVIGATE
import de.quervia.app.planner.Endpoint
import de.quervia.app.planner.NavigationRequest
import de.quervia.app.transit.TransitConnection
import java.time.ZonedDateTime
import java.util.Collections
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A route sent from the website as https://quervia.de/route#… opens planned in the app, cold or while it runs; so does a
 * navigation request (`geo:`) from Android Auto, the Assistant or another app.
 */
@RunWith(AndroidJUnit4::class)
class RouteLinkFlowTest {
    @get:Rule val compose = createEmptyComposeRule()

    @get:Rule val layout = LayoutGuard()

    @get:Rule val withoutLocation = WithoutLocation()

    private val application = ApplicationProvider.getApplicationContext<QuerviaApplication>()
    private val routes = Collections.synchronizedList(mutableListOf<Pair<MapPoint, MapPoint>>())
    private val transit = Collections.synchronizedList(mutableListOf<Pair<Endpoint, Endpoint>>())
    private val searches = Collections.synchronizedList(mutableListOf<String>())
    private val dom = Place("Kölner Dom", "Altstadt-Nord, Köln", "Kirche", MapPoint(50.9413, 6.9583))

    // As written by the website (web/tests/share.spec.ts).
    private val zooToDom = "https://quervia.de/route#from=50.9584%2C6.9739&fromName=K%C3%B6lner+Zoo" +
        "&to=50.9413%2C6.9583&toName=K%C3%B6lner+Dom&mode=bicycle"

    @Before fun setUp() {
        application.clearSavedDestinations()
        application.testService = object : PlanningService {
            override val mapStyle = PLAIN_MAP_STYLE
            override suspend fun search(query: String): List<Place> {
                searches += query
                return if (query == "Kölner Dom") listOf(dom) else emptyList()
            }
            override suspend fun bicycleRoute(start: MapPoint, destination: MapPoint): BicycleRoute {
                routes += start to destination
                return BicycleRoute(listOf(start, destination), 3_000.0, 700.0)
            }
            override suspend fun transitConnections(
                start: Endpoint,
                destination: Endpoint,
                time: ZonedDateTime,
                arriveBy: Boolean,
                regionalOnly: Boolean
            ): List<TransitConnection> {
                transit += start to destination
                return emptyList()
            }
        }
    }

    @After fun tearDown() {
        application.testService = null
        application.clearSavedDestinations()
    }

    private fun link(address: String) = Intent(Intent.ACTION_VIEW, Uri.parse(address)).addCategory(Intent.CATEGORY_BROWSABLE)

    /** As a browser or the camera opens a link: from outside, in a new task. */
    private fun open(address: String) =
        application.startActivity(link(address).setClass(application, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

    private fun waitForMap() = compose.waitUntil(15_000) {
        compose.onAllNodesWithContentDescription("Karte bereit").fetchSemanticsNodes().isNotEmpty()
    }

    @Test fun aLinkOpensTheAppWithTheRoutePlanned() {
        val scenario = ActivityScenario.launch<MainActivity>(link(zooToDom).setClass(application, MainActivity::class.java))
        try {
            waitForMap()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("routeDuration").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("routeFrom", useUnmergedTree = true).assertTextEquals("von Kölner Zoo")
            compose.onNodeWithTag("routeTitle", useUnmergedTree = true).assertTextEquals("Kölner Dom")
            compose.onNodeWithTag("modeBicycle").assertIsSelected().assertIsDisplayed()
            compose.onNodeWithTag("routeDuration").assertIsDisplayed()
            assertEquals(listOf(MapPoint(50.9584, 6.9739) to MapPoint(50.9413, 6.9583)), routes.toList())
            // Turning the phone or switching the design rebuilds the screen; the link is not applied again.
            scenario.recreate()
            waitForMap()
            compose.onNodeWithTag("routeFrom", useUnmergedTree = true).assertTextEquals("von Kölner Zoo")
            compose.onNodeWithTag("routeDuration").assertIsDisplayed()
            assertEquals(1, routes.size)
            // Like a destination chosen here, it becomes a recent one; the saved destinations come with the fields.
            compose.onNodeWithTag("routeHeader").performClick()
            compose.onNodeWithTag("destinationField").performClick()
            compose.onNodeWithTag("recentDestination").assertTextContains("Kölner Dom")
        } finally {
            scenario.close()
        }
    }

    @Test fun aLinkWhileTheAppRunsReplacesTheRouteInTheSameScreen() {
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            waitForMap()
            compose.onNodeWithTag("startField").assertDoesNotExist()
            var running: android.app.Activity? = null
            scenario.onActivity { running = it }
            open(HBF_TO_DOM_LINK)
            compose.waitUntil(10_000) { transit.isNotEmpty() }
            compose.onNodeWithTag("modeTransit").assertIsSelected()
            compose.onNodeWithTag("routeFrom", useUnmergedTree = true).assertTextEquals("von Köln Hbf")
            // The station mark travels along, so transit starts at the trains.
            assertEquals(
                listOf(
                    Endpoint(MapPoint(50.9429, 6.9589), "Köln Hbf", station = true) to Endpoint(MapPoint(50.9413, 6.9583), "Kölner Dom")
                ),
                transit.toList()
            )
            // The running screen took the link; no second copy of the app opened over it.
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                assertEquals(listOf(running), ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).toList())
            }

            // Without a start the app asks for one (the own position is not allowed in this test) and plans nothing.
            compose.waitUntil(5_000) { routes.size == 1 }
            val asked = routes.toList()
            open("https://quervia.de/route#to=50.9584%2C6.9739&toName=K%C3%B6lner+Zoo")
            compose.waitUntil(
                10_000
            ) { runCatching { compose.onNodeWithTag("destinationField").assertTextContains("Kölner Zoo") }.isSuccess }
            compose.onNodeWithTag("modeBicycle").assertIsSelected()
            compose.onNodeWithTag("startField").assert(!hasText("Köln Hbf", substring = true))
            assertEquals(asked, routes.toList())
        } finally {
            scenario.close()
        }
    }

    /** As Android Auto, the Assistant or another app asks to navigate somewhere. */
    private fun navigate(geo: String) = Intent(CAR_NAVIGATE, Uri.parse(geo)).setClass(application, MainActivity::class.java)

    private fun view(uri: String) = Intent(Intent.ACTION_VIEW, Uri.parse(uri)).setClass(application, MainActivity::class.java)

    @Test fun navigationRequestsReachTheConnectingOrConnectedCarAndShownPlacesDoNot() {
        val scenario = ActivityScenario.launch<MainActivity>(view("google.navigation:q=K%C3%B6lner+Dom"))
        val received = Collections.synchronizedList(mutableListOf<NavigationRequest>())
        try {
            // Taken at once: a car connecting later than half a minute after the request no longer gets it.
            scenario.onActivity {
                assertEquals(NavigationRequest.Search(dom.name), application.carRequests.take())
                assertEquals(null, application.carRequests.take())
                application.carRequests.receiver = { received.add(it) }
            }
            waitForMap()
            compose.waitUntil(10_000) { compose.onAllNodesWithTag("searchResult").fetchSemanticsNodes().size == 1 }
            compose.onNodeWithTag("searchResult").assertTextContains(dom.name, substring = true).assertIsDisplayed()

            // The phone hands a request to the car before it searches for it, so the search marks that the car had its turn.
            application.startActivity(view("geo:0,0?q=Roncalliplatz+4").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            compose.waitUntil(10_000) { "Roncalliplatz 4" in searches }
            application.startActivity(navigate("geo:0,0?q=Neumarkt").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            compose.waitUntil(10_000) { "Neumarkt" in searches }
            assertEquals(listOf(NavigationRequest.Search("Neumarkt")), received.toList())
        } finally {
            scenario.onActivity { application.carRequests.receiver = null }
            scenario.close()
        }
    }

    @Test fun aNavigationRequestOpensTheDestinationSearchWithItsPlace() {
        val scenario = ActivityScenario.launch<MainActivity>(navigate("geo:0,0?q=K%C3%B6lner+Dom&mode=d&intent=navigation"))
        try {
            waitForMap()
            compose.waitUntil(10_000) { compose.onAllNodesWithTag("searchResult").fetchSemanticsNodes().size == 1 }
            compose.onNodeWithTag("destinationField").assertTextContains("Kölner Dom")
            compose.onNodeWithTag("searchResult").assertTextContains("Kölner Dom", substring = true).assertIsDisplayed()
            assertEquals(listOf("Kölner Dom"), searches.toList())
            // Rebuilt by turning or the design, the screen keeps the hits and does not search again.
            scenario.recreate()
            waitForMap()
            compose.onNodeWithTag("searchResult").assertIsDisplayed()
            assertEquals(1, searches.size)
        } finally {
            scenario.close()
        }
    }

    @Test fun aNavigationRequestWhileTheAppRunsMakesItsPointTheDestination() {
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            waitForMap()
            application.startActivity(navigate("geo:0,0?q=50.9413,6.9583(K%C3%B6lner%20Dom)").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            compose.waitUntil(
                10_000
            ) { runCatching { compose.onNodeWithTag("destinationField").assertTextContains("Kölner Dom") }.isSuccess }
            compose.onNodeWithTag("searchResults").assertDoesNotExist()
            assertEquals("a point is taken as it is, without a search", emptyList<String>(), searches.toList())
        } finally {
            scenario.close()
        }
    }
}

/** A transit route from Köln Hbf, marked as a station, to the cathedral, as the website writes it. */
internal const val HBF_TO_DOM_LINK = "https://quervia.de/route#from=50.9429%2C6.9589&fromName=K%C3%B6ln+Hbf&fromStation=1" +
    "&to=50.9413%2C6.9583&toName=K%C3%B6lner+Dom&mode=transit"
