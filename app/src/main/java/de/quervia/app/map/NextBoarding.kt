package de.quervia.app.map

import androidx.compose.ui.geometry.Rect
import de.quervia.app.planner.MapRoute
import de.quervia.app.planner.NameRank

/**
 * Of the [sides] of the stop where the next ride is boarded after getting off ([NameRank.BOARD_NEXT], or [NameRank.OFFER] where
 * that ride is offered), those whose name keeps [gap] from the name of the stop acted at next on its first side: MapLibre would
 * drop it where the two touch.
 */
internal fun besideNext(route: MapRoute, placed: List<PlacedName>, sides: List<List<LabelSide>>, gap: Float): List<List<LabelSide>> {
    val next = route.labels.indexOfFirst { it.next }
    val board = route.boardingNext()
    val nextSide = sides.getOrNull(next)?.firstOrNull()
    if (board < 0 || nextSide == null) return sides
    val nextBox = placed[next].box(nextSide).inflate(gap)
    return sides.mapIndexed { i, own -> if (i == board) own.filter { !placed[i].box(it).overlaps(nextBox) } else own }
}

/**
 * Whether the stop where the next ride is boarded after getting off has a side, or has nothing to gain from room: no name, or its
 * stop, [placed] where it stands, off the [free] map.
 */
internal fun boardingNamed(route: MapRoute, placed: List<PlacedName>, sides: List<List<LabelSide>>, free: Rect): Boolean {
    val board = route.boardingNext()
    return board < 0 || sides[board].isNotEmpty() || !free.contains(placed[board].at)
}

/** The route with the name of the stop acted at next on its own, without the action below it. */
internal fun MapRoute.withoutAction() = copy(labels = labels.map { if (it.next && it.action != null) it.copy(action = null) else it })

/** In a vehicle, the name of the stop where the next ride is boarded after getting off, offered or not; -1 where none is named. */
private fun MapRoute.boardingNext() = labels.indexOfFirst { it.rank == NameRank.BOARD_NEXT }.takeIf { it >= 0 }
    ?: if (vehicle != null) labels.indexOfFirst { it.rank == NameRank.OFFER } else -1
