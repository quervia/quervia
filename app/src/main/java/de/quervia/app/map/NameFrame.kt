package de.quervia.app.map

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import de.quervia.app.data.MapPoint
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.tan

/**
 * The stop the rider acts at next and its name, which the guidance map frames together: [at] on the map, the name [size] pixels
 * large and [offset] pixels from its ring; [pill], relative to the ring, the line to board hanging there, which the name keeps
 * clear of.
 */
internal data class FramedName(val at: MapPoint, val size: Size, val offset: Float, val pill: Rect? = null)

/** A camera worked out without the map: [target] in the middle of the free map, at [zoom], and the [side] the name fits on. */
internal data class NameCamera(val target: MapPoint, val zoom: Double, val side: LabelSide?)

/** The route's lines near a framed name: the [walks], which never run through it, and the [rides], which it keeps off where it can. */
internal class FrameCourse(val walks: List<List<MapPoint>> = emptyList(), val rides: List<List<MapPoint>> = emptyList())

/**
 * What the guidance map frames: [points] each [pointEdge] pixels clear of the free map's edges, and the [name] of the next stop
 * whole on a side of its ring, [nameEdge] clear of them, off the lines of the [course]. The map turns to [bearing].
 */
internal class NameFrame(
    val points: List<MapPoint>,
    val name: FramedName?,
    val course: FrameCourse = FrameCourse(),
    val bearing: Double = 0.0,
    val pointEdge: Float,
    val nameEdge: Float
)

/**
 * The closest camera, no nearer than [maxZoom], that holds [frame] in a free map of [free] size, pixels at [density]: the zoom
 * steps down until the points and the name fit on some side of its ring. Null without points; where the name fits nowhere even
 * at [minZoom], the points alone are framed and [NameCamera.side] is null.
 */
internal fun frameName(frame: NameFrame, free: Size, density: Float, maxZoom: Double, minZoom: Double = NAME_FRAME_MIN_ZOOM): NameCamera? {
    if (frame.points.isEmpty() || free.width <= 0f || free.height <= 0f) return null
    val world = WorldScreen(frame.bearing, density, frame.points.first())
    val zooms = generateSequence(maxZoom) { it - ZOOM_STEP }.takeWhile { it >= minZoom - ZOOM_STEP / 2 }
    val named = frame.name?.let { name ->
        // A side clear of the rides is worth up to [RIDE_CLEAR_ZOOMS] of zoom; past that the closest fit on a ride stands.
        var onRide: Pair<Double, NameCamera>? = null
        zooms.firstNotNullOfOrNull { zoom ->
            val fit = fitWithName(frame, name, world, free, zoom)
            val earlier = onRide
            when {
                earlier != null && zoom < earlier.first - RIDE_CLEAR_ZOOMS -> earlier.second
                fit == null -> null
                fit.clear -> fit.camera
                else -> {
                    if (earlier == null) onRide = zoom to fit.camera
                    null
                }
            }
        } ?: onRide?.second
    }
    return named ?: zooms.map { it to spread(frame, world, it) }.firstOrNull { (_, spread) -> spread.fits(free) }?.let { (zoom, spread) ->
        world.camera(spread.center / 2.0.pow(zoom).toFloat(), zoom, null)
    }
}

/** The points of [frame] at [zoom], each with its room. */
private fun spread(frame: NameFrame, world: WorldScreen, zoom: Double): Bounds {
    val scale = 2.0.pow(zoom).toFloat()
    return Bounds.around(frame.points.map { world.at(it) * scale }, frame.pointEdge)
}

/** A camera holding the frame, and whether its name stands [clear] of the rides. */
private class NameFit(val camera: NameCamera, val clear: Boolean)

/**
 * The camera at [zoom] that holds the points and [name] on the first side where it fits clear of the walks and the line to board,
 * a side clear of the rides first; null if none.
 */
