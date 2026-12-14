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
 * A stop's name the map frames with the route: its stop [at] on the map, the name [size] pixels large and [offset] from its ring;
 * on the side [last], the one facing a card on the map, only where another side would cost more than [PREFERENCE_ZOOMS] of zoom;
 * [pill], relative to the ring, the line to board hanging there, which the name keeps clear of; on a side away from the vehicle
 * [from] where it can.
 */
internal data class FramedName(
    val at: MapPoint,
    val size: Size,
    val offset: Float,
    val last: LabelSide? = null,
    val pill: Rect? = null,
    val from: MapPoint? = null
)

/** The route's lines near a framed name: the [walks] and the [rides], which never run through it. */
internal class FrameCourse(val walks: List<List<MapPoint>> = emptyList(), val rides: List<List<MapPoint>> = emptyList())

/**
 * A camera worked out without the map: [target] in the middle of the free map, at [zoom], and the [sides] the framed names fit
 * on, by their order; empty where they were given up.
 */
internal data class NameCamera(val target: MapPoint, val zoom: Double, val sides: List<LabelSide>) {
    /** The side of the only or first name. */
    val side get() = sides.firstOrNull()
}

/**
 * What a map frames: [points] each [pointEdge] pixels clear of the free map's edges, and [names] whole on a side of their rings,
 * [nameEdge] clear of them, apart from each other and off the lines of the [course]. The map turns to [bearing].
 */
internal class NameFrame(
    val points: List<MapPoint>,
    val names: List<FramedName>,
    val course: FrameCourse = FrameCourse(),
    val bearing: Double = 0.0,
    val pointEdge: Float,
    val nameEdge: Float
)

/**
 * This frame for a free map of [free] size, pixels at [density]: on board, on a strip lower than [NARROW_FREE_DP], only the stops
 * of the names, each with its name, centred; the vehicle may then lie outside. On foot the rider stays framed.
 */
internal fun NameFrame.onFree(free: Size, density: Float): NameFrame =
    if (names.none { it.from != null } || free.height >= NARROW_FREE_DP * density) {
        this
    } else {
        NameFrame(names.map { it.at }, names, course, bearing, pointEdge = nameEdge, nameEdge = nameEdge)
    }

/**
 * The closest camera, no nearer than [maxZoom], that holds [frame] in a free map of [free] size, pixels at [density]: the zoom
 * steps down until the points and every name fit on some side of its ring. Null without points; where the names fit nowhere even
 * at [minZoom], the points alone are framed and [NameCamera.sides] is empty.
 */
internal fun frameName(frame: NameFrame, free: Size, density: Float, maxZoom: Double, minZoom: Double = NAME_FRAME_MIN_ZOOM): NameCamera? {
    if (frame.points.isEmpty() || free.width <= 0f || free.height <= 0f) return null
    val world = WorldScreen(frame.bearing, density, frame.points.first())
    val zooms = generateSequence(maxZoom) { it - ZOOM_STEP }.takeWhile { it >= minZoom - ZOOM_STEP / 2 }
    val named = if (frame.names.isEmpty()) null else withNames(frame, world, free, zooms)
    return named ?: zooms.map { it to spread(frame, world, it) }.firstOrNull { (_, spread) -> spread.fits(free) }?.let { (zoom, spread) ->
        world.camera(spread.center / 2.0.pow(zoom).toFloat(), zoom, emptyList())
    }
}

/**
 * The closest of the [zooms] that holds the points and the names: each name off its side facing a card is worth up to
 * [PREFERENCE_ZOOMS] of zoom; past that the closest fit that gives up that preference stands.
 */
private fun withNames(frame: NameFrame, world: WorldScreen, free: Size, zooms: Sequence<Double>): NameCamera? {
    val framing = Framing(frame, world)
    var loose: Pair<Double, NameCamera>? = null
    return zooms.firstNotNullOfOrNull { zoom ->
        val earlier = loose
        if (earlier != null && zoom < earlier.first - PREFERENCE_ZOOMS) {
            earlier.second
        } else {
            fitWithNames(framing, free, zoom, strict = true) ?: run {
                if (earlier == null &&
                    frame.names.any {
                        it.last != null
                    }
                ) {
                    loose = fitWithNames(framing, free, zoom, strict = false)?.let { zoom to it }
                }
                null
            }
        }
    } ?: loose?.second
}

