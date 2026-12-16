package de.quervia.app.map

import de.quervia.app.data.METERS_PER_DEGREE_LATITUDE
import de.quervia.app.data.MapPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** How far the following map zooms out to show the next turn by bicycle or car. */
class FollowZoomTest {
    private val rider = MapPoint(50.94, 6.96)
    private val density = 2.625f

    // A phone upright, 1080 × 2400: the head covers 520 px, the foot 300 px; the rider at 72 % of the free map.
    private val perMeter = pixelsPerMeter(0.0, rider.latitude, density)
    private val view = run {
        val top = 520.0
        val bottom = 300.0
        val free = 2_400 - top - bottom
        val middle = (top + free * .45 + 2_400 - bottom) / 2
        FollowView(1_080f, 2_400f, (middle - top).toFloat(), (2_400 - bottom - middle).toFloat(), 24 * density, perMeter)
    }

    private fun ahead(meters: Double) = MapPoint(rider.latitude + meters / METERS_PER_DEGREE_LATITUDE, rider.longitude)

    private fun zoom(meters: Double, reach: FollowReach = FollowReach.CAR) = turnZoom(rider, ahead(meters), 0.0, view, reach)

    @Test fun `a nearer turn gives a closer zoom`() {
        val near = zoom(400.0)
        val far = zoom(1_200.0)
        assertTrue("$near after 400 m, $far after 1.2 km", near > far)
    }

    @Test fun `a turn close by keeps today's zoom, one far away the widest of the mode`() {
        assertEquals(FOLLOW_ZOOM, zoom(50.0), 0.0)
        FollowReach.entries.forEach { reach ->
            assertEquals(reachZoom(reach, view), zoom(20_000.0, reach), 0.0)
        }
        assertTrue(reachZoom(FollowReach.CAR, view) < reachZoom(FollowReach.BICYCLE, view))
    }

    @Test fun `the zoom never leaves its bounds, wherever the turn lies`() {
        FollowReach.entries.forEach { reach ->
            val widest = reachZoom(reach, view)
            listOf(0.0, 90.0, 180.0, 270.0).forEach { bearing ->
                listOf(10.0, 300.0, 800.0, 2_500.0, 9_000.0).forEach { meters ->
                    val zoom = turnZoom(rider, ahead(meters), bearing, view, reach)
                    assertTrue("$reach $bearing° $meters m: $zoom", zoom in widest..FOLLOW_ZOOM)
                }
            }
        }
    }

    @Test fun `the turn stands no higher than four fifths of the way to the top`() {
        val zoom = zoom(1_200.0)
        assertTrue(zoom < FOLLOW_ZOOM)
        // The turn just fits: one a little nearer takes a closer zoom, one a little farther a wider one.
        assertTrue(zoom(1_150.0) > zoom)
        assertTrue(zoom(1_250.0) < zoom)
    }

    @Test fun `without free map above the rider the map stays at street level`() {
        val covered = FollowView(1_080f, 2_400f, 0f, 300f, 24 * density, perMeter)
        assertEquals(FOLLOW_ZOOM, turnZoom(rider, ahead(1_200.0), 0.0, covered, FollowReach.CAR), 0.0)
    }

    @Test fun `a change under a quarter level is not made`() {
        assertEquals(15.0, steadyZoom(15.0, 15.2), 0.0)
        assertEquals(15.0, steadyZoom(15.0, 14.8), 0.0)
        assertEquals(14.7, steadyZoom(15.0, 14.7), 0.0)
        assertEquals(16.4, steadyZoom(null, 16.4), 0.0)
    }
}
