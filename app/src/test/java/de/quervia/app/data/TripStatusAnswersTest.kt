package de.quervia.app.data

import android.app.Application
import de.quervia.app.transit.TripRef
import de.quervia.app.transit.TripStatus
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What the app takes from the service's answers about the live state of rides, and from the lack of one. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class TripStatusAnswersTest {
    private val gateway = StandInGateway()

    @After fun close() = gateway.close()

    @Test fun whatTheServiceCannotTellOfARideIsNotTakenForOnTime() = runBlocking {
        val service = HttpPlanningService("http://127.0.0.1:${gateway.socket.localPort}")
        val trips = listOf(TripRef("nv:t1", "2026-11-24", "nv:a", "nv:b"), TripRef("nv:t2", "2026-11-24", "nv:c", "nv:d"))
        gateway.answer(
            "200 OK",
            """{"live": true, "trips": [{"cancelled": false, "departureDelay": null, "arrivalDelay": null, "timedOut": true},
            {"cancelled": false, "departureDelay": 0, "arrivalDelay": 0}]}"""
        )
        assertEquals(listOf(null, TripStatus(false, 0, 0)), service.tripStatus(trips))
        // Without fresh live data it tells of no ride, whatever stands in the answer.
        gateway.answer("200 OK", """{"live": false, "trips": [{"cancelled": false}, {"cancelled": false}]}""")
        assertNull(service.tripStatus(trips))
    }

    @Test fun anEntryThatDoesNotSayWhetherTheRideIsCancelledTellsNothing() = runBlocking {
        val service = HttpPlanningService("http://127.0.0.1:${gateway.socket.localPort}")
        val trips = List(4) { TripRef("nv:t$it", "2026-11-24", "nv:a", "nv:b") }
        gateway.answer("200 OK", """{"live": true, "trips": [{}, {"cancelled": "yes"}, {"cancelled": 1}, {"cancelled": null}]}""")
        assertEquals(List(4) { null }, service.tripStatus(trips))
        gateway.answer("200 OK", """{"live": null, "trips": [{"cancelled": false}, {}, {}, {}]}""")
        assertNull(service.tripStatus(trips))
    }

    @Test fun aRefusedGroupIsToldApartFromAServiceThatAnswersNobody() = runBlocking {
        val service = HttpPlanningService("http://127.0.0.1:${gateway.socket.localPort}")
        val trips = listOf(TripRef("nv:t1", "2026-11-24", "nv:a", "nv:b"))
        suspend fun outage() = (runCatching { service.tripStatus(trips) }.exceptionOrNull() as PlanningException).outage
        gateway.answer("400 Bad Request", """{"error": "invalid_request"}""")
        assertFalse(outage())
        gateway.answer("429 Too Many Requests", "{}")
        assertTrue(outage())
        gateway.close()
        assertTrue(outage())
    }
}
