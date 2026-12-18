package de.quervia.app.planner

import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.DataStatus
import de.quervia.app.data.LocationOutcome
import de.quervia.app.data.MAINTENANCE
import de.quervia.app.data.MAX_RECENTS
import de.quervia.app.data.MapPoint
import de.quervia.app.data.MemoryDestinationStore
import de.quervia.app.data.Place
import de.quervia.app.data.PlanningException
import de.quervia.app.data.PlanningService
import de.quervia.app.data.Recovery
import de.quervia.app.data.SavedDestinations
import de.quervia.app.data.SharedRoute
import de.quervia.app.data.label
import de.quervia.app.data.preciseSource
import de.quervia.app.guidance.NavigationSession
import de.quervia.app.guidance.RouteStep
import de.quervia.app.guidance.Turn
import de.quervia.app.transit.TimetableNotice
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.TravelMode
import de.quervia.app.transit.clock
import de.quervia.app.transit.label
import de.quervia.app.transit.timetableNotice
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
internal class PlannerViewModelTest : PlannerTestBase() {
    @Test fun `two map points produce the selected route and replacing start clears the previous route`() = runTest(dispatcher) {
        val requests = mutableListOf<Pair<MapPoint, MapPoint>>()
        val service = object : PlanningService {
            override val mapStyle = ""
            override suspend fun search(query: String) = emptyList<Place>()
            override suspend fun bicycleRoute(start: MapPoint, destination: MapPoint): BicycleRoute {
                requests += start to destination
                return route
            }
        }
        val model = PlannerViewModel(service)
        model.select(PointSelection.START)
        model.place(start)
        assertEquals(PointSelection.DESTINATION, model.state.value.selection)
        assertTrue(requests.isEmpty())
        model.place(end)
        assertTrue(model.state.value.loading)
        advanceUntilIdle()
        assertEquals(listOf(start to end), requests)
        assertEquals(route, model.state.value.route)
        model.select(PointSelection.START)
        model.place(MapPoint(50.94, 6.95))
        assertNull(model.state.value.route)
        advanceUntilIdle()
        assertEquals(MapPoint(50.94, 6.95), requests.last().first)
    }

    @Test fun `the car is asked beside the bicycle, each field keeps its own answer and a switch asks nothing again`() = runTest(
        dispatcher
    ) {
        val cars = mutableListOf<Pair<MapPoint, MapPoint>>()
        val drive = BicycleRoute(listOf(start, end), 2500.0, 240.0, listOf(RouteStep(Turn.KEEP_RIGHT, null, end, 0.0, towards = "Bonn")))
        val service = object : FakeService() {
            override suspend fun carRoute(start: MapPoint, destination: MapPoint): BicycleRoute {
                cars += start to destination
                delay(5_000)
                return drive
            }
        }
        val model = PlannerViewModel(service)
        model.selectMode(TravelMode.CAR)
        model.place(end)
        model.place(start)
        runCurrent()
        // Both fields load at once; the bicycle answers first, the car takes five seconds.
        assertTrue(model.state.value.car.loading)
        advanceTimeBy(1_000)
        assertEquals(1000.0, model.state.value.bicycle.route!!.meters, 0.0)
        assertEquals(300.0, model.state.value.seconds(TravelMode.BICYCLE)!!, 0.0)
        assertTrue(model.state.value.loading)
        assertNull(model.state.value.seconds(TravelMode.CAR))
        advanceUntilIdle()
        assertEquals(listOf(start to end), cars)
        assertEquals(1, service.routes.size)
        assertEquals(drive, model.state.value.route)
        assertEquals(240.0, model.state.value.seconds(TravelMode.CAR)!!, 0.0)
        assertEquals(listOf(MapLeg(drive.points, street = false, look = RouteLook.CAR)), model.state.value.mapLegs)
        // A new car answer on its way never touches the bicycle route, and a switch shows the answer at hand.
        model.retry()
        advanceTimeBy(1_000)
        model.selectMode(TravelMode.BICYCLE)
        advanceUntilIdle()
        assertEquals(TravelMode.BICYCLE, model.state.value.mode)
        assertEquals(1000.0, model.state.value.route!!.meters, 0.0)
        assertEquals(drive, model.state.value.car.route)
        assertEquals(2, cars.size)
        assertEquals(1, service.routes.size)
    }

