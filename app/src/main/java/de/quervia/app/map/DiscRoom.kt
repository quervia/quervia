package de.quervia.app.map

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import kotlin.math.abs

/**
 * The own position's disc on the map and the room it keeps, in pixels: its radius [disc], the [clear] room kept to the free map's
 * edge where the map moves it in, and the [most] the map shifts for it.
 */
internal class DiscRoom(val disc: Float, val clear: Float, val most: Float) {
    companion object {
        /**
         * The disc with its halo, or the accuracy circle of radius [circle] pixels around it where that is larger, up to
         * [POSITION_CIRCLE_MOST_DP]: a larger circle may run under the controls.
         */
        fun of(density: Float, circle: Float = 0f) = DiscRoom(
            maxOf(POSITION_HALO_DP * density, minOf(circle, POSITION_CIRCLE_MOST_DP * density)),
            POSITION_CLEAR_DP * density,
            POSITION_SHIFT_MOST_DP * density
        )
    }
}

/**
 * How far to shift the map along one axis (positive moves what is shown toward the end of the axis) so the own position's disc,
 * centred at [at], is whole within [along] with room to spare, or wholly outside it. Null where it already is, or where no
 * shift within reach gets it there while [keep] (the framed place) stays within [keepIn]. Of the shifts that do, the shorter.
 */
internal fun positionShift(
    at: Float,
    along: ClosedFloatingPointRange<Float>,
    keep: Float,
    keepIn: ClosedFloatingPointRange<Float>,
    room: DiscRoom
): Float? {
    val (from, to) = along.start to along.endInclusive
    val disc = room.disc
    val whole = at - disc >= from && at + disc <= to
    val outside = at + disc <= from || at - disc >= to
    if (whole || outside) return null
    return listOf(from + disc + room.clear - at, from - disc - at, to - disc - room.clear - at, to + disc - at)
        .filter { abs(it) <= room.most && keep + it in keepIn }
        .minByOrNull { abs(it) }
}

/** [positionShift] on both axes of the [free] map, for the position at [own] and the framed place at [place], kept in [keepIn]. */
internal fun positionOffset(own: Offset, place: Offset, free: Rect, keepIn: Rect, room: DiscRoom) = Offset(
    positionShift(own.x, free.left..free.right, place.x, keepIn.left..keepIn.right, room) ?: 0f,
    positionShift(own.y, free.top..free.bottom, place.y, keepIn.top..keepIn.bottom, room) ?: 0f
)

/** The own position's disc as the map draws it: its halo around the dot, in dp. */
internal const val POSITION_HALO_DP = 20f

/** Room kept between the disc and the edge of the free map where the map moves it in. */
private const val POSITION_CLEAR_DP = 8f

/** The largest accuracy circle the map keeps whole or off, in dp. */
private const val POSITION_CIRCLE_MOST_DP = 48f

/** The farthest the map shifts, without zooming, to show the position whole or not at all. */
private const val POSITION_SHIFT_MOST_DP = 48f
