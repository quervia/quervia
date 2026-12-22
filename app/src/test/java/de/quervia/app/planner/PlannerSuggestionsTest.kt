package de.quervia.app.planner

import de.quervia.app.data.DataStatus
import de.quervia.app.data.LocationOutcome
import de.quervia.app.data.MapPoint
import de.quervia.app.data.MemoryTransitPreferences
import de.quervia.app.data.NO_CONNECTION
import de.quervia.app.data.NO_REGIONAL_CONNECTION
import de.quervia.app.data.NO_RENTAL
import de.quervia.app.data.PlanningException
import de.quervia.app.data.PlanningProblem
import de.quervia.app.data.Recovery
import de.quervia.app.data.cyclingFaster
import de.quervia.app.data.preciseSource
import de.quervia.app.guidance.NavigationSession
import de.quervia.app.transit.PageDirection
import de.quervia.app.transit.TimeKind
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.TransitLeg
import de.quervia.app.transit.TransitStop
import de.quervia.app.transit.TransitTime
import de.quervia.app.transit.TravelMode
import de.quervia.app.transit.clock
import de.quervia.app.transit.fasterBikeAndRide
import de.quervia.app.transit.modeLabel
import de.quervia.app.transit.quickestBikeAndRide
import de.quervia.app.transit.quickestRental
import de.quervia.app.transit.transferAfter
import de.quervia.app.transit.wayNote
import java.time.LocalDateTime
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
internal class PlannerSuggestionsTest : PlannerTestBase() {
    @Test fun `bike departure keeps its place and the map choice across overlapping pages`() {
        val first = PlannerState(connections = listOf(direct), fieldConnection = direct, bikeAndRide = quickBikeAndRide)
        val later = first.withPage(PageDirection.LATER, listOf(direct, noName))
        val earlier = later.withPage(PageDirection.EARLIER, listOf(withTransfer, direct))
        assertEquals(listOf(quickBikeAndRide, direct), first.departureRows().map { it.value })
        assertEquals(listOf(quickBikeAndRide, direct, noName), later.departureRows().map { it.value })
        assertEquals(listOf(withTransfer, quickBikeAndRide, direct, noName), earlier.departureRows().map { it.value })
        assertEquals(direct, earlier.shownConnection)
        earlier.departureRows().forEach { (index, trip) -> assertEquals(trip, earlier.connectionAt(index)) }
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
        // The map above the list draws the connection the transit field stands for until one is opened.
        assertEquals(noName.legs.map { it.points to it.onStreet }, model.state.value.mapLegs.map { it.points to it.street })
        model.selectMode(TravelMode.BICYCLE)
        advanceUntilIdle()
        assertEquals(listOf(withTransfer, direct, noName), model.state.value.connections)
        assertNotNull(model.state.value.route)
        // One bicycle route and one transit search, nothing more for the switches.
        assertEquals(2, service.routes.size)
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
        val model = PlannerViewModel(service, stores = PlannerStores(transit = preferences)) { morning }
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
        val restarted = PlannerViewModel(object : FakeService() {}, stores = PlannerStores(transit = preferences)) { morning }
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
                leg("WALK", null, null, at(8, 4)..at(8, 5)),
                leg("BICYCLE", null, null, at(8, 5)..at(8, 22)).copy(meters = 4_400.0, rental = kvb),
                leg("WALK", null, null, at(8, 22)..at(8, 23))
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
        val quicker = TransitConnection(at(9, 0), at(9, 25), listOf(leg("TRAM", null, null, at(9, 0)..at(9, 25), line = "18")))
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
            val later = TransitConnection(at(9, 5), at(9, 20), listOf(leg("BUS", ebertplatz, null, at(9, 5)..at(9, 20), line = "140")))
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
            val source = preciseSource(kotlinx.coroutines.flow.emptyFlow<LocationOutcome>())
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
                "Mit dem Rad direkt bist du schneller am Ziel (7 Min., 2,1 km) als mit jeder Verbindung mit Rad und ÖPNV. " +
                    "Modus Fahrrad wählen.",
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
}
