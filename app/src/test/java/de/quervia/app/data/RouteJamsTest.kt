package de.quervia.app.data

import android.app.Application
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RouteJamsTest {

    @Test fun theGatewaysJamsAreReadAndBrokenOnesLeftOut() {
        val traffic = JSONObject(
            """{"delay": 900, "jams": [
                {"from": 1200, "to": 4800, "delay": 600, "road": "A5", "kind": "stationaryTraffic"},
                {"from": 9000, "to": 9500, "delay": 300, "road": null, "kind": "queuingTraffic"},
                {"from": 5000, "to": 4000, "delay": 60, "road": "A3", "kind": "stationaryTraffic"},
                {"from": 100, "to": 200, "delay": -5},
                {"from": 300, "to": 400, "delay": 0, "road": "A1"},
                "kaputt"
            ]}"""
        )
        assertEquals(
            listOf(Jam(1200.0, 4800.0, 600.0, "A5", standing = true), Jam(9000.0, 9500.0, 300.0, null, standing = false)),
            jams(traffic)
        )
        assertEquals(emptyList<Jam>(), jams(JSONObject("""{"delay": 0, "jams": []}""")))
        assertNull("without a list nothing is known", jams(JSONObject("{}")))
    }

    @Test fun theGatewaysIncidentsAreReadInOrderAndBrokenOnesLeftOut() {
        val value = JSONObject(
            """{"closures": [{"from": 5000, "to": 5400, "road": "A4", "kind": "roadClosed", "text": "A4 gesperrt"}],
                "notices": [
                    {"from": 1000, "to": 1500, "road": "A1", "kind": "roadworks", "text": "A1 Baustelle"},
                    {"from": 2000, "to": 1000, "text": "rückwärts"},
                    {"from": 3000, "to": 3100, "text": " "},
                    {"from": 3200, "to": 3300, "text": null},
                    "kaputt"
                ],
                "avoided": [{"road": "A57", "text": "A57 gesperrt"}, {"text": "  "}, {"text": null}, 7]}"""
        )
        assertEquals(
            Incidents(
                listOf(
                    Incident(1000.0, 1500.0, "A1", "roadworks", "A1 Baustelle", closed = false),
                    Incident(5000.0, 5400.0, "A4", "roadClosed", "A4 gesperrt", closed = true)
                ),
                listOf(AvoidedClosure("A57", "A57 gesperrt"))
            ),
            incidents(value)
        )
        assertNull("without both lists nothing is known", incidents(JSONObject("""{"closures": []}""")))
    }

    @Test fun theRouteTakesWhatItsJamsCost() {
        val route = BicycleRoute(listOf(MapPoint(50.0, 7.0), MapPoint(50.1, 7.0)), 11_000.0, 400.0)
        assertEquals(400.0, route.travelSeconds, 0.0)
        assertEquals(
            1300.0,
            route.copy(jams = listOf(Jam(0.0, 1.0, 600.0, null, true), Jam(2.0, 3.0, 300.0, null, true))).travelSeconds,
            0.0
        )
    }
}