    @Test fun `a car navigation replans by car`() = runTest(dispatcher) {
        val west = MapPoint(50.9300, 6.9300)
        val north = MapPoint(50.9345, 6.9300)
        val drive = BicycleRoute(listOf(west, north), 500.0, 40.0, listOf(RouteStep(Turn.DEPART, null, west, 500.0)))
        val replanned = mutableListOf<MapPoint>()
        val service = object : FakeService() {
            override suspend fun carRoute(start: MapPoint, destination: MapPoint): BicycleRoute {
                if (start != west) replanned += start
                return drive
            }
        }
        var time = 0L
        val navigation = NavigationSession(CoroutineScope(dispatcher), clock = { time })
        val fixes = kotlinx.coroutines.flow.MutableSharedFlow<LocationOutcome>()
        val source = preciseSource(fixes)
        val model = PlannerViewModel(service, navigation = navigation, location = source)
        model.selectMode(TravelMode.CAR)
        model.select(PointSelection.START)
        model.place(west)
        model.place(north)
        advanceUntilIdle()
        val bicycles = service.routes.size
        assertEquals(emptySet<Grant>(), model.request(LocationAction.Guide()))
        advanceUntilIdle()
        val away = MapPoint(50.9320, 6.9330)
        repeat(3) {
            fixes.emit(LocationOutcome.Fix(away, 5f, false))
            time += 5_000
            advanceUntilIdle()
        }
        assertEquals(listOf(away), replanned)
        assertEquals(bicycles, service.routes.size)
        model.stopNavigation()
    }

    @Test fun `failure keeps both points and a retry succeeds`() = runTest(dispatcher) {
        var failed = true
        val model = PlannerViewModel(object : PlanningService {
            override val mapStyle = ""
            override suspend fun search(query: String) = emptyList<Place>()
            override suspend fun bicycleRoute(start: MapPoint, destination: MapPoint): BicycleRoute {
                if (failed) throw PlanningException("Dienst nicht erreichbar")
                return route
            }
        })
        model.place(end)
        model.place(start)
        advanceUntilIdle()
        assertEquals(end, model.state.value.destination?.point)
        assertEquals("Dienst nicht erreichbar", model.state.value.error?.message)
        failed = false
        model.plan()
        advanceUntilIdle()
        assertEquals(route, model.state.value.route)
        assertNull(model.state.value.error)
    }

    @Test fun `late answer from older points cannot overwrite newer selection`() = runTest(dispatcher) {
        var count = 0
        val model = PlannerViewModel(object : PlanningService {
            override val mapStyle = ""
            override suspend fun search(query: String) = emptyList<Place>()
            override suspend fun bicycleRoute(start: MapPoint, destination: MapPoint): BicycleRoute {
                val request = ++count
                withContext(NonCancellable) { delay(if (request == 1) 1000 else 1) }
                return route.copy(meters = request.toDouble())
            }
        })
        model.place(end)
        model.place(start)
        runCurrent()
        model.place(MapPoint(50.93, 6.97))
        advanceUntilIdle()
        assertEquals(2.0, model.state.value.route!!.meters, 0.0)
    }

    @Test fun `only chosen destinations become recents, newest first, without duplicates and capped`() = runTest(dispatcher) {
        val store = MemoryDestinationStore()
        val model = PlannerViewModel(FakeService(), stores = PlannerStores(destinations = store))
        model.select(PointSelection.START)
        model.place(start)
        assertTrue(model.state.value.saved.recents.isEmpty())
        model.search(PointSelection.DESTINATION, "Bonn Hauptbahnhof")
        advanceUntilIdle()
        assertTrue(model.state.value.saved.recents.isEmpty())
        model.choose(platform)
        advanceUntilIdle()
        model.place(end)
        advanceUntilIdle()
        model.search(PointSelection.DESTINATION, "Bonn Hauptbahnhof")
        advanceUntilIdle()
        model.choose(platform)
        advanceUntilIdle()
        assertEquals(
            listOf(Endpoint(platform.point, platform.name, detail = "Bahnsteig · Zentrum, Bonn"), Endpoint(end)),
            model.state.value.saved.recents
        )
        assertEquals(model.state.value.saved, store.load())
        repeat(MAX_RECENTS + 3) { model.place(MapPoint(50.0 + it / 100.0, 7.0)) }
        assertEquals(MAX_RECENTS, model.state.value.saved.recents.size)
        assertEquals(MapPoint(50.12, 7.0), model.state.value.saved.recents.first().point)
    }

