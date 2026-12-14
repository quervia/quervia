package de.quervia.app.map

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import de.quervia.app.data.METERS_PER_DEGREE_LATITUDE
import de.quervia.app.data.MapPoint
import de.quervia.app.data.metersPerDegreeLongitude
import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NameFrameTest {
    private val density = 2.625f
    private var free = Size(1080f, 1300f)
    private val rider = MapPoint(50.9360, 6.9470)
    private val name = Size(420f, 130f)
    private val offset = 30f
    private val pointEdge = 48 * density
    private val nameEdge = 16 * density

    /** Where [point] lands in the free map under [camera], worked out on a flat map around it: good to a pixel over a few km. */
    private fun screen(camera: NameCamera, point: MapPoint, bearing: Double = 0.0): Offset {
        val perMeter = pixelsPerMeter(camera.zoom, camera.target.latitude, density)
        val east = (point.longitude - camera.target.longitude) * metersPerDegreeLongitude(camera.target.latitude) * perMeter
        val south = -(point.latitude - camera.target.latitude) * METERS_PER_DEGREE_LATITUDE * perMeter
        val turn = Math.toRadians(bearing)
        val x = east * cos(turn) + south * sin(turn)
        val y = -east * sin(turn) + south * cos(turn)
        return Offset((free.width / 2 + x).toFloat(), (free.height / 2 + y).toFloat())
    }

    private fun inside(box: Rect, edge: Float) =
        box.left >= edge - 2 && box.top >= edge - 2 && box.right <= free.width - edge + 2 && box.bottom <= free.height - edge + 2

    private fun assertFramed(frame: NameFrame, camera: NameCamera) {
        frame.points.forEach { point ->
            val at = screen(camera, point, frame.bearing)
            assertTrue("$point at $at", inside(Rect(at, at), frame.pointEdge))
        }
        val stop = frame.names.single()
        val box = PlacedName(screen(camera, stop.at, frame.bearing), stop.size, stop.offset).box(camera.side!!)
        assertTrue("name at $box", inside(box, frame.nameEdge))
    }

    @Test fun aStopNearByIsFramedAtStreetLevelWithItsNameWhole() {
        val stop = MapPoint(50.9368, 6.9478)
        val frame = NameFrame(listOf(rider, stop), listOf(FramedName(stop, name, offset)), pointEdge = pointEdge, nameEdge = nameEdge)
        val camera = frameName(frame, free, density, maxZoom = 17.0)!!
        assertEquals(17.0, camera.zoom, 1e-9)
        assertFramed(frame, camera)
    }

    @Test fun theNameIsRoomedLikeThePoints() {
        // Two kilometres apart across the corner of the map, with a long name that juts out of their span on every side: the
        // stop needs a wider view with its name than the points alone.
        val stop = MapPoint(50.9540, 6.9750)
        free = Size(1080f, 1080f)
        val named =
            NameFrame(listOf(rider, stop), listOf(FramedName(stop, Size(900f, 300f), offset)), pointEdge = pointEdge, nameEdge = nameEdge)
        val bare = NameFrame(listOf(rider, stop), emptyList(), pointEdge = pointEdge, nameEdge = nameEdge)
        val withName = frameName(named, free, density, maxZoom = 17.0)!!
        val without = frameName(bare, free, density, maxZoom = 17.0)!!
        assertTrue("${withName.zoom} < ${without.zoom}", withName.zoom < without.zoom)
        assertFramed(named, withName)
        assertNull(without.side)
    }

    @Test fun theNameNeverStandsAcrossTheWalk() {
        // The walk reaches the stop from the west: the name, which would lean west towards the middle, takes another side.
        val stop = MapPoint(50.9360, 6.9500)
        val walk = listOf(rider, MapPoint(50.9360, 6.9490), stop)
        val frame =
            NameFrame(
                listOf(rider, stop),
                listOf(FramedName(stop, name, offset)),
                FrameCourse(walks = listOf(walk)),
                pointEdge = pointEdge,
                nameEdge = nameEdge
            )
        val camera = frameName(frame, free, density, maxZoom = 17.0)!!
        assertNotEquals(LabelSide.WEST, camera.side)
        assertFramed(frame, camera)
        val box = PlacedName(screen(camera, stop), name, offset).box(camera.side!!)
        val line = walk.map { screen(camera, it) }.zipWithNext(::Segment)
        assertTrue(line.none { it.crosses(box) })
    }

    @Test fun aNameKeepsOffTheSideFacingTheCardWhereAnotherFits() {
        // The stop east of the rider would lean west, towards the middle and the card on the left; it takes another side.
        val stop = MapPoint(50.9360, 6.9500)
        fun framed(last: LabelSide?) =
            NameFrame(listOf(rider, stop), listOf(FramedName(stop, name, offset, last)), pointEdge = pointEdge, nameEdge = nameEdge)
        assertEquals(LabelSide.WEST, frameName(framed(null), free, density, maxZoom = 17.0)!!.side)
        val facing = framed(LabelSide.WEST)
        val camera = frameName(facing, free, density, maxZoom = 17.0)!!
        assertNotEquals(LabelSide.WEST, camera.side)
        assertFramed(facing, camera)
    }

    @Test fun theNameTakesASideClearOfTheRideWhereOneFits() {
        // Coming from the east, the name would lean east towards the middle, along the ride that leaves the stop eastwards.
        val stop = MapPoint(50.9360, 6.9500)
        val from = MapPoint(50.9362, 6.9530)
        val ride = listOf(stop, MapPoint(50.9360, 6.9525))
        val frame =
            NameFrame(
                listOf(from, stop),
                listOf(FramedName(stop, name, offset)),
                FrameCourse(rides = listOf(ride)),
                pointEdge = pointEdge,
                nameEdge = nameEdge
            )
        val camera = frameName(frame, free, density, maxZoom = 17.0)!!
        assertFramed(frame, camera)
        val box = PlacedName(screen(camera, stop), name, offset).box(camera.side!!)
        assertTrue("${camera.side} on the ride", ride.map { screen(camera, it) }.zipWithNext(::Segment).none { it.crosses(box) })
    }

    @Test fun aTurnedMapFramesWhatItShowsTurned() {
        // Going east, the stop ahead stands above the rider on the screen.
        val stop = MapPoint(50.9360, 6.9560)
        val frame = NameFrame(
            listOf(rider, stop),
            listOf(FramedName(stop, name, offset)),
            bearing = 90.0,
            pointEdge = pointEdge,
            nameEdge = nameEdge
        )
        val camera = frameName(frame, free, density, maxZoom = 17.0)!!
        assertFramed(frame, camera)
        assertTrue(screen(camera, stop, 90.0).y < screen(camera, rider, 90.0).y)
    }

    @Test fun aNameTooLargeForTheMapLeavesThePointsFramed() {
        val stop = MapPoint(50.9362, 6.9472)
        val huge = FramedName(stop, Size(2000f, 400f), offset)
        val camera =
            frameName(NameFrame(listOf(rider, stop), listOf(huge), pointEdge = pointEdge, nameEdge = nameEdge), free, density, 17.0)
        assertNotNull(camera)
        assertNull(camera!!.side)
        assertEquals(17.0, camera.zoom, 1e-9)
    }

    @Test fun aNameNeverStandsAcrossTheRideEvenWhereItsOtherSidesFaceTheCard() {
        // The ride runs through the east and west of the stop; only the side above, the one facing the card, is clear of it.
        val stop = MapPoint(50.9360, 6.9500)
        val ride = listOf(MapPoint(50.9360, 6.9470), stop, MapPoint(50.9360, 6.9530))
        val frame = NameFrame(
            listOf(rider, stop),
            listOf(FramedName(stop, name, offset, last = LabelSide.ABOVE)),
            FrameCourse(rides = listOf(ride)),
            pointEdge = pointEdge,
            nameEdge = nameEdge
        )
        val camera = frameName(frame, free, density, maxZoom = 17.0)!!
        val box = PlacedName(screen(camera, stop), name, offset).box(camera.side!!)
        assertTrue("${camera.side} on the ride", ride.map { screen(camera, it) }.zipWithNext(::Segment).none { it.crosses(box) })
    }

    @Test fun alongTheRideTheNameTakesTheSideAwayFromTheVehicle() {
        // The line runs south to north through the stop; the vehicle comes from the south-west, so the name stands east.
        val stop = MapPoint(50.9360, 6.9500)
        val ride = listOf(MapPoint(50.9340, 6.9500), stop, MapPoint(50.9380, 6.9500))
        val vehicle = MapPoint(50.9345, 6.9490)
        val frame = NameFrame(
            listOf(vehicle, stop),
            listOf(FramedName(stop, name, offset, from = vehicle)),
            FrameCourse(rides = listOf(ride)),
            pointEdge = pointEdge,
            nameEdge = nameEdge
        )
        assertEquals(LabelSide.EAST, frameName(frame, free, density, maxZoom = 17.0)!!.side)
    }

    @Test fun onAStripTooLowForTheVehicleTheStopIsFramedWithItsName() {
        // 90 dp of free map: the vehicle 1.5 km away is given up, the stop and its name stand whole in the middle.
        free = Size(1080f, 90 * density)
        val stop = MapPoint(50.9360, 6.9500)
        val vehicle = MapPoint(50.9230, 6.9500)
        val small = Size(300f, 60f)
        val frame = NameFrame(
            listOf(vehicle, stop),
            listOf(FramedName(stop, small, offset, from = vehicle)),
            pointEdge = pointEdge,
            nameEdge = nameEdge
        ).onFree(free, density)
        assertEquals(listOf(stop), frame.points)
        val camera = frameName(frame, free, density, maxZoom = 17.0)!!
        val at = screen(camera, stop)
        val box = PlacedName(at, small, offset).box(camera.side!!)
        assertTrue("name at $box", inside(box, 0f))
        assertTrue("stop at $at", inside(Rect(at, at), 0f))
    }

    @Test fun aMapHighEnoughKeepsTheVehicleInTheFrame() {
        val stop = MapPoint(50.9360, 6.9500)
        val vehicle = MapPoint(50.9330, 6.9500)
        val frame =
            NameFrame(
                listOf(vehicle, stop),
                listOf(FramedName(stop, name, offset, from = vehicle)),
                pointEdge = pointEdge,
                nameEdge = nameEdge
            )
        assertEquals(frame, frame.onFree(Size(1080f, 96 * density), density))
    }

    @Test fun onFootTheRiderStaysFramedOnALowStrip() {
        val stop = MapPoint(50.9360, 6.9500)
        val frame = NameFrame(listOf(rider, stop), listOf(FramedName(stop, name, offset)), pointEdge = pointEdge, nameEdge = nameEdge)
        assertEquals(frame, frame.onFree(Size(1080f, 60 * density), density))
    }
}
