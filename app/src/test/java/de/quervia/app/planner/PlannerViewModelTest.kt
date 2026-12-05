package de.quervia.app.planner

import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.DataStatus
import de.quervia.app.data.LocationAccess
import de.quervia.app.data.LocationOutcome
import de.quervia.app.data.LocationSource
import de.quervia.app.data.MAINTENANCE
import de.quervia.app.data.MAX_RECENTS
import de.quervia.app.data.MapPoint
import de.quervia.app.data.MemoryDestinationStore
import de.quervia.app.data.MemoryTransitPreferences
import de.quervia.app.data.NO_CAR_SERVICE
import de.quervia.app.data.NO_CONNECTION
import de.quervia.app.data.NO_REGIONAL_CONNECTION
import de.quervia.app.data.NO_RENTAL
import de.quervia.app.data.Place
import de.quervia.app.data.PlaceDetails
import de.quervia.app.data.PlanningException
import de.quervia.app.data.PlanningProblem
import de.quervia.app.data.PlanningService
import de.quervia.app.data.Recovery
import de.quervia.app.data.SavedDestinations
import de.quervia.app.data.SharedRoute
import de.quervia.app.data.cyclingFaster
import de.quervia.app.data.endpointHint
import de.quervia.app.data.isOwnPosition
import de.quervia.app.data.label
import de.quervia.app.data.locationAccess
import de.quervia.app.data.validateEndpoint
import de.quervia.app.guidance.NavigationSession
import de.quervia.app.guidance.RouteStep
import de.quervia.app.guidance.Turn
import de.quervia.app.guidance.switchDuration
import de.quervia.app.place.placeKind
import de.quervia.app.place.placeLike
import de.quervia.app.transit.BandPiece
import de.quervia.app.transit.PageDirection
import de.quervia.app.transit.PlanningZone
import de.quervia.app.transit.Punctuality
import de.quervia.app.transit.Rental
import de.quervia.app.transit.TimeKind
import de.quervia.app.transit.TimetableNotice
import de.quervia.app.transit.Transfer
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.TransitLeg
import de.quervia.app.transit.TransitStop
import de.quervia.app.transit.TransitTime
import de.quervia.app.transit.TravelMode
import de.quervia.app.transit.atMostThreeRunning
import de.quervia.app.transit.bandPieces
import de.quervia.app.transit.bandWidths
import de.quervia.app.transit.clock
import de.quervia.app.transit.dayLabel
import de.quervia.app.transit.delayLabel
import de.quervia.app.transit.description
import de.quervia.app.transit.endangeredConnection
import de.quervia.app.transit.fasterBikeAndRide
import de.quervia.app.transit.kind
import de.quervia.app.transit.label
import de.quervia.app.transit.lineColors
import de.quervia.app.transit.liveSummary
import de.quervia.app.transit.minutes
import de.quervia.app.transit.modeLabel
import de.quervia.app.transit.punctuality
import de.quervia.app.transit.quickestBikeAndRide
import de.quervia.app.transit.quickestRental
import de.quervia.app.transit.requestLocalTime
import de.quervia.app.transit.tight
import de.quervia.app.transit.timetableNotice
import de.quervia.app.transit.transferAfter
import de.quervia.app.transit.wayNote
import java.time.Instant
import java.time.LocalDateTime
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.test.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlannerViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val start = MapPoint(50.943, 6.958)
    private val end = MapPoint(50.937, 6.974)
    private val route = BicycleRoute(listOf(start, end), 2000.0, 600.0)
    private val station = Place("Bonn Hauptbahnhof", "Zentrum, Bonn", "Bahnhof", MapPoint(50.7319, 7.0973))
    private val platform = Place("Gleis 1", "Zentrum, Bonn", "Bahnsteig", MapPoint(50.7317, 7.0969))
    private val building = Place("Bahnhofsgebäude", "Zentrum, Bonn", "Gebäude", MapPoint(50.7321, 7.0975))
    private val amHofNorth = Place("Am Hof 1", "Altstadt-Nord, Köln", "Adresse", MapPoint(50.9394, 6.9583))
    private val amHofPorz = Place("Am Hof 1", "Porz, Köln", "Adresse", MapPoint(50.8790, 7.0560))

    private open inner class FakeService : PlanningService {
        override val mapStyle = ""
        val searches = mutableListOf<String>()
        val routes = mutableListOf<Pair<MapPoint, MapPoint>>()
        override suspend fun search(query: String): List<Place> {
            searches += query
            return if (query.startsWith("Am Hof")) listOf(amHofNorth, amHofPorz) else listOf(station, platform, building)
        }
        override suspend fun bicycleRoute(start: MapPoint, destination: MapPoint): BicycleRoute {
            routes += start to destination
            return BicycleRoute(listOf(start, destination), 1000.0, 300.0)
        }
    }

    @Before fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After fun tearDown() {
        Dispatchers.resetMain()
    }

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
        assertEquals(listOf(MapLeg(drive.points, street = false)), model.state.value.mapLegs)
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
        val source = object : LocationSource {
            override fun access() = LocationAccess.PRECISE
            override suspend fun currentFix() = LocationOutcome.NoFix
            override fun fixes() = fixes
        }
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

    @Test fun `ambiguous hits stay a choice and only the chosen destination is planned`() = runTest(dispatcher) {
        val service = FakeService()
        val model = PlannerViewModel(service)
        model.select(PointSelection.START)
        model.place(start)
        model.search(PointSelection.DESTINATION, "  Bonn Hauptbahnhof ")
        assertTrue(model.state.value.search!!.loading)
        advanceUntilIdle()
        assertEquals(listOf("Bonn Hauptbahnhof"), service.searches)
        assertEquals(listOf(station, platform, building), model.state.value.search!!.places)
        assertNull(model.state.value.destination)
        assertTrue(service.routes.isEmpty())
        model.choose(platform)
        assertNull(model.state.value.search)
        assertEquals(Endpoint(platform.point, "Gleis 1", detail = "Bahnsteig · Zentrum, Bonn"), model.state.value.destination)
        advanceUntilIdle()
        assertEquals(listOf(start to platform.point), service.routes)
        assertNotNull(model.state.value.route)
    }

    @Test fun `a destination hit is planned at once and its place view opens from the planning and returns to it`() = runTest(dispatcher) {
        val service = FakeService()
        val model = PlannerViewModel(service)
        model.select(PointSelection.START)
        model.place(start)
        advanceUntilIdle()
        model.search(PointSelection.DESTINATION, "Bonn Hbf")
        advanceUntilIdle()
        model.choose(platform)
        assertNull(model.state.value.placeView)
        assertNull(model.state.value.search)
        assertEquals(Endpoint(platform.point, "Gleis 1", detail = "Bahnsteig · Zentrum, Bonn"), model.state.value.destination)
        advanceUntilIdle()
        assertEquals(listOf(start to platform.point), service.routes)
        // "Ort ansehen" shows the hit as it was chosen, without asking again; back and the button return to the planning.
        model.showDestinationPlace()
        assertEquals(PlaceView(platform, PointSelection.DESTINATION, tapped = true, planned = true), model.state.value.placeView)
        model.closePlace()
        assertNull(model.state.value.placeView)
        model.showDestinationPlace()
        model.usePlace()
        advanceUntilIdle()
        assertNull(model.state.value.placeView)
        assertEquals(platform.point, model.state.value.destination!!.point)
        assertEquals(listOf(start to platform.point), service.routes)
        // A new search closes nothing it should not; a tap on the bare map replaces the destination.
        model.search(PointSelection.DESTINATION, "Am Hof")
        advanceUntilIdle()
        assertNull(model.state.value.placeView)
        model.place(end)
        advanceUntilIdle()
        assertNull(model.state.value.placeView)
        assertEquals(Endpoint(end), model.state.value.destination)
        // A point on the map has no place view.
        model.showDestinationPlace()
        assertNull(model.state.value.placeView)
    }

    @Test fun `the place view of a saved destination starts with what was saved and asks the search for the rest`() = runTest(dispatcher) {
        val bakery =
            Place(
                "Bäckerei",
                "Ehrenfeld, Köln",
                "Bäckerei",
                end,
                details = PlaceDetails(openingHours = "Mo-Sa 06:00-18:00", phone = "+49 221 1")
            )
        val asked = mutableListOf<String>()
        val model = PlannerViewModel(object : FakeService() {
            override suspend fun place(name: String, point: MapPoint): Place? {
                asked += name
                delay(10)
                return bakery
            }
        })
        val saved = Endpoint(end, "Bäckerei", hours = "Mo-Sa 06:00-18:00", detail = "Bäckerei · Ehrenfeld, Köln")
        model.select(PointSelection.START)
        model.place(start)
        model.chooseSaved(saved)
        advanceUntilIdle()
        model.showDestinationPlace()
        assertEquals(
            PlaceView(
                Place("Bäckerei", null, "Bäckerei · Ehrenfeld, Köln", end, details = PlaceDetails(openingHours = "Mo-Sa 06:00-18:00")),
                PointSelection.DESTINATION,
                loading = true,
                tapped = true,
                planned = true
            ),
            model.state.value.placeView
        )
        advanceUntilIdle()
        assertEquals(PlaceView(bakery, PointSelection.DESTINATION, tapped = true, planned = true), model.state.value.placeView)
        assertEquals(listOf("Bäckerei"), asked)
        // Found once, it is not asked again.
        model.closePlace()
        model.showDestinationPlace()
        advanceUntilIdle()
        assertEquals(listOf("Bäckerei"), asked)
        assertEquals(bakery, model.state.value.placeView!!.place)
    }

    @Test fun `only a destination with something to see is a place`() {
        assertTrue(Endpoint(end, "Bäckerei", detail = "Bäckerei · Köln").placeLike)
        assertTrue(Endpoint(end, "Kiosk", hours = "24/7").placeLike)
        assertTrue(Endpoint(end, "Bonn Hbf", station = true, detail = "Bahnhof · Bonn").placeLike)
        assertFalse(Endpoint(end, "Am Hof 1", detail = "Adresse · Porz, Köln").placeLike)
        assertFalse(Endpoint(end, "Ringstraße", detail = "Straße · Köln").placeLike)
        assertFalse(Endpoint(end, "Köln", detail = "Stadt").placeLike)
        assertFalse(Endpoint(end).placeLike)
        assertFalse(Endpoint(end, "Mein Standort").placeLike)
        assertFalse(Endpoint(end, "Neumarkt").placeLike)
    }

    @Test fun `opening hours of a chosen place go with the destination into the recents`() = runTest(dispatcher) {
        val bakery =
            Place(
                "Bäckerei",
                "Ehrenfeld, Köln",
                "Bäckerei",
                end,
                details = PlaceDetails(openingHours = "Mo-Sa 06:00-18:00", phone = "+49 221 1")
            )
        val store = MemoryDestinationStore()
        val model = PlannerViewModel(
            object : FakeService() {
                override suspend fun search(query: String) = listOf(bakery)
            },
            destinations = store
        )
        model.search(PointSelection.DESTINATION, "Bäckerei")
        advanceUntilIdle()
        model.choose(bakery)
        advanceUntilIdle()
        assertEquals(
            Endpoint(end, "Bäckerei", hours = "Mo-Sa 06:00-18:00", detail = "Bäckerei · Ehrenfeld, Köln"),
            model.state.value.destination
        )
        assertEquals(
            listOf(Endpoint(end, "Bäckerei", hours = "Mo-Sa 06:00-18:00", detail = "Bäckerei · Ehrenfeld, Köln")),
            store.load().recents
        )
    }

    @Test fun `back from a place tapped on the map returns to the hits shown or closed before, but not to a search cleared or used`() =
        runTest(dispatcher) {
            val dom = Place("Kölner Dom", "Altstadt-Nord, Köln", "Kirche", MapPoint(50.9413, 6.9583))
            val model = PlannerViewModel(object : FakeService() {
                override suspend fun search(query: String) = listOf(dom)
                override suspend fun place(name: String, point: MapPoint): Place? = null
            })
            // Hits closed by back, then a tap on the map: back from the place shows the hits again.
            model.search(PointSelection.DESTINATION, "Dom")
            advanceUntilIdle()
            val hits = model.state.value.search!!
            model.dismissSearch()
            assertNull(model.state.value.search)
            model.showMapPlace("Kölner Dom", dom.point)
            advanceUntilIdle()
            assertNull(model.state.value.search)
            model.closePlace()
            assertNull(model.state.value.placeView)
            assertEquals(hits, model.state.value.search)
            // Closed by back, then closed once more while only the saved destinations show (field still "Dom"): the hits stay.
            model.dismissSearch()
            model.select(PointSelection.DESTINATION)
            model.dismissSearch()
            model.showMapPlace("Kölner Dom", dom.point)
            advanceUntilIdle()
            model.closePlace()
            assertEquals(hits, model.state.value.search)
            // Hits still shown when the map is tapped: the same.
            model.showMapPlace("Kölner Dom", dom.point)
            advanceUntilIdle()
            model.closePlace()
            assertEquals(hits, model.state.value.search)
            // The field emptied below two letters: nothing to return to.
            model.suggest(PointSelection.DESTINATION, "D")
            assertNull(model.state.value.search)
            model.showMapPlace("Kölner Dom", dom.point)
            advanceUntilIdle()
            model.closePlace()
            assertNull(model.state.value.search)
            // A hit chosen: the search is used, back from a later place leads to the map.
            model.search(PointSelection.DESTINATION, "Dom")
            advanceUntilIdle()
            model.choose(dom)
            advanceUntilIdle()
            model.showMapPlace("Kölner Dom", dom.point)
            advanceUntilIdle()
            model.closePlace()
            assertNull(model.state.value.search)
        }

    // What is open and what back does, formerly five BackHandlers in the screen and only testable on a device.

    @Test fun `back closes hits, saved destinations, place and route in turn and leaves the app only from the start screen`() =
        runTest(dispatcher) {
            val dom = Place("Kölner Dom", "Altstadt-Nord, Köln", "Kirche", MapPoint(50.9413, 6.9583))
            val service = object : FakeService() {
                override suspend fun search(query: String) = listOf(dom)
                override suspend fun place(name: String, point: MapPoint): Place? = null
            }
            val model =
                PlannerViewModel(
                    service,
                    MemoryDestinationStore(SavedDestinations(favorites = listOf(Endpoint(end, "Bonn Hbf", station = true))))
                )
            fun view() = model.state.value.view
            assertEquals(PlannerView.START, view())
            assertEquals(PlannerBar.SEARCH, model.state.value.bar)
            assertTrue(model.state.value.savedRowShown)
            assertFalse(model.state.value.modeSwitchShown)
            assertNull(model.state.value.back)
            assertFalse("back leaves the app from the bare start screen", model.back())

            // Typed, the suggestions are open: back closes them, never the app.
            model.openSearch(PointSelection.DESTINATION)
            model.suggest(PointSelection.DESTINATION, "Dom")
            advanceUntilIdle()
            assertEquals(PlannerView.SEARCH, view())
            assertEquals(PlannerBar.SEARCH, model.state.value.bar)
            assertFalse(model.state.value.savedRowShown)
            assertTrue(model.back())
            assertEquals(PlannerView.START, view())
            assertNull(model.state.value.search)

            // The field opens the search with the saved destinations; back returns to the map.
            model.openSearch(PointSelection.DESTINATION)
            assertEquals(PlannerView.SEARCH, view())
            assertNull(model.state.value.search)
            assertTrue(model.back())
            assertEquals(PlannerView.START, view())

            // A place tapped on the map after the hits were closed: back returns to the hits, back once more to the map.
            model.showMapPlace("Kölner Dom", dom.point)
            advanceUntilIdle()
            assertEquals(PlannerView.PLACE, view())
            assertFalse(model.state.value.modeSwitchShown)
            assertEquals(PlannerBack.CLOSE_PLACE, model.state.value.back)
            assertTrue(model.back())
            assertEquals(PlannerView.SEARCH, view())
            assertEquals(listOf(dom), model.state.value.search!!.places)
            assertTrue(model.back())
            assertEquals(PlannerView.START, view())

            // With a destination, back from the hits for the start keeps it and asks nothing; the next back closes the planning.
            model.search(PointSelection.DESTINATION, "Dom")
            advanceUntilIdle()
            model.choose(dom)
            assertEquals(PlannerView.CHOOSING, view())
            assertEquals(PlannerBar.FIELDS, model.state.value.bar)
            assertTrue(model.state.value.chipsShown)
            assertTrue(model.state.value.modeSwitchShown)
            model.openSearch(PointSelection.START)
            model.search(PointSelection.START, "Dom")
            advanceUntilIdle()
            assertEquals(PlannerView.SEARCH, view())
            assertEquals(PlannerBar.FIELDS, model.state.value.bar)
            assertFalse(model.state.value.chipsShown)
            assertFalse("the search covers the switch, also with a destination", model.state.value.modeSwitchShown)
            assertTrue(model.back())
            assertEquals(PlannerView.CHOOSING, view())
            assertEquals(dom.point, model.state.value.destination!!.point)
            assertNull(model.state.value.start)
            assertTrue(service.routes.isEmpty())
            assertEquals(PlannerBack.CLOSE_ROUTE, model.state.value.back)
            assertTrue(model.back())
            assertEquals(PlannerView.START, view())
            assertNull(model.state.value.destination)
            assertFalse(model.back())
        }

    @Test fun `the header opens start and destination as fields, back returns to it and a new start or a swap closes them`() =
        runTest(dispatcher) {
            val service = FakeService()
            val model = PlannerViewModel(service)
            model.select(PointSelection.START)
            model.place(start)
            model.place(end)
            advanceUntilIdle()
            assertEquals(PlannerView.ROUTE, model.state.value.view)
            assertTrue(model.state.value.modeSwitchShown)
            assertEquals(PlannerBar.HEADER, model.state.value.bar)
            assertFalse(model.state.value.chipsShown)
            val asked = service.routes.size

            // The route stays below the fields while they are open.
            model.edit()
            assertEquals(PlannerView.ROUTE, model.state.value.view)
            assertEquals(PlannerBar.FIELDS, model.state.value.bar)
            assertEquals(PlannerBack.STOP_EDITING, model.state.value.back)
            assertTrue(model.back())
            assertEquals(PlannerBar.HEADER, model.state.value.bar)
            assertEquals(Endpoint(start), model.state.value.start)
            assertEquals(Endpoint(end), model.state.value.destination)
            assertNotNull(model.state.value.route)

            // From the fields, back first closes the search, then returns to the header.
            model.edit()
            model.openSearch(PointSelection.START)
            assertEquals(PlannerView.SEARCH, model.state.value.view)
            assertTrue(model.back())
            assertEquals(PlannerView.ROUTE, model.state.value.view)
            assertEquals(PlannerBar.FIELDS, model.state.value.bar)
            assertTrue(model.back())
            assertEquals(PlannerView.ROUTE, model.state.value.view)
            assertEquals(PlannerBar.HEADER, model.state.value.bar)
            assertEquals(asked, service.routes.size)

            // A new start closes the fields: the planning answers at once below the header.
            model.edit()
            model.openSearch(PointSelection.START)
            model.search(PointSelection.START, "Am Hof")
            advanceUntilIdle()
            model.choose(amHofNorth)
            assertEquals(PlannerView.ROUTE, model.state.value.view)
            assertEquals(amHofNorth.point, model.state.value.start!!.point)
            advanceUntilIdle()
            assertEquals(amHofNorth.point to end, service.routes.last())

            model.edit()
            model.swapEndpoints()
            assertEquals(PlannerBar.HEADER, model.state.value.bar)
            assertEquals(end, model.state.value.start!!.point)

            // Without both points there is no header to return to.
            model.reset()
            model.edit()
            assertFalse(model.state.value.editing)
        }

    @Test fun `changing a whole route keeps its answer below the fields and offers the own position only where it is not the start`() =
        runTest(dispatcher) {
            // Bicycle from the own position: the fields open over the route, not over a hint to choose a destination.
            val location = FakeLocation(LocationOutcome.Fix(start, 5f, false), access = LocationAccess.NONE)
            val model = PlannerViewModel(TransitService(listOf(direct, withTransfer)), location = location) { morning }
            model.chooseSaved(Endpoint(end, "Bäckerei", detail = "Bäckerei · Köln"))
            assertTrue(model.state.value.locationChipShown)
            assertEquals(setOf(Grant.LOCATION), model.request(LocationAction.Start))
            location.access = LocationAccess.PRECISE
            model.answered()
            advanceUntilIdle()
            assertTrue(model.state.value.start!!.isOwnPosition)
            assertNotNull(model.state.value.route)
            model.edit()
            assertEquals(PlannerView.ROUTE, model.state.value.view)
            assertEquals(PlannerBar.FIELDS, model.state.value.bar)
            assertNotNull(model.state.value.route)
            assertFalse(model.state.value.locationChipShown)
            assertFalse(model.state.value.savedChipsShown)
            assertFalse(model.state.value.chipsShown)
            // The place of the destination belongs to the header, which the fields replace.
            assertFalse(model.state.value.placeLineShown)

            // Bus and train: the list stays, with the own position offered for a start that is not it.
            model.stopEditing()
            model.selectMode(TravelMode.TRANSIT)
            model.select(PointSelection.START)
            model.place(amHofNorth.point)
            advanceUntilIdle()
            assertEquals(PlannerView.CONNECTIONS, model.state.value.view)
            model.edit()
            assertEquals(PlannerView.CONNECTIONS, model.state.value.view)
            assertEquals(PlannerBar.FIELDS, model.state.value.bar)
            assertTrue(model.state.value.listShown)
            assertTrue(model.state.value.locationChipShown)
            assertTrue(model.state.value.chipsShown)
            assertTrue(model.state.value.modeSwitchShown)

            // A connection tapped below the fields opens the trip; back from it finds the header, not the fields.
            model.toggleConnection(0)
            assertEquals(PlannerView.TRIP, model.state.value.view)
            assertFalse(model.state.value.modeSwitchShown)
            assertTrue(model.back())
            assertEquals(PlannerView.CONNECTIONS, model.state.value.view)
            assertEquals(PlannerBar.HEADER, model.state.value.bar)

            // While a point is missing, the panel still asks for it.
            model.reset()
            model.chooseSaved(Endpoint(end, "Bäckerei"))
            assertEquals(PlannerView.CHOOSING, model.state.value.view)
            assertEquals(PlannerBar.FIELDS, model.state.value.bar)
        }

    @Test fun `a new start or destination closes the open search, also one from the own position`() = runTest(dispatcher) {
        val location = FakeLocation(LocationOutcome.Fix(start, 5f, false), access = LocationAccess.NONE)
        val model = PlannerViewModel(FakeService(), location = location)
        model.openSearch(PointSelection.DESTINATION)
        model.chooseSaved(Endpoint(end, "Bäckerei"))
        assertFalse(model.state.value.searchOpen)
        assertEquals(PlannerView.CHOOSING, model.state.value.view)

        // The own position arrives while the search for the destination is open again: it becomes the start and closes the search.
        model.openSearch(PointSelection.DESTINATION)
        assertEquals(PlannerView.SEARCH, model.state.value.view)
        model.request(LocationAction.Start)
        location.access = LocationAccess.PRECISE
        model.answered()
        advanceUntilIdle()
        assertEquals(start, model.state.value.start!!.point)
        assertEquals(PlannerView.ROUTE, model.state.value.view)

        // "Mein Standort" from the search for the start closes it at once, before the fix is there.
        location.access = LocationAccess.NONE
        model.reset()
        model.chooseSaved(Endpoint(end, "Bäckerei"))
        model.openSearch(PointSelection.START)
        model.closeSearch(keep = false)
        assertEquals(PlannerView.CHOOSING, model.state.value.view)
    }

    @Test fun `bus and train show the list, a tapped connection the trip, and back returns from the trip to the list`() = runTest(
        dispatcher
    ) {
        val model = PlannerViewModel(TransitService(listOf(direct, withTransfer))) { morning }
        model.selectMode(TravelMode.TRANSIT)
        model.select(PointSelection.START)
        model.place(start)
        model.chooseSaved(Endpoint(end, "Bonn Hbf", station = true, detail = "Bahnhof · Bonn"))
        advanceUntilIdle()
        assertEquals(PlannerView.CONNECTIONS, model.state.value.view)
        assertTrue(model.state.value.listShown)
        assertTrue(model.state.value.placeLineShown)
        assertNull(model.state.value.trip)
        model.toggleConnection(1)
        assertEquals(PlannerView.TRIP, model.state.value.view)
        assertEquals(PlannerBar.TRIP, model.state.value.bar)
        assertEquals(withTransfer, model.state.value.trip)
        assertFalse(model.state.value.placeLineShown)
        assertTrue(model.back())
        assertEquals(PlannerView.CONNECTIONS, model.state.value.view)
        // The place view opened from the planning returns to it; back from the list closes the planning.
        model.showDestinationPlace()
        assertEquals(PlannerView.PLACE, model.state.value.view)
        assertEquals(PlannerBar.SEARCH, model.state.value.bar)
        assertFalse(model.state.value.listShown)
        assertTrue(model.back())
        assertEquals(PlannerView.CONNECTIONS, model.state.value.view)
        assertTrue(model.back())
        assertEquals(PlannerView.START, model.state.value.view)
    }

    @Test fun `a place tapped on the map is looked up, a late answer for an earlier tap is dropped and the button uses the selection`() =
        runTest(dispatcher) {
            val cafe =
                Place(
                    "Café Reichard",
                    "Altstadt-Nord, Köln",
                    "Café",
                    MapPoint(50.9381, 6.9593),
                    details = PlaceDetails(openingHours = "24/7")
                )
            val asked = mutableListOf<Pair<String, MapPoint>>()
            val service = object : FakeService() {
                override suspend fun place(name: String, point: MapPoint): Place? {
                    asked += name to point
                    delay(if (name == "Dom") 1_000 else 10)
                    return if (name == "Dom") station else cafe
                }
            }
            val model = PlannerViewModel(service)
            model.showMapPlace("Dom", MapPoint(50.9413, 6.9583))
            assertEquals(
                PlaceView(Place("Dom", null, null, MapPoint(50.9413, 6.9583)), PointSelection.DESTINATION, loading = true, tapped = true),
                model.state.value.placeView
            )
            runCurrent()
            model.showMapPlace("Café Reichard", MapPoint(50.93812, 6.95934))
            advanceUntilIdle()
            assertEquals(listOf("Dom", "Café Reichard"), asked.map { it.first })
            assertEquals(PlaceView(cafe, PointSelection.DESTINATION, tapped = true), model.state.value.placeView)
            // Not found or failed: the view keeps the name from the map.
            val quiet = PlannerViewModel(object : FakeService() {
                override suspend fun place(name: String, point: MapPoint): Place? = throw PlanningException("aus")
            })
            quiet.showMapPlace("Kiosk", end)
            advanceUntilIdle()
            assertEquals(PlaceView(Place("Kiosk", null, null, end), PointSelection.DESTINATION, tapped = true), quiet.state.value.placeView)
            // While the start is being chosen, the place becomes the start.
            model.closePlace()
            model.select(PointSelection.START)
            model.showMapPlace("Café Reichard", MapPoint(50.93812, 6.95934))
            advanceUntilIdle()
            assertEquals(PointSelection.START, model.state.value.placeView!!.target)
            model.usePlace()
            advanceUntilIdle()
            assertEquals(cafe.endpoint(), model.state.value.start)
            assertNull(model.state.value.destination)
            assertNull(model.state.value.placeView)
        }

    @Test fun `a chosen hit replaces only its own endpoint`() = runTest(dispatcher) {
        val service = FakeService()
        val model = PlannerViewModel(service)
        model.search(PointSelection.DESTINATION, "Bonn Hbf")
        advanceUntilIdle()
        model.choose(station)
        assertEquals(PointSelection.START, model.state.value.selection)
        model.search(PointSelection.START, "Am Hof 1")
        advanceUntilIdle()
        model.choose(amHofPorz)
        advanceUntilIdle()
        assertEquals(amHofPorz.point to station.point, service.routes.last())
        model.search(PointSelection.DESTINATION, "Bonn Hbf")
        advanceUntilIdle()
        model.choose(building)
        advanceUntilIdle()
        assertEquals(Endpoint(amHofPorz.point, "Am Hof 1", detail = "Adresse · Porz, Köln"), model.state.value.start)
        assertEquals(amHofPorz.point to building.point, service.routes.last())
    }

    @Test fun `late search answer cannot overwrite a newer search or a map choice`() = runTest(dispatcher) {
        val model = PlannerViewModel(object : FakeService() {
            override suspend fun search(query: String): List<Place> {
                withContext(NonCancellable) { delay(if (query == "Bonn") 1000 else 1) }
                return super.search(query)
            }
        })
        model.search(PointSelection.START, "Bonn")
        runCurrent()
        model.search(PointSelection.START, "Am Hof")
        advanceUntilIdle()
        assertEquals(listOf(amHofNorth, amHofPorz), model.state.value.search!!.places)
        model.search(PointSelection.START, "Bonn")
        runCurrent()
        model.select(PointSelection.START)
        model.place(start)
        advanceUntilIdle()
        assertNull(model.state.value.search)
        assertEquals(Endpoint(start), model.state.value.start)
    }

    @Test fun `search failure keeps the query and a retry shows the hits`() = runTest(dispatcher) {
        var failed = true
        val model = PlannerViewModel(object : FakeService() {
            override suspend fun search(query: String): List<Place> {
                if (failed) throw PlanningException("Suche nicht erreichbar", Recovery.RETRY)
                return super.search(query)
            }
        })
        model.search(PointSelection.DESTINATION, "Bonn Hauptbahnhof")
        advanceUntilIdle()
        assertEquals(
            SearchState(PointSelection.DESTINATION, "Bonn Hauptbahnhof", error = PlanningProblem("Suche nicht erreichbar", Recovery.RETRY)),
            model.state.value.search
        )
        failed = false
        model.retrySearch()
        advanceUntilIdle()
        assertEquals(listOf(station, platform, building), model.state.value.search!!.places)
        model.dismissSearch()
        assertNull(model.state.value.search)
    }

    @Test fun `typing asks once per pause, keeps the last hits meanwhile and prefers places near the start or the map`() = runTest(
        dispatcher
    ) {
        val asked = mutableListOf<Pair<String, MapPoint?>>()
        val model = PlannerViewModel(object : FakeService() {
            override suspend fun search(query: String, near: MapPoint?): List<Place> {
                asked += query to near
                return search(query)
            }
        })
        model.mapMoved(MapPoint(50.73, 7.10))
        model.suggest(PointSelection.DESTINATION, "Bo")
        assertNull(model.state.value.search)
        for (typed in listOf("Bon", "Bonn", "Bonn H")) {
            model.suggest(PointSelection.DESTINATION, typed)
            advanceTimeBy(100)
        }
        assertTrue(asked.isEmpty())
        advanceUntilIdle()
        assertEquals(listOf("Bonn H" to MapPoint(50.73, 7.10)), asked)
        assertEquals(listOf(station, platform, building), model.state.value.search!!.places)

        model.suggest(PointSelection.DESTINATION, "Bonn Hb")
        runCurrent()
        assertEquals(
            SearchState(PointSelection.DESTINATION, "Bonn Hb", loading = true, places = listOf(station, platform, building)),
            model.state.value.search
        )
        model.search(PointSelection.DESTINATION, "Bonn Hb")
        advanceUntilIdle()
        assertEquals(2, asked.size)

        model.suggest(PointSelection.DESTINATION, "Bo")
        assertNull(model.state.value.search)

        model.select(PointSelection.START)
        model.place(start)
        model.suggest(PointSelection.DESTINATION, "Am Hof")
        advanceUntilIdle()
        assertEquals("Am Hof" to start, asked.last())
    }

    @Test fun `the own position is shown, centered on request and only asked for once nothing is known`() = runTest(dispatcher) {
        val here = LocationOutcome.Fix(MapPoint(50.9359, 6.9476), 12f, false)
        val location = FakeLocation(here)
        val model = PlannerViewModel(FakeService(), location = location)
        model.positionChanged(here)
        assertEquals(here, model.state.value.position)
        model.request(LocationAction.Center)
        advanceUntilIdle()
        assertEquals(Recenter(here.point, 1, ring = true), model.state.value.recenter)
        assertEquals(0, location.fixes)
        model.request(LocationAction.Center)
        advanceUntilIdle()
        assertEquals(2, model.state.value.recenter!!.id)

        model.positionChanged(LocationOutcome.Disabled)
        assertNull(model.state.value.position)
        model.request(LocationAction.Center)
        advanceUntilIdle()
        assertEquals(1, location.fixes)
        assertEquals(here, model.state.value.position)
        assertEquals(Recenter(here.point, 3, ring = true), model.state.value.recenter)
        // Once carried out the request is gone, so a recreated map does not jump back; a new one still counts on.
        model.recentered(2)
        assertEquals(Recenter(here.point, 3, ring = true), model.state.value.recenter)
        model.recentered(3)
        assertNull(model.state.value.recenter)
        model.request(LocationAction.Center)
        advanceUntilIdle()
        assertEquals(Recenter(here.point, 4, ring = true), model.state.value.recenter)

        val asked = mutableListOf<MapPoint?>()
        val searching = PlannerViewModel(object : FakeService() {
            override suspend fun search(query: String, near: MapPoint?): List<Place> {
                asked += near
                return emptyList()
            }
        })
        searching.mapMoved(MapPoint(50.73, 7.10))
        searching.positionChanged(here)
        searching.search(PointSelection.DESTINATION, "Neumarkt")
        advanceUntilIdle()
        assertEquals(listOf<MapPoint?>(here.point), asked)
    }

    @Test fun `without a grant or a fix centering says why and draws no position`() = runTest(dispatcher) {
        val location = FakeLocation(LocationOutcome.Disabled)
        val model = PlannerViewModel(FakeService(), location = location)
        model.request(LocationAction.Center)
        advanceUntilIdle()
        assertNull(model.state.value.position)
        assertNull(model.state.value.recenter)
        assertTrue(model.state.value.locationNotice!!.startsWith("Standort ist auf dem Gerät ausgeschaltet"))
        // Without a grant the dialog is asked for; refused, the map says why and nothing is read.
        location.access = LocationAccess.NONE
        assertEquals(setOf(Grant.LOCATION), model.request(LocationAction.Center))
        model.answered()
        advanceUntilIdle()
        assertEquals(1, location.fixes)
        assertTrue(model.state.value.locationNotice!!.startsWith("Standort nicht freigegeben"))
        assertEquals(PointSelection.DESTINATION, model.state.value.selection)
    }

    private class FakeLocation(var outcome: LocationOutcome, val delayMs: Long = 0, var access: LocationAccess = LocationAccess.PRECISE) :
        LocationSource {
        var fixes = 0
        override fun access() = access
        override suspend fun currentFix(): LocationOutcome {
            fixes++
            if (delayMs > 0) withContext(NonCancellable) { delay(delayMs) }
            return outcome
        }
    }

    private class StartLocation(val access: LocationAccess, val last: MapPoint?) : LocationSource {
        val asked = mutableListOf<Long>()
        override fun access() = access
        override suspend fun currentFix(): LocationOutcome = LocationOutcome.NoFix
        override fun lastPosition(maxAgeMs: Long): MapPoint? {
            asked += maxAgeMs
            return last
        }
    }

    private inner class RoughService(val place: MapPoint?, val delayMs: Long = 0) : FakeService() {
        var asked = 0
        override suspend fun roughLocation(): MapPoint? {
            asked++
            delay(delayMs)
            return place
        }
    }

    @Test fun `without a grant the map opens on the city the own service finds for the IP address, once`() = runTest(dispatcher) {
        val bonn = MapPoint(50.73, 7.1)
        val service = RoughService(bonn)
        val location = StartLocation(LocationAccess.NONE, MapPoint(1.0, 1.0))
        val model = PlannerViewModel(service, location = location)
        model.showWhereTheUserIs()
        advanceUntilIdle()
        assertEquals(Recenter(bonn, 1, 11.0, start = true), model.state.value.recenter)
        // DB-IP's data is used, so its source is named (CC BY 4.0).
        assertTrue(model.state.value.roughStart)
        // Without a grant the device is never asked, not even for its last position.
        assertTrue(location.asked.isEmpty())
        model.recentered(1)
        // A rotation calls it again; the first view is only shown once.
        model.showWhereTheUserIs()
        advanceUntilIdle()
        assertEquals(1, service.asked)
        assertNull(model.state.value.recenter)
        // Nothing known: the map stays where it is.
        val unknown = PlannerViewModel(RoughService(null), location = location)
        unknown.showWhereTheUserIs()
        advanceUntilIdle()
        assertNull(unknown.state.value.recenter)
    }

    @Test fun `with a grant the last known position comes at once and the first fix replaces it, the IP address is not asked`() =
        runTest(dispatcher) {
            val last = MapPoint(50.94, 6.96)
            val service = RoughService(MapPoint(50.73, 7.1))
            val location = StartLocation(LocationAccess.PRECISE, last)
            val model = PlannerViewModel(service, location = location)
            model.showWhereTheUserIs()
            advanceUntilIdle()
            assertEquals(Recenter(last, 1, 15.0, start = true, ring = true), model.state.value.recenter)
            assertEquals(listOf(24 * 60 * 60_000L), location.asked)
            assertEquals(0, service.asked)
            assertFalse(model.state.value.roughStart)
            val here = LocationOutcome.Fix(MapPoint(50.9359, 6.9476), 12f, false)
            model.positionChanged(here)
            assertEquals(Recenter(here.point, 2, 15.0, start = true, ring = true), model.state.value.recenter)
            // Only the first fix moves the map; later ones only move the dot.
            model.positionChanged(LocationOutcome.Fix(MapPoint(50.95, 6.95), 12f, false))
            assertEquals(2, model.state.value.recenter!!.id)
            // An approximate grant opens on the part of town, not on streets.
            val approximate = PlannerViewModel(RoughService(null), location = StartLocation(LocationAccess.APPROXIMATE, last))
            approximate.showWhereTheUserIs()
            assertEquals(13.0, approximate.state.value.recenter!!.zoom!!, 0.0)
            // Without a precise position there is no ring of five minutes on foot to fit.
            assertFalse(approximate.state.value.recenter!!.ring)
        }

    @Test fun `with a grant but no position yet the city stands in until the first fix, which a late city answer never overrides`() =
        runTest(dispatcher) {
            val service = RoughService(MapPoint(50.73, 7.1), delayMs = 1_000)
            val model = PlannerViewModel(service, location = StartLocation(LocationAccess.PRECISE, null))
            model.showWhereTheUserIs()
            runCurrent()
            val here = LocationOutcome.Fix(MapPoint(50.9359, 6.9476), 2_000f, false)
            model.positionChanged(here)
            advanceUntilIdle()
            // A fix with a radius of kilometres is an area: the map shows the part of town.
            assertEquals(Recenter(here.point, 1, 13.0, start = true), model.state.value.recenter)

            val early = PlannerViewModel(RoughService(MapPoint(50.73, 7.1)), location = StartLocation(LocationAccess.PRECISE, null))
            early.showWhereTheUserIs()
            advanceUntilIdle()
            assertEquals(Recenter(MapPoint(50.73, 7.1), 1, 11.0, start = true), early.state.value.recenter)
            early.positionChanged(here)
            assertEquals(Recenter(here.point, 2, 13.0, start = true), early.state.value.recenter)
        }

    @Test fun `the first view never moves a map the user moved or something is planned or opened on`() = runTest(dispatcher) {
        val touched =
            PlannerViewModel(RoughService(MapPoint(50.73, 7.1), delayMs = 1_000), location = StartLocation(LocationAccess.PRECISE, null))
        touched.showWhereTheUserIs()
        runCurrent()
        touched.mapTouched()
        advanceUntilIdle()
        touched.positionChanged(LocationOutcome.Fix(MapPoint(50.9359, 6.9476), 12f, false))
        assertNull(touched.state.value.recenter)

        // A route from a link came first: its route is framed instead.
        val shared = PlannerViewModel(RoughService(MapPoint(50.73, 7.1)), location = StartLocation(LocationAccess.PRECISE, start))
        shared.place(end)
        shared.showWhereTheUserIs()
        advanceUntilIdle()
        assertNull(shared.state.value.recenter)

        val opened =
            PlannerViewModel(RoughService(MapPoint(50.73, 7.1), delayMs = 1_000), location = StartLocation(LocationAccess.NONE, null))
        opened.showWhereTheUserIs()
        runCurrent()
        opened.showMapPlace("Café Reichard", MapPoint(50.94, 6.96))
        advanceUntilIdle()
        assertNull(opened.state.value.recenter)
    }

    @Test fun `with location granted a destination takes the own position as start by itself, and it keeps the destination`() =
        runTest(dispatcher) {
            val service = FakeService()
            val location = FakeLocation(LocationOutcome.Fix(start, 14f, approximate = false))
            val model = PlannerViewModel(service, location = location)
            model.search(PointSelection.DESTINATION, "Bonn Hbf")
            advanceUntilIdle()
            assertEquals(0, location.fixes)
            model.choose(station)
            assertTrue(model.state.value.locating)
            advanceUntilIdle()
            assertEquals(Endpoint(start, "Mein Standort · ± 10 m"), model.state.value.start)
            assertEquals(Endpoint(station.point, "Bonn Hauptbahnhof", detail = "Bahnhof · Zentrum, Bonn"), model.state.value.destination)
            assertEquals(start to station.point, service.routes.last())
            assertFalse(model.state.value.locating)
            assertEquals(1, location.fixes)
            // A location start can always be replaced manually.
            model.select(PointSelection.START)
            model.place(end)
            advanceUntilIdle()
            assertEquals(Endpoint(end), model.state.value.start)
            assertEquals(end to station.point, service.routes.last())
            assertEquals(1, location.fixes)
        }

    // Location requests: what the permission dialog asks for and what happens after its answer, formerly three flags and three
    // copies of the same decision in MainActivity, each with its own test hook.

    @Test fun `the dialog asks only for what is missing, and its answer carries out what was asked`() = runTest(dispatcher) {
        val area = LocationOutcome.Fix(start, 1_200f, approximate = true)
        val location = FakeLocation(area, access = LocationAccess.NONE)
        var notifications = false
        val navigation = NavigationSession(CoroutineScope(dispatcher), clock = { 0L })
        val model = PlannerViewModel(FakeService(), navigation = navigation, location = location, notificationsAllowed = { notifications })
        assertFalse(model.state.value.locationGranted)
        model.chooseSaved(Endpoint(end, "Bäckerei"))
        // No grant: a new destination does not ask by itself, and nothing is read.
        assertFalse(model.state.value.locating)

        // "Mein Standort als Start": only the location; granted approximately, the area becomes the start.
        assertEquals(setOf(Grant.LOCATION), model.request(LocationAction.Start))
        assertEquals(0, location.fixes)
        location.access = LocationAccess.APPROXIMATE
        model.answered()
        advanceUntilIdle()
        assertEquals(1, location.fixes)
        assertEquals(Endpoint(start, area.label()), model.state.value.start)
        assertTrue(model.state.value.locationGranted)
        assertNotNull(model.state.value.route)

        // "Begleiten" with the location granted but notifications off: only those are asked; refused, the guidance starts anyway.
        assertEquals(setOf(Grant.NOTIFICATIONS), model.request(LocationAction.Guide()))
        assertNull(model.state.value.navigation)
        model.answered()
        advanceUntilIdle()
        assertNotNull(model.state.value.navigation)
        model.stopNavigation()

        // Neither granted: both asked; the location refused, the planning says so and nothing starts.
        location.access = LocationAccess.NONE
        assertEquals(setOf(Grant.LOCATION, Grant.NOTIFICATIONS), model.request(LocationAction.Guide()))
        model.answered()
        advanceUntilIdle()
        assertNull(model.state.value.navigation)
        assertTrue(model.state.value.locationNotice!!.startsWith("Standort nicht freigegeben. Start suchen"))
        assertFalse(model.state.value.locationGranted)

        // The button that centers the map: refused, the map says why in its own words.
        assertEquals(setOf(Grant.LOCATION), model.request(LocationAction.Center))
        model.answered()
        assertTrue(model.state.value.locationNotice!!.startsWith("Standort nicht freigegeben. Die Karte zeigt ihn"))
        assertNull(model.state.value.recenter)

        // Everything granted: nothing to ask, carried out at once.
        location.access = LocationAccess.PRECISE
        notifications = true
        assertEquals(emptySet<Grant>(), model.request(LocationAction.Center))
        advanceUntilIdle()
        assertEquals(start, model.state.value.recenter!!.point)
        assertEquals(emptySet<Grant>(), model.request(LocationAction.Guide()))
        advanceUntilIdle()
        assertNotNull(model.state.value.navigation)
        model.stopNavigation()
    }

    @Test fun `a request waiting for the dialog outlives the process, and an answer without one takes the own position as start`() =
        runTest(dispatcher) {
            val here = LocationOutcome.Fix(start, 10f, approximate = false)
            val saved = androidx.lifecycle.SavedStateHandle()
            val location = FakeLocation(here, access = LocationAccess.NONE)
            val before = PlannerViewModel(FakeService(), location = location, saved = saved)
            assertEquals(setOf(Grant.LOCATION), before.request(LocationAction.Center))
            // The process dies while the dialog is open; the new screen gets the answer.
            location.access = LocationAccess.PRECISE
            val after = PlannerViewModel(FakeService(), location = location, saved = saved)
            after.answered()
            advanceUntilIdle()
            assertEquals(Recenter(start, 1, ring = true), after.state.value.recenter)
            assertNull(after.state.value.start)
            // Once answered it is gone: another answer is the most common ask, the own position as start.
            after.answered()
            advanceUntilIdle()
            assertEquals(Endpoint(start, here.label()), after.state.value.start)
        }

    @Test fun `the grant is read again when the app returns, and with it the own position is followed`() = runTest(dispatcher) {
        val here = LocationOutcome.Fix(start, 10f, approximate = false)
        val location = FakeLocation(here, access = LocationAccess.NONE)
        val model = PlannerViewModel(FakeService(), location = location)
        model.refreshAccess()
        assertFalse(model.state.value.locationGranted)
        // Granted in the system settings while the app was in the background.
        location.access = LocationAccess.PRECISE
        model.refreshAccess()
        assertTrue(model.state.value.locationGranted)
        model.followPosition()
        assertEquals(here, model.state.value.position)
        // Now a new destination takes the own position as start by itself.
        model.chooseSaved(Endpoint(end, "Bäckerei"))
        assertTrue(model.state.value.locating)
        advanceUntilIdle()
        assertEquals(start, model.state.value.start!!.point)
    }

    @Test fun `a position known at once plans the route once, also where the main thread runs the request right away`() = runTest(
        dispatcher
    ) {
        // On the device the model's scope starts work at once (Dispatchers.Main.immediate): the fix arrives inside the choice of the
        // destination. Planning twice there showed a second set of connections before the guidance (device run).
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        val service = TransitService(listOf(direct))
        val model = PlannerViewModel(service, location = FakeLocation(LocationOutcome.Fix(start, 10f, approximate = false))) { morning }
        model.selectMode(TravelMode.TRANSIT)
        model.chooseSaved(Endpoint(end, "Bäckerei"))
        advanceUntilIdle()
        assertEquals(start, model.state.value.start!!.point)
        assertEquals(1, service.departures.size)
        assertEquals(listOf(direct), model.state.value.connections)
    }

    @Test fun `denied, disabled or missing location leaves a manual alternative`() = runTest(dispatcher) {
        val service = FakeService()
        val location = FakeLocation(LocationOutcome.Disabled, access = LocationAccess.NONE)
        val model = PlannerViewModel(service, location = location)
        assertEquals(setOf(Grant.LOCATION), model.request(LocationAction.Start))
        model.answered()
        assertTrue(model.state.value.locationNotice!!.contains("nicht freigegeben"))
        assertEquals(0, location.fixes)
        assertEquals(PointSelection.START, model.state.value.selection)
        assertNull(model.state.value.start)
        model.place(start)
        model.place(end)
        advanceUntilIdle()
        assertNull(model.state.value.locationNotice)
        assertEquals(start to end, service.routes.single())

        location.access = LocationAccess.PRECISE
        model.request(LocationAction.Start)
        advanceUntilIdle()
        assertTrue(model.state.value.locationNotice!!.contains("ausgeschaltet"))
        assertEquals(Endpoint(start), model.state.value.start)
        assertNotNull(model.state.value.route)
        location.outcome = LocationOutcome.NoFix
        model.request(LocationAction.Start)
        advanceUntilIdle()
        assertTrue(model.state.value.locationNotice!!.contains("nicht ermittelbar"))
        assertFalse(model.state.value.locating)
        // With a start already set, a failed location request does not redirect the next map tap.
        assertEquals(PointSelection.DESTINATION, model.state.value.selection)
        model.dismissLocationNotice()
        assertNull(model.state.value.locationNotice)
        assertEquals(1, service.routes.size)
    }

    @Test fun `late location fix cannot overwrite a manual start`() = runTest(dispatcher) {
        val service = FakeService()
        val model =
            PlannerViewModel(
                service,
                location = FakeLocation(LocationOutcome.Fix(MapPoint(50.0, 7.0), 30f, approximate = false), delayMs = 1000)
            )
        model.request(LocationAction.Start)
        runCurrent()
        model.select(PointSelection.START)
        model.place(start)
        advanceUntilIdle()
        assertEquals(Endpoint(start), model.state.value.start)
        assertFalse(model.state.value.locating)
        model.request(LocationAction.Start)
        runCurrent()
        model.search(PointSelection.START, "Am Hof")
        advanceUntilIdle()
        model.choose(amHofPorz)
        advanceUntilIdle()
        assertEquals(Endpoint(amHofPorz.point, "Am Hof 1", detail = "Adresse · Porz, Köln"), model.state.value.start)
    }

    @Test fun `approximate location is labelled with its real radius only`() {
        assertEquals("Ungefährer Standort · ± 1,6 km", LocationOutcome.Fix(start, 1_563f, approximate = true).label())
        assertEquals("Ungefährer Standort", LocationOutcome.Fix(start, null, approximate = true).label())
        assertEquals("Mein Standort · ± 40 m", LocationOutcome.Fix(start, 37f, approximate = false).label())
        assertEquals("Mein Standort", LocationOutcome.Fix(start, Float.NaN, approximate = false).label())
        assertEquals(LocationAccess.APPROXIMATE, locationAccess(fine = false, coarse = true))
        assertEquals(LocationAccess.PRECISE, locationAccess(fine = true, coarse = true))
        assertEquals(LocationAccess.NONE, locationAccess(fine = false, coarse = false))
    }

    private val morning = LocalDateTime.of(2026, 11, 18, 8, 0).atZone(PlanningZone)
    private fun at(hour: Int, minute: Int, plusDays: Long = 0): Instant =
        morning.plusDays(plusDays).withHour(hour).withMinute(minute).toInstant()
    private val unCampus = TransitStop("Bonn UN Campus", "1")
    private val cologneHbf = TransitStop("Köln Hbf", null)
    private val dom = TransitStop("Köln Dom/Hbf (U)", "1")
    private fun leg(
        mode: String,
        from: TransitStop?,
        to: TransitStop?,
        departure: Instant,
        arrival: Instant,
        line: String? = null,
        lineName: String? = null,
        tripName: String? = null
    ) = TransitLeg(mode, line, lineName, tripName, null, from, to, departure, arrival, 250.0, listOf(start, end))
    private val withTransfer = TransitConnection(
        at(8, 2),
        at(9, 5),
        listOf(
            leg("WALK", null, unCampus, at(8, 2), at(8, 10)),
            leg("RAIL", unCampus, cologneHbf, at(8, 10), at(8, 40), tripName = "RB 26"),
            leg("WALK", cologneHbf, dom, at(8, 40), at(8, 45)),
            leg("TRAM", dom, null, at(8, 49), at(8, 58), line = "18"),
            leg("WALK", null, null, at(8, 58), at(9, 5))
        )
    )
    private val direct = TransitConnection(at(8, 20), at(9, 1), listOf(leg("TRAM", null, null, at(8, 20), at(9, 1), line = "16")))
    private val noName = TransitConnection(at(8, 30), at(9, 10), listOf(leg("RAIL", null, null, at(8, 30), at(9, 10))))

    private inner class TransitService(var answer: List<TransitConnection>) : FakeService() {
        val departures = mutableListOf<java.time.ZonedDateTime>()
        val arriveBys = mutableListOf<Boolean>()
        override suspend fun transitConnections(
            start: MapPoint,
            destination: MapPoint,
            time: java.time.ZonedDateTime,
            arriveBy: Boolean
        ): List<TransitConnection> {
            routes += start to destination
            departures += time
            arriveBys += arriveBy
            return answer
        }
    }

    @Test fun `a station chosen in the search is planned as a station and a map point is not`() = runTest(dispatcher) {
        val hauptbahnhof = station.copy(station = true)
        val asked = mutableListOf<Pair<Endpoint, Endpoint>>()
        val service = object : FakeService() {
            override suspend fun search(query: String) = listOf(hauptbahnhof)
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
        val model = PlannerViewModel(service) { morning }
        model.selectMode(TravelMode.TRANSIT)
        model.search(PointSelection.START, "Bonn Hbf")
        advanceUntilIdle()
        model.choose(hauptbahnhof)
        model.place(end)
        advanceUntilIdle()
        assertEquals(
            listOf(Endpoint(hauptbahnhof.point, hauptbahnhof.name, station = true, detail = "Bahnhof · Zentrum, Bonn") to Endpoint(end)),
            asked
        )
    }

    @Test fun `transit is asked with the route departing now and switching to it shows the answer without asking again`() = runTest(
        dispatcher
    ) {
        val service = TransitService(listOf(withTransfer, direct, noName))
        val model = PlannerViewModel(service) { morning }
        model.place(end)
        model.place(start)
        advanceUntilIdle()
        assertNotNull(model.state.value.route)
        assertEquals(listOf(morning), service.departures)
        // The transit field shows the quickest of the first page: 40 minutes by the train without a name.
        assertEquals(40 * 60.0, model.state.value.seconds(TravelMode.TRANSIT)!!, 0.0)
        model.selectMode(TravelMode.TRANSIT)
        assertNull(model.state.value.route)
        assertFalse(model.state.value.loading)
        assertEquals(Endpoint(start), model.state.value.start)
        assertEquals(Endpoint(end), model.state.value.destination)
        assertEquals(listOf(morning), service.departures)
        assertEquals(listOf(false), service.arriveBys)
        assertEquals(TransitTime.Now, model.state.value.time)
        assertEquals(morning, model.state.value.requestedAt)
        assertEquals(listOf(withTransfer, direct, noName), model.state.value.connections)
        assertNull(model.state.value.expanded)
        // The map strip above the list draws the first connection until one is opened.
        assertEquals(withTransfer.legs.map { it.points to it.onStreet }, model.state.value.mapLegs.map { it.points to it.street })
        model.selectMode(TravelMode.BICYCLE)
        advanceUntilIdle()
        assertEquals(listOf(withTransfer, direct, noName), model.state.value.connections)
        assertNotNull(model.state.value.route)
        // One bicycle route and one transit search, nothing more for the switches.
        assertEquals(2, service.routes.size)
    }

    private val bikeAndRide = TransitConnection(
        at(7, 50),
        at(8, 40),
        listOf(
            leg("BICYCLE", null, cologneHbf, at(7, 50), at(8, 2)).copy(meters = 3_200.0),
            leg("RAIL", cologneHbf, unCampus, at(8, 10), at(8, 35), tripName = "RE 5"),
            leg("WALK", unCampus, null, at(8, 35), at(8, 40))
        )
    )

    // 30 minutes against 41 for [direct].
    private val quickBikeAndRide = TransitConnection(
        at(8, 5),
        at(8, 35),
        listOf(
            leg("BICYCLE", null, cologneHbf, at(8, 5), at(8, 15)).copy(meters = 2_600.0),
            leg("RAIL", cologneHbf, unCampus, at(8, 18), at(8, 31), tripName = "RE 5"),
            leg("WALK", unCampus, null, at(8, 31), at(8, 35))
        )
    )

    private inner class BikeAndRideService(var answer: List<TransitConnection>) : FakeService() {
        val asked = mutableListOf<String>()
        val departures = mutableListOf<java.time.ZonedDateTime>()
        var transit = listOf(direct)
        override suspend fun transitConnections(
            start: MapPoint,
            destination: MapPoint,
            time: java.time.ZonedDateTime,
            arriveBy: Boolean
        ): List<TransitConnection> {
            asked += if (arriveBy) "transit arriving" else "transit"
            departures += time
            return transit
        }
        override suspend fun bikeAndRideConnections(
            start: MapPoint,
            destination: MapPoint,
            time: java.time.ZonedDateTime,
            arriveBy: Boolean
        ): List<TransitConnection> {
            asked += if (arriveBy) "bikeAndRide arriving" else "bikeAndRide"
            departures += time
            refusal?.let { throw it }
            return answer
        }
        var refusal: PlanningException? = null
    }

    @Test fun `transit also asks for bike and ride and suggests the quickest one apart when it is faster`() = runTest(dispatcher) {
        val service = BikeAndRideService(listOf(bikeAndRide, quickBikeAndRide))
        val model = PlannerViewModel(service) { morning }
        model.selectMode(TravelMode.TRANSIT)
        model.place(end)
        model.place(start)
        advanceUntilIdle()
        assertEquals(listOf("transit", "bikeAndRide"), service.asked)
        assertEquals(listOf(morning, morning), service.departures)
        assertEquals(listOf(direct), model.state.value.connections)
        assertEquals(quickBikeAndRide, model.state.value.suggestion)
        // Opened, the cycled stretch is drawn like the walks, apart from the ride; one connection is open at a time.
        model.toggleConnection(SUGGESTION)
        assertEquals(quickBikeAndRide, model.state.value.openConnection)
        assertEquals(listOf(true, false, true), model.state.value.mapLegs.map { it.street })
        model.toggleConnection(0)
        assertEquals(direct, model.state.value.openConnection)
        // A new time asks for both again, with the same time and direction.
        assertNull(model.chooseTime(TimeKind.ARRIVE, LocalDateTime.of(2026, 11, 18, 9, 0)))
        advanceUntilIdle()
        assertEquals(listOf("transit", "bikeAndRide", "transit arriving", "bikeAndRide arriving"), service.asked)
        assertEquals(quickBikeAndRide, model.state.value.suggestion)
        // Switching away and back asks neither again.
        model.selectMode(TravelMode.BICYCLE)
        advanceUntilIdle()
        model.selectMode(TravelMode.TRANSIT)
        advanceUntilIdle()
        assertEquals(quickBikeAndRide, model.state.value.suggestion)
        assertEquals(4, service.asked.size)
    }

    @Test fun `bike and ride and the rental bicycle are asked only once the transit list is shown`() = runTest(dispatcher) {
        val service = RentalService(listOf(quickRental))
        val model = PlannerViewModel(service) { morning }
        advanceUntilIdle()
        model.place(end)
        model.place(start)
        advanceUntilIdle()
        assertEquals(listOf("transit"), service.asked)
        assertNull(model.state.value.suggestion)
        model.selectMode(TravelMode.CAR)
        advanceUntilIdle()
        assertEquals(listOf("transit"), service.asked)
        model.selectMode(TravelMode.TRANSIT)
        advanceUntilIdle()
        assertEquals(listOf("transit", "bikeAndRide", "rental"), service.asked)
        assertEquals(quickBikeAndRide, model.state.value.suggestion)
        model.selectMode(TravelMode.BICYCLE)
        model.selectMode(TravelMode.TRANSIT)
        advanceUntilIdle()
        assertEquals(3, service.asked.size)
    }

    @Test fun `regional only is remembered and asks transit and bike and ride without long distance trains`() = runTest(dispatcher) {
        val asked = mutableListOf<Pair<String, Boolean>>()
        var transit = listOf(direct)
        val status = DataStatus(false, "r1", null, null, null, null, regionalOnly = true)
        val service = object : FakeService() {
            override suspend fun dataStatus() = status
            override suspend fun transitConnections(
                start: Endpoint,
                destination: Endpoint,
                time: java.time.ZonedDateTime,
                arriveBy: Boolean,
                regionalOnly: Boolean
            ): List<TransitConnection> {
                asked += "transit" to regionalOnly
                return transit
            }
            override suspend fun bikeAndRideConnections(
                start: Endpoint,
                destination: Endpoint,
                time: java.time.ZonedDateTime,
                arriveBy: Boolean,
                regionalOnly: Boolean
            ): List<TransitConnection> {
                asked += "bikeAndRide" to regionalOnly
                return listOf(quickBikeAndRide)
            }
        }
        val preferences = MemoryTransitPreferences()
        val model = PlannerViewModel(service, transitPreferences = preferences) { morning }
        model.selectMode(TravelMode.TRANSIT)
        model.place(end)
        model.place(start)
        advanceUntilIdle()
        assertEquals(listOf("transit" to false, "bikeAndRide" to false), asked)
        assertTrue(model.state.value.offersRegionalOnly)
        model.toggleConnection(0)
        model.setRegionalOnly(true)
        // The shown connections were found with long-distance trains; they go at once, and both searches run again without them.
        assertNull(model.state.value.connections)
        assertNull(model.state.value.expanded)
        advanceUntilIdle()
        assertEquals(listOf("transit" to true, "bikeAndRide" to true), asked.drop(2))
        assertEquals(listOf(direct), model.state.value.connections)
        assertEquals(quickBikeAndRide, model.state.value.suggestion)
        assertTrue(preferences.regionalOnly())
        model.loadMore(PageDirection.LATER)
        advanceUntilIdle()
        assertEquals("transit" to true, asked.last())
        // A new start of the app keeps the choice; while it is on it is offered also by a service that cannot plan it.
        val restarted = PlannerViewModel(object : FakeService() {}, transitPreferences = preferences) { morning }
        assertTrue(restarted.state.value.regionalOnly)
        assertTrue(restarted.state.value.offersRegionalOnly)
        assertFalse(PlannerState().offersRegionalOnly)
        transit = emptyList()
        model.plan()
        advanceUntilIdle()
        assertEquals(PlanningProblem(NO_REGIONAL_CONNECTION, Recovery.CHANGE_TIME), model.state.value.error)
        model.setRegionalOnly(false)
        advanceUntilIdle()
        assertFalse(preferences.regionalOnly())
        assertEquals(PlanningProblem(NO_CONNECTION, Recovery.CHANGE_TIME), model.state.value.error)
    }

    @Test fun `regional only switched in bicycle mode asks only transit again and keeps the bicycle route`() = runTest(dispatcher) {
        val asked = mutableListOf<Boolean>()
        val service = object : FakeService() {
            override suspend fun transitConnections(
                start: Endpoint,
                destination: Endpoint,
                time: java.time.ZonedDateTime,
                arriveBy: Boolean,
                regionalOnly: Boolean
            ): List<TransitConnection> = listOf(direct).also { asked += regionalOnly }
        }
        val model = PlannerViewModel(service) { morning }
        model.place(end)
        model.place(start)
        advanceUntilIdle()
        assertEquals(listOf(false), asked)
        val route = model.state.value.route
        model.setRegionalOnly(true)
        advanceUntilIdle()
        assertEquals(route, model.state.value.route)
        assertEquals(1, service.routes.size)
        assertEquals(listOf(false, true), asked)
        model.selectMode(TravelMode.TRANSIT)
        advanceUntilIdle()
        assertEquals(listOf(false, true), asked)
        assertEquals(listOf(direct), model.state.value.connections)
    }

    @Test fun `bike and ride that is not at least a minute faster is not suggested`() = runTest(dispatcher) {
        val service = BikeAndRideService(listOf(bikeAndRide))
        val model = PlannerViewModel(service) { morning }
        model.selectMode(TravelMode.TRANSIT)
        model.place(end)
        model.place(start)
        advanceUntilIdle()
        assertEquals(bikeAndRide, model.state.value.bikeAndRide)
        assertNull(model.state.value.suggestion)
        val minuteFaster = quickBikeAndRide.copy(departure = at(7, 55))
        assertEquals(minuteFaster, fasterBikeAndRide(listOf(direct), minuteFaster))
        assertNull(fasterBikeAndRide(listOf(direct), minuteFaster.copy(departure = at(7, 55).minusSeconds(1))))
        // A cancelled connection is no benchmark, and a cancelled or only cycled answer is no suggestion.
        val gone = direct.copy(legs = direct.legs.map { it.copy(cancelled = true) })
        assertNull(fasterBikeAndRide(listOf(gone), quickBikeAndRide))
        assertNull(fasterBikeAndRide(listOf(direct), quickBikeAndRide.copy(legs = quickBikeAndRide.legs.map { it.copy(cancelled = true) })))
        assertNull(listOf(quickBikeAndRide.copy(legs = quickBikeAndRide.legs.map { it.copy(cancelled = true) })).quickestBikeAndRide())
        assertNull(listOf(TransitConnection(at(8, 5), at(8, 20), listOf(quickBikeAndRide.legs.first()))).quickestBikeAndRide())
    }

    // 28 minutes against 41 for [direct]: on foot to the rental station, by rental bicycle to the stop, then the train.
    private val kvb = Rental("KVB Rad", "Hansaring", "Köln Hbf Breslauer Platz")
    private val quickRental = TransitConnection(
        at(8, 4),
        at(8, 32),
        listOf(
            leg("WALK", null, null, at(8, 4), at(8, 6)),
            leg("BICYCLE", null, null, at(8, 6), at(8, 12)).copy(meters = 1_900.0, rental = kvb),
            leg("WALK", null, cologneHbf, at(8, 12), at(8, 15)),
            leg("RAIL", cologneHbf, unCampus, at(8, 18), at(8, 28), tripName = "RE 5"),
            leg("WALK", unCampus, null, at(8, 28), at(8, 32))
        )
    )

    private inner class RentalService(var answer: List<TransitConnection>, rental: Boolean = true) : FakeService() {
        val asked = mutableListOf<String>()
        val status = DataStatus(false, "r1", null, null, null, null, rental = rental, rentalAttribution = "Leihräder: nextbike, CC0 1.0")
        override suspend fun dataStatus() = status
        override suspend fun transitConnections(
            start: MapPoint,
            destination: MapPoint,
            time: java.time.ZonedDateTime,
            arriveBy: Boolean
        ): List<TransitConnection> {
            asked += "transit"
            return listOf(direct)
        }
        override suspend fun bikeAndRideConnections(
            start: MapPoint,
            destination: MapPoint,
            time: java.time.ZonedDateTime,
            arriveBy: Boolean
        ): List<TransitConnection> {
            asked += "bikeAndRide"
            return listOf(quickBikeAndRide)
        }
        override suspend fun rentalConnections(
            start: Endpoint,
            destination: Endpoint,
            time: java.time.ZonedDateTime,
            arriveBy: Boolean,
            regionalOnly: Boolean
        ): List<TransitConnection> {
            asked += "rental"
            refusal?.let { throw it }
            return answer
        }
        var refusal: PlanningException? = null
    }

    @Test fun `a service with rental bicycles is also asked for them and the quicker rental connection is offered beside bike and ride`() =
        runTest(dispatcher) {
            // MOTIS may find a connection on foot quicker; only one that really rides a rental bicycle is offered.
            val service = RentalService(listOf(direct, quickRental))
            val model =
                PlannerViewModel(
                    service,
                    location = FakeLocation(LocationOutcome.Fix(MapPoint(50.94, 6.96), 8f, approximate = false))
                ) { morning }
            advanceUntilIdle()
            model.selectMode(TravelMode.TRANSIT)
            model.select(PointSelection.START)
            model.place(start)
            model.place(end)
            advanceUntilIdle()
            assertEquals(listOf("transit", "bikeAndRide", "rental"), service.asked)
            assertEquals(quickBikeAndRide, model.state.value.suggestion)
            assertEquals(quickRental, model.state.value.rentalSuggestion)
            model.toggleConnection(RENTAL_SUGGESTION)
            assertEquals(quickRental, model.state.value.openConnection)
            assertEquals(listOf(true, true, true, false, true), model.state.value.mapLegs.map { it.street })
            model.toggleConnection(SUGGESTION)
            assertEquals(quickBikeAndRide, model.state.value.openConnection)
            // Without the own bicycle at hand, the rental bicycle is still offered.
            model.searchAgainFromHere()
            advanceUntilIdle()
            assertEquals(listOf("transit", "rental"), service.asked.takeLast(2))
            assertNull(model.state.value.suggestion)
            assertEquals(quickRental, model.state.value.rentalSuggestion)
            // Pages keep an open rental suggestion and never ask for rentals again.
            model.toggleConnection(RENTAL_SUGGESTION)
            model.loadMore(PageDirection.LATER)
            advanceUntilIdle()
            assertEquals("transit", service.asked.last())
            assertEquals(RENTAL_SUGGESTION, model.state.value.expanded)
        }

    @Test fun `the whole way by rental bicycle is offered when it is the quickest with one`() = runTest(dispatcher) {
        // The service no longer adds a minute by bus to a rental ride past the destination; the rental bicycle alone comes instead.
        val alone = TransitConnection(
            at(8, 4),
            at(8, 23),
            listOf(
                leg("WALK", null, null, at(8, 4), at(8, 5)),
                leg("BICYCLE", null, null, at(8, 5), at(8, 22)).copy(meters = 4_400.0, rental = kvb),
                leg("WALK", null, null, at(8, 22), at(8, 23))
            )
        )
        assertEquals(alone, listOf(quickRental, alone).quickestRental())
        assertEquals(quickRental, listOf(quickRental, alone.copy(arrival = at(8, 40))).quickestRental())
        // A cancelled connection or one on foot only is still no offer.
        assertNull(listOf(alone.copy(legs = alone.legs.map { it.copy(rental = null, mode = "WALK") })).quickestRental())
        val service = RentalService(listOf(alone))
        val model = PlannerViewModel(service) { morning }
        advanceUntilIdle()
        model.selectMode(TravelMode.TRANSIT)
        model.place(end)
        model.place(start)
        advanceUntilIdle()
        assertEquals(alone, model.state.value.rentalSuggestion)
        assertEquals("mit Leihrad", alone.wayNote())
        model.toggleConnection(RENTAL_SUGGESTION)
        assertEquals(alone, model.state.value.openConnection)
        assertEquals(listOf(true, true, true), model.state.value.mapLegs.map { it.street })
    }

    @Test fun `rental bicycles are not asked for where the service has none and a refusal leaves nothing behind`() = runTest(dispatcher) {
        val none = RentalService(listOf(quickRental), rental = false)
        val model = PlannerViewModel(none) { morning }
        advanceUntilIdle()
        model.selectMode(TravelMode.TRANSIT)
        model.place(end)
        model.place(start)
        advanceUntilIdle()
        assertEquals(listOf("transit", "bikeAndRide"), none.asked)
        assertNull(model.state.value.rentalSuggestion)
        val refusing = RentalService(listOf(quickRental)).apply { refusal = PlanningException(NO_RENTAL, Recovery.CHANGE_TIME) }
        val other = PlannerViewModel(refusing) { morning }
        advanceUntilIdle()
        other.selectMode(TravelMode.TRANSIT)
        other.place(end)
        other.place(start)
        advanceUntilIdle()
        assertEquals(listOf("transit", "bikeAndRide", "rental"), refusing.asked)
        assertNull(other.state.value.rentalSuggestion)
        assertNull(other.state.value.error)
        // A rental connection that is not quicker than the shown ones is no offer either.
        val slow = RentalService(listOf(quickRental.copy(departure = at(8, 0), arrival = at(9, 5))))
        val third = PlannerViewModel(slow) { morning }
        advanceUntilIdle()
        third.selectMode(TravelMode.TRANSIT)
        third.place(end)
        third.place(start)
        advanceUntilIdle()
        assertNull(third.state.value.rentalSuggestion)
        assertEquals(listOf(quickRental), listOf(quickRental, quickBikeAndRide).let { listOf(it.quickestRental()) })
        assertEquals(quickBikeAndRide, listOf(quickRental, quickBikeAndRide).quickestBikeAndRide())
    }

    @Test fun `a refused bike and ride request leaves the transit connections as they are`() = runTest(dispatcher) {
        val service = BikeAndRideService(listOf(quickBikeAndRide)).apply { refusal = cyclingFaster(420L, 2_140.0) }
        val model = PlannerViewModel(service) { morning }
        model.selectMode(TravelMode.TRANSIT)
        model.place(end)
        model.place(start)
        advanceUntilIdle()
        assertEquals(listOf(direct), model.state.value.connections)
        assertNull(model.state.value.error)
        assertNull(model.state.value.suggestion)
    }

    @Test fun `a faster later connection retires the open suggestion and pages never ask for bike and ride`() = runTest(dispatcher) {
        val service = BikeAndRideService(listOf(quickBikeAndRide))
        val model = PlannerViewModel(service) { morning }
        model.selectMode(TravelMode.TRANSIT)
        model.place(end)
        model.place(start)
        advanceUntilIdle()
        model.toggleConnection(SUGGESTION)
        val quicker = TransitConnection(at(9, 0), at(9, 25), listOf(leg("TRAM", null, null, at(9, 0), at(9, 25), line = "18")))
        service.transit = listOf(quicker)
        model.loadMore(PageDirection.LATER)
        advanceUntilIdle()
        assertEquals(listOf("transit", "bikeAndRide", "transit"), service.asked)
        assertEquals(listOf(direct, quicker), model.state.value.connections)
        assertNull(model.state.value.suggestion)
        assertNull(model.state.value.expanded)
    }

    @Test fun `in a guided ride the rest of the way is searched from the stop to get off at to the same destination with Nur Nahverkehr`() =
        runTest(dispatcher) {
            val neumarkt = TransitStop("Neumarkt", "1", "nv:n")
            val ebertplatz = TransitStop("Ebertplatz", null, "nv:e")
            val tram =
                TransitConnection(
                    at(8, 20),
                    at(9, 1),
                    listOf(
                        TransitLeg(
                            "TRAM", "16", null, null, "Niehl", neumarkt, ebertplatz, at(8, 20), at(9, 1),
                            2_000.0, listOf(start, end), trip = "nv:16", serviceDate = "2026-11-18"
                        )
                    )
                )
            val later = TransitConnection(at(9, 5), at(9, 20), listOf(leg("BUS", ebertplatz, null, at(9, 5), at(9, 20), line = "140")))
            val asked = mutableListOf<List<Any?>>()
            val service = object : FakeService() {
                override suspend fun transitConnections(
                    start: Endpoint,
                    destination: Endpoint,
                    time: java.time.ZonedDateTime,
                    arriveBy: Boolean,
                    regionalOnly: Boolean
                ): List<TransitConnection> {
                    asked += listOf(start, destination, time.toInstant(), arriveBy, regionalOnly)
                    return if (asked.size == 1) listOf(tram) else listOf(later)
                }
            }
            var time = at(8, 30).toEpochMilli()
            val navigation = NavigationSession(CoroutineScope(dispatcher), clock = { time })
            val source = object : LocationSource {
                override fun access() = LocationAccess.PRECISE
                override suspend fun currentFix() = LocationOutcome.NoFix
                override fun fixes() = kotlinx.coroutines.flow.emptyFlow<LocationOutcome>()
            }
            val model = PlannerViewModel(service, navigation = navigation, location = source) { morning }
            model.selectMode(TravelMode.TRANSIT)
            model.setRegionalOnly(true)
            model.select(PointSelection.START)
            model.place(start)
            model.place(end)
            advanceUntilIdle()
            assertEquals(emptySet<Grant>(), model.request(LocationAction.Guide(0)))
            runCurrent()
            model.replanTransit()
            runCurrent()
            assertEquals(listOf(Endpoint(end, "Ebertplatz", stop = "nv:e"), Endpoint(end), at(9, 1), false, true), asked.last())
            assertEquals(listOf(later), model.state.value.navigation!!.replan!!.options)
            model.adoptConnection(later)
            runCurrent()
            assertEquals(listOf("16", "140"), model.state.value.navigation!!.connection!!.rides.map { it.line })
            model.stopNavigation()
        }

    @Test fun `searching again from here during a guidance offers no bicycle until a start or destination is chosen by hand`() =
        runTest(dispatcher) {
            val service = BikeAndRideService(listOf(quickBikeAndRide))
            val model =
                PlannerViewModel(
                    service,
                    location = FakeLocation(LocationOutcome.Fix(MapPoint(50.94, 6.96), 8f, approximate = false))
                ) { morning }
            model.selectMode(TravelMode.TRANSIT)
            model.select(PointSelection.START)
            model.place(start)
            model.place(end)
            advanceUntilIdle()
            model.searchAgainFromHere()
            advanceUntilIdle()
            assertEquals(listOf("transit", "bikeAndRide", "transit"), service.asked)
            assertNull(model.state.value.suggestion)
            model.select(PointSelection.START)
            model.place(MapPoint(50.95, 6.95))
            advanceUntilIdle()
            assertEquals(listOf("transit", "bikeAndRide"), service.asked.takeLast(2))
            assertEquals(quickBikeAndRide, model.state.value.suggestion)
            model.searchAgainFromHere()
            advanceUntilIdle()
            assertEquals("transit", service.asked.last())
            model.select(PointSelection.DESTINATION)
            model.place(MapPoint(50.93, 6.97))
            advanceUntilIdle()
            assertEquals("bikeAndRide", service.asked.last())
        }

    @Test fun `when cycling is quicker than every bike and ride connection the refusal says how long cycling takes`() {
        // Local unit tests have no org.json; reading the gateway's answer is checked in GatewayAnswersTest.
        assertEquals(
            PlanningProblem(
                "Mit dem Rad direkt bist du schneller am Ziel (7 Min., 2,1 km) als mit jeder Verbindung mit Rad und ÖPNV. Modus Fahrrad wählen.",
                Recovery.NONE
            ),
            cyclingFaster(420L, 2_140.0).problem
        )
        assertEquals(
            "Mit dem Rad direkt bist du schneller am Ziel als mit jeder Verbindung mit Rad und ÖPNV. Modus Fahrrad wählen.",
            cyclingFaster(-1L, Double.NaN).userMessage
        )
    }

    @Test fun `the bicycle leg is neither a ride nor a walk`() {
        assertEquals(listOf("RAIL"), bikeAndRide.rides.map { it.mode })
        assertEquals(0, bikeAndRide.transfers)
        assertEquals(3_200.0, bikeAndRide.cycleMeters, 0.0)
        assertEquals(12 * 60L, bikeAndRide.cycleSeconds)
        assertEquals(250.0, bikeAndRide.walkMeters, 0.0)
        assertEquals(5 * 60L, bikeAndRide.walkSeconds)
        assertNull(bikeAndRide.transferAfter(bikeAndRide.legs[1]))
        assertEquals("Rad", modeLabel("BICYCLE"))
    }

    private fun ride(departure: Instant, arrival: Instant, line: String, trip: String) = TransitConnection(
        departure,
        arrival,
        listOf(leg("TRAM", null, null, departure, arrival, line = line).copy(trip = trip, serviceDate = "2026-11-18"))
    )

    @Test fun `earlier and later add connections beyond the shown ones and the open one stays open`() = runTest(dispatcher) {
        val first = ride(at(8, 20, 0).plusSeconds(30), at(9, 1), "16", "a")
        val second = ride(at(8, 40), at(9, 21), "16", "b")
        val earlier = ride(at(7, 40), at(8, 21), "16", "c")
        val later = ride(at(9, 0), at(9, 41), "16", "d")
        // The later page repeats a shown ride with a new live time; it is the same ride and is not listed twice.
        val secondDelayed = second.copy(departure = at(8, 43), arrival = at(9, 24))
        val pages = mutableListOf<Pair<java.time.ZonedDateTime, Boolean>>()
        val service = object : FakeService() {
            override suspend fun transitConnections(
                start: MapPoint,
                destination: MapPoint,
                time: java.time.ZonedDateTime,
                arriveBy: Boolean
            ): List<TransitConnection> {
                pages += time to arriveBy
                return when (pages.size) {
                    1 -> listOf(first, second)
                    2 -> listOf(secondDelayed, later)
                    else -> listOf(earlier)
                }
            }
        }
        val model = PlannerViewModel(service) { morning }
        model.selectMode(TravelMode.TRANSIT)
        model.place(end)
        model.place(start)
        advanceUntilIdle()
        model.toggleConnection(1)
        model.loadMore(PageDirection.LATER)
        assertEquals(PageDirection.LATER, model.state.value.paging)
        model.loadMore(PageDirection.EARLIER)
        advanceUntilIdle()
        // A second tap while a page loads asks nothing; later leaves a minute after the last shown departure.
        assertEquals(2, pages.size)
        assertEquals(at(8, 41) to false, pages[1].first.toInstant() to pages[1].second)
        assertEquals(listOf(first, second, later), model.state.value.connections)
        assertEquals(second, model.state.value.openConnection)
        assertNull(model.state.value.paging)
        assertNull(model.state.value.pageNotice)
        model.loadMore(PageDirection.EARLIER)
        advanceUntilIdle()
        // Earlier arrives by a minute before the first shown arrival.
        assertEquals(at(9, 0) to true, pages[2].first.toInstant() to pages[2].second)
        assertEquals(listOf(earlier, first, second, later), model.state.value.connections)
        assertEquals(second, model.state.value.openConnection)
        assertEquals(morning, model.state.value.requestedAt)
        assertEquals(TransitTime.Now, model.state.value.time)
    }

    @Test fun `a page that adds nothing or fails says so and keeps the shown connections`() = runTest(dispatcher) {
        var answer: () -> List<TransitConnection> = { listOf(direct) }
        val service = object : FakeService() {
            override suspend fun transitConnections(
                start: MapPoint,
                destination: MapPoint,
                time: java.time.ZonedDateTime,
                arriveBy: Boolean
            ) = answer()
        }
        val model = PlannerViewModel(service) { morning }
        model.selectMode(TravelMode.TRANSIT)
        model.place(end)
        model.place(start)
        advanceUntilIdle()
        model.loadMore(PageDirection.LATER)
        advanceUntilIdle()
        assertEquals(PageNotice(PageDirection.LATER, "Keine späteren Verbindungen gefunden."), model.state.value.pageNotice)
        assertEquals(listOf(direct), model.state.value.connections)
        answer = { throw PlanningException(NO_CONNECTION, Recovery.CHANGE_TIME) }
        model.loadMore(PageDirection.EARLIER)
        advanceUntilIdle()
        assertEquals(PageNotice(PageDirection.EARLIER, "Keine früheren Verbindungen gefunden."), model.state.value.pageNotice)
        answer = { throw PlanningException("Der Fahrplan gilt nur bis So 04.01.2027.", Recovery.CHANGE_TIME) }
        model.loadMore(PageDirection.LATER)
        advanceUntilIdle()
        assertEquals(PageNotice(PageDirection.LATER, "Der Fahrplan gilt nur bis So 04.01.2027."), model.state.value.pageNotice)
        assertEquals(listOf(direct), model.state.value.connections)
        assertNull(model.state.value.error)
        // A new search clears the notice with the old results.
        answer = { listOf(direct) }
        model.plan()
        advanceUntilIdle()
        assertNull(model.state.value.pageNotice)
    }

    @Test fun `a page still loading is dropped when a new time is chosen`() = runTest(dispatcher) {
        val late = ride(at(9, 0), at(9, 41), "16", "late")
        val fresh = ride(at(10, 0), at(10, 41), "16", "fresh")
        var calls = 0
        val service = object : FakeService() {
            override suspend fun transitConnections(
                start: MapPoint,
                destination: MapPoint,
                time: java.time.ZonedDateTime,
                arriveBy: Boolean
            ): List<TransitConnection> {
                calls++
                return when (calls) {
                    1 -> listOf(direct)
                    2 -> {
                        withContext(NonCancellable) { delay(1000) }
                        listOf(late)
                    }
                    else -> listOf(fresh)
                }
            }
        }
        val model = PlannerViewModel(service) { morning }
        model.selectMode(TravelMode.TRANSIT)
        model.place(end)
        model.place(start)
        advanceUntilIdle()
        model.loadMore(PageDirection.LATER)
        runCurrent()
        model.setTime(TransitTime.DepartAt(morning.withHour(10)))
        assertNull(model.state.value.paging)
        advanceUntilIdle()
        assertEquals(listOf(fresh), model.state.value.connections)
        assertNull(model.state.value.paging)
    }

    @Test fun `exactly one connection opens as the chosen trip and the map follows it`() = runTest(dispatcher) {
        val model = PlannerViewModel(TransitService(listOf(withTransfer, direct, noName))) { morning }
        model.selectMode(TravelMode.TRANSIT)
        model.place(end)
        model.place(start)
        advanceUntilIdle()
        model.toggleConnection(1)
        assertEquals(direct, model.state.value.openConnection)
        assertEquals(listOf(MapLeg(direct.legs[0].points, street = false, line = direct.legs[0].lineColors())), model.state.value.mapLegs)
        model.toggleConnection(0)
        assertEquals(withTransfer, model.state.value.openConnection)
        assertEquals(listOf(true, false, true, false, true), model.state.value.mapLegs.map { it.street })
        model.toggleConnection(0)
        assertNull(model.state.value.expanded)
        // Closed again, the strip shows the first connection that runs.
        assertEquals(withTransfer.legs.map { it.points to it.onStreet }, model.state.value.mapLegs.map { it.points to it.street })
        model.toggleConnection(7)
        assertNull(model.state.value.expanded)
        // New points: old connections and the open one never stay attached to the new request.
        model.toggleConnection(2)
        model.place(MapPoint(50.95, 6.97))
        assertNull(model.state.value.connections)
        assertNull(model.state.value.expanded)
    }

    @Test fun `back from the chosen trip returns to the list and the strip keeps that connection`() = runTest(dispatcher) {
        val model = PlannerViewModel(TransitService(listOf(withTransfer, direct, noName))) { morning }
        model.selectMode(TravelMode.TRANSIT)
        model.place(end)
        model.place(start)
        advanceUntilIdle()
        model.toggleConnection(1)
        assertEquals(direct, model.state.value.openConnection)
        model.closeConnection()
        assertNull(model.state.value.expanded)
        // The list is back with the tapped row as the one the map strip draws.
        assertEquals(direct, model.state.value.shownConnection)
        assertEquals(listOf(MapLeg(direct.legs[0].points, street = false, line = direct.legs[0].lineColors())), model.state.value.mapLegs)
        model.closeConnection()
        assertEquals(direct, model.state.value.shownConnection)
    }

    @Test fun `the map marks where rides are boarded and left and each transfer as a capsule`() = runTest(dispatcher) {
        val model = PlannerViewModel(TransitService(listOf(withTransfer, direct))) { morning }
        model.selectMode(TravelMode.TRANSIT)
        model.place(end)
        model.place(start)
        advanceUntilIdle()
        model.toggleConnection(0)
        val rail = withTransfer.legs[1]
        val tram = withTransfer.legs[3]
        assertEquals(
            listOf(
                MapStop(rail.points.first(), rail.lineColors()),
                MapStop(rail.points.last(), transfer = tram.points.first()),
                MapStop(tram.points.last(), tram.lineColors())
            ),
            model.state.value.mapStops
        )
        // Walks stay dotted; only a cycled stretch is drawn solid like its piece of the line band.
        assertEquals(listOf(false, false, false, false, false), model.state.value.mapLegs.map { it.cycled })
        model.toggleConnection(1)
        val ride = direct.legs[0]
        assertEquals(
            listOf(MapStop(ride.points.first(), ride.lineColors()), MapStop(ride.points.last(), ride.lineColors())),
            model.state.value.mapStops
        )
        model.selectMode(TravelMode.BICYCLE)
        assertTrue(model.state.value.mapStops.isEmpty())
    }

    @Test fun `a transfer is tight when less than three minutes are left besides the walk`() {
        assertTrue(Transfer(null, seconds = 240, walkSeconds = 120).tight())
        assertFalse(Transfer(null, seconds = 300, walkSeconds = 120).tight())
        assertFalse(Transfer(null, seconds = 180, walkSeconds = 0).tight())
        // The live times leave none at all.
        assertTrue(Transfer(null, seconds = -60, walkSeconds = 0).tight())
    }

    @Test fun `no connection is an explicit result, not an old one`() = runTest(dispatcher) {
        val service = TransitService(listOf(direct))
        val model = PlannerViewModel(service) { morning }
        model.selectMode(TravelMode.TRANSIT)
        model.place(end)
        model.place(start)
        advanceUntilIdle()
        assertEquals(listOf(direct), model.state.value.connections)
        service.answer = emptyList()
        model.plan()
        advanceUntilIdle()
        assertNull(model.state.value.connections)
        assertTrue(model.state.value.error!!.message.contains("Keine ÖPNV-Verbindung"))
        assertEquals(Recovery.CHANGE_TIME, model.state.value.error!!.recovery)
    }

    @Test fun `unexpected failure is offered as a retry and keeps mode, time and points`() = runTest(dispatcher) {
        var failure: Exception? = IllegalStateException("socket")
        val service = object : FakeService() {
            override suspend fun transitConnections(
                start: MapPoint,
                destination: MapPoint,
                time: java.time.ZonedDateTime,
                arriveBy: Boolean
            ): List<TransitConnection> {
                failure?.let { throw it }
                return listOf(direct)
            }
        }
        val model = PlannerViewModel(service) { morning }
        model.place(end)
        model.place(start)
        advanceUntilIdle()
        model.selectMode(TravelMode.TRANSIT)
        assertNull(model.chooseTime(TimeKind.DEPART, LocalDateTime.of(2026, 11, 19, 9, 15)))
        advanceUntilIdle()
        val failed = model.state.value
        assertEquals(Recovery.RETRY, failed.error?.recovery)
        assertFalse(failed.error!!.message.contains("Gebiet"))
        assertTrue(failed.mapLegs.isEmpty())
        assertEquals(TravelMode.TRANSIT, failed.mode)
        assertEquals(TimeKind.DEPART, failed.time.kind)
        assertEquals(Endpoint(start) to Endpoint(end), failed.start to failed.destination)
        failure = null
        model.plan()
        assertTrue(model.state.value.loading)
        assertNull(model.state.value.error)
        advanceUntilIdle()
        assertEquals(listOf(direct), model.state.value.connections)
    }

    @Test fun `a point outside the data is preselected so that only it gets replaced`() = runTest(dispatcher) {
        val far = MapPoint(48.137, 11.575)
        val model = PlannerViewModel(object : FakeService() {
            override suspend fun bicycleRoute(start: MapPoint, destination: MapPoint): BicycleRoute {
                if (destination == far) throw PlanningException("Das Ziel liegt außerhalb.", Recovery.CHANGE_DESTINATION)
                if (start == far) throw PlanningException("Der Start liegt außerhalb.", Recovery.CHANGE_START)
                return route
            }
        })
        model.place(far)
        model.place(start)
        advanceUntilIdle()
        assertEquals(Recovery.CHANGE_DESTINATION, model.state.value.error?.recovery)
        assertEquals(PointSelection.DESTINATION, model.state.value.selection)
        assertNull(model.state.value.route)
        model.place(end)
        advanceUntilIdle()
        assertEquals(Endpoint(start), model.state.value.start)
        assertEquals(route, model.state.value.route)
        assertNull(model.state.value.error)

        model.select(PointSelection.START)
        model.place(far)
        advanceUntilIdle()
        assertEquals(PointSelection.START, model.state.value.selection)
        model.select(PointSelection.START)
        model.place(start)
        advanceUntilIdle()
        assertEquals(Endpoint(end), model.state.value.destination)
        assertEquals(route, model.state.value.route)
    }

    @Test fun `a time outside the timetable keeps the points and a new time plans again`() = runTest(dispatcher) {
        val service = object : FakeService() {
            val times = mutableListOf<java.time.ZonedDateTime>()
            override suspend fun transitConnections(
                start: MapPoint,
                destination: MapPoint,
                time: java.time.ZonedDateTime,
                arriveBy: Boolean
            ): List<TransitConnection> {
                times += time
                if (time.year == 2027) throw PlanningException("Für diese Zeit liegt kein Sollfahrplan vor.", Recovery.CHANGE_TIME)
                return listOf(direct)
            }
        }
        val model = PlannerViewModel(service) { morning }
        model.selectMode(TravelMode.TRANSIT)
        assertNull(model.chooseTime(TimeKind.ARRIVE, LocalDateTime.of(2027, 2, 1, 9, 0)))
        model.place(end)
        model.place(start)
        advanceUntilIdle()
        assertEquals(Recovery.CHANGE_TIME, model.state.value.error?.recovery)
        assertEquals(PointSelection.DESTINATION, model.state.value.selection)
        assertNull(model.chooseTime(TimeKind.ARRIVE, LocalDateTime.of(2026, 11, 19, 9, 0)))
        advanceUntilIdle()
        assertNull(model.state.value.error)
        assertEquals(listOf(direct), model.state.value.connections)
        assertEquals(2, service.times.size)
    }

    @Test fun `late bicycle answer cannot replace transit results after a mode switch`() = runTest(dispatcher) {
        val model = PlannerViewModel(object : FakeService() {
            override suspend fun bicycleRoute(start: MapPoint, destination: MapPoint): BicycleRoute {
                withContext(NonCancellable) { delay(1000) }
                return route
            }
            override suspend fun transitConnections(
                start: MapPoint,
                destination: MapPoint,
                time: java.time.ZonedDateTime,
                arriveBy: Boolean
            ) = listOf(direct)
        }) { morning }
        model.place(end)
        model.place(start)
        runCurrent()
        model.selectMode(TravelMode.TRANSIT)
        advanceUntilIdle()
        assertNull(model.state.value.route)
        assertEquals(listOf(direct), model.state.value.connections)
    }

    @Test fun `planned departure and latest arrival reach the service in the region zone and keep both points`() = runTest(dispatcher) {
        val service = TransitService(listOf(direct))
        val model = PlannerViewModel(service) { morning }
        model.selectMode(TravelMode.TRANSIT)
        model.place(end)
        model.place(start)
        advanceUntilIdle()
        assertNull(model.chooseTime(TimeKind.DEPART, LocalDateTime.of(2026, 11, 19, 8, 30)))
        // Old connections disappear immediately; nothing from the previous time stays visible while loading.
        assertNull(model.state.value.connections)
        assertTrue(model.state.value.loading)
        advanceUntilIdle()
        val departAt = LocalDateTime.of(2026, 11, 19, 8, 30).atZone(PlanningZone)
        assertEquals(departAt, service.departures.last())
        assertEquals(PlanningZone, service.departures.last().zone)
        assertEquals(false, service.arriveBys.last())
        assertEquals(TransitTime.DepartAt(departAt), model.state.value.time)
        assertEquals(departAt, model.state.value.requestedAt)
        assertEquals("Abfahrt Do 19.11. 08:30", model.state.value.time.description())

        assertNull(model.chooseTime(TimeKind.ARRIVE, LocalDateTime.of(2026, 11, 19, 9, 0)))
        advanceUntilIdle()
        assertEquals(LocalDateTime.of(2026, 11, 19, 9, 0).atZone(PlanningZone), service.departures.last())
        assertEquals(true, service.arriveBys.last())
        assertEquals("Ankunft bis Do 19.11. 09:00", model.state.value.time.description())
        assertEquals(listOf(direct), model.state.value.connections)
        assertEquals(Endpoint(start), model.state.value.start)
        assertEquals(Endpoint(end), model.state.value.destination)
        // The bicycle route once with the points, transit for each time.
        assertEquals(List(4) { start to end }, service.routes)

        // The time choice survives a bicycle detour and new points.
        model.selectMode(TravelMode.BICYCLE)
        advanceUntilIdle()
        model.selectMode(TravelMode.TRANSIT)
        advanceUntilIdle()
        model.place(MapPoint(50.95, 6.97))
        advanceUntilIdle()
        assertEquals(true, service.arriveBys.last())
        assertEquals(LocalDateTime.of(2026, 11, 19, 9, 0).atZone(PlanningZone), service.departures.last())

        assertNull(model.chooseTime(TimeKind.NOW, LocalDateTime.of(2030, 1, 1, 0, 0)))
        advanceUntilIdle()
        assertEquals(morning, service.departures.last())
        assertEquals(false, service.arriveBys.last())
        assertEquals("Abfahrt jetzt", model.state.value.time.description())
    }

    @Test fun `a new time asks only transit again and swapping start and destination asks every mode again`() = runTest(dispatcher) {
        val service = TransitService(listOf(direct))
        val model = PlannerViewModel(service) { morning }
        model.place(end)
        model.place(start)
        advanceUntilIdle()
        assertEquals(List(2) { start to end }, service.routes)
        assertNull(model.chooseTime(TimeKind.ARRIVE, LocalDateTime.of(2026, 11, 18, 9, 0)))
        // The bicycle route stays while only transit loads again.
        assertNotNull(model.state.value.route)
        assertTrue(model.state.value.loading(TravelMode.TRANSIT))
        assertFalse(model.state.value.loading)
        advanceUntilIdle()
        assertEquals(3, service.routes.size)
        assertEquals(listOf(false, true), service.arriveBys)
        model.swapEndpoints()
        assertEquals(Endpoint(end), model.state.value.start)
        assertEquals(Endpoint(start), model.state.value.destination)
        assertNull(model.state.value.route)
        assertNull(model.state.value.connections)
        advanceUntilIdle()
        assertEquals(List(2) { end to start }, service.routes.drop(3))
        assertEquals(true, service.arriveBys.last())
        // The old start does not become a recent destination.
        assertEquals(listOf(Endpoint(end)), model.state.value.saved.recents)
    }

    @Test fun `late answers of every mode for the old direction are dropped after swapping`() = runTest(dispatcher) {
        val calls = mutableMapOf<TravelMode, Int>()
        suspend fun answer(mode: TravelMode): Int {
            val request = calls.merge(mode, 1, Int::plus)!!
            withContext(NonCancellable) { delay(if (request == 1) 1000 else 1) }
            return request
        }
        val model = PlannerViewModel(object : FakeService() {
            override suspend fun bicycleRoute(start: MapPoint, destination: MapPoint) =
                route.copy(meters = answer(TravelMode.BICYCLE).toDouble())
            override suspend fun carRoute(start: MapPoint, destination: MapPoint) = route.copy(meters = answer(TravelMode.CAR).toDouble())
            override suspend fun transitConnections(
                start: MapPoint,
                destination: MapPoint,
                time: java.time.ZonedDateTime,
                arriveBy: Boolean
            ) = if (answer(TravelMode.TRANSIT) == 1) listOf(direct) else listOf(noName)
        }) { morning }
        model.place(end)
        model.place(start)
        runCurrent()
        model.swapEndpoints()
        advanceUntilIdle()
        assertEquals(mapOf(TravelMode.BICYCLE to 2, TravelMode.CAR to 2, TravelMode.TRANSIT to 2), calls.toMap())
        assertEquals(2.0, model.state.value.routeAnswer(TravelMode.BICYCLE)!!.route!!.meters, 0.0)
        assertEquals(2.0, model.state.value.routeAnswer(TravelMode.CAR)!!.route!!.meters, 0.0)
        assertEquals(listOf(noName), model.state.value.connections)
    }

    @Test fun `the last used mode stays chosen for the next trip`() = runTest(dispatcher) {
        val service = TransitService(listOf(direct))
        val model = PlannerViewModel(service) { morning }
        model.place(end)
        model.place(start)
        advanceUntilIdle()
        model.selectMode(TravelMode.TRANSIT)
        assertEquals(listOf(direct), model.state.value.connections)
        model.reset()
        assertTrue(model.state.value.idle)
        assertEquals(TravelMode.TRANSIT, model.state.value.mode)
        assertNull(model.state.value.connections)
        // The next trip gets its own answer, so the list below can only come from planning it anew.
        val next = TransitConnection(at(9, 0), at(9, 25), listOf(leg("TRAM", null, null, at(9, 0), at(9, 25), line = "18")))
        service.answer = listOf(next)
        model.place(end)
        model.place(start)
        advanceUntilIdle()
        assertEquals(TravelMode.TRANSIT, model.state.value.mode)
        assertEquals(listOf(next), model.state.value.connections)
    }

    @Test fun `a mode without a route shows no duration and its own reason while the others keep theirs`() = runTest(dispatcher) {
        // The fake plans only by bicycle: transit and car are refused.
        val model = PlannerViewModel(FakeService()) { morning }
        model.place(end)
        model.place(start)
        advanceUntilIdle()
        assertEquals(300.0, model.state.value.seconds(TravelMode.BICYCLE)!!, 0.0)
        assertNull(model.state.value.seconds(TravelMode.TRANSIT))
        assertNull(model.state.value.seconds(TravelMode.CAR))
        assertFalse(model.state.value.loading(TravelMode.TRANSIT))
        assertEquals("ÖPNV ist an diesem Dienst nicht verfügbar.", model.state.value.error(TravelMode.TRANSIT)?.message)
        assertEquals(NO_CAR_SERVICE, model.state.value.error(TravelMode.CAR)?.message)
        assertNull(model.state.value.error)
        model.selectMode(TravelMode.CAR)
        assertEquals(NO_CAR_SERVICE, model.state.value.error?.message)
        assertNull(model.state.value.route)
    }

    @Test fun `the switch shows minutes and from an hour on hours with minutes`() {
        assertEquals("34 Min.", switchDuration(34 * 60.0, transit = true))
        assertEquals("6 Min.", switchDuration(5 * 60.0 + 1, transit = false))
        assertEquals("59 Min.", switchDuration(59 * 60.0 + 20, transit = true))
        assertEquals("1:32 Std.", switchDuration(92 * 60.0, transit = true))
        assertEquals("2:00 Std.", switchDuration(119 * 60.0 + 30, transit = false))
    }

    @Test fun `a time chosen before both points is used for the transit answer asked beside the route`() = runTest(dispatcher) {
        val service = TransitService(listOf(direct))
        val model = PlannerViewModel(service) { morning }
        assertNull(model.chooseTime(TimeKind.ARRIVE, LocalDateTime.of(2026, 11, 20, 18, 15)))
        assertTrue(service.departures.isEmpty())
        model.place(end)
        model.place(start)
        advanceUntilIdle()
        assertNotNull(model.state.value.route)
        assertEquals(LocalDateTime.of(2026, 11, 20, 18, 15).atZone(PlanningZone), service.departures.single())
        assertEquals(listOf(true), service.arriveBys)
        model.selectMode(TravelMode.TRANSIT)
        advanceUntilIdle()
        assertEquals(1, service.departures.size)
        assertEquals(listOf(direct), model.state.value.connections)
    }

    @Test fun `late answer of a previous time choice cannot overwrite the new results`() = runTest(dispatcher) {
        val first = TransitConnection(at(8, 2), at(9, 5), direct.legs)
        val model = PlannerViewModel(object : FakeService() {
            override suspend fun transitConnections(
                start: MapPoint,
                destination: MapPoint,
                time: java.time.ZonedDateTime,
                arriveBy: Boolean
            ): List<TransitConnection> {
                if (!arriveBy) {
                    withContext(NonCancellable) { delay(1000) }
                    return listOf(first)
                }
                return listOf(direct)
            }
        }) { morning }
        model.selectMode(TravelMode.TRANSIT)
        model.place(end)
        model.place(start)
        runCurrent()
        assertTrue(model.state.value.loading)
        model.chooseTime(TimeKind.ARRIVE, LocalDateTime.of(2026, 11, 18, 9, 30))
        advanceUntilIdle()
        assertEquals(listOf(direct), model.state.value.connections)
        assertEquals(LocalDateTime.of(2026, 11, 18, 9, 30).atZone(PlanningZone), model.state.value.requestedAt)
        assertFalse(model.state.value.loading)
    }

    @Test fun `nonexistent and repeated local times are refused instead of shifted or guessed`() = runTest(dispatcher) {
        val service = TransitService(listOf(direct))
        val model = PlannerViewModel(service) { morning }
        model.selectMode(TravelMode.TRANSIT)
        model.place(end)
        model.place(start)
        advanceUntilIdle()
        val requests = service.departures.size

        val gap = model.chooseTime(TimeKind.DEPART, LocalDateTime.of(2027, 3, 28, 2, 30))!!
        assertEquals(
            "Am So 28.03.2027 gibt es 02:00 bis 02:59 Uhr wegen der Umstellung auf Sommerzeit nicht. Bitte eine andere Uhrzeit wählen.",
            gap
        )
        val overlap = model.chooseTime(TimeKind.ARRIVE, LocalDateTime.of(2026, 10, 25, 2, 30))!!
        assertTrue(overlap.startsWith("Am So 25.10.2026 gibt es 02:00 bis 02:59 Uhr wegen der Umstellung auf Winterzeit zweimal."))
        advanceUntilIdle()
        assertEquals(requests, service.departures.size)
        assertEquals(TransitTime.Now, model.state.value.time)
        assertEquals(listOf(direct), model.state.value.connections)

        // The minutes right around both switches are unambiguous and keep their offset.
        assertNull(model.chooseTime(TimeKind.DEPART, LocalDateTime.of(2027, 3, 28, 3, 0)))
        advanceUntilIdle()
        assertEquals("+02:00", service.departures.last().offset.id)
        assertEquals(LocalDateTime.of(2027, 3, 28, 3, 0), service.departures.last().toLocalDateTime())
        assertNull(model.chooseTime(TimeKind.ARRIVE, LocalDateTime.of(2026, 10, 25, 1, 59)))
        advanceUntilIdle()
        assertEquals("+02:00", service.departures.last().offset.id)
        assertNull(model.chooseTime(TimeKind.ARRIVE, LocalDateTime.of(2026, 10, 25, 3, 0)))
        advanceUntilIdle()
        assertEquals("+01:00", service.departures.last().offset.id)
    }

    @Test fun `now inside the repeated autumn hour is requested conservatively`() {
        val zone = PlanningZone
        val summer = java.time.ZonedDateTime.ofStrict(LocalDateTime.of(2026, 10, 25, 2, 30), java.time.ZoneOffset.ofHours(2), zone)
        val winter = java.time.ZonedDateTime.ofStrict(LocalDateTime.of(2026, 10, 25, 2, 30), java.time.ZoneOffset.ofHours(1), zone)
        assertEquals(LocalDateTime.of(2026, 10, 25, 2, 30), requestLocalTime(summer, arriveBy = false))
        // OTP would read 02:30 as summer time, an hour too early: depart from the first unambiguous minute instead.
        assertEquals(LocalDateTime.of(2026, 10, 25, 3, 0), requestLocalTime(winter, arriveBy = false))
        assertEquals(LocalDateTime.of(2026, 10, 25, 2, 30), requestLocalTime(winter, arriveBy = true))
        // Instants given in another zone are sent as local time of the region, without seconds.
        val utc = java.time.ZonedDateTime.of(2026, 11, 18, 23, 30, 45, 0, java.time.ZoneOffset.UTC)
        assertEquals(LocalDateTime.of(2026, 11, 19, 0, 30), requestLocalTime(utc, arriveBy = false))
    }

    @Test fun `results are marked relative to the chosen date across midnight`() {
        val chosen = LocalDateTime.of(2026, 11, 19, 0, 10).atZone(PlanningZone).toInstant()
        // Latest arrival shortly after midnight: a departure the evening before is marked as the previous day.
        assertEquals("23:40 (-1)", clock(at(23, 40), chosen))
        assertEquals("00:05", clock(at(0, 5, plusDays = 1), chosen))
        // Departure late in the evening: the arrival after midnight is marked as the next day.
        assertEquals("00:20 (+1)", clock(at(0, 20, plusDays = 1), at(23, 50)))
        assertEquals(
            "Abfahrt Do 31.12. 23:50",
            TransitTime.DepartAt(LocalDateTime.of(2026, 12, 31, 23, 50).atZone(PlanningZone)).description()
        )
        assertEquals("Fr 01.01.2027", dayLabel(java.time.LocalDate.of(2027, 1, 1), year = true))
    }

    @Test fun `the button above the list names the time in short and another day than today`() {
        val today = morning.toLocalDate()
        assertEquals("Ab jetzt", TransitTime.Now.label(today))
        assertEquals("Ab 08:30", TransitTime.DepartAt(morning.withHour(8).withMinute(30)).label(today))
        assertEquals("An 18:00", TransitTime.ArriveBy(morning.withHour(18)).label(today))
        assertEquals("Ab morgen 07:55", TransitTime.DepartAt(LocalDateTime.of(2026, 11, 19, 7, 55).atZone(PlanningZone)).label(today))
        assertEquals("An Fr 20.11. 07:55", TransitTime.ArriveBy(LocalDateTime.of(2026, 11, 20, 7, 55).atZone(PlanningZone)).label(today))
        assertEquals(
            "Ankunft bis Do 19.11. 07:55",
            TransitTime.ArriveBy(LocalDateTime.of(2026, 11, 19, 7, 55).atZone(PlanningZone)).description()
        )
    }

    @Test fun `the line band has a pill per ride and cycled stretch and dots for walks that take the waiting along`() {
        // Walk 8 min, RB 26 30 min, walk 5 min plus 4 min waiting, tram 18 9 min, walk 7 min.
        assertEquals(
            listOf(null to 8, "RB 26" to 30, null to 9, "18" to 9, null to 7),
            withTransfer.bandPieces().map { it.leg?.lineLabel to (it.seconds / 60).toInt() }
        )
        // A wait at the stop without walking is no piece: bicycle 10 min, RE 5 13 min, walk 4 min.
        assertEquals(
            listOf("BICYCLE" to 10, "RAIL" to 13, null to 4),
            quickBikeAndRide.bandPieces().map {
                it.leg?.mode to (it.seconds / 60).toInt()
            }
        )
        assertEquals(listOf("16" to 41), direct.bandPieces().map { it.leg?.lineLabel to (it.seconds / 60).toInt() })
        val onFoot = TransitConnection(at(8, 0), at(8, 20), listOf(leg("WALK", null, null, at(8, 0), at(8, 20))))
        assertEquals(listOf(BandPiece(null, 20 * 60L)), onFoot.bandPieces())
    }

    @Test fun `band widths follow the durations and a pill never gets narrower than its number`() {
        assertEquals(listOf(10, 30, 60), bandWidths(listOf(10L, 30L, 60L), listOf(0, 0, 0), 100))
        // The short ride keeps the width of its number, the others share the rest in proportion.
        assertEquals(listOf(30, 35, 35), bandWidths(listOf(1L, 50L, 50L), listOf(30, 0, 0), 100))
        // Rounding never loses a pixel.
        val widths = bandWidths(listOf(480L, 1_800L, 540L, 540L, 420L), listOf(12, 40, 12, 28, 12), 301)
        assertEquals(301, widths.sum())
        assertTrue("RB 26 (30 min) is the longest: $widths", widths[1] == widths.max())
        assertTrue("$widths", widths[1] > 3 * widths[3])
        // Nothing fits: the minimums stand, the band clips.
        assertEquals(listOf(60, 60), bandWidths(listOf(1L, 1L), listOf(60, 60), 100))
        assertEquals(listOf(50, 50), bandWidths(listOf(0L, 0L), listOf(0, 0), 100))
    }

    @Test fun `a row says how punctual it runs, how it is travelled and which connection the live times endanger`() {
        assertNull(withTransfer.punctuality())
        val delayed = withTransfer.copy(
            legs = withTransfer.legs.map {
                if (it.walking) it else it.copy(departureDelay = 0, arrivalDelay = 120)
            },
            live = true
        )
        assertEquals(Punctuality("+2 Min.", late = true), delayed.punctuality())
        val onTime = withTransfer.copy(
            legs = withTransfer.legs.mapIndexed { index, leg ->
                if (index == 1) {
                    leg.copy(
                        departureDelay = 10,
                        arrivalDelay = -20
                    )
                } else {
                    leg
                }
            },
            live = true
        )
        assertEquals(Punctuality("pünktlich", late = false), onTime.punctuality())
        val cancelled = onTime.copy(legs = onTime.legs.mapIndexed { index, leg -> if (index == 3) leg.copy(cancelled = true) else leg })
        assertNull(cancelled.punctuality())

        assertEquals("direkt", direct.wayNote())
        assertNull(withTransfer.wayNote())
        assertEquals("mit dem Rad", quickBikeAndRide.wayNote())
        assertEquals("mit Leihrad", quickRental.wayNote())
        assertEquals("zu Fuß", TransitConnection(at(8, 0), at(8, 20), listOf(leg("WALK", null, null, at(8, 0), at(8, 20)))).wayNote())

        assertNull(withTransfer.endangeredConnection())
        // RB 26 arrives 8:46 instead of 8:40; with 5 minutes on foot the tram at 8:49 is out of reach.
        val late = withTransfer.copy(
            legs = withTransfer.legs.mapIndexed { index, leg ->
                if (index == 1) {
                    leg.copy(
                        arrival = at(8, 46),
                        arrivalDelay = 360
                    )
                } else {
                    leg
                }
            },
            live = true
        )
        assertEquals("18", late.endangeredConnection()?.lineLabel)
    }

    @Test fun `the list holds a place for bike and ride while it is asked and the map strip keeps the connection last tapped`() =
        runTest(dispatcher) {
            val gate = CompletableDeferred<Unit>()
            val service = object : FakeService() {
                override suspend fun transitConnections(
                    start: MapPoint,
                    destination: MapPoint,
                    time: java.time.ZonedDateTime,
                    arriveBy: Boolean
                ) = listOf(direct, noName)
                override suspend fun bikeAndRideConnections(
                    start: MapPoint,
                    destination: MapPoint,
                    time: java.time.ZonedDateTime,
                    arriveBy: Boolean
                ): List<TransitConnection> {
                    gate.await()
                    return listOf(quickBikeAndRide)
                }
            }
            val model = PlannerViewModel(service) { morning }
            model.selectMode(TravelMode.TRANSIT)
            model.place(end)
            model.place(start)
            advanceUntilIdle()
            assertTrue(model.state.value.bikeAndRideLoading)
            assertFalse(model.state.value.rentalLoading)
            assertNull(model.state.value.suggestion)
            assertEquals(direct, model.state.value.shownConnection)
            // Opened and closed again, the second connection stays on the map.
            model.toggleConnection(1)
            model.toggleConnection(1)
            assertNull(model.state.value.expanded)
            assertEquals(noName, model.state.value.shownConnection)
            gate.complete(Unit)
            advanceUntilIdle()
            assertFalse(model.state.value.bikeAndRideLoading)
            assertEquals(quickBikeAndRide, model.state.value.suggestion)
            // The rows above stay as they were.
            assertEquals(listOf(direct, noName), model.state.value.connections)
            assertEquals(noName, model.state.value.shownConnection)
            // A new time starts over with the first connection.
            assertNull(model.chooseTime(TimeKind.DEPART, LocalDateTime.of(2026, 11, 18, 9, 0)))
            advanceUntilIdle()
            assertEquals(direct, model.state.value.shownConnection)
            assertFalse(model.state.value.bikeAndRideLoading)
        }

    @Test fun `summary counts transfers and walking only from the given legs`() {
        assertEquals(1, withTransfer.transfers)
        assertEquals(750.0, withTransfer.walkMeters, 0.0)
        assertEquals(20 * 60L, withTransfer.walkSeconds)
        assertEquals(63 * 60L, withTransfer.seconds)
        val transfer = withTransfer.transferAfter(withTransfer.legs[1])!!
        assertEquals(cologneHbf, transfer.at)
        assertEquals(9 * 60L, transfer.seconds)
        assertEquals(5 * 60L, transfer.walkSeconds)
        assertNull(withTransfer.transferAfter(withTransfer.legs[3]))
        assertEquals(0, direct.transfers)
    }

    @Test fun `missing short line names fall back to real data and never get invented`() {
        assertEquals("RB 26", withTransfer.legs[1].lineLabel)
        assertEquals("18", withTransfer.legs[3].lineLabel)
        assertEquals("Rhein-Express", leg("RAIL", null, null, at(8, 0), at(9, 0), lineName = "Rhein-Express").lineLabel)
        assertEquals("Zug", noName.legs[0].lineLabel)
        assertEquals("Bonn UN Campus · Gleis 1", unCampus.label("RAIL"))
        assertEquals("Bonn ZOB · Steig C3", TransitStop("Bonn ZOB", "C3").label("BUS"))
        assertEquals("Köln Hbf (Gleis 9)", TransitStop("Köln Hbf (Gleis 9)", "9").label("RAIL"))
    }

    @Test fun `live delays are rounded to minutes and the card names the largest one`() {
        assertEquals("+4 Min.", delayLabel(240))
        assertEquals("−1 Min.", delayLabel(-60))
        assertNull(delayLabel(29))
        assertNull(withTransfer.liveSummary())
        val delayed = withTransfer.copy(
            legs = withTransfer.legs.map {
                if (it.walking) it else it.copy(departureDelay = 0, arrivalDelay = 120)
            },
            live = true
        )
        assertEquals("Live: bis +2 Min.", delayed.liveSummary())
        val onTime = withTransfer.copy(
            legs = withTransfer.legs.mapIndexed { index, leg ->
                if (index == 1) {
                    leg.copy(
                        departureDelay = 10,
                        arrivalDelay = -20
                    )
                } else {
                    leg
                }
            },
            live = true
        )
        assertEquals("Live: pünktlich (nicht für alle Fahrten)", onTime.liveSummary())
        assertTrue(onTime.legs[1].live)
        assertFalse(onTime.legs[3].live)
    }

    @Test fun `a cancelled ride is named on the card and never costs a running connection its place`() {
        val gone = withTransfer.copy(
            legs = withTransfer.legs.mapIndexed { index, leg -> if (index == 3) leg.copy(cancelled = true) else leg },
            live = true
        )
        assertTrue(gone.cancelled)
        assertEquals("Fällt aus: 18", gone.liveSummary())
        val allGone = direct.copy(legs = direct.legs.map { it.copy(cancelled = true) })
        assertEquals("Fällt aus", allGone.liveSummary())
        assertFalse(withTransfer.cancelled)
        val list = listOf(withTransfer, gone, direct, allGone, noName, withTransfer)
        assertEquals(listOf(withTransfer, gone, direct, allGone, noName), list.atMostThreeRunning())
    }

    @Test fun `times are shown in the region's zone and mark the next day`() {
        assertEquals("08:02", clock(at(8, 2)))
        assertEquals("00:15 (+1)", clock(at(0, 15, plusDays = 1), at(23, 40)))
        // Across the switch to winter time the local clock is still correct.
        val octoberNight = LocalDateTime.of(2026, 10, 25, 2, 30).atZone(PlanningZone).toInstant()
        assertEquals("02:30", clock(octoberNight))
        assertEquals("63 Min.", minutes(withTransfer.seconds))
    }

    @Test fun `station, platform and building hits are distinguishable`() {
        assertEquals("Bahnhof", placeKind("railway", "station"))
        assertEquals("Bahnsteig", placeKind("railway", "platform"))
        assertEquals("Bahnsteig", placeKind("public_transport", "platform"))
        assertEquals("Bussteig", placeKind("highway", "platform"))
        assertEquals("Gebäude", placeKind("building", "yes"))
        assertEquals("Adresse", placeKind("place", "house"))
        assertEquals("Ort", placeKind("unknown", "thing"))
    }

    @Test fun `own endpoint permits HTTPS and only local cleartext addresses`() {
        assertEquals("https://maps.example", validateEndpoint("https://maps.example/"))
        assertEquals("http://127.0.0.1:18750", validateEndpoint("http://127.0.0.1:18750"))
        listOf(
            "http://maps.example",
            "https://name:password@maps.example",
            "https://maps.example/route",
            "file:///tmp/a",
            "https://maps.example?key=x"
        ).forEach {
            assertTrue(runCatching { validateEndpoint(it) }.isFailure)
        }
    }

    @Test fun `adb reverse hint appears only in debug builds`() {
        assertTrue("adb reverse" in endpointHint(debug = true))
        assertTrue("127.0.0.1:18750" in endpointHint(debug = true))
        assertFalse("adb" in endpointHint(debug = false))
        assertFalse("127.0.0.1" in endpointHint(debug = false))
        assertTrue("HTTPS" in endpointHint(debug = false))
    }

    @Test fun `only chosen destinations become recents, newest first, without duplicates and capped`() = runTest(dispatcher) {
        val store = MemoryDestinationStore()
        val model = PlannerViewModel(FakeService(), destinations = store)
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
        val model = PlannerViewModel(service, destinations = MemoryDestinationStore(SavedDestinations(favorites = listOf(home))))
        model.place(end)
        model.chooseSaved(home, PointSelection.START)
        advanceUntilIdle()
        assertEquals(home, model.state.value.start)
        assertEquals(Endpoint(end), model.state.value.destination)
        assertEquals(listOf(home.point to end), service.routes)
    }

    @Test fun `a favourite is saved explicitly, planned like a hit after a restart and removable`() = runTest(dispatcher) {
        val store = MemoryDestinationStore()
        val first = PlannerViewModel(FakeService(), destinations = store)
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
        val restarted = PlannerViewModel(service, destinations = store)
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
        assertEquals(SavedDestinations(), PlannerViewModel(FakeService(), destinations = store).state.value.saved)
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
        val source = object : LocationSource {
            override fun access() = LocationAccess.PRECISE
            override suspend fun currentFix() = LocationOutcome.NoFix
            override fun fixes() = fixes.onSubscription { listening++ }.onCompletion { listening-- }
        }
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
        val model = PlannerViewModel(service, destinations = store) { morning }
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