/** The points of [frame] at [zoom], each with its room. */
private fun spread(frame: NameFrame, world: WorldScreen, zoom: Double): Bounds {
    val scale = 2.0.pow(zoom).toFloat()
    return Bounds.around(frame.points.map { world.at(it) * scale }, frame.pointEdge)
}

/**
 * The camera at [zoom] that holds the points and each name on the first of its sides where it fits clear of the walks, the rides,
 * its line to board and the names before it, [strict]ly also not on its [FramedName.last]; null if one fits nowhere.
 */
private fun fitWithNames(framing: Framing, free: Size, zoom: Double, strict: Boolean): NameCamera? {
    val frame = framing.frame
    val world = framing.world
    val scale = 2.0.pow(zoom).toFloat()
    var all = spread(frame, world, zoom)
    val middle = all.center
    val boxes = mutableListOf<Rect>()
    val sides = frame.names.mapIndexed { i, name ->
        val placed = PlacedName(world.at(name.at) * scale, name.size, name.offset, name.pill)
        val order = sideOrder(leansWest = placed.at.x > middle.x, name.last, framing.away[i])
        order.filter { !strict || it != name.last }.firstOrNull { side ->
            val box = placed.box(side)
            val grown = all.with(box, frame.nameEdge)
            val clear = !framing.crosses(box, scale) && placed.clearOfPill(side) && boxes.none { it.overlaps(box) }
            (clear && grown.fits(free)).also { fits ->
                if (fits) {
                    all = grown
                    boxes += box
                }
            }
        } ?: return null
    }
    return world.camera(all.center / scale, zoom, sides)
}

/**
 * The [frame] on the [world]'s screen: its walks and rides at zoom 0, worked out once for every zoom tried, and for each name the
 * way [away] from its vehicle.
 */
private class Framing(val frame: NameFrame, val world: WorldScreen) {
    private val lines = (frame.course.walks + frame.course.rides).flatMap { line -> line.map(world::at).zipWithNext(::Segment) }
    val away = frame.names.map { name -> name.from?.let { world.at(name.at) - world.at(it) } ?: Offset.Zero }

    /** Whether a line runs through [box], a box on the screen at a zoom of [scale]. */
    fun crosses(box: Rect, scale: Float): Boolean {
        val atZero = Rect(box.left / scale, box.top / scale, box.right / scale, box.bottom / scale)
        return lines.any { it.crosses(atZero) }
    }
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

    /** The camera whose target lies at [screen], a place on the screen at zoom 0, and the [sides] the names take. */
    fun camera(screen: Offset, zoom: Double, sides: List<LabelSide>): NameCamera {
        val sx = screen.x.toDouble()
        val sy = screen.y.toDouble()
        // Turned back from the screen to the map.
        val dx = (sx * cosine - sy * sine) / (WORLD_DP * density)
        val dy = (sx * sine + sy * cosine) / (WORLD_DP * density)
        val longitude = (originX + dx) * FULL_CIRCLE - HALF_CIRCLE
        val y = originY + dy
        val latitude = Math.toDegrees(2 * atan(exp(PI * (1 - 2 * y))) - PI / 2)
        return NameCamera(MapPoint(latitude, longitude), zoom, sides)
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

/** How much zoom keeping a name off the side facing a card is worth. */
private const val PREFERENCE_ZOOMS = 1.0

/** A free map lower than this in dp has no room for the vehicle as well as the stop and its name. */
private const val NARROW_FREE_DP = 96f

/** Below this the next stop's name is given up rather than the map zoomed out to a whole country. */
private const val NAME_FRAME_MIN_ZOOM = 5.0
