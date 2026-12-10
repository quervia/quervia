package de.quervia.app.data

import android.app.Application
import de.quervia.app.guidance.RouteStep
import de.quervia.app.guidance.Turn
import de.quervia.app.guidance.Way
import de.quervia.app.guidance.instruction
import de.quervia.app.guidance.spoken
import de.quervia.app.guidance.withSameWays
import de.quervia.app.planner.climbLabel
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class BicycleWaysTest {

    private val at = MapPoint(50.73, 7.1)

    private fun step(turn: Turn, street: String? = null, way: Way? = null) = RouteStep(turn, street, at, 100.0, way = way)

    @Test fun unnamedStepsSayTheKindOfWayAndTheSpokenTextToo() {
        val steps = listOf(
            step(Turn.DEPART, "Poppelsdorfer Allee"),
            step(Turn.RIGHT, way = Way.CYCLEWAY),
            step(Turn.SLIGHT_RIGHT, way = Way.CYCLEWAY),
            step(Turn.CONTINUE, way = Way.CYCLEWAY),
            step(Turn.LEFT, way = Way.PATH),
            step(Turn.SLIGHT_RIGHT, way = Way.PATH),
            step(Turn.LEFT, way = Way.TRACK),
            step(Turn.RIGHT, way = Way.SERVICE),
            step(Turn.RIGHT, way = Way.ROAD),
            step(Turn.RIGHT, "Kaiserstraße", Way.CYCLEWAY)
        ).withSameWays()
        assertEquals(
            listOf(
                "Los auf Poppelsdorfer Allee",
                "Rechts abbiegen auf den Radweg",
                "Leicht rechts, weiter auf dem Radweg",
                "Weiter auf dem Radweg",
                "Links abbiegen auf den Weg",
                "Leicht rechts, weiter auf dem Weg",
                "Links abbiegen auf den Weg",
                "Rechts abbiegen",
                "Rechts abbiegen",
                "Rechts abbiegen auf Kaiserstraße"
            ),
            steps.map { it.instruction() }
        )
        assertEquals("rechts abbiegen auf den Radweg", spoken(steps[1]))
        assertEquals("leicht rechts, weiter auf dem Radweg", spoken(steps[2]))
    }

    @Test fun theGatewaysWaysAndSharesAreReadAndAnOlderGatewayKeepsWorking() {
        val json = JSONObject(
            """{"coordinates": [[7.0969, 50.7317], [7.1, 50.73], [7.122, 50.7198]], "meters": 2940.4, "seconds": 640,
                "bikeMeters": 1361.0, "roadMeters": 1579.4,
                "steps": [{"turn": "DEPART", "street": "Am Hauptbahnhof", "at": [7.0969, 50.7317], "meters": 300},
                          {"turn": "RIGHT", "street": null, "way": "cycleway", "at": [7.1, 50.73], "meters": 900},
                          {"turn": "LEFT", "street": null, "way": "cycleway", "at": [7.11, 50.725], "meters": 600},
                          {"turn": "LEFT", "street": null, "way": "ferry", "at": [7.12, 50.72], "meters": 10}]}"""
        )
        val route = parseRoute(json)
        assertEquals(1361.0, route.bikeMeters!!, 0.0)
        assertEquals(1579.4, route.roadMeters!!, 0.0)
        assertEquals(listOf(null, Way.CYCLEWAY, Way.CYCLEWAY, null), route.steps.map { it.way })
        assertEquals(listOf(false, false, true, false), route.steps.map { it.sameWay })

        val older = JSONObject(json.toString()).apply {
            remove("bikeMeters")
            remove("roadMeters")
            getJSONArray("steps").getJSONObject(1).remove("way")
        }
        val plain = parseRoute(older)
        assertNull(plain.bikeMeters)
        assertNull(plain.roadMeters)
        assertEquals("Rechts abbiegen", plain.steps[1].instruction())

        val notAddingUp = JSONObject(json.toString()).put("roadMeters", 100.0)
        assertNull("shares that do not add up to the route are left out", parseRoute(notAddingUp).bikeMeters)
    }

    @Test fun theStatusSaysWhetherBicycleRoutesKnowHeights() {
        assertEquals(true, parseDataStatus(JSONObject("""{"release": {"id": "r", "heights": true}}""")).heights)
        assertEquals(false, parseDataStatus(JSONObject("""{"release": {"id": "r"}}""")).heights)
    }

    @Test fun theClimbIsReadOnlyWithBothDirectionsAsWholeMetres() {
        val json = JSONObject(
            """{"coordinates": [[7.0969, 50.7317], [7.122, 50.7198]], "meters": 2940.4, "seconds": 640,
                "upMeters": 48, "downMeters": 12}"""
        )
        assertEquals(Climb(48, 12), parseRoute(json).climb)
        assertEquals("48\u00A0m bergauf, 12\u00A0m bergab", climbLabel(parseRoute(json).climb!!))
        assertNull(
            "an older gateway or a graph without heights",
            parseRoute(JSONObject(json.toString()).apply { remove("upMeters") }).climb
        )
        assertNull(parseRoute(JSONObject(json.toString()).put("downMeters", -3)).climb)
        assertNull(parseRoute(JSONObject(json.toString()).put("upMeters", "48")).climb)
    }
}
