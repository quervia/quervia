package de.quervia.app

import de.quervia.app.data.METERS_PER_DEGREE_LATITUDE
import de.quervia.app.data.MapPoint
import de.quervia.app.data.metersPerDegreeLongitude
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.ln
import kotlin.math.round
import kotlin.math.sin
import kotlin.math.sinh
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TileGridTest {
    private val stop = MapPoint(50.9050, 6.9440)
    private val beside = off(stop, east = 29.0)

    private fun off(point: MapPoint, east: Double = 0.0, north: Double = 0.0) = MapPoint(
        point.latitude + north / METERS_PER_DEGREE_LATITUDE,
        point.longitude + east / metersPerDegreeLongitude(point.latitude)
    )

    /** [point] as a tile of [zoom] gives it back. */
    private fun stored(point: MapPoint, zoom: Int): MapPoint {
        val around = 8192.0 * (1 shl zoom)
        val s = sin(point.latitude * PI / 180)
        val x = round((point.longitude + 180) / 360 * around)
        val y = round((0.5 - ln((1 + s) / (1 - s)) / (4 * PI)) * around)
        return MapPoint(atan(sinh(PI * (1 - 2 * y / around))) * 180 / PI, x / around * 360 - 180)
    }

    private fun walk(from: MapPoint, to: MapPoint, zoom: Int, look: String = "OFFERED_WALK") =
        look to listOf(stored(from, zoom), stored(to, zoom))

    private fun joins(vararg walks: Pair<String, List<MapPoint>>) = walkJoins(walks.toList(), beside, stop, "OFFERED_WALK")

    @Test fun aWalkIsFoundAsTilesOfAnyZoomStoreIt() {
        for (zoom in 9..18) {
            assertTrue("zoom $zoom", joins(walk(beside, stop, zoom)))
            val corner = off(stop, east = 10.0)
            assertTrue("onto a walk, zoom $zoom", joins(walk(beside, corner, zoom), walk(corner, stop, zoom)))
        }
    }

    @Test fun aMissingOrMisplacedWalkIsNotFound() {
        assertFalse(joins())
        for (zoom in 9..18) {
            assertFalse("elsewhere, zoom $zoom", joins(walk(off(stop, east = -60.0), stop, zoom)))
            assertFalse("from the stop, zoom $zoom", joins(walk(stop, stop, zoom)))
            assertFalse("other look, zoom $zoom", joins(walk(beside, stop, zoom, "WALK")))
            val onto = off(stop, east = 10.0)
            assertFalse("onto nothing, zoom $zoom", joins(walk(beside, onto, zoom), walk(off(stop, east = 20.0), stop, zoom)))
        }
        for (zoom in 10..18) {
            for ((east, north) in listOf(4.0 to 0.0, -4.0 to 0.0, 0.0 to 4.0, 0.0 to -4.0)) {
                assertFalse("start $east $north, zoom $zoom", joins(walk(off(beside, east, north), stop, zoom)))
                assertFalse("end $east $north, zoom $zoom", joins(walk(beside, off(stop, east, north), zoom)))
            }
        }
    }

    @Test fun aFinerTileIsHeldToItsOwnGrid() {
        assertTrue(inTiles(stored(beside, 16), beside))
        assertFalse(inTiles(stored(off(beside, east = 1.0), 16), beside))
        assertTrue("3 m a step at zoom 10", inTiles(stored(off(beside, east = 1.0), 10), beside))
    }
}
