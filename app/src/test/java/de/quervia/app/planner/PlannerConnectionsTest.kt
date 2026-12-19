package de.quervia.app.planner

import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.DataStatus
import de.quervia.app.data.MapPoint
import de.quervia.app.data.NO_CAR_SERVICE
import de.quervia.app.data.NO_CONNECTION
import de.quervia.app.data.PlanningException
import de.quervia.app.data.Recovery
import de.quervia.app.transit.PageDirection
import de.quervia.app.transit.PlanningZone
import de.quervia.app.transit.TimeKind
import de.quervia.app.transit.Transfer
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.TransitTime
import de.quervia.app.transit.TravelMode
import de.quervia.app.transit.description
import de.quervia.app.transit.kind
import de.quervia.app.transit.lineColors
import de.quervia.app.transit.tight
import java.time.LocalDateTime
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
internal class PlannerConnectionsTest : PlannerTestBase() {
    @Test fun `service live status applies only until there is a connection to judge`() {
        val service = DataStatus(false, "r1", null, null, null, null, realtime = true)
        val state = PlannerState(dataStatus = service, connections = emptyList())
        assertTrue(state.live)
        assertFalse(state.copy(dataStatus = service.copy(realtime = false)).live)
        val trip = ride(at(8, 20), at(9, 1), "16", "a")
        assertFalse(state.copy(connections = listOf(trip.copy(live = false))).live)
        assertTrue(state.copy(dataStatus = null, connections = listOf(trip.copy(live = true))).live)
    }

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
        // The test ride has only its two ends, no track shape: a thin straight line in its colour.
        assertEquals(
            listOf(MapLeg(direct.legs[0].points, street = false, line = direct.legs[0].lineColors(), look = RouteLook.SCHEMATIC)),
            model.state.value.mapLegs
        )
        model.toggleConnection(0)
        assertEquals(withTransfer, model.state.value.openConnection)
        assertEquals(listOf(true, false, true, false, true), model.state.value.mapLegs.map { it.street })
        model.toggleConnection(0)
        assertNull(model.state.value.expanded)
        // Closed again, the map draws the connection the transit field stands for: the quickest, the train without a name.
        assertEquals(noName.legs.map { it.points to it.onStreet }, model.state.value.mapLegs.map { it.points to it.street })
        model.toggleConnection(7)
        assertNull(model.state.value.expanded)
        // New points: old connections and the open one never stay attached to the new request.
        model.toggleConnection(2)
        model.place(MapPoint(50.95, 6.97))
        assertNull(model.state.value.connections)
        assertNull(model.state.value.expanded)
    }

    @Test fun `back from the chosen trip returns to the list and the map draws the marked connection again`() = runTest(dispatcher) {
        val model = PlannerViewModel(TransitService(listOf(withTransfer, direct, noName))) { morning }
        model.selectMode(TravelMode.TRANSIT)
        model.place(end)
        model.place(start)
        advanceUntilIdle()
        // The quickest connection of the page stands on the transit field, its row is marked and the map draws it.
        assertEquals(noName, model.state.value.fieldConnection)
        assertEquals(40 * 60.0, model.state.value.seconds(TravelMode.TRANSIT)!!, 0.0)
        assertEquals(noName, model.state.value.shownConnection)
        model.toggleConnection(1)
        assertEquals(direct, model.state.value.openConnection)
        // The test ride has only its two ends, no track shape: a thin straight line in its colour.
        assertEquals(
            listOf(MapLeg(direct.legs[0].points, street = false, line = direct.legs[0].lineColors(), look = RouteLook.SCHEMATIC)),
            model.state.value.mapLegs
        )
        model.closeConnection()
        assertNull(model.state.value.expanded)
        // The mark does not move to the tapped row; the map draws the marked connection again.
        assertEquals(noName, model.state.value.fieldConnection)
        assertEquals(noName, model.state.value.shownConnection)
        assertEquals(noName.legs.map { it.points to it.onStreet }, model.state.value.mapLegs.map { it.points to it.street })
    }

    @Test fun `the map marks where rides are boarded and left and each transfer from one stop to the next`() = runTest(dispatcher) {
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
                MapStop(rail.points.last(), rail.lineColors(), transfer = MapStop(tram.points.first(), tram.lineColors())),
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
                if (time.year == 2027) throw PlanningException("Für diese Zeit liegt kein Fahrplan vor.", Recovery.CHANGE_TIME)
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
        val next = TransitConnection(at(9, 0), at(9, 25), listOf(leg("TRAM", null, null, at(9, 0)..at(9, 25), line = "18")))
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
        assertEquals("Dieser Server bietet keine Fahrpläne an. Wähle Rad oder Auto.", model.state.value.error(TravelMode.TRANSIT)?.message)
        assertEquals(NO_CAR_SERVICE, model.state.value.error(TravelMode.CAR)?.message)
        assertNull(model.state.value.error)
        model.selectMode(TravelMode.CAR)
        assertEquals(NO_CAR_SERVICE, model.state.value.error?.message)
        assertNull(model.state.value.route)
    }
}