    /** From the search for the start, a saved destination becomes the start, without touching the destination. */
    @Test fun `a saved destination chosen for the start becomes the start`() = runTest(dispatcher) {
        val home = Endpoint(MapPoint(50.93, 6.94), "Zuhause", detail = "Adresse · Lindenthal, Köln")
        val service = FakeService()
        val model =
            PlannerViewModel(
                service,
                stores = PlannerStores(destinations = MemoryDestinationStore(SavedDestinations(favorites = listOf(home))))
            )
        model.place(end)
        model.chooseSaved(home, PointSelection.START)
        advanceUntilIdle()
        assertEquals(home, model.state.value.start)
        assertEquals(Endpoint(end), model.state.value.destination)
        assertEquals(listOf(home.point to end), service.routes)
    }

    @Test fun `a favourite is saved explicitly, planned like a hit after a restart and removable`() = runTest(dispatcher) {
        val store = MemoryDestinationStore()
        val first = PlannerViewModel(FakeService(), stores = PlannerStores(destinations = store))
        first.select(PointSelection.START)
        first.place(start)
        first.search(PointSelection.DESTINATION, "Bonn Hauptbahnhof")
        advanceUntilIdle()
        first.choose(station)
        advanceUntilIdle()
        assertTrue(first.state.value.saved.favorites.isEmpty())
        first.toggleFavorite()
        assertEquals(listOf(Endpoint(station.point, station.name, detail = "Bahnhof · Zentrum, Bonn")), store.load().favorites)

        val service = FakeService()
        val restarted = PlannerViewModel(service, stores = PlannerStores(destinations = store))
        assertEquals(store.load(), restarted.state.value.saved)
        restarted.select(PointSelection.START)
        restarted.place(start)
        restarted.chooseSaved(restarted.state.value.saved.favorites.single())
        advanceUntilIdle()
        assertEquals(listOf(start to station.point), service.routes)
        assertEquals("Bonn Hauptbahnhof", restarted.state.value.destination?.label)
        assertTrue(restarted.state.value.saved.isFavorite(restarted.state.value.destination!!))

        restarted.toggleFavorite()
        assertTrue(store.load().favorites.isEmpty())
        restarted.toggleFavorite()
        restarted.removeFavorite(Endpoint(station.point, station.name))
        restarted.clearRecents()
        assertEquals(SavedDestinations(), store.load())
        assertEquals(SavedDestinations(), PlannerViewModel(FakeService(), stores = PlannerStores(destinations = store)).state.value.saved)
    }

    @Test fun `a removed favourite comes back in its place on undo, and the undo goes with the search`() {
        val favorites = listOf(
            Endpoint(MapPoint(50.94, 6.95), "Köln Hbf"),
            Endpoint(station.point, station.name),
            Endpoint(MapPoint(50.73, 7.10), "Bonn Beuel")
        )
        val store = MemoryDestinationStore(SavedDestinations(favorites))
        val model = PlannerViewModel(FakeService(), stores = PlannerStores(destinations = store))
        model.openSearch(PointSelection.DESTINATION)

        model.removeFavorite(favorites[1])
        assertEquals(listOf(favorites[0], favorites[2]), store.load().favorites)
        assertEquals(RemovedFavorite(favorites[1], 1), model.state.value.removedFavorite)
        model.undoRemoveFavorite()
        assertEquals(favorites, store.load().favorites)
        assertEquals(favorites, model.state.value.saved.favorites)
        assertNull(model.state.value.removedFavorite)

        // Clearing the recents in the same open search leaves the undo, and it still puts the favourite back.
        model.removeFavorite(favorites[2])
        model.clearRecents()
        assertEquals(RemovedFavorite(favorites[2], 2), model.state.value.removedFavorite)
        model.undoRemoveFavorite()
        assertEquals(favorites, store.load().favorites)
        assertTrue(store.load().recents.isEmpty())

        model.removeFavorite(favorites[0])
        model.closeSearch()
        assertNull(model.state.value.removedFavorite)
        model.undoRemoveFavorite()
        assertEquals(listOf(favorites[1], favorites[2]), store.load().favorites)
        model.openSearch(PointSelection.DESTINATION)
        assertNull(model.state.value.removedFavorite)
    }

