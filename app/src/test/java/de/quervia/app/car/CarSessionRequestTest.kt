package de.quervia.app.car

import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.car.app.CarContext
import androidx.car.app.model.CarText
import androidx.car.app.model.Row
import androidx.car.app.model.SearchTemplate
import androidx.car.app.navigation.model.RoutePreviewNavigationTemplate
import androidx.car.app.testing.SessionController
import androidx.car.app.testing.TestAppManager
import androidx.car.app.testing.TestCarContext
import androidx.car.app.testing.TestScreenManager
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import de.quervia.app.CarRequests
import de.quervia.app.QuerviaApplication
import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.LocationAccess
import de.quervia.app.data.LocationOutcome
import de.quervia.app.data.LocationSource
import de.quervia.app.data.MapPoint
import de.quervia.app.data.Place
import de.quervia.app.data.PlanningService
import de.quervia.app.guidance.Pace
import de.quervia.app.guidance.RouteStep
import de.quervia.app.guidance.Turn
import de.quervia.app.guidance.startTransit
import de.quervia.app.planner.NavigationRequest
import de.quervia.app.planner.PHONE_NAVIGATE
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.TransitLeg
import de.quervia.app.transit.TransitStop
import de.quervia.app.transit.TravelMode
import java.time.Instant
import java.util.Collections
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The car session answers navigation requests in every form Android Auto and the Play review send them: when the car connects
 * with one (cold), while Quervia runs in the car (warm), and when the phone receives one shortly before or while the car runs.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = CarSessionRequestTest.WithoutMaps::class)
class CarSessionRequestTest {
    class WithoutMaps : QuerviaApplication() {
        override fun startMaps() = Unit
        override fun keepMapAlong(route: BicycleRoute) = Unit
    }

    private val here = MapPoint(50.9356, 6.9472)
    private val dom = MapPoint(50.9413, 6.9583)
    private val app = ApplicationProvider.getApplicationContext<QuerviaApplication>()
    private val carContext = TestCarContext.createCarContext(app)
    private val screens get() = carContext.getCarService(TestScreenManager::class.java)
    private val service = Service()
    private var controller: SessionController? = null

    private class Service : PlanningService {
        override val mapStyle = "{}"
        val searches: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val routesTo: MutableList<MapPoint> = Collections.synchronizedList(mutableListOf())
        override suspend fun search(query: String): List<Place> {
            searches += query
            return listOf(Place(query, "Köln", null, MapPoint(50.94, 6.96)))
        }
        override suspend fun bicycleRoute(start: MapPoint, destination: MapPoint) = error("not by bicycle")
        override suspend fun carRoute(start: MapPoint, destination: MapPoint): BicycleRoute {
            routesTo += destination
            return BicycleRoute(listOf(start, destination), 1_200.0, 240.0, listOf(RouteStep(Turn.DEPART, "Neumarkt", start, 1_200.0)))
        }
    }

    private inner class Here : LocationSource {
        override fun access() = LocationAccess.PRECISE
        override suspend fun currentFix() = LocationOutcome.Fix(here, 8f, false)
        override fun lastPosition(maxAgeMs: Long) = here
    }

    // As in CarPlanningTest: screens are only created while the car context runs, and only a created one can be popped.
    @Before fun services() {
        carContext.lifecycleOwner.registry.currentState = Lifecycle.State.RESUMED
        app.testService = service
        app.testLocation = Here()
    }

    @After fun endSession() {
        controller?.moveToState(Lifecycle.State.DESTROYED)
        app.navigation.stop()
        app.carRequests.take()
        app.testService = null
        app.testLocation = null
    }

    private fun connect(intent: Intent): QuerviaCarSession {
        val created = QuerviaCarSession()
        controller = SessionController(created, carContext, intent).moveToState(Lifecycle.State.RESUMED)
        return created
    }

    // The session's screens search and plan in its lifecycle scope, on the main looper.
    private fun settle() = shadowOf(Looper.getMainLooper()).idle()

    private val CarText?.plain get() = this?.toCharSequence()?.toString()

    /** The car's search rows, once the search the request started has answered. */
    private fun shownResults(): List<String> {
        settle()
        val template = screens.top.onGetTemplate() as SearchTemplate
        return template.itemList!!.items.map { (it as Row).title.plain!! }
    }

    private fun intent(action: String, uri: String) = Intent(action, Uri.parse(uri))

    @Test fun aCarConnectingWithARequestShowsItsPlaceWithoutTyping() {
        connect(intent(CarContext.ACTION_NAVIGATE, "geo:0,0?q=K%C3%B6lner%20Dom"))
        assertEquals(listOf("Kölner Dom"), shownResults())
    }