private fun fitWithName(frame: NameFrame, name: FramedName, world: WorldScreen, free: Size, zoom: Double): NameFit? {
    val scale = 2.0.pow(zoom).toFloat()
    val spread = spread(frame, world, zoom)
    val ring = world.at(name.at) * scale
    fun List<List<MapPoint>>.segments() = flatMap { line -> line.map { world.at(it) * scale }.zipWithNext(::Segment) }
    val walks = frame.course.walks.segments()
    val rides = frame.course.rides.segments()
    val placed = PlacedName(ring, name.size, name.offset, name.pill)
    val fitting = sideOrder(leansWest = ring.x > spread.center.x).filter { side ->
        val box = placed.box(side)
        walks.none { it.crosses(box) } && placed.clearOfPill(side) && spread.with(box, frame.nameEdge).fits(free)
    }
    // The track only chooses the side, it is not framed.
    val clear = fitting.firstOrNull { side -> rides.none { it.crosses(placed.box(side)) } }
    val side = clear ?: fitting.firstOrNull() ?: return null
    return NameFit(world.camera(spread.with(placed.box(side), frame.nameEdge).center / scale, zoom, side), clear != null)
}

/** A rectangle grown to hold items, each with its own room around it. */
private data class Bounds(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val center get() = Offset((left + right) / 2, (top + bottom) / 2)

    fun with(box: Rect, edge: Float) =
        Bounds(minOf(left, box.left - edge), minOf(top, box.top - edge), maxOf(right, box.right + edge), maxOf(bottom, box.bottom + edge))

    fun fits(free: Size) = right - left <= free.width && bottom - top <= free.height

    companion object {
        fun around(points: List<Offset>, edge: Float) = Bounds(
            points.minOf { it.x } - edge,
            points.minOf { it.y } - edge,
            points.maxOf { it.x } + edge,
            points.maxOf { it.y } + edge
        )
    }
}

/**
 * The map as the screen shows it at zoom 0, turned to [bearing] and measured in pixels at [density] from [origin]: MapLibre's
 * world is 512 dp wide at zoom 0, and each zoom step doubles it.
 */
private class WorldScreen(bearing: Double, private val density: Float, origin: MapPoint) {
    private val turn = Math.toRadians(bearing)
    private val cosine = cos(turn)
    private val sine = sin(turn)
    private val originX = worldX(origin.longitude)
    private val originY = worldY(origin.latitude)

    /** The point's place on the screen at zoom 0, relative to the origin's. */
    fun at(point: MapPoint): Offset {
        val dx = (worldX(point.longitude) - originX) * WORLD_DP * density
        val dy = (worldY(point.latitude) - originY) * WORLD_DP * density
        return Offset((dx * cosine + dy * sine).toFloat(), (-dx * sine + dy * cosine).toFloat())
    }

    /** The camera whose target lies at [screen], a place on the screen at zoom 0, and the [side] the name takes. */
    fun camera(screen: Offset, zoom: Double, side: LabelSide?): NameCamera {
        val sx = screen.x.toDouble()
        val sy = screen.y.toDouble()
        // Turned back from the screen to the map.
        val dx = (sx * cosine - sy * sine) / (WORLD_DP * density)
        val dy = (sx * sine + sy * cosine) / (WORLD_DP * density)
        val longitude = (originX + dx) * FULL_CIRCLE - HALF_CIRCLE
        val y = originY + dy
        val latitude = Math.toDegrees(2 * atan(exp(PI * (1 - 2 * y))) - PI / 2)
        return NameCamera(MapPoint(latitude, longitude), zoom, side)
    }

    private fun worldX(longitude: Double) = (longitude + HALF_CIRCLE) / FULL_CIRCLE

    private fun worldY(latitude: Double): Double {
        val phi = Math.toRadians(latitude)
        return (1 - ln(tan(QUARTER_TURN + phi / 2)) / PI) / 2
    }
}

private const val WORLD_DP = 512.0
private const val QUARTER_TURN = PI / 4
private const val FULL_CIRCLE = 360.0
private const val HALF_CIRCLE = 180.0

/** How finely the zoom steps down until the frame fits. */
private const val ZOOM_STEP = .1

/** How much zoom a side of the name clear of the rides is worth. */
private const val RIDE_CLEAR_ZOOMS = 1.0

/** Below this the next stop's name is given up rather than the map zoomed out to a whole country. */
private const val NAME_FRAME_MIN_ZOOM = 5.0