    @Test fun `the timetable stand is shown as loaded and an expired or future one is said plainly`() {
        val status = DataStatus(false, "r1", java.time.LocalDate.of(2026, 9, 2), java.time.LocalDate.of(2026, 12, 12), "V1", null)
        assertEquals(
            TimetableNotice("Geladener Sollfahrplan: Mi 02.09.2026 bis Sa 12.12.2026", false),
            timetableNotice(status, java.time.LocalDate.of(2026, 12, 12))
        )
        assertEquals(
            TimetableNotice(
                "Der geladene Sollfahrplan ist am Sa 12.12.2026 abgelaufen. ÖPNV-Verbindungen gibt es erst nach dem nächsten Datenwechsel.",
                true
            ),
            timetableNotice(status, java.time.LocalDate.of(2026, 12, 13))
        )
        assertEquals(
            TimetableNotice("Der geladene Sollfahrplan gilt erst ab Mi 02.09.2026.", true),
            timetableNotice(status, java.time.LocalDate.of(2026, 9, 1))
        )
        assertNull(timetableNotice(status.copy(lastDay = null), java.time.LocalDate.of(2026, 11, 1)))
        assertNull(timetableNotice(null, java.time.LocalDate.of(2026, 11, 1)))
    }

    @Test fun `data stand is loaded at start and again after maintenance, keeping the inputs`() = runTest(dispatcher) {
        var stand = DataStatus(true, "old", null, null, null, null)
        var maintenance = true
        val statuses = mutableListOf<String?>()
        val model = PlannerViewModel(object : FakeService() {
            override suspend fun dataStatus() = stand.also { statuses += it.releaseId }
            override suspend fun bicycleRoute(start: MapPoint, destination: MapPoint): BicycleRoute {
                if (maintenance) throw PlanningException(MAINTENANCE, Recovery.RETRY)
                return route
            }
        })
        advanceUntilIdle()
        assertEquals("old", model.state.value.dataStatus?.releaseId)
        stand = DataStatus(false, "new", null, null, null, null)
        model.place(end)
        model.place(start)
        advanceUntilIdle()
        assertEquals(Recovery.RETRY, model.state.value.error?.recovery)
        assertEquals(listOf<String?>("old", "new"), statuses)
        assertEquals("new", model.state.value.dataStatus?.releaseId)
        maintenance = false
        model.plan()
        advanceUntilIdle()
        assertEquals(route, model.state.value.route)
        assertEquals(Endpoint(start) to Endpoint(end), model.state.value.start to model.state.value.destination)
    }

