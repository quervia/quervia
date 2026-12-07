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
