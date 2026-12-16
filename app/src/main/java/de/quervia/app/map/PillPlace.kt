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
 * another ride, keeps [KeepOff.walkClear] from every walk and [PillRoom.clear] from the [KeepOff.marks] such as the position;
 * the one boarded first or next as close
 * past its stop as that allows, the others as near to their meant place as they can. A cancelled ride's pill stands where its thin
 * stroke shows by itself, [PillRoom.clear] from every ride of the [legs] still to be taken or offered, the nearer the better to
 * where it was meant to stand, none of them across its box; where such a ride covers all of it, it has no pill. Two pills keep
 * [KeepOff.pillsApart] between their boxes: the cancelled ones give way to the running ones. Every pill stands whole inside
 * [PillRoom.within] with [PillRoom.edge] of room around it and off the stops' [KeepOff.names], which the map would hide it behind,
 * or is left out. Only the pieces of the legs in [seen] are placed on the screen: a tilted camera would mirror the rest.
 */
internal fun pillsOnScreen(
    pills: List<RoutePill>,
    legs: List<MapLeg>,
    screen: (MapPoint) -> Offset,
    room: PillRoom,
    seen: SeenArea? = null
): List<RoutePill> {
    fun piecesOf(points: List<MapPoint>) = seen?.pieces(points) ?: listOf(points)
    fun onScreen(pieces: List<List<MapPoint>>) = pieces.flatMap { piece -> piece.map(screen).zipWithNext(::Segment) }
    // Every leg is placed on the screen once, however many pills look at it.
    val placed by lazy { PlacedLegs(legs.map { it to onScreen(piecesOf(it.points)) }, room.keepOff.pillsApart) }
    val spots = pills.indices.sortedBy { pills[it].state == LineState.CANCELLED }.associateWith { i ->
        val pill = pills[i]
        val pieces = piecesOf(pill.leg).filter { it.size >= 2 }
        val track = onScreen(pieces)
        val size = room.size(pill)
        if (track.isEmpty() || track.lengthIn(room.within) - size.width < room.least) return@associateWith null
        val spot = if (pill.state == LineState.CANCELLED) {
            cancelledSpot(pill, pieces, placed, screen, room)
        } else {
            runningSpot(pill, pieces, placed, screen, room)
        }
        spot?.also { placed.taken += room.box(it, screen(it.at)) }
    }
    return pills.indices.mapNotNull { spots[it] }
}

/** The spot of a running ride's pill on the [pieces] of its own leg in view, or null where none keeps the rules of [pillsOnScreen]. */
private fun runningSpot(
    pill: RoutePill,
    pieces: List<List<MapPoint>>,
    placed: PlacedLegs,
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
    val others = placed.legs.filter { (leg, _) -> leg.look.walked || !leg.isOwn() }.flatMap { it.second }
    // The stop where the ride is boarded, where it is in view.
    val stop = pill.leg.first().takeIf { pieces.first().first() == it }?.let(screen)
    val meant = screen(pill.at)
    val step = maxOf(MIN_STEP, room.least / STEPS_PER_LEAST)
    val spots = pieces.flatMap { spotsAlong(it, it.map(screen), step) }
    val ordered = if (pill.nearBoarding) spots else spots.sortedBy { (it.second - meant).getDistanceSquared() }
    return ordered.firstOrNull { (_, at) ->
        val box = room.box(pill, at)
        room.whole(pill, at) &&
            (stop == null || box.distanceTo(stop) >= room.least) &&
            others.none { it.crosses(box) } &&
            room.clearOfMarks(pill, at, placed.walks) &&
            placed.apart(box)
    }?.let { pill.copy(at = it.first) }
}

/** The spot of a cancelled ride's pill where its thin stroke shows by itself, or null where the rides over it cover all of it. */
private fun cancelledSpot(
    pill: RoutePill,
    pieces: List<List<MapPoint>>,
    placed: PlacedLegs,
    screen: (MapPoint) -> Offset,
    room: PillRoom
): RoutePill? {
    // Spots along the leg in view about half the clearance apart, the one closest to the pill's own place first.
    val spots = pieces.flatMap { piece ->
        val length = piece.map(screen).zipWithNext { a, b -> (b - a).getDistance() }.sum()
        val meters = piece.zipWithNext(::metersBetween).sum()
        if (length > 0f) everyAlong(piece, meters * room.clear / 2 / length) else emptyList()
    }
    val meant = screen(pill.at)
    return spots.map { it to screen(it) }.sortedBy { (it.second - meant).getDistanceSquared() }
        .firstOrNull { (_, at) ->
            val box = room.box(pill, at)
            room.whole(pill, at) &&
                placed.covering.none { it.distanceTo(at) < room.clear || it.crosses(box) } &&
                room.clearOfMarks(pill, at, placed.walks) &&
                placed.apart(box)
        }
        ?.let { pill.copy(at = it.first) }
}

/**
 * The route's [legs] each with its pieces on the screen; the rides that cover a cancelled one, and the walks; and the boxes of the
 * pills set so far, which a new one keeps [pillsApart] from: the running rides' first, then the cancelled ones', which give way.
 */
private class PlacedLegs(val legs: List<Pair<MapLeg, List<Segment>>>, private val pillsApart: Float) {
    val taken = mutableListOf<Rect>()

    fun apart(box: Rect) = taken.none { it.distanceTo(box) < pillsApart }

    val covering by lazy {
        legs.filter { (leg, _) -> leg.look == RouteLook.RIDE || leg.look == RouteLook.OFFERED }.flatMap { it.second }
    }
    val walks by lazy { legs.filter { (leg, _) -> leg.look.walked }.flatMap { it.second } }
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
internal fun visibleLength(track: List<Offset>, within: Rect?): Float = track.zipWithNext(::Segment).lengthIn(within)

/** How much of these pieces of line lies inside [within]; all of them without one. */
private fun List<Segment>.lengthIn(within: Rect?): Float =
    sumOf { (if (within == null) (it.to - it.from).getDistance() else it.clippedLength(within)).toDouble() }.toFloat()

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

/** The least distance between two boxes; none where they overlap. */
internal fun Rect.distanceTo(other: Rect): Float {
    val dx = maxOf(left - other.right, 0f, other.left - right)
    val dy = maxOf(top - other.bottom, 0f, other.top - bottom)
    return Offset(dx, dy).getDistance()
}

private const val MIN_STEP = 2f
private const val STEPS_PER_LEAST = 6f