    @Test fun `navigation follows fixes until arrival and stops listening there`() = runTest(dispatcher) {
        val north = MapPoint(50.9345, 6.9300)
        val guided = BicycleRoute(
            listOf(MapPoint(50.9300, 6.9300), north),
            500.0,
            120.0,
            listOf(RouteStep(Turn.DEPART, "Gottesweg", MapPoint(50.9300, 6.9300), 500.0))
        )
        val service = object : FakeService() {
            override suspend fun bicycleRoute(start: MapPoint, destination: MapPoint) = guided
        }
        val fixes = kotlinx.coroutines.flow.MutableSharedFlow<LocationOutcome>()
        var listening = 0
        val source = preciseSource(fixes.onSubscription { listening++ }.onCompletion { listening-- })
        val model = PlannerViewModel(service, location = source)
        model.select(PointSelection.START)
        model.place(guided.points.first())
        model.place(north)
        advanceUntilIdle()
        model.request(LocationAction.Guide())
        advanceUntilIdle()
        assertNull(model.state.value.navigation!!.progress)
        assertEquals(1, listening)
        fixes.emit(LocationOutcome.Fix(MapPoint(50.9310, 6.9300), 10f, approximate = true))
        advanceUntilIdle()
        val progress = model.state.value.navigation!!.progress!!
        assertEquals(Turn.ARRIVE, progress.next.turn)
        assertEquals(389.0, progress.remainingMeters, 5.0)
        assertTrue(model.state.value.navigation!!.notice!!.contains("ungefährer Standort"))
        fixes.emit(LocationOutcome.Disabled)
        advanceUntilIdle()
        assertTrue(model.state.value.navigation!!.notice!!.contains("ausgeschaltet"))
        assertEquals(progress, model.state.value.navigation!!.progress)
        fixes.emit(LocationOutcome.Fix(MapPoint(50.9344, 6.9300), 5f, approximate = false))
        advanceUntilIdle()
        assertTrue(model.state.value.navigation!!.progress!!.arrived)
        assertEquals(0, listening)
        model.stopNavigation()
        assertNull(model.state.value.navigation)
        assertEquals(guided, model.state.value.route)
    }

    @Test fun `the destination comes first and closing the route returns to the bare search`() = runTest(dispatcher) {
        val service = FakeService()
        val model = PlannerViewModel(service)
        assertTrue(model.state.value.idle)
        model.place(end)
        assertFalse(model.state.value.idle)
        assertEquals(Endpoint(end), model.state.value.destination)
        assertEquals(PointSelection.START, model.state.value.selection)
        model.place(start)
        advanceUntilIdle()
        assertEquals(start to end, service.routes.single())
        model.reset()
        assertTrue(model.state.value.idle)
        assertNull(model.state.value.route)
        assertEquals(PointSelection.DESTINATION, model.state.value.selection)
        assertEquals(listOf(Endpoint(end)), model.state.value.saved.recents)
    }

    @Test fun `a route from a link replaces what was shown and is planned like a choice here`() = runTest(dispatcher) {
        val hauptbahnhof = Endpoint(station.point, station.name, station = true)
        val asked = mutableListOf<Pair<Endpoint, Endpoint>>()
        val service = object : FakeService() {
            override suspend fun transitConnections(
                start: Endpoint,
                destination: Endpoint,
                time: java.time.ZonedDateTime,
                arriveBy: Boolean,
                regionalOnly: Boolean
            ): List<TransitConnection> {
                asked += start to destination
                return listOf(direct)
            }
        }
        val store = MemoryDestinationStore()
        val model = PlannerViewModel(service, stores = PlannerStores(destinations = store)) { morning }
        model.place(end)
        model.place(start)
        advanceUntilIdle()
        assertEquals(1, service.routes.size)
        asked.clear()

        model.openShared(SharedRoute(hauptbahnhof, Endpoint(end, "Dom"), TravelMode.TRANSIT))
        advanceUntilIdle()
        assertEquals(TravelMode.TRANSIT, model.state.value.mode)
        assertEquals(listOf(hauptbahnhof to Endpoint(end, "Dom")), asked)
        assertEquals(listOf(direct), model.state.value.connections)
        assertEquals(Endpoint(end, "Dom"), store.load().recents.first())

        // Without a start nothing is planned yet; the screen asks for the start (or takes the own position once allowed).
        val routes = service.routes.size
        model.openShared(SharedRoute(null, Endpoint(start), TravelMode.BICYCLE))
        advanceUntilIdle()
        assertNull(model.state.value.start)
        assertEquals(Endpoint(start), model.state.value.destination)
        assertEquals(TravelMode.BICYCLE, model.state.value.mode)
        assertEquals(PointSelection.START, model.state.value.selection)
        assertNull(model.state.value.connections)
        assertEquals(routes, service.routes.size)
    }
}
