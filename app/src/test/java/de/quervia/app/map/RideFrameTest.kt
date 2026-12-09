package de.quervia.app.map

import de.quervia.app.data.MapPoint
import de.quervia.app.planner.Vehicle
import de.quervia.app.transit.LineColors
import org.junit.Assert.assertEquals
import org.junit.Test

class RideFrameTest {
    // A track running north, a point every 100 m or so, and a walk east from its end.
    private val track = (0..20).map { MapPoint(50.9 + it * 0.0009, 6.95) }
    private val walk = (0..5).map { MapPoint(track.last().latitude, 6.95 + it * 0.0014) }
    private val line = LineColors(0, 0)

    @Test fun `on the way the camera holds the vehicle and the track ahead of it, not all of it`() {
        val shown = rideFrame(Vehicle(track[0], 0.0, line, track, getOff = false, walk = walk), ahead = 250.0)
        assertEquals(track[0], shown.first())
        // 250 m along the track end between its third and fourth point: up to the fourth; nothing of the walk.
        assertEquals(track.take(4), shown.drop(1))
    }

    @Test fun `from getting off next the camera holds the stop to get off at and where the walk leaves it`() {
        val ahead = track.drop(15)
        val shown = rideFrame(Vehicle(ahead[0], 0.0, line, ahead, getOff = true, walk = walk), ahead = 300.0, walk = 150.0)
        assertEquals(listOf(ahead[0]) + ahead + walk.take(3), shown)
    }
}
