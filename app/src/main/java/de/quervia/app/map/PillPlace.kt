package de.quervia.app.map

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import de.quervia.app.data.MapPoint
import de.quervia.app.planner.MapLeg
import de.quervia.app.planner.RouteLook
import de.quervia.app.planner.RoutePill
import de.quervia.app.planner.everyAlong
import de.quervia.app.transit.LineState
import kotlin.math.ceil

/**
 * The pills the map shows as it stands, with [screen] placing a point on it. Every pill sits on its own leg, and only where at
 * least [PillRoom.least] of that leg besides the pill is on the free map; the band in the list and the guidance's head carry the
 * line otherwise. A running ride's pill keeps [PillRoom.least] from the stop where the ride is boarded, never lies on a walk or on
 * another ride, and keeps [PillRoom.clear] from the [PillRoom.marks] such as the position; the one boarded first or next as close
 * past its stop as that allows, the others as near to their meant place as they can. A cancelled ride's pill stands where its thin
 * stroke shows by itself, [PillRoom.clear] from every ride of the [legs] still to be taken or offered, the nearer the better to
 * where it was meant to stand; where such a ride covers all of it, it has no pill. Every pill stands whole inside
 * [PillRoom.within] with [PillRoom.edge] of room around it and off the stops' [PillRoom.names], which the map would hide it behind,
 * or is left out.
 */
internal fun pillsOnScreen(pills: List<RoutePill>, legs: List<MapLeg>, screen: (MapPoint) -> Offset, room: PillRoom): List<RoutePill> {
    // Every leg is placed on the screen once, however many pills look at it.
    val placed by lazy { legs.map { it to it.points.map(screen).zipWithNext(::Segment) } }
    val covering by lazy {
        placed.filter { (leg, _) -> leg.look == RouteLook.RIDE || leg.look == RouteLook.OFFERED }.flatMap { it.second }
    }
    return pills.mapNotNull { pill ->
        val track = pill.leg.map(screen)
        if (track.size < 2) return@mapNotNull null
        val size = room.size(pill)
        if (visibleLength(track, room.within) - size.width < room.least) return@mapNotNull null
        if (pill.state == LineState.CANCELLED) {
            cancelledSpot(
                pill,
                track,
                covering,
                screen,
                room
            )
        } else {
            runningSpot(pill, track, placed, screen, room)
        }
    }
}

/** The spot of a running ride's pill on its own [track], or null where none keeps the rules of [pillsOnScreen]. */
private fun runningSpot(
    pill: RoutePill,
    track: List<Offset>,
    legs: List<Pair<MapLeg, List<Segment>>>,
    screen: (MapPoint) -> Offset,
    room: PillRoom
): RoutePill? {
    val own = pill.leg.toSet()

    // A piece of the pill's own leg, such as the part ahead of the rider: its points are the leg's, but where it was cut. A ride
    // of another line that only meets it at a stop is not, though a straight one has no points in between.
    fun MapLeg.isOwn() = line == pill.line &&
        points.drop(1).dropLast(1).all { it in own } &&
        (points.first() in own || points.last() in own)
    // The route's other lines: the walks, and every ride that is not this pill's own, whatever its look.
    val others = legs.filter { (leg, _) -> leg.look.walked || !leg.isOwn() }.flatMap { it.second }
    val stop = track.first()
    val meant = screen(pill.at)
    val spots = spotsAlong(pill.leg, track, maxOf(MIN_STEP, room.least / STEPS_PER_LEAST))
    val ordered = if (pill.nearBoarding) spots else spots.sortedBy { (it.second - meant).getDistanceSquared() }
    return ordered.firstOrNull { (_, at) ->
        val box = room.box(pill, at)
        room.whole(pill, at) &&
            box.distanceTo(stop) >= room.least &&
            others.none { it.crosses(box) } &&
            room.marks.none { box.distanceTo(it) < room.clear } &&
            room.names.none { it.overlaps(box) }
    }?.let { pill.copy(at = it.first) }
}

/** The spot of a cancelled ride's pill where its thin stroke shows by itself, or null where the rides over it cover all of it. */
private fun cancelledSpot(
    pill: RoutePill,
    track: List<Offset>,
    covering: List<Segment>,
    screen: (MapPoint) -> Offset,
    room: PillRoom
): RoutePill? {
    val length = track.zipWithNext { a, b -> (b - a).getDistance() }.sum()
    // Spots along the leg about half the clearance apart, the one closest to the pill's own place first.
    val meters = pill.leg.zipWithNext(::metersBetween).sum()
    val spots = everyAlong(pill.leg, meters * room.clear / 2 / length)
    val meant = screen(pill.at)
    return spots.map { it to screen(it) }.sortedBy { (it.second - meant).getDistanceSquared() }
        .firstOrNull { (_, at) ->
            room.whole(pill, at) &&
                covering.none { it.distanceTo(at) < room.clear } &&
                room.marks.none { room.box(pill, at).distanceTo(it) < room.clear } &&
                room.names.none { it.overlaps(room.box(pill, at)) }
        }
        ?.let { pill.copy(at = it.first) }
}

/** Points along [points], whose places on the screen are [track], about [step] pixels apart, with those places, from the first on. */
private fun spotsAlong(points: List<MapPoint>, track: List<Offset>, step: Float): List<Pair<MapPoint, Offset>> =
    points.indices.toList().zipWithNext().flatMap { (i, j) ->
        val count = ceil((track[j] - track[i]).getDistance() / step).toInt().coerceAtLeast(1)
        (0 until count).map { k ->
            val t = k.toFloat() / count
            val a = points[i]
            val b = points[j]
            MapPoint(a.latitude + (b.latitude - a.latitude) * t, a.longitude + (b.longitude - a.longitude) * t) to
                (track[i] + (track[j] - track[i]) * t)
        }
    } + (points.last() to track.last())

/** How much of [track] lies inside [within]; all of it without one. */
internal fun visibleLength(track: List<Offset>, within: Rect?): Float = track.zipWithNext { a, b ->
    if (within == null) (b - a).getDistance() else Segment(a, b).clippedLength(within)
}.sum()

/** The length of this piece of line inside [box]. */
private fun Segment.clippedLength(box: Rect): Float {
    var enter = 0f
    var leave = 1f
    val dx = to.x - from.x
    val dy = to.y - from.y
    val edges = listOf(-dx to from.x - box.left, dx to box.right - from.x, -dy to from.y - box.top, dy to box.bottom - from.y)
    for ((p, q) in edges) {
        if (p == 0f) {
            if (q < 0f) return 0f
        } else {
            val t = q / p
            if (p < 0f) enter = maxOf(enter, t) else leave = minOf(leave, t)
        }
    }
    return if (enter < leave) (to - from).getDistance() * (leave - enter) else 0f
}

/** The least distance between [point] and this piece of line. */
internal fun Segment.distanceTo(point: Offset): Float {
    val along = to - from
    val squared = along.getDistanceSquared()
    val share = if (squared == 0f) 0f else (((point - from).x * along.x + (point - from).y * along.y) / squared).coerceIn(0f, 1f)
    return (from + along * share - point).getDistance()
}

/** The least distance between [point] and this box; none inside it. */
internal fun Rect.distanceTo(point: Offset): Float {
    val dx = maxOf(left - point.x, 0f, point.x - right)
    val dy = maxOf(top - point.y, 0f, point.y - bottom)
    return Offset(dx, dy).getDistance()
}

private const val MIN_STEP = 2f
private const val STEPS_PER_LEAST = 6f