    @Test fun googleNavigationWithAddressOrCoordinatesReachesARunningCar() {
        val running = connect(Intent())
        running.onNewIntent(intent(Intent.ACTION_VIEW, "google.navigation:q=Roncalliplatz%204%2C%20K%C3%B6ln&mode=d"))
        assertEquals(listOf("Roncalliplatz 4, Köln"), shownResults())

        running.onNewIntent(intent(PHONE_NAVIGATE, "google.navigation:q=50.9413,6.9583"))
        settle()
        assertEquals(RoutePreviewNavigationTemplate::class.java, screens.top.onGetTemplate().javaClass)
        assertEquals(listOf(dom), service.routesTo.toList())
    }

    /** What reaches the car's real map, whose drawing itself needs a device. */
    @Test fun theCarsMapShowsTheRouteOfACarGuidanceOnly() {
        fun route(meters: Double) = BicycleRoute(listOf(here, dom), meters, 240.0, listOf(RouteStep(Turn.DEPART, "Neumarkt", here, meters)))
        val drive = route(1_200.0)
        val ride = route(1_000.0)
        val now = Instant.now()
        val walk = TransitLeg(
            "WALK",
            null,
            null,
            null,
            null,
            TransitStop("Neumarkt", null),
            TransitStop("Dom", null),
            now,
            now.plusSeconds(900),
            1_000.0,
            listOf(here, dom)
        )
        val trip = TransitConnection(now, now.plusSeconds(900), listOf(walk))
        val others = mapOf(
            "bicycle" to { app.navigation.start(ride, "Dom", Here(), Pace.BICYCLE) },
            "walk" to { app.navigation.start(ride, "Dom", Here(), Pace.WALK) },
            "transit" to { app.navigation.startTransit(trip, "Dom", Here()) { emptyList() } }
        )
        connect(Intent())
        val map = carContext.getCarService(TestAppManager::class.java).surfaceCallback as CarMap
        for ((name, start) in others) {
            start()
            settle()
            assertNull(name, map.route)
            app.navigation.start(drive, "Dom", Here(), Pace.CAR)
            settle()
            assertEquals("car after $name", drive, map.route)
            start()
            settle()
            assertNull("$name after car", map.route)
            app.navigation.stop()
            settle()
            assertNull("$name ended", map.route)
        }
        app.navigation.start(drive, "Dom", Here(), Pace.CAR)
        settle()
        app.navigation.stop()
        settle()
        assertNull("car ended", map.route)
    }

    @Test fun aRequestTheConnectingCarMissedIsShownOnceItsSessionStarts() {
        app.carRequests.offer(NavigationRequest.Search("Kölner Dom"))
        connect(Intent())
        assertEquals(listOf("Kölner Dom"), shownResults())
        assertNull("the car's request is shown once, not on the next drive", app.carRequests.take())
    }

    @Test fun aRequestOnThePhoneReachesTheRunningCarAndAnEndedOneNoLonger() {
        connect(Intent())
        app.carRequests.offer(NavigationRequest.Search("Kölner Dom"))
        assertEquals(listOf("Kölner Dom"), shownResults())

        controller?.moveToState(Lifecycle.State.DESTROYED)
        controller = null
        val later = NavigationRequest.Search("Roncalliplatz 4")
        app.carRequests.offer(later)
        settle()
        assertEquals(listOf("Kölner Dom"), service.searches.toList())
        assertEquals(later, app.carRequests.take())
    }
}

class CarRequestsTest {
    @Test fun aRequestWaitsHalfAMinuteForTheCarAndIsTakenOnce() {
        var now = 1_000L
        val requests = CarRequests { now }
        val dom = NavigationRequest.Search("Kölner Dom")
        requests.offer(dom)
        now += 29_999
        assertEquals(dom, requests.take())
        assertNull(requests.take())

        requests.offer(dom)
        now += 30_000
        assertNull("a phone search is not replayed on a later drive", requests.take())
    }

    @Test fun aWayOnFootNeverReachesTheCarEveryOtherModeDoes() {
        val requests = CarRequests { 0L }
        fun to(mode: TravelMode?) = NavigationRequest.Search("Kölner Dom", mode = mode)
        val others = listOf(null) + (TravelMode.entries - TravelMode.WALK)
        for (mode in others) {
            requests.offer(to(mode))
            assertEquals(to(mode), requests.take())
        }
        requests.offer(to(TravelMode.CAR))
        requests.offer(to(TravelMode.WALK))
        assertNull("nor does the drive asked for before it", requests.take())

        val received = mutableListOf<NavigationRequest>()
        requests.receiver = received::add
        (others + TravelMode.WALK).forEach { requests.offer(to(it)) }
        assertEquals(others.map(::to), received)
    }
}
