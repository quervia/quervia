package de.quervia.app.map

import de.quervia.app.planner.MapRoute
import de.quervia.app.planner.NameRank

/**
 * Of the [sides] of the stop where the next ride is boarded after getting off ([NameRank.BOARD_NEXT]), those whose name keeps
 * [gap] from the name of the stop acted at next on its first side: MapLibre would drop it where the two touch.
 */
internal fun besideNext(route: MapRoute, placed: List<PlacedName>, sides: List<List<LabelSide>>, gap: Float): List<List<LabelSide>> {
    val next = route.labels.indexOfFirst { it.next }
    val board = route.labels.indexOfFirst { it.rank == NameRank.BOARD_NEXT }
    val nextSide = sides.getOrNull(next)?.firstOrNull()
    if (board < 0 || nextSide == null) return sides
    val nextBox = placed[next].box(nextSide).inflate(gap)
    return sides.mapIndexed { i, own -> if (i == board) own.filter { !placed[i].box(it).overlaps(nextBox) } else own }
}

/** Whether the stop where the next ride is boarded after getting off has a side, where it has a name at all. */
internal fun boardingNamed(route: MapRoute, sides: List<List<LabelSide>>): Boolean {
    val board = route.labels.indexOfFirst { it.rank == NameRank.BOARD_NEXT }
    return board < 0 || sides[board].isNotEmpty()
}

/** The route with the name of the stop acted at next on its own, without the action below it. */
internal fun MapRoute.withoutAction() = copy(labels = labels.map { if (it.next && it.action != null) it.copy(action = null) else it })
