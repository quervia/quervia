package de.quervia.app.planner

import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.LocationOutcome
import de.quervia.app.data.METERS_PER_DEGREE_LATITUDE
import de.quervia.app.data.MapPoint
import de.quervia.app.guidance.Navigator
import de.quervia.app.guidance.Pace
import de.quervia.app.guidance.RouteStep
import de.quervia.app.guidance.Turn
import de.quervia.app.map.metersBetween
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The bicycle and car route as the guidance draws it: grey behind the rider, ink ahead, the next manoeuvre marked. */
class GuidedRouteTest {
    private fun north(meters: Double) = MapPoint(50.90 + meters / METERS_PER_DEGREE_LATITUDE, 6.95)

    // Five kilometres north with a bend every kilometre; the rider turns right at 3 km and left at 4 km.
    private val points = (0..10).map { north(it * 500.0) }
    private val route = BicycleRoute(
        points,
        5_000.0,
        1_200.0,
        listOf(
            RouteStep(Turn.DEPART, "Bonner Straße", points[0], 3_000.0),
            RouteStep(Turn.RIGHT, "Rheinufer", points[6], 1_000.0),
            RouteStep(Turn.LEFT, "Kölner Straße", points[8], 1_000.0)
        )
    )

    private fun at(meters: Double) = Navigator(route).update(LocationOutcome.Fix(north(meters), 5f, false))!!

    private fun length(points: List<MapPoint>) = points.zipWithNext(::metersBetween).sum()

    @Test fun `in planning the whole route is in ink without a mark`() {
        listOf(Pace.BICYCLE to RouteLook.BIKE, Pace.CAR to RouteLook.CAR).forEach { (pace, look) ->
            val drawn = route.mapRoute(pace, null)
            assertEquals(listOf(look), drawn.legs.map { it.look })
            assertNull(drawn.turn)
        }
    }

    @Test fun `two kilometres in, what lies behind is grey and the next turn is marked`() {
        listOf(
            Pace.BICYCLE to (RouteLook.RIDDEN to RouteLook.BIKE),
            Pace.CAR to (RouteLook.DRIVEN to RouteLook.CAR)
        ).forEach { (pace, looks) ->
            val drawn = route.mapRoute(pace, at(2_000.0))
            assertEquals(listOf(looks.first, looks.second), drawn.legs.map { it.look })
            // Two of five kilometres: the grey part ends where the arrow is.
            assertEquals(.4, length(drawn.legs[0].points) / length(points), .002)
            assertEquals(.6, length(drawn.legs[1].points) / length(points), .002)
            assertEquals(points[6], drawn.turn)
        }
    }

    @Test fun `past a turn the mark moves to the next one and none marks the destination`() {
        assertEquals(points[8], route.mapRoute(Pace.BICYCLE, at(3_200.0)).turn)
        assertNull(route.mapRoute(Pace.BICYCLE, at(4_500.0)).turn)
    }

    @Test fun `on foot the way is dotted, behind the walker in grey, and the next turn is marked`() {
        assertEquals(listOf(RouteLook.WALK), route.mapRoute(Pace.WALK, null).legs.map { it.look })
        val drawn = route.mapRoute(Pace.WALK, at(2_000.0))
        assertEquals(listOf(RouteLook.WALKED, RouteLook.WALK), drawn.legs.map { it.look })
        assertEquals(points[6], drawn.turn)
    }
}
