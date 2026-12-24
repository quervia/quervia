package de.quervia.app.map

import de.quervia.app.data.METERS_PER_DEGREE_LATITUDE
import de.quervia.app.data.MapPoint
import de.quervia.app.data.metersPerDegreeLongitude
import de.quervia.app.guidance.Navigation
import de.quervia.app.guidance.Pace
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.sin

/**
 * The view the following camera looks through, in pixels: [width] across; the rider stands [above] below the free map's top edge
 * and [below] above its bottom edge, at the middle of the padded view, which is where the tilted camera looks. [height] is the
 * whole view's: MapLibre puts the camera 1.5 view heights from that middle. A metre takes [pixelsAtZoom0] pixels at zoom 0 there.
 */
internal class FollowView(
    val width: Float,
    val height: Float,
    val above: Float,
    val below: Float,
    val margin: Float,
    val pixelsAtZoom0: Double
) {
    /** How far the camera stands from the rider, in pixels. */
    val camera get() = CAMERA_HEIGHTS * height
}

/** How far the map may zoom out while following: [reach] metres straight ahead stay in view at the widest. */
internal enum class FollowReach(val meters: Double) {
    BICYCLE(BICYCLE_REACH_METERS),
    CAR(CAR_REACH_METERS);

    companion object {
        /** By bicycle or car the map zooms out as far as the next turn needs; on foot it keeps street level. */
        fun of(navigation: Navigation): FollowReach? = if (navigation.connection != null) {
            null
        } else {
            when (navigation.pace) {
                Pace.BICYCLE -> BICYCLE
                Pace.CAR -> CAR
                Pace.WALK -> null
            }
        }
    }
}

private const val BICYCLE_REACH_METERS = 1_000.0
private const val CAR_REACH_METERS = 3_000.0

/**
 * The zoom at which the following map, tilted by [FOLLOW_TILT] and turned to [bearing], shows [turn] inside the free map of [view],
 * no higher than [TURN_SHARE] of the way from the rider at [rider] to its upper edge: street level ([FOLLOW_ZOOM]) where it fits
 * there, else as close as it fits, and at most as wide as [reach] needs.
 */
internal fun turnZoom(rider: MapPoint, turn: MapPoint, bearing: Double, view: FollowView, reach: FollowReach): Double {
    // Without free map above the rider there is nothing to fit: street level, as on foot.
    if (view.above <= 0f) return FOLLOW_ZOOM
    val widest = minOf(FOLLOW_ZOOM, reachZoom(reach, view))
    val angle = Math.toRadians(bearing)
    val east = (turn.longitude - rider.longitude) * metersPerDegreeLongitude(rider.latitude)
    val north = (turn.latitude - rider.latitude) * METERS_PER_DEGREE_LATITUDE
    val ahead = north * cos(angle) + east * sin(angle)
    val side = east * cos(angle) - north * sin(angle)
    val fits = { zoom: Double -> view.shows(ahead, side, view.pixelsAtZoom0 * 2.0.pow(zoom)) }
    return when {
        fits(FOLLOW_ZOOM) -> FOLLOW_ZOOM
        !fits(widest) -> widest
        else -> {
            // Closer zooms spread every point farther from the rider: the closest one that still holds the turn lies between.
            var far = widest
            var near = FOLLOW_ZOOM
            repeat(SEARCH_STEPS) {
                val middle = (far + near) / 2
                if (fits(middle)) far = middle else near = middle
            }
            far
        }
    }
}

/** The zoom at which [reach] straight ahead stands at [TURN_SHARE] of the way to the free map's upper edge. */
internal fun reachZoom(reach: FollowReach, view: FollowView): Double {
    val angle = Math.toRadians(FOLLOW_TILT)
    val camera = view.camera
    val up = TURN_SHARE * view.above
    // The flat distance in pixels that the tilted camera shows [up] pixels above the middle.
    val ground = up * camera / (camera * cos(angle) - up * sin(angle))
    return log2(ground / (reach.meters * view.pixelsAtZoom0))
}

/**
 * Whether a point [ahead] metres in front of the rider and [side] metres to the right lies inside the free map at [pixelsPerMeter]:
 * at most [TURN_SHARE] of the way up, and [FollowView.margin] clear of the other edges.
 */
private fun FollowView.shows(ahead: Double, side: Double, pixelsPerMeter: Double): Boolean {
    val angle = Math.toRadians(FOLLOW_TILT)
    val depth = camera + ahead * pixelsPerMeter * sin(angle)
    if (depth <= 0) return false
    val up = camera * ahead * pixelsPerMeter * cos(angle) / depth
    val right = camera * side * pixelsPerMeter / depth
    return up <= TURN_SHARE * above && -up <= below - margin && abs(right) <= width / 2 - margin
}

/**
 * The zoom the following camera takes: [wanted], unless it differs from the [shown] one by less than [LEAST_ZOOM_CHANGE], so the map does
 * not breathe with every fix.
 */
internal fun steadyZoom(shown: Double?, wanted: Double): Double =
    if (shown != null && abs(wanted - shown) < LEAST_ZOOM_CHANGE) shown else wanted

/** The guidance's zoom at street level, and the closest the following camera comes. */
internal const val FOLLOW_ZOOM = 17.0

/** The following camera's tilt, in degrees. */
internal const val FOLLOW_TILT = 45.0

/** The least change of zoom the following camera makes. */
internal const val LEAST_ZOOM_CHANGE = .25

/** How high the next turn may stand: this share of the way from the rider to the free map's upper edge. */
private const val TURN_SHARE = .8

/** MapLibre's camera stands this many view heights from the middle it looks at (a field of view of about 37°). */
private const val CAMERA_HEIGHTS = 1.5

private const val SEARCH_STEPS = 24
