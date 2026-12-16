package de.quervia.app.map

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import kotlin.math.abs

/**
 * The own position's disc on the map and the room it keeps, in pixels: its radius [disc], the [clear] room kept to the free map's
 * edge where the map moves it in, the [most] the map shifts for it, and the [keepClear] room the framed place keeps meanwhile.
 */
internal class DiscRoom(val disc: Float, val clear: Float, val most: Float, val keepClear: Float) {
    companion object {
        fun of(density: Float, keepClear: Float) =
            DiscRoom(POSITION_DISC_DP * density, POSITION_CLEAR_DP * density, POSITION_SHIFT_MOST_DP * density, keepClear)
    }
}

/**
 * How far to shift the map along one axis (positive moves what is shown toward the end of the axis) so the own position's disc,
 * centred at [at], is whole within [from]..[to] with room to spare, or wholly outside it. Null where it already is, or where no
 * shift within reach gets it there while [keep] (the framed place) stays within [from]..[to]. Of the shifts that do, the shorter.
 */
internal fun positionShift(at: Float, from: Float, to: Float, keep: Float, room: DiscRoom): Float? {
    val disc = room.disc
    val whole = at - disc >= from && at + disc <= to
    val outside = at + disc <= from || at - disc >= to
    if (whole || outside) return null
    return listOf(from + disc + room.clear - at, from - disc - at, to - disc - room.clear - at, to + disc - at)
        .filter { abs(it) <= room.most && keep + it in (from + room.keepClear)..(to - room.keepClear) }
        .minByOrNull { abs(it) }
}

/** [positionShift] on both axes of the [free] map, for the position at [own] and the framed place at [place]. */
internal fun positionOffset(own: Offset, place: Offset, free: Rect, room: DiscRoom) = Offset(
    positionShift(own.x, free.left, free.right, place.x, room) ?: 0f,
    positionShift(own.y, free.top, free.bottom, place.y, room) ?: 0f
)

/** The own position's disc as the map draws it: its halo of 20 dp around the dot. */
private const val POSITION_DISC_DP = 20f

/** Room kept between the disc and the edge of the free map where the map moves it in. */
private const val POSITION_CLEAR_DP = 8f

/** The farthest the map shifts, without zooming, to show the position whole or not at all. */
private const val POSITION_SHIFT_MOST_DP = 48f
