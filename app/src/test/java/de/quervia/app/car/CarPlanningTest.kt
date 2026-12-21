package de.quervia.app.car

import android.app.Application
import android.os.Looper
import androidx.car.app.OnDoneCallback
import androidx.car.app.model.Action
import androidx.car.app.model.CarText
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.SearchTemplate
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.car.app.navigation.model.RoutePreviewNavigationTemplate
import androidx.car.app.testing.TestCarContext
import androidx.car.app.testing.TestScreenManager
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import de.quervia.app.CarRequests
import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.DataStatus
import de.quervia.app.data.LocationAccess
import de.quervia.app.data.LocationOutcome
import de.quervia.app.data.LocationSource
import de.quervia.app.data.MapPoint
import de.quervia.app.data.NO_CAR_ROUTE
import de.quervia.app.data.Place
import de.quervia.app.data.PlanningException
import de.quervia.app.data.PlanningService
import de.quervia.app.data.SavedDestinations
import de.quervia.app.guidance.NavigationSession
import de.quervia.app.guidance.Pace
import de.quervia.app.guidance.RouteStep
import de.quervia.app.guidance.Turn
import de.quervia.app.map.metersBetween
import de.quervia.app.planner.Endpoint
import de.quervia.app.planner.NavigationRequest
import de.quervia.app.planner.navigationRequest
import de.quervia.app.transit.PlanningZone
import java.time.LocalDateTime
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Android Auto, stage 2: choosing a destination in the car, planning from the current position and starting there. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CarPlanningTest {
    private val here = MapPoint(50.9356, 6.9472)
    private val dom = Endpoint(MapPoint(50.9413, 6.9583), "Kölner Dom")
    private val zoo = Endpoint(MapPoint(50.9583, 6.9750), "Kölner Zoo")
    private val noon = LocalDateTime.of(2026, 11, 27, 12, 0).atZone(PlanningZone)
    private val carContext = TestCarContext.createCarContext(ApplicationProvider.getApplicationContext())
    private val screens get() = carContext.getCarService(TestScreenManager::class.java)

    @Test fun failedSurfaceSetupUnwindsAndTheNextDisplayCanReconnect() {
        val resources = CarSurfaceResources()
        val released = mutableListOf<String>()
        resources.setup {
            onRelease { released += "display" }
            onRelease {
                released += "presentation"
                error("window detached")
            }
            onRelease { released += "view" }
            error("show failed")
        }
        assertEquals(listOf("view", "presentation", "display"), released)
        resources.setup { onRelease { released += "next" } }
        resources.release()
        resources.release()
        assertEquals(listOf("view", "presentation", "display", "next"), released)
    }

    // Android Auto only shows screens while the car session runs; without that, popping a screen fails as it was never created.
    @Before fun carSessionRuns() {
        carContext.lifecycleOwner.registry.currentState = Lifecycle.State.RESUMED
    }

    private class Service(var carArea: String? = "Deutschland") : PlanningService {
        override val mapStyle = "{}"
        val searches = mutableListOf<Pair<String, MapPoint?>>()
        val answers = mutableMapOf<String, CompletableDeferred<List<Place>>>()
        val routesFrom = mutableListOf<MapPoint>()
        var refuse: String? = null
        override suspend fun search(query: String) = search(query, null)
        override suspend fun search(query: String, near: MapPoint?): List<Place> {
            searches += query to near
            return withContext(NonCancellable) { answers.getOrPut(query) { CompletableDeferred() }.await() }
        }
        override suspend fun bicycleRoute(start: MapPoint, destination: MapPoint) = error("not by bicycle")
        override suspend fun carRoute(start: MapPoint, destination: MapPoint): BicycleRoute {
            routesFrom += start
            refuse?.let { throw PlanningException(it) }
            return BicycleRoute(listOf(start, destination), 2_340.0, 420.0, listOf(RouteStep(Turn.DEPART, "Neumarkt", start, 2_340.0)))
        }
        override suspend fun dataStatus() = DataStatus(false, "test", null, null, null, null, carArea = carArea)
        var rough: MapPoint? = null
        var roughAsked = 0
        override suspend fun roughLocation(): MapPoint? {
            roughAsked++
            return rough
        }
    }

    private class Position(var outcome: LocationOutcome, val last: MapPoint? = null) : LocationSource {
        override fun access() = if (outcome == LocationOutcome.Denied) LocationAccess.NONE else LocationAccess.PRECISE
        override suspend fun currentFix() = outcome
        override fun fixes() = emptyFlow<LocationOutcome>()
        override fun lastKnown() = last
    }

    private class StartPosition(val access: LocationAccess, val last: MapPoint?, val fix: LocationOutcome) : LocationSource {
        override fun access() = access
        override suspend fun currentFix() = fix
        override fun lastPosition(maxAgeMs: Long) = last
    }

    // Public places only.
    @Test fun theCarMapOpensAtTheLastPositionThenTheFixAndWithoutAGrantAtTheCityOfTheConnection() = runTest {
        val bonn = MapPoint(50.7323, 7.0982)
        val service = Service().apply { rough = bonn }
        val session = NavigationSession(TestScope(StandardTestDispatcher(testScheduler)))
        val shown = mutableListOf<Pair<MapPoint, Double>>()
        val granted = StartPosition(LocationAccess.PRECISE, dom.point, LocationOutcome.Fix(here, 8f, false))
        CarPlanner({ service }, { SavedDestinations() }, { granted }, session).startView { point, zoom -> shown += point to zoom }
        assertEquals(listOf(dom.point to 15.0, here to 15.0), shown)
        assertEquals(0, service.roughAsked)

        shown.clear()
        val noLast = StartPosition(LocationAccess.APPROXIMATE, null, LocationOutcome.Fix(here, 2_000f, true))
        CarPlanner({ service }, { SavedDestinations() }, { noLast }, session).startView { point, zoom -> shown += point to zoom }
        assertEquals(listOf(bonn to 11.0, here to 13.0), shown)

        shown.clear()
        val denied = StartPosition(LocationAccess.NONE, dom.point, LocationOutcome.Denied)
        CarPlanner({ service }, { SavedDestinations() }, { denied }, session).startView { point, zoom -> shown += point to zoom }
        // Without a grant the device is not asked, not even for its last position.
        assertEquals(listOf(bonn to 11.0), shown)

        shown.clear()
        service.rough = null
        val nothing = StartPosition(LocationAccess.PRECISE, null, LocationOutcome.NoFix)
        CarPlanner({ service }, { SavedDestinations() }, { nothing }, session).startView { point, zoom -> shown += point to zoom }
        assertEquals(emptyList<Pair<MapPoint, Double>>(), shown)
    }

    private val CarText?.plain get() = this?.toCharSequence()?.toString()

    private fun click(action: Action) {
        action.onClickDelegate!!.sendClick(object : OnDoneCallback {})
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun click(row: Row) {
        row.onClickDelegate!!.sendClick(object : OnDoneCallback {})
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun favouritesAndRecentsAreOfferedAndADestinationIsPlannedAndStartedInTheCar() {
        val dispatcher = StandardTestDispatcher()
        runTest(dispatcher) {
            // Screens work in their own scope, which lives as long as the car session; the test only shares its clock.
            val screenScope = TestScope(dispatcher)
            val service = Service()
            val session = NavigationSession(TestScope(dispatcher))
            val position = Position(LocationOutcome.Fix(here, 8f, false))
            val planner =
                CarPlanner({ service }, { SavedDestinations(favorites = listOf(dom), recents = listOf(zoo, dom)) }, { position }, session)
            val root = NavigationCarScreen(
                carContext,
                session,
                object : CarMapControls {
                    override val following = true
                    override fun recenter() = Unit
                    override fun zoomBy(steps: Double) = Unit
                },
                { noon }
            ) { screens.push(DestinationsCarScreen(carContext, planner, null, screenScope, { noon })) }
            screens.push(root)

            click((root.onGetTemplate() as NavigationTemplate).actionStrip!!.actions.single { it.title.plain == "Ziel" })
            val destinations = screens.top as DestinationsCarScreen
            assertTrue("checks the car area first", (destinations.onGetTemplate() as ListTemplate).isLoading)
            advanceUntilIdle()
            val lists = (destinations.onGetTemplate() as ListTemplate).sectionedLists
            assertEquals(listOf("Favoriten", "Zuletzt"), lists.map { it.header.plain })
            assertEquals(listOf("Kölner Dom"), lists[0].itemList.items.map { (it as Row).title.plain })
            assertEquals(
                "a favourite is not repeated under recents",
                listOf("Kölner Zoo"),
                lists[1].itemList.items.map { (it as Row).title.plain }
            )

            click(lists[0].itemList.items.single() as Row)
            val preview = screens.top as RoutePreviewCarScreen
            assertTrue((preview.onGetTemplate() as RoutePreviewNavigationTemplate).isLoading)
            advanceUntilIdle()
            assertEquals("planned from the current position", listOf(here), service.routesFrom)
            val planned = preview.onGetTemplate() as RoutePreviewNavigationTemplate
            val row = planned.itemList!!.items.single() as Row
            assertEquals("7 Min. · Ankunft ca. 12:07", row.title.plain)
            assertEquals("2,3 km", row.texts.single().plain)

            click(planned.navigateAction!!)
            val navigation = session.state.value!!
            assertEquals(Pace.CAR, navigation.pace)
            assertEquals("Kölner Dom", navigation.destination)
            assertEquals(root, screens.top)
        }
    }

    @Test fun withoutCarRoutesOnTheServiceTheCarSaysSo() {
        val dispatcher = StandardTestDispatcher()
        runTest(dispatcher) {
            // Screens work in their own scope, which lives as long as the car session; the test only shares its clock.
            val screenScope = TestScope(dispatcher)
            val planner =
                CarPlanner({
                    Service(carArea = null)
                }, { SavedDestinations() }, { Position(LocationOutcome.NoFix) }, NavigationSession(TestScope(dispatcher)))
            val screen = DestinationsCarScreen(carContext, planner, null, screenScope, { noon })
            advanceUntilIdle()
            val message = screen.onGetTemplate() as MessageTemplate
            assertEquals(CarPlanner.UNAVAILABLE.title, message.title.plain)
            assertTrue("nothing to retry", message.actions.isEmpty())
        }
    }

    @Test fun noSavedDestinationsPointsToTheSearch() {
        val dispatcher = StandardTestDispatcher()
        runTest(dispatcher) {
            // Screens work in their own scope, which lives as long as the car session; the test only shares its clock.
            val screenScope = TestScope(dispatcher)
            val planner =
                CarPlanner(
                    { Service() },
                    { SavedDestinations() },
                    { Position(LocationOutcome.NoFix) },
                    NavigationSession(TestScope(dispatcher))
                )
            val screen = DestinationsCarScreen(carContext, planner, null, screenScope, { noon })
            advanceUntilIdle()
            val template = screen.onGetTemplate() as ListTemplate
            assertEquals(DestinationsCarScreen.EMPTY, template.singleList!!.noItemsMessage.plain)
            assertEquals("Suchen", template.actionStrip!!.actions.single().title.plain)
        }
    }

    @Test fun theSearchWaitsForAPauseNearTheCarAndDropsALateAnswer() {
        val dispatcher = StandardTestDispatcher()
        runTest(dispatcher) {
            // Screens work in their own scope, which lives as long as the car session; the test only shares its clock.
            val screenScope = TestScope(dispatcher)
            val service = Service()
            val planner =
                CarPlanner({
                    service
                }, { SavedDestinations() }, { Position(LocationOutcome.Fix(here, 8f, false)) }, NavigationSession(TestScope(dispatcher)))
            planner.locate()
            val search = SearchCarScreen(carContext, planner, null, screenScope, { noon })
            search.onSearchTextChanged("Do")
            advanceTimeBy(1_000)
            assertEquals("two characters wait for more", emptyList<Pair<String, MapPoint?>>(), service.searches)

            search.onSearchTextChanged("Dom")
            advanceTimeBy(200)
            runCurrent()
            assertEquals(emptyList<Pair<String, MapPoint?>>(), service.searches)
            advanceTimeBy(200)
            runCurrent()
            assertEquals(listOf("Dom" to here), service.searches)
            assertFalse("typing keeps the search screen with its keyboard", (search.onGetTemplate() as SearchTemplate).isLoading)

            search.onSearchSubmitted("Domplatte")
            runCurrent()
            assertEquals("a submitted search goes at once", "Domplatte", service.searches.last().first)
            service.answers.getValue("Domplatte").complete(listOf(Place("Domplatte", "Köln", null, dom.point)))
            runCurrent()
            service.answers.getValue("Dom").complete(listOf(Place("Falscher Dom", null, null, here)))
            advanceUntilIdle()
            val rows = (search.onGetTemplate() as SearchTemplate).itemList!!.items.map { it as Row }
            assertEquals(listOf("Domplatte"), rows.map { it.title.plain })
            assertEquals("Köln", rows.single().texts.single().plain)

            click(rows.single())
            assertTrue(screens.top is RoutePreviewCarScreen)
        }
    }

    @Test fun planningProblemsAreExplainedAndCanBeRetried() {
        val dispatcher = StandardTestDispatcher()
        runTest(dispatcher) {
            // Screens work in their own scope, which lives as long as the car session; the test only shares its clock.
            val screenScope = TestScope(dispatcher)
            val service = Service().apply { refuse = NO_CAR_ROUTE }
            val position = Position(LocationOutcome.Denied)
            val planner = CarPlanner({ service }, { SavedDestinations() }, { position }, NavigationSession(TestScope(dispatcher)))
            val preview = RoutePreviewCarScreen(carContext, planner, null, screenScope, { noon }, dom)
            advanceUntilIdle()
            val denied = preview.onGetTemplate() as MessageTemplate
            assertEquals("Standort nicht freigegeben", denied.title.plain)
            assertTrue("a permission is not granted by retrying in the car", denied.actions.isEmpty())

            position.outcome = LocationOutcome.Fix(here, 8f, false)
            val again = RoutePreviewCarScreen(carContext, planner, null, screenScope, { noon }, dom)
            advanceUntilIdle()
            val refused = again.onGetTemplate() as MessageTemplate
            assertEquals(NO_CAR_ROUTE, refused.message.plain)
            service.refuse = null
            click(refused.actions.single())
            advanceUntilIdle()
            assertTrue(again.onGetTemplate() is RoutePreviewNavigationTemplate)
        }
    }

    @Test fun connectingCarShowsTheRequestedPlaceWithoutTyping() {
        val dispatcher = StandardTestDispatcher()
        runTest(dispatcher) {
            val service = Service()
            val planner =
                CarPlanner(
                    { service },
                    { SavedDestinations() },
                    { Position(LocationOutcome.NoFix) },
                    NavigationSession(TestScope(dispatcher))
                )
            val requests = CarRequests()
            requests.offer(requireNotNull(navigationRequest("google.navigation:q=K%C3%B6lner+Dom")))
            val search =
                SearchCarScreen(carContext, planner, null, TestScope(dispatcher), { noon }, requests.take() as NavigationRequest.Search)
            runCurrent()
            val place = Place("Kölner Dom", "Köln", null, dom.point)
            service.answers.getValue(place.name).complete(listOf(place))
            advanceUntilIdle()
            val result = (search.onGetTemplate() as SearchTemplate).itemList!!.items.single() as Row
            assertEquals(place.name, result.title.plain)
            assertEquals(null, requests.take())
        }
    }

    @Test fun withoutAFreshPositionTheSearchStaysNearTheLastOne() {
        val dispatcher = StandardTestDispatcher()
        runTest(dispatcher) {
            val service = Service()
            val parked = MapPoint(50.9400, 6.9500)
            val planner =
                CarPlanner({
                    service
                }, { SavedDestinations() }, { Position(LocationOutcome.NoFix, last = parked) }, NavigationSession(TestScope(dispatcher)))
            val search = SearchCarScreen(carContext, planner, null, TestScope(dispatcher), { noon }, NavigationRequest.Search("Dom"))
            runCurrent()
            assertTrue("a search from another app shows that it is busy", (search.onGetTemplate() as SearchTemplate).isLoading)
            assertEquals(listOf("Dom" to parked), service.searches)
            service.answers.getValue("Dom").complete(emptyList())
            advanceUntilIdle()
            assertEquals("Nichts gefunden für „Dom“.", (search.onGetTemplate() as SearchTemplate).itemList!!.noItemsMessage.plain)
        }
    }

    @Test fun aSearchFromANavigationRequestRanksNearThePositionItNames() {
        val dispatcher = StandardTestDispatcher()
        runTest(dispatcher) {
            val service = Service()
            val planner =
                CarPlanner({
                    service
                }, { SavedDestinations() }, { Position(LocationOutcome.Fix(here, 8f, false)) }, NavigationSession(TestScope(dispatcher)))
            val asked = MapPoint(50.7319, 7.0973)
            SearchCarScreen(carContext, planner, null, TestScope(dispatcher), { noon }, NavigationRequest.Search("Münsterplatz", asked))
            runCurrent()
            assertEquals(listOf("Münsterplatz" to asked), service.searches)
        }
    }

    @Test fun inAGoogleReviewDriveTheCarNavigationDrivesAlongItsRouteNotTheDevicePosition() {
        val dispatcher = StandardTestDispatcher()
        runTest(dispatcher) {
            val service = Service()
            val navigationScope = TestScope(dispatcher)
            val session = NavigationSession(navigationScope)
            // The device stands still at [here]; only the simulated drive can bring the car to the destination.
            val planner = CarPlanner({ service }, { SavedDestinations() }, { Position(LocationOutcome.Fix(here, 8f, false)) }, session)
            val plan = planner.plan(dom) as CarPlan.Ready
            planner.autoDrive = true
            planner.start(plan)
            navigationScope.runCurrent()
            assertEquals("starts where the route starts", here, session.state.value!!.progress!!.position)
            // The route's own speed: 2,340 m in 420 s.
            navigationScope.advanceTimeBy(30_000)
            val driven = metersBetween(here, session.state.value!!.progress!!.position)
            assertTrue("30 s at 5.6 m/s, not $driven m", driven in 150.0..185.0)
            navigationScope.advanceTimeBy(plan.route.seconds.toLong() * 1_000)
            assertTrue("the drive arrives", session.state.value!!.arrived)
            navigationScope.cancel()
        }
    }
}
