package de.quervia.app.data

import android.app.Application
import de.quervia.app.guidance.RouteStep
import de.quervia.app.guidance.Turn
import de.quervia.app.guidance.Way
import de.quervia.app.planner.Endpoint
import de.quervia.app.transit.LineColors
import de.quervia.app.transit.PassedStop
import de.quervia.app.transit.PlanningZone
import de.quervia.app.transit.Rental
import de.quervia.app.transit.TransitStop
import de.quervia.app.transit.TripRef
import de.quervia.app.transit.TripStatus
import de.quervia.app.transit.kind
import de.quervia.app.transit.lineColors
import de.quervia.app.transit.liveSummary
import de.quervia.app.transit.planningTime
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URI
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The app's real HTTP adapter against a stand-in gateway that answers with fixed status lines; Robolectric supplies
 * Android's own org.json, which plain local unit tests lack. The requests go through the JDK's HttpURLConnection, not
 * Android's, and the app's network security config (cleartext only to loopback) is not applied here.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class GatewayAnswersTest {
    private val socket = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
    private val answers = ConcurrentLinkedQueue<String>()
    private val requests = ConcurrentLinkedQueue<String>()

    init {
        thread(isDaemon = true) {
            while (!socket.isClosed) {
                val client = runCatching { socket.accept() }.getOrNull() ?: break
                client.use {
                    val input = it.getInputStream()
                    val head = StringBuilder()
                    while (!head.endsWith("\r\n\r\n")) head.append(input.read().takeIf { byte -> byte >= 0 }?.toChar() ?: break)
                    val length = Regex("Content-Length: *(\\d+)", RegexOption.IGNORE_CASE).find(head)?.groupValues?.get(1)?.toInt() ?: 0
                    val body = ByteArray(length)
                    java.io.DataInputStream(input).readFully(body)
                    requests += String(body, Charsets.UTF_8)
                    it.getOutputStream().write(answers.poll()!!.toByteArray())
                }
            }
        }
    }

    @After fun close() = socket.close()

    private fun answer(status: String, body: String, vararg headers: String) {
        answers += "HTTP/1.1 $status\r\nContent-Type: application/json\r\nContent-Length: ${body.toByteArray().size}\r\n" +
            headers.joinToString("") { "$it\r\n" } + "Connection: close\r\n\r\n$body"
    }

    @Test fun cancellationClosesOffTheCallingThreadEvenIfTheTransportThrows() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val closed = CountDownLatch(1)
        val closingThread = CompletableDeferred<Thread>()
        val transport = object : HttpURLConnection(URI("http://127.0.0.1").toURL()) {
            override fun connect() = Unit
            override fun usingProxy() = false
            override fun disconnect() {
                if (closingThread.complete(Thread.currentThread())) {
                    closed.countDown()
                    error("already closed")
                }
            }
        }
        val request = launch(Dispatchers.IO) {
            transport.cancellable {
                started.complete(Unit)
                check(closed.await(5, TimeUnit.SECONDS))
            }
        }
        started.await()
        request.cancel()
        request.join()
        assertTrue(request.isCancelled)
        assertNotSame(Thread.currentThread(), closingThread.await())
    }

    @Test fun cancellingASearchClosesTheConnectionBeforeTheGatewayResponds() = runBlocking {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 5000
            val service = HttpPlanningService("http://127.0.0.1:${server.localPort}")
            val search = launch(Dispatchers.IO) { service.search("Dom") }
            server.accept().use { client ->
                client.soTimeout = 5000
                val input = client.getInputStream().bufferedReader()
                val headers = generateSequence { input.readLine() }.takeWhile { it.isNotEmpty() }.toList()
                val length = headers.first { it.startsWith("Content-Length:", true) }.substringAfter(':').trim().toInt()
                repeat(length) { check(input.read() >= 0) }
                search.cancel()
                assertEquals(-1, input.read())
            }
            search.join()
            assertTrue(search.isCancelled)
        }
    }

    @Test fun cancellationIsNeverAPlanningFailure() {
        assertThrows(CancellationException::class.java) {
            planningResult { throw CancellationException() }.getOrNull()
        }
    }

    @Test fun unreachableServerSuggestsCheckingBothTheNetworkAndTheAddress() = runBlocking {
        val service = HttpPlanningService("http://127.0.0.1:${socket.localPort}")
        socket.close()
        val failure = runCatching { service.search("Dom") }.exceptionOrNull() as PlanningException
        assertEquals(Recovery.RETRY, failure.recovery)
        assertEquals("Der Server ist nicht erreichbar. Prüfe Internetverbindung und Serveradresse.", failure.userMessage)
    }

    @Test fun oversizedSearchAnswersAreRejected() = runBlocking {
        val service = HttpPlanningService("http://127.0.0.1:${socket.localPort}")
        answer("200 OK", """{"places":[]}""" + " ".repeat(8 * 1024 * 1024))
        val failure = runCatching { service.search("Dom") }.exceptionOrNull()
        assertTrue(failure is PlanningException)
    }

    @Test fun guidanceDataOfAConnectionAndTheLiveStateOfItsRidesArriveAsSent() = runBlocking {
        val service = HttpPlanningService("http://127.0.0.1:${socket.localPort}")
        answer(
            "200 OK",
            """{"schedule": "realtime", "connections": [{"departure": 1795209600000, "arrival": 1795210800000, "legs": [
            {"mode": "WALK", "line": null, "lineName": null, "tripName": null, "headsign": null, "from": null,
             "to": {"name": "Zollstockgürtel", "platform": "1", "id": "nv:a"}, "departure": 1795209600000, "arrival": 1795209780000,
             "meters": 111.0, "coordinates": [[6.944, 50.906], [6.944, 50.905]],
             "steps": [{"turn": "DEPART", "street": "Alfterstraße", "at": [6.944, 50.906], "meters": 111.0}], "stops": []},
            {"mode": "TRAM", "line": "12", "lineName": null, "tripName": null, "headsign": "Merkenich",
             "from": {"name": "Zollstockgürtel", "platform": "1", "id": "nv:a"},
             "to": {"name": "Ebertplatz", "platform": null, "id": "nv:b"},
             "departure": 1795209780000, "arrival": 1795210800000, "departureDelay": 60, "arrivalDelay": 60, "cancelled": false,
             "meters": 6000.0, "coordinates": [[6.944, 50.905], [6.959, 50.951]], "steps": [],
             "stops": [{"name": "Gottesweg", "at": [6.9415, 50.9102], "arrival": 1795209960000, "live": true},
             {"name": "kaputt", "at": [6.9]}],
             "trip": "nv:t1", "serviceDate": "2026-11-24"}]}]}"""
        )
        val connection = service.transitConnections(
            MapPoint(50.906, 6.944),
            MapPoint(50.951, 6.959),
            java.time.ZonedDateTime.now(PlanningZone),
            false
        ).single()
        val (walk, ride) = connection.legs
        assertEquals(listOf(RouteStep(Turn.DEPART, "Alfterstraße", MapPoint(50.906, 6.944), 111.0)), walk.steps)
        assertEquals(
            listOf(PassedStop("Gottesweg", MapPoint(50.9102, 6.9415), java.time.Instant.ofEpochMilli(1795209960000), true)),
            ride.stops
        )
        assertEquals(TripRef("nv:t1", "2026-11-24", "nv:a", "nv:b"), ride.tripRef)

        answer("200 OK", """{"live": true, "trips": [{"cancelled": true, "departureDelay": null, "arrivalDelay": 120}]}""")
        assertEquals(listOf(TripStatus(true, null, 120)), service.tripStatus(listOf(ride.tripRef!!)))
    }

    @Test fun bikeAndRideAsksForTheBicycleAndCyclesToTheStopAsSent() = runBlocking {
        val service = HttpPlanningService("http://127.0.0.1:${socket.localPort}")
        answer("200 OK", BIKE_AND_RIDE)
        answer("422 Unprocessable Content", """{"error": "no_connection"}""")
        answer("422 Unprocessable Content", """{"error": "outside_area", "points": ["destination"], "area": "Köln–Bonn"}""")
        answer("422 Unprocessable Content", """{"error": "cycling_faster", "cycling": {"seconds": 420, "meters": 2140}}""")
        val now = java.time.ZonedDateTime.of(2026, 11, 20, 8, 0, 0, 0, PlanningZone)
        val start = MapPoint(50.95, 6.90)
        val bonn = MapPoint(50.7317, 7.0969)
        val (cycled, ride) = service.bikeAndRideConnections(start, bonn, now, false).single().legs
        assertEquals(TransitStop("Köln Hbf", "4", "nv:hbf"), cycled.to)
        assertNull(cycled.tripRef)
        assertTrue(cycled.cycling && cycled.onStreet && !cycled.walking)
        assertEquals(listOf(RouteStep(Turn.DEPART, "Venloer Straße", start, 3200.0)), cycled.steps)
        assertEquals(TripRef("nv:re5", "2026-11-20", "nv:hbf", "nv:bonn"), ride.tripRef)
        val none = runCatching { service.bikeAndRideConnections(start, bonn, now, false) }.exceptionOrNull() as PlanningException
        assertEquals(PlanningProblem(NO_BIKE_AND_RIDE, Recovery.CHANGE_TIME), none.problem)
        val outside = runCatching {
            service.bikeAndRideConnections(start, MapPoint(48.14, 11.56), now, false)
        }.exceptionOrNull() as PlanningException
        assertEquals(
            "Das Ziel liegt außerhalb des Gebiets Köln–Bonn, in dem der eigene Dienst bisher Rad + ÖPNV planen kann. " +
                "Ziel im Planungsgebiet suchen oder auf der Karte antippen.",
            outside.userMessage
        )
        val faster = runCatching {
            service.bikeAndRideConnections(start, MapPoint(50.943, 6.959), now, false)
        }.exceptionOrNull() as PlanningException
        assertEquals(
            PlanningProblem(
                "Mit dem Rad direkt bist du schneller am Ziel (7 Min., 2,1 km) " +
                    "als mit jeder Verbindung mit Rad und ÖPNV. Modus Fahrrad wählen.",
                Recovery.NONE
            ),
            faster.problem
        )
        assertNull(cyclingFaster(org.json.JSONObject("""{"error": "no_connection"}""")))
        assertEquals(
            cyclingFaster(-1L, Double.NaN).userMessage,
            cyclingFaster(org.json.JSONObject("""{"error": "cycling_faster", "cycling": {"seconds": "x"}}"""))!!.userMessage
        )
        // The same transit request as on foot, with the bicycle named; walking transit does not send it.
        val sent = requests.map { org.json.JSONObject(it) }
        assertEquals(listOf("park"), sent.map { it.getString("bicycle") }.distinct())
        assertEquals(listOf("2026-11-20" to "08:00"), sent.map { it.getString("date") to it.getString("time") }.distinct())
        requests.clear()
        answer("200 OK", """{"schedule": "planned", "connections": []}""")
        service.transitConnections(start, bonn, now, false)
        assertFalse(requests.single(), org.json.JSONObject(requests.single()).has("bicycle"))
        // A gateway from before Bike & Ride: said plainly, not shown as Bike & Ride.
        answer("200 OK", WALK_TO_THE_STATION)
        val old = runCatching { service.bikeAndRideConnections(start, bonn, now, false) }.exceptionOrNull() as PlanningException
        assertEquals(PlanningProblem(NO_BIKE_AND_RIDE_SERVICE, Recovery.NONE), old.problem)
    }

    @Test fun rentalBicyclesAreAskedForAndTheirStationsAndLinkArriveAsSent() = runBlocking {
        val service = HttpPlanningService("http://127.0.0.1:${socket.localPort}")
        answer(
            "200 OK",
            """{"maintenance": false, "release": {"id": "r", "timetable": {}, "rental": {"attribution": "Leihräder: nextbike, CC0 1.0"}}}"""
        )
        answer("200 OK", """{"maintenance": false, "release": {"id": "r", "timetable": {}}}""")
        assertEquals(true to "Leihräder: nextbike, CC0 1.0", service.dataStatus()!!.let { it.rental to it.rentalAttribution })
        assertEquals(false to null, service.dataStatus()!!.let { it.rental to it.rentalAttribution })
        answer("200 OK", rentalConnection())
        answer("422 Unprocessable Content", """{"error": "rental_unavailable"}""")
        answer("422 Unprocessable Content", """{"error": "no_connection"}""")
        val start = Endpoint(MapPoint(50.94, 6.90))
        val bonn = Endpoint(MapPoint(50.7317, 7.0969))
        val now = planningTime(java.time.LocalDateTime.of(2026, 11, 20, 8, 0))
        val connection = service.rentalConnections(start, bonn, now, false).single()
        val (walk, rented, ride) = connection.legs
        val free = connection.legs[3]
        assertNull(walk.rental)
        assertEquals(
            Rental(
                "KVB Rad",
                "KVB Hauptverwaltung",
                "Breslauer Platz",
                electric = false,
                link = "https://nxtb.it/p/430479",
                returnTo = "station"
            ),
            rented.rental
        )
        assertTrue(rented.rented && rented.onStreet && connection.rented)
        assertEquals(listOf(RouteStep(Turn.DEPART, "Aachener Straße", MapPoint(50.939, 6.906), 1900.0)), rented.steps)
        assertNull(ride.rental)
        // Only plain https links are kept; a free-floating bicycle names no station.
        assertEquals(Rental("nextbike", null, null, electric = true, link = null), free.rental)
        assertEquals(
            PlanningProblem(NO_RENTAL_SERVICE, Recovery.NONE),
            (
                runCatching {
                    service.rentalConnections(start, bonn, now, false)
                }.exceptionOrNull() as PlanningException
                ).problem
        )
        assertEquals(
            PlanningProblem(NO_RENTAL, Recovery.CHANGE_TIME),
            (
                runCatching {
                    service.rentalConnections(start, bonn, now, false)
                }.exceptionOrNull() as PlanningException
                ).problem
        )
        assertEquals(
            listOf("rental"),
            requests.filter {
                it.isNotBlank()
            }.map { org.json.JSONObject(it) }.filter { it.has("date") }.map { it.getString("bicycle") }.distinct()
        )
    }

    @Test fun regionalOnlyIsSentForTransitAndBikeAndRideAndItsRefusalsAreSaidPlainly() = runBlocking {
        val service = HttpPlanningService("http://127.0.0.1:${socket.localPort}")
        val start = Endpoint(MapPoint(50.93, 6.91))
        val bonn = Endpoint(MapPoint(50.7317, 7.0969))
        val now = planningTime(java.time.LocalDateTime.of(2026, 11, 20, 8, 0))
        answer("200 OK", """{"schedule": "planned", "connections": []}""")
        answer("200 OK", """{"schedule": "planned", "connections": []}""")
        answer("200 OK", """{"schedule": "planned", "connections": []}""")
        service.transitConnections(start, bonn, now, false, regionalOnly = true)
        service.bikeAndRideConnections(start, bonn, now, false, regionalOnly = true)
        service.transitConnections(start, bonn, now, false)
        val sent = requests.map { org.json.JSONObject(it) }
        assertEquals(listOf(true, true, false), sent.map { it.optBoolean("regionalOnly", false) })
        assertFalse(sent.last().has("regionalOnly"))
        assertEquals(listOf(false, true, false), sent.map { it.has("bicycle") })
        // A release that cannot leave long-distance trains out says so; no connection with the setting points at the setting.
        answer("422 Unprocessable Entity", """{"error": "regional_unavailable"}""")
        val unavailable = runCatching {
            service.transitConnections(start, bonn, now, false, regionalOnly = true)
        }.exceptionOrNull() as PlanningException
        assertEquals(PlanningProblem(NO_REGIONAL_SERVICE, Recovery.NONE), unavailable.problem)
        answer("422 Unprocessable Entity", """{"error": "no_connection"}""")
        val none = runCatching {
            service.transitConnections(
                start,
                bonn,
                now,
                false,
                regionalOnly = true
            )
        }.exceptionOrNull() as PlanningException
        assertEquals(PlanningProblem(NO_REGIONAL_CONNECTION, Recovery.CHANGE_TIME), none.problem)
        answer("200 OK", """{"maintenance": false, "realtime": false, "release": {"id": "r", "regionalOnly": true, "timetable": {}}}""")
        assertTrue(service.dataStatus()!!.regionalOnly)
        answer("200 OK", """{"maintenance": false, "realtime": false, "release": {"id": "r", "timetable": {}}}""")
        assertFalse(service.dataStatus()!!.regionalOnly)
    }

    @Test fun aStationChosenInTheSearchIsSentAsStationForTransitOnly() = runBlocking {
        val service = HttpPlanningService("http://127.0.0.1:${socket.localPort}")
        answer(
            "200 OK",
            """{"places": [
            {"name": "Bonn Hauptbahnhof", "locality": "Bonn", "category": "railway",
            "type": "station", "lat": 50.7320436, "lon": 7.0967647},
            {"name": "Bonn Hauptbahnhof", "locality": "Bonn", "category": "highway", "type": "bus_stop", "lat": 50.73217, "lon": 7.0991},
            {"name": "Köln Hauptbahnhof", "locality": "Köln", "category": "building",
            "type": "train_station", "lat": 50.9427839, "lon": 6.9590705}]}"""
        )
        val (train, bus, building) = service.search("Hauptbahnhof", null)
        assertEquals(listOf(true, false, true), listOf(train.station, bus.station, building.station))
        requests.clear()

        answer("200 OK", """{"schedule": "planned", "connections": []}""")
        service.transitConnections(
            Endpoint(train.point, train.name, train.station),
            Endpoint(MapPoint(50.94, 6.96)),
            java.time.ZonedDateTime.now(PlanningZone),
            false
        )
        val sent = org.json.JSONObject(requests.single())
        assertEquals(true, sent.getJSONObject("start").getBoolean("station"))
        assertFalse(sent.getJSONObject("destination").has("station"))
        requests.clear()

        // Bicycle routes start at the point itself; the station marker belongs to transit only.
        answer("200 OK", """{"coordinates": [[7.0967647, 50.7320436], [6.96, 50.94]], "meters": 30000.0, "seconds": 6000.0}""")
        service.bicycleRoute(train.point, MapPoint(50.94, 6.96))
        assertFalse(org.json.JSONObject(requests.single()).getJSONObject("start").has("station"))
    }

    @Test fun openingHoursAndContactOfPlacesArriveAsSentAndAnythingUntrustworthyIsLeftOut() = runBlocking {
        val service = HttpPlanningService("http://127.0.0.1:${socket.localPort}")
        answer(
            "200 OK",
            """{"places": [
            {"name": "Bäckerei Schmitz", "locality": "Köln", "category": "shop", "type": "bakery", "lat": 50.949, "lon": 6.918,
             "details": {"openingHours": "Mo-Sa 06:00-18:00", "phone": "+49 221 123456",
             "website": "https://baeckerei.example", "wheelchair": "limited"}},
            {"name": "Kiosk", "locality": "Köln", "category": "shop", "type": "kiosk", "lat": 50.95, "lon": 6.92,
             "details": {"phone": "ruf an", "website": "javascript:alert(1)", "wheelchair": "vielleicht"}},
            {"name": "Dom", "locality": "Köln", "category": "amenity", "type": "place_of_worship", "lat": 50.9413, "lon": 6.9583}]}"""
        )
        val (bakery, kiosk, cathedral) = service.search("Köln", null)
        assertEquals(PlaceDetails("Mo-Sa 06:00-18:00", "+49 221 123456", "https://baeckerei.example", "limited"), bakery.details)
        assertEquals(Endpoint(bakery.point, "Bäckerei Schmitz", hours = "Mo-Sa 06:00-18:00", detail = "Bäckerei · Köln"), bakery.endpoint())
        assertNull(kiosk.details)
        assertNull(cathedral.details)
        requests.clear()

        // A tapped place: its name and the symbol's position go to the own gateway, which answers with the search entry or none.
        answer(
            "200 OK",
            """{"place": {"name": "Café Reichard", "locality": "Köln", "category": "amenity", "type": "cafe", "lat": 50.9381, "lon": 6.9593,
            "details": {"openingHours": "Mo-Su 08:30-20:00"}}}"""
        )
        val cafe = service.place("Café Reichard", MapPoint(50.93812, 6.95934))!!
        assertEquals("Café" to "Mo-Su 08:30-20:00", cafe.kind to cafe.details?.openingHours)
        val sent = org.json.JSONObject(requests.single())
        assertEquals("Café Reichard", sent.getString("name"))
        assertEquals(50.93812, sent.getJSONObject("point").getDouble("lat"), 1e-9)
        answer("200 OK", """{"place": null}""")
        assertNull(service.place("Café Reichard", MapPoint(50.93812, 6.95934)))
    }

    @Test fun turnByTurnStepsArriveAsSentAndUnknownOnesAreLeftOut() = runBlocking {
        val service = HttpPlanningService("http://127.0.0.1:${socket.localPort}")
        answer(
            "200 OK",
            """{"coordinates": [[6.93, 50.90], [6.92, 50.95]], "meters": 7000.0, "seconds": 1900.0, "steps": [
            {"turn": "DEPART", "street": "Weg", "at": [6.93, 50.90], "meters": 57.1},
            {"turn": "ROUNDABOUT", "street": null, "at": [6.925, 50.92], "meters": 40.0, "exit": "2"},
            {"turn": "FLY", "street": "x", "at": [6.92, 50.93], "meters": 1.0},
            {"turn": "LEFT", "street": "Venloer Straße", "at": [6.92], "meters": 1.0}]}"""
        )
        val route = service.bicycleRoute(MapPoint(50.90, 6.93), MapPoint(50.95, 6.92))
        assertEquals(
            listOf(
                RouteStep(Turn.DEPART, "Weg", MapPoint(50.90, 6.93), 57.1),
                RouteStep(Turn.ROUNDABOUT, null, MapPoint(50.92, 6.925), 40.0, "2")
            ),
            route.steps
        )
        answer("200 OK", """{"coordinates": [[6.93, 50.90], [6.92, 50.95]], "meters": 7000.0, "seconds": 1900.0}""")
        assertEquals(emptyList<RouteStep>(), service.bicycleRoute(MapPoint(50.90, 6.93), MapPoint(50.95, 6.92)).steps)
    }

    @Test fun walkingRoutesAskForAWalkAndNameWhatFoundNone() = runBlocking {
        val service = HttpPlanningService("http://127.0.0.1:${socket.localPort}")
        val castle = MapPoint(49.4106, 8.7153)
        val square = MapPoint(49.4123, 8.7100)
        answer(
            "200 OK",
            """{"coordinates": [[8.7100, 49.4123], [8.7153, 49.4106]], "meters": 609.0, "seconds": 505.0, "steps": [
            {"turn": "DEPART", "street": "Ingrimstraße", "at": [8.7100, 49.4123], "meters": 593.0},
            {"turn": "CONTINUE", "street": null, "at": [8.7151, 49.4115], "meters": 16.0, "way": "stairs"}]}"""
        )
        val route = service.walkRoute(square, castle)
        assertTrue(requests.last(), requests.last().contains("\"mode\":\"walk\""))
        assertEquals(
            listOf(
                RouteStep(Turn.DEPART, "Ingrimstraße", square, 593.0),
                RouteStep(Turn.CONTINUE, null, MapPoint(49.4115, 8.7151), 16.0, way = Way.STAIRS)
            ),
            route.steps
        )
        answer("422 Unprocessable Content", """{"error": "no_route"}""")
        val refused = runCatching { service.walkRoute(square, castle) }.exceptionOrNull() as PlanningException
        assertEquals(NO_WALK_ROUTE, refused.userMessage)
    }

    @Test fun aRefusedWalkSaysWhetherItIsTooFarOutsideOrNotOffered() = runBlocking {
        val service = HttpPlanningService("http://127.0.0.1:${socket.localPort}")
        suspend fun refusal(status: String, body: String): PlanningProblem {
            answer(status, body)
            val refused = runCatching { service.walkRoute(MapPoint(50.7317, 7.0969), MapPoint(50.9413, 6.9583)) }.exceptionOrNull()
            return (refused as PlanningException).problem
        }
        assertEquals(PlanningProblem(WALK_TOO_FAR, Recovery.CHANGE_MODE), refusal("422 Unprocessable Content", """{"error": "too_far"}"""))
        assertEquals(
            PlanningProblem(
                "Das Ziel liegt außerhalb des Gebiets Deutschland, in dem der eigene Dienst bisher Fußwege planen kann. " +
                    "Ziel im Planungsgebiet suchen oder auf der Karte antippen.",
                Recovery.CHANGE_DESTINATION
            ),
            refusal("422 Unprocessable Content", """{"error": "outside_area", "points": ["destination"], "area": "Deutschland"}""")
        )
        // A gateway from before walks does not know the mode.
        assertEquals(PlanningProblem(NO_WALK_SERVICE, Recovery.CHANGE_MODE), refusal("400 Bad Request", """{"error": "invalid_request"}"""))
        assertEquals(Recovery.RETRY, refusal("502 Bad Gateway", """{"error": "routing_unavailable"}""").recovery)
    }

    @Test fun theStatusSaysWhetherTheServicePlansWalks() = runBlocking {
        val service = HttpPlanningService("http://127.0.0.1:${socket.localPort}")
        answer("200 OK", """{"maintenance": false, "release": {"id": "r", "planningArea": "Deutschland", "walk": true}}""")
        assertTrue(service.dataStatus()!!.walk)
        answer("200 OK", """{"maintenance": false, "release": {"id": "r", "planningArea": "Deutschland"}}""")
        assertFalse(service.dataStatus()!!.walk)
    }

    @Test fun carRoutesAskForTheCarAndCarryTheSignsAsSent() = runBlocking {
        val service = HttpPlanningService("http://127.0.0.1:${socket.localPort}")
        answer(
            "200 OK",
            """{"maintenance": false, "release": {"id": "r", "planningArea": "Deutschland",
            "planningAreas": {"search": "Deutschland", "bicycle": "Deutschland",
            "car": "Deutschland", "transit": "Deutschland"}, "timetable": {}}}"""
        )
        assertEquals("Deutschland", service.dataStatus()!!.carArea)
        answer(
            "200 OK",
            """{"coordinates": [[6.95, 50.94], [11.57, 48.13]], "meters": 553400.0, "seconds": 18834.0, "steps": [
            {"turn": "DEPART", "street": "Trankgasse", "at": [6.95, 50.94], "meters": 148.0},
            {"turn": "KEEP_RIGHT", "street": null, "at": [7.2, 50.8], "meters": 9000.0,
            "ref": "A 560", "towards": "Frankfurt am Main, Siegburg",
             "towardsRef": "A 560", "junction": "Dreieck Sankt Augustin-West"},
            {"turn": "KEEP_LEFT", "street": null, "at": [7.3, 50.7], "meters": 500000.0, "ref": "A 3", "towards": "", "junction": null}]}"""
        )
        val route = service.carRoute(MapPoint(50.94, 6.95), MapPoint(48.13, 11.57))
        assertTrue(requests.last(), requests.last().contains("\"mode\":\"car\""))
        assertEquals(
            listOf(
                RouteStep(Turn.DEPART, "Trankgasse", MapPoint(50.94, 6.95), 148.0),
                RouteStep(
                    Turn.KEEP_RIGHT,
                    null,
                    MapPoint(50.8, 7.2),
                    9000.0,
                    ref = "A 560",
                    towards = "Frankfurt am Main, Siegburg",
                    towardsRef = "A 560",
                    junction = "Dreieck Sankt Augustin-West"
                ),
                RouteStep(Turn.KEEP_LEFT, null, MapPoint(50.7, 7.3), 500000.0, ref = "A 3")
            ),
            route.steps
        )
        answer("422 Unprocessable Content", """{"error": "no_route"}""")
        assertEquals(
            NO_CAR_ROUTE,
            (
                runCatching {
                    service.carRoute(MapPoint(50.94, 6.95), MapPoint(48.13, 11.57))
                }.exceptionOrNull() as PlanningException
                ).userMessage
        )
        // A release without car graph, after a rollback or opened from a shared link; the bicycle request stays without a mode.
        answer("422 Unprocessable Content", """{"error": "no_car"}""")
        assertEquals(
            NO_CAR_SERVICE,
            (
                runCatching {
                    service.carRoute(MapPoint(50.94, 6.95), MapPoint(48.13, 11.57))
                }.exceptionOrNull() as PlanningException
                ).userMessage
        )
        answer("200 OK", """{"coordinates": [[6.93, 50.90], [6.92, 50.95]], "meters": 7000.0, "seconds": 1900.0}""")
        service.bicycleRoute(MapPoint(50.90, 6.93), MapPoint(50.95, 6.92))
        assertFalse(requests.last(), requests.last().contains("mode"))
    }

    @Test fun liveDelaysAndTheLiveStateComeFromTheGatewayAndAreNeverInvented() = runBlocking {
        val service = HttpPlanningService("http://127.0.0.1:${socket.localPort}")
        fun leg(mode: String, delays: String) =
            """{"mode": "$mode", "line": "18", "lineName": null, "tripName": null, "headsign": null, "from": null, "to": null,
            "departure": 1795209600000, "arrival": 1795210200000, "meters": 900.0, "coordinates": [[6.95, 50.94], [6.96, 50.95]]$delays}"""
        val legs =
            listOf(
                leg("WALK", ""),
                leg("TRAM", """, "departureDelay": 240, "arrivalDelay": -30, "cancelled": false"""),
                leg("BUS", """, "departureDelay": null, "arrivalDelay": null, "cancelled": true""")
            )
        val body = """{"schedule": "%s", "connections": [""" +
            """{"departure": 1795209600000, "arrival": 1795210200000, "legs": [${legs.joinToString()}]}]}"""
        answer("200 OK", body.format("realtime"))
        answer("200 OK", body.format("planned"))
        answer(
            "200 OK",
            """{"maintenance": false, "realtime": true, "release": {"id": "r", "transitAttribution": "Fahrplandaten: gtfs.de",
               "timetable": {}}}"""
        )
        val now = java.time.ZonedDateTime.of(2026, 11, 20, 23, 0, 0, 0, PlanningZone)
        val live = service.transitConnections(MapPoint(50.94, 6.95), MapPoint(50.95, 6.96), now, false).single()
        assertTrue(live.live)
        assertEquals(listOf(null to null, 240L to -30L, null to null), live.legs.map { it.departureDelay to it.arrivalDelay })
        assertEquals(listOf(false, false, true), live.legs.map { it.cancelled })
        assertEquals("Fällt aus: 18", live.liveSummary())
        assertEquals(false, service.transitConnections(MapPoint(50.94, 6.95), MapPoint(50.95, 6.96), now, false).single().live)
        val status = service.dataStatus()!!
        assertEquals("Fahrplandaten: gtfs.de" to true, status.transitAttribution to status.realtime)
        answer("200 OK", body.format("planned").replace("[[6.95, 50.94], [6.96, 50.95]]", "[]"))
        val failure = runCatching { service.transitConnections(MapPoint(50.94, 6.95), MapPoint(50.95, 6.96), now, false) }.exceptionOrNull()
        assertEquals(
            "Verbindungen lassen sich gerade nicht laden.",
            (failure as PlanningException).userMessage
        )
    }

    @Test fun lineColoursAndTheKindOfTrainArriveAsSentAndAnythingThatIsNoColourIsLeftOut() = runBlocking {
        val service = HttpPlanningService("http://127.0.0.1:${socket.localPort}")
        fun leg(mode: String, extra: String) =
            """{"mode": "$mode", "line": "RB48", "lineName": null, "tripName": null, "headsign": null, "from": null, "to": null,
            "departure": 1795209600000, "arrival": 1795210200000, "meters": 900.0, "coordinates": [[6.95, 50.94], [6.96, 50.95]]$extra}"""
        val legs = listOf(
            leg("WALK", ""),
            leg("RAIL", """, "color": "#ffc82e", "textColor": "#000000", "service": "REGIONAL""""),
            leg("RAIL", """, "color": "rot", "textColor": "#12345", "service": "LONG_DISTANCE""""),
            leg("TRAM", """, "color": null, "textColor": null""")
        )
        answer("200 OK", """{"connections": [{"departure": 1795209600000, "arrival": 1795210200000, "legs": [${legs.joinToString()}]}]}""")
        val connection = service.transitConnections(
            MapPoint(50.94, 6.95),
            MapPoint(50.95, 6.96),
            java.time.ZonedDateTime.now(PlanningZone),
            false
        ).single()
        assertEquals(
            listOf(
                Triple(null, null, null),
                Triple(0xffc82e, 0x000000, "REGIONAL"),
                Triple(null, null, "LONG_DISTANCE"),
                Triple(null, null, null)
            ),
            connection.legs.map { Triple(it.color, it.textColor, it.service) }
        )
        assertEquals(
            listOf(LineColors(0xffc82e, 0x000000), LineColors(0xa3122a, 0xffffff), LineColors(0xd4007a, 0xffffff)),
            connection.rides.map { it.lineColors() }
        )
    }

    @Test fun theRoughPlaceOfTheConnectionIsAPointOrNothingButNeverAnError() = runBlocking {
        val service = HttpPlanningService("http://127.0.0.1:${socket.localPort}")
        answer("200 OK", """{"place": {"lat": 50.73, "lon": 7.1}}""")
        answer("200 OK", """{"place": null}""")
        // An older gateway without /locate, a rate limit, a broken or impossible answer: the map just stays.
        answer("404 Not Found", """{"error": "not_found"}""")
        answer("429 Too Many Requests", """{"error": "rate_limited"}""", "Retry-After: 10")
        answer("200 OK", """{"place": {"lat": 95.0, "lon": 7.1}}""")
        answer("200 OK", """kaputt""")
        assertEquals(MapPoint(50.73, 7.1), service.roughLocation())
        repeat(5) { assertNull(service.roughLocation()) }
    }

    @Test fun eachKindOfPlanningNamesTheAreaItCoversAndOlderServicesKeepOneArea() = runBlocking {
        val service = HttpPlanningService("http://127.0.0.1:${socket.localPort}")
        answer(
            "200 OK",
            """{"maintenance": false, "release": {"id": "r", "planningArea": "Köln–Bonn",
            "planningAreas": {"search": "Deutschland", "bicycle": "Deutschland", "transit": "Köln–Bonn"}, "timetable": {}}}"""
        )
        answer("200 OK", """{"maintenance": false, "release": {"id": "r", "planningArea": "Köln–Bonn", "timetable": {}}}""")
        val split = service.dataStatus()!!
        assertEquals(Triple("Deutschland", "Deutschland", "Köln–Bonn"), Triple(split.searchArea, split.bicycleArea, split.transitArea))
        val older = service.dataStatus()!!
        assertEquals(Triple("Köln–Bonn", "Köln–Bonn", "Köln–Bonn"), Triple(older.searchArea, older.bicycleArea, older.transitArea))
        // Without a car area the app offers no car.
        assertNull(split.carArea)
        assertNull(older.carArea)

        answer("422 Unprocessable Content", """{"error": "outside_area", "points": ["start"], "area": "Köln–Bonn"}""")
        answer("422 Unprocessable Content", """{"error": "outside_area", "points": ["destination"], "area": "Deutschland"}""")
        answer("422 Unprocessable Content", """{"error": "outside_area", "points": ["destination"]}""")
        val munich = MapPoint(48.14, 11.56)
        val cologne = MapPoint(50.958, 6.973)
        val transit = runCatching {
            service.transitConnections(munich, cologne, java.time.ZonedDateTime.now(PlanningZone), false)
        }.exceptionOrNull() as PlanningException
        assertEquals(
            "Der Start liegt außerhalb des Gebiets Köln–Bonn, in dem der eigene Dienst bisher ÖPNV planen kann. " +
                "Start im Planungsgebiet suchen oder auf der Karte antippen.",
            transit.userMessage
        )
        assertEquals(Recovery.CHANGE_START, transit.recovery)
        val bicycle = runCatching { service.bicycleRoute(cologne, MapPoint(47.0, 8.3)) }.exceptionOrNull() as PlanningException
        assertTrue(
            bicycle.userMessage,
            bicycle.userMessage.startsWith(
                "Das Ziel liegt außerhalb des Gebiets Deutschland, in dem der eigene Dienst bisher Fahrradrouten planen kann."
            )
        )
        val unnamed = runCatching { service.bicycleRoute(cologne, MapPoint(47.0, 8.3)) }.exceptionOrNull() as PlanningException
        assertTrue(
            unnamed.userMessage,
            unnamed.userMessage.startsWith(
                "Das Ziel liegt außerhalb des Gebiets, in dem der eigene Dienst bisher Fahrradrouten planen kann."
            )
        )
    }

    @Test fun aSlowedDownSenderIsToldWhenToRetryAndTheRetrySucceeds() = runBlocking {
        val service = HttpPlanningService("http://127.0.0.1:${socket.localPort}")
        answer("429 Too Many Requests", """{"error": "rate_limited"}""", "Retry-After: 5")
        answer("200 OK", """{"places": [{"name": "Köln Hbf", "lat": 50.943, "lon": 6.959, "type": "station"}]}""")
        try {
            service.search("Köln Hbf")
            fail("a 429 answer must not look like an empty search")
        } catch (error: PlanningException) {
            assertEquals(Recovery.RETRY, error.recovery)
            assertTrue(error.userMessage, error.userMessage.contains("in 5 Sekunden erneut versuchen"))
        }
        assertEquals("Köln Hbf", service.search("Köln Hbf").single().name)
    }

    @Test fun slowingDownIsNotMistakenForMaintenanceOrAnOutage() = runBlocking {
        val service = HttpPlanningService("http://127.0.0.1:${socket.localPort}")
        answer("429 Too Many Requests", """{"error": "rate_limited"}""")
        answer("503 Service Unavailable", """{"error": "maintenance"}""")
        val start = MapPoint(50.72, 7.115)
        val destination = MapPoint(50.958, 6.973)
        val slowed = runCatching { service.bicycleRoute(start, destination) }.exceptionOrNull() as PlanningException
        assertTrue(slowed.userMessage.contains("Zu viele Anfragen") && slowed.userMessage.contains("gleich erneut versuchen"))
        val maintenance = runCatching { service.bicycleRoute(start, destination) }.exceptionOrNull() as PlanningException
        assertEquals(MAINTENANCE, maintenance.userMessage)
    }
}

private const val BIKE_AND_RIDE =
    """{"schedule": "planned", "connections": [{"departure": 1795209000000, "arrival": 1795210800000, "legs": [
    {"mode": "BICYCLE", "line": null, "lineName": null, "tripName": null, "headsign": null, "from": null,
     "to": {"name": "Köln Hbf", "platform": "4", "id": "nv:hbf"},
     "departure": 1795209000000, "arrival": 1795209600000, "departureDelay": null, "arrivalDelay": null, "cancelled": false,
     "meters": 3200.0, "coordinates": [[6.90, 50.95], [6.958, 50.943]],
     "steps": [{"turn": "DEPART", "street": "Venloer Straße", "at": [6.90, 50.95], "meters": 3200.0}], "stops": []},
    {"mode": "RAIL", "line": "RE 5", "lineName": null, "tripName": null, "headsign": null,
     "from": {"name": "Köln Hbf", "platform": "4", "id": "nv:hbf"}, "to": {"name": "Bonn Hbf", "platform": "1", "id": "nv:bonn"},
     "departure": 1795209900000, "arrival": 1795210800000, "meters": 30000.0, "coordinates": [[6.958, 50.943], [7.097, 50.732]],
     "steps": [], "stops": [], "trip": "nv:re5", "serviceDate": "2026-11-20"}]}]}"""

// The answer of a gateway from before Bike & Ride, which ignores the bicycle and walks to the station.
private const val WALK_TO_THE_STATION =
    """{"schedule": "planned", "connections": [{"departure": 1795209000000, "arrival": 1795210800000, "legs": [
    {"mode": "WALK", "line": null, "lineName": null, "tripName": null, "headsign": null, "from": null,
     "to": {"name": "Köln Hbf", "platform": "4", "id": "nv:hbf"}, "departure": 1795209000000, "arrival": 1795209600000,
     "meters": 300.0, "coordinates": [[6.90, 50.95], [6.958, 50.943]], "steps": [], "stops": []}]}]}"""

// As the gateway passes on MOTIS' rental: a bicycle leg with its system, stations and the operator's https link.
private fun rentalConnection(): String {
    fun bicycle(rental: String) =
        """{"mode": "BICYCLE", "line": null, "lineName": null, "tripName": null, "headsign": null, "from": null, "to": null,
         "departure": 1795209120000, "arrival": 1795209480000, "departureDelay": null, "arrivalDelay": null, "cancelled": false,
         "meters": 1900.0, "coordinates": [[6.906, 50.939], [6.958, 50.943]],
         "steps": [{"turn": "DEPART", "street": "Aachener Straße", "at": [6.906, 50.939], "meters": 1900.0}],
         "stops": [], "rental": $rental}"""
    return """{"schedule": "planned", "connections": [{"departure": 1795209000000, "arrival": 1795210800000, "legs": [
    {"mode": "WALK", "line": null, "lineName": null, "tripName": null, "headsign": null, "from": null, "to": null,
     "departure": 1795209000000, "arrival": 1795209120000, "meters": 150.0,
     "coordinates": [[6.90, 50.94], [6.906, 50.939]], "steps": [], "stops": []},
    ${bicycle(
        """{"system": "KVB Rad", "pickUp": "KVB Hauptverwaltung", "dropOff": "Breslauer Platz",
           "electric": false, "returnTo": "station",
                 "link": "https://nxtb.it/p/430479"}"""
    )},
    {"mode": "RAIL", "line": "RE 5", "lineName": null, "tripName": null, "headsign": null,
     "from": {"name": "Köln Hbf", "platform": "4", "id": "nv:hbf"}, "to": {"name": "Bonn Hbf", "platform": "1", "id": "nv:bonn"},
     "departure": 1795209900000, "arrival": 1795210500000, "meters": 30000.0, "coordinates": [[6.958, 50.943], [7.097, 50.732]],
     "steps": [], "stops": [], "trip": "nv:re5", "serviceDate": "2026-11-20"},
    ${bicycle(
        """{"system": "nextbike", "pickUp": null, "dropOff": null, "electric": true, "link": "nextbike://station?id=1"}"""
    )}]}]}"""
}
