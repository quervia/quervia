package de.quervia.app.map

import de.quervia.app.data.MapPoint
import kotlin.math.cos
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CorridorTest {
    private val start = MapPoint(50.9300, 6.9300)

    // About 7 km north in 30 m steps, like a real route with many points.
    private val route = (0..233).map { MapPoint(50.9300 + it * 30 / 110_574.0, 6.9300) }

    private fun inside(point: MapPoint, box: List<MapPoint>) =
        point.latitude in box[0].latitude..box[2].latitude && point.longitude in box[0].longitude..box[2].longitude

    @Test fun everyPointOfTheRouteAndItsSurroundingsLieInABox() {
        val boxes = corridor(route)
        assertTrue(boxes.size in 15..20)
        val side = 240 / (111_320.0 * cos(Math.toRadians(50.93)))
        for (point in route) {
            for (offset in listOf(-side, side)) {
                val beside = MapPoint(point.latitude, point.longitude + offset)
                assertTrue("$beside", boxes.any { inside(beside, it) })
            }
        }
        assertTrue(boxes.none { inside(MapPoint(50.93, 6.9300 + 2 * side), it) })
    }

    @Test fun aSinglePointStillGetsItsSurroundings() {
        val box = corridor(listOf(start)).single()
        assertTrue(inside(MapPoint(50.9320, 6.9330), box))
        assertEquals(box.first(), box.last())
    }
}
