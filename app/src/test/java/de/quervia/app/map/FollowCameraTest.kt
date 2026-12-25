package de.quervia.app.map

import android.app.Application
import de.quervia.app.data.LocationOutcome
import de.quervia.app.data.METERS_PER_DEGREE_LATITUDE
import de.quervia.app.data.MapPoint
import de.quervia.app.data.metersPerDegreeLongitude
import de.quervia.app.guidance.Navigator
import de.quervia.app.guidance.Pace
import de.quervia.app.guidance.RecordedWalk
import de.quervia.app.guidance.WalkLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.maplibre.android.camera.CameraPosition
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** When the following map moves; here every move is over before the next position, as on the phone. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class FollowCameraTest {
    private val here = MapPoint(50.9413, 6.9583)

    private fun north(meters: Double, east: Double = 0.0) =
        MapPoint(here.latitude + meters / METERS_PER_DEGREE_LATITUDE, here.longitude + east / metersPerDegreeLongitude(here.latitude))

    private fun camera(
        at: MapPoint = here,
        bearing: Double = 0.0,
        zoom: Double = FOLLOW_ZOOM,
        tilt: Double = FOLLOW_TILT,
        top: Double = 900.0
    ) = CameraPosition.Builder().target(at.latLng()).zoom(zoom).tilt(tilt).bearing(bearing).padding(0.0, top, 0.0, 300.0).build()

    /** The cameras the map moves to while it follows [wanted] one after the other, the first one included. */
    private fun moves(wanted: List<CameraPosition>) = wanted.fold(emptyList<CameraPosition>()) { taken, next ->
        if (taken.isEmpty() || worthMoving(taken.last(), next)) taken + next else taken
    }

    @Test fun `a position that strays by decimetres leaves the map at rest`() {
        val strays = listOf(0.0 to 0.0, .4 to .3, -.5 to .2, .1 to -.6, .6 to .5, -.3 to -.4)
        assertEquals(1, moves(strays.map { (n, e) -> camera(north(n, e)) }).size)
    }

    @Test fun `small moves add up, however slow`() {
        for (speed in listOf(.1, .3, .5, 1.2, 14.0)) {
            val positions = (0..120).map { north(it * speed) }
            var shown = camera(positions.first())
            for (position in positions) {
                val wanted = camera(position)
                if (worthMoving(shown, wanted)) shown = wanted
                val behind = metersBetween(checkNotNull(shown.target?.toMapPoint()), position)
                assertTrue("at $speed m/s the map is $behind m behind", behind < LEAST_MOVE_METERS)
            }
        }
    }

    @Test fun `a walker moves the map with every position`() {
        val positions = (0..60).map { camera(north(it * 1.2)) }
        assertEquals(positions.size, moves(positions).size)
    }

    @Test fun `along a real walk with stairs and turns the map keeps up with place and direction`() {
        val route = RecordedWalk.HEIDELBERG.route
        val line = WalkLine(route)
        val navigator = Navigator(route, Pace.WALK)
        var shown: CameraPosition? = null
        var meters = 0.0
        while (meters < line.length) {
            val progress = checkNotNull(navigator.update(LocationOutcome.Fix(line.at(meters), 5f, false)))
            val wanted = camera(progress.position, progress.bearing)
            if (shown?.let { worthMoving(it, wanted) } != false) shown = wanted
            val target = checkNotNull(shown.target?.toMapPoint())
            assertTrue("place at $meters m", metersBetween(target, progress.position) < LEAST_MOVE_METERS)
            assertTrue("direction at $meters m", degreesOffNorth(shown.bearing - progress.bearing) < LEAST_TURN_DEGREES)
            meters += .4
        }
    }

    @Test fun `turning on the spot turns the map, also across north`() {
        assertTrue(worthMoving(camera(bearing = 10.0), camera(bearing = 40.0)))
        assertTrue(worthMoving(camera(bearing = 357.0), camera(bearing = 4.0)))
        assertFalse(worthMoving(camera(bearing = 359.0), camera(bearing = 1.0)))
        // Two degrees a second: each too small, together a turn.
        val turned = moves((0..45).map { camera(bearing = it * 2.0) })
        assertTrue("the last camera points at ${turned.last().bearing}", 90.0 - turned.last().bearing < LEAST_TURN_DEGREES)
    }

    @Test fun `another zoom, tilt or free map always moves it`() {
        assertTrue(worthMoving(camera(), camera(zoom = FOLLOW_ZOOM - LEAST_ZOOM_CHANGE)))
        assertTrue(worthMoving(camera(), camera(tilt = 0.0)))
        assertTrue(worthMoving(camera(), camera(top = 960.0)))
        assertTrue(worthMoving(CameraPosition.Builder(camera()).padding(null as DoubleArray?).build(), camera()))
        assertFalse(worthMoving(camera(), camera(top = 900.4)))
    }
}
