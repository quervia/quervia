package de.quervia.app.planner

import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.DataStatus
import de.quervia.app.data.LocationAccess
import de.quervia.app.data.LocationOutcome
import de.quervia.app.data.LocationSource
import de.quervia.app.data.MapPoint
import de.quervia.app.data.Place
import de.quervia.app.data.PlanningException
import de.quervia.app.data.PlanningService
import de.quervia.app.transit.PlanningZone
import de.quervia.app.transit.Rental
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.TransitLeg
import de.quervia.app.transit.TransitStop
import java.time.Instant
import java.time.LocalDateTime
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before

/** Fixtures shared by the planner tests: points, places, connections and fake services. */
@OptIn(ExperimentalCoroutinesApi::class)
internal abstract class PlannerTestBase {
    protected val dispatcher = StandardTestDispatcher()

    protected val start = MapPoint(50.943, 6.958)

    protected val end = MapPoint(50.937, 6.974)

    protected val route = BicycleRoute(listOf(start, end), 2000.0, 600.0)

    protected val station = Place("Bonn Hauptbahnhof", "Zentrum, Bonn", "Bahnhof", MapPoint(50.7319, 7.0973))

    protected val platform = Place("Gleis 1", "Zentrum, Bonn", "Bahnsteig", MapPoint(50.7317, 7.0969))

    protected val building = Place("Bahnhofsgebäude", "Zentrum, Bonn", "Gebäude", MapPoint(50.7321, 7.0975))

    protected val amHofNorth = Place("Am Hof 1", "Altstadt-Nord, Köln", "Adresse", MapPoint(50.9394, 6.9583))

    protected val amHofPorz = Place("Am Hof 1", "Porz, Köln", "Adresse", MapPoint(50.8790, 7.0560))

    protected open inner class FakeService : PlanningService {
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

    protected class FakeLocation(var outcome: LocationOutcome, val delayMs: Long = 0, var access: LocationAccess = LocationAccess.PRECISE) :
        LocationSource {
        var fixes = 0
        override fun access() = access
        override suspend fun currentFix(): LocationOutcome {
            fixes++
            if (delayMs > 0) withContext(NonCancellable) { delay(delayMs) }
            return outcome
        }
    }

    protected class StartLocation(val access: LocationAccess, val last: MapPoint?) : LocationSource {
        val asked = mutableListOf<Long>()
        override fun access() = access
        override suspend fun currentFix(): LocationOutcome = LocationOutcome.NoFix
        override fun lastPosition(maxAgeMs: Long): MapPoint? {
            asked += maxAgeMs
            return last
        }
    }

    protected inner class RoughService(val place: MapPoint?, val delayMs: Long = 0) : FakeService() {
        var asked = 0
        override suspend fun roughLocation(): MapPoint? {
            asked++
            delay(delayMs)
            return place
        }
    }

    protected val morning = LocalDateTime.of(2026, 11, 18, 8, 0).atZone(PlanningZone)

    protected fun at(hour: Int, minute: Int, plusDays: Long = 0): Instant =
        morning.plusDays(plusDays).withHour(hour).withMinute(minute).toInstant()

    protected val unCampus = TransitStop("Bonn UN Campus", "1")

    protected val cologneHbf = TransitStop("Köln Hbf", null)

    protected val dom = TransitStop("Köln Dom/Hbf (U)", "1")

    protected fun leg(mode: String, from: TransitStop?, to: TransitStop?, time: ClosedRange<Instant>, line: String? = null) =
        TransitLeg(mode, line, null, null, null, from, to, time.start, time.endInclusive, 250.0, listOf(start, end))

    protected val withTransfer = TransitConnection(
        at(8, 2),
        at(9, 5),
        listOf(
            leg("WALK", null, unCampus, at(8, 2)..at(8, 10)),
            leg("RAIL", unCampus, cologneHbf, at(8, 10)..at(8, 40)).copy(tripName = "RB 26"),
            leg("WALK", cologneHbf, dom, at(8, 40)..at(8, 45)),
            leg("TRAM", dom, null, at(8, 49)..at(8, 58), line = "18"),
            leg("WALK", null, null, at(8, 58)..at(9, 5))
        )
    )

    protected val direct = TransitConnection(at(8, 20), at(9, 1), listOf(leg("TRAM", null, null, at(8, 20)..at(9, 1), line = "16")))

    protected val noName = TransitConnection(at(8, 30), at(9, 10), listOf(leg("RAIL", null, null, at(8, 30)..at(9, 10))))

    protected open inner class TransitService(var answer: List<TransitConnection>) : FakeService() {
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

    protected val bikeAndRide = TransitConnection(
        at(7, 50),
        at(8, 40),
        listOf(
            leg("BICYCLE", null, cologneHbf, at(7, 50)..at(8, 2)).copy(meters = 3_200.0),
            leg("RAIL", cologneHbf, unCampus, at(8, 10)..at(8, 35)).copy(tripName = "RE 5"),
            leg("WALK", unCampus, null, at(8, 35)..at(8, 40))
        )
    )

    // 30 minutes against 41 for [direct].
    protected val quickBikeAndRide = TransitConnection(
        at(8, 5),
        at(8, 35),
        listOf(
            leg("BICYCLE", null, cologneHbf, at(8, 5)..at(8, 15)).copy(meters = 2_600.0),
            leg("RAIL", cologneHbf, unCampus, at(8, 18)..at(8, 31)).copy(tripName = "RE 5"),
            leg("WALK", unCampus, null, at(8, 31)..at(8, 35))
        )
    )

    protected inner class BikeAndRideService(var answer: List<TransitConnection>) : FakeService() {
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

    // 28 minutes against 41 for [direct]: on foot to the rental station, by rental bicycle to the stop, then the train.
    protected val kvb = Rental("KVB Rad", "Hansaring", "Köln Hbf Breslauer Platz")

    protected val quickRental = TransitConnection(
        at(8, 4),
        at(8, 32),
        listOf(
            leg("WALK", null, null, at(8, 4)..at(8, 6)),
            leg("BICYCLE", null, null, at(8, 6)..at(8, 12)).copy(meters = 1_900.0, rental = kvb),
            leg("WALK", null, cologneHbf, at(8, 12)..at(8, 15)),
            leg("RAIL", cologneHbf, unCampus, at(8, 18)..at(8, 28)).copy(tripName = "RE 5"),
            leg("WALK", unCampus, null, at(8, 28)..at(8, 32))
        )
    )

    protected inner class RentalService(var answer: List<TransitConnection>, rental: Boolean = true) : FakeService() {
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

    protected fun ride(departure: Instant, arrival: Instant, line: String, trip: String) = TransitConnection(
        departure,
        arrival,
        listOf(leg("TRAM", null, null, departure..arrival, line).copy(trip = trip, serviceDate = "2026-11-18"))
    )
}
