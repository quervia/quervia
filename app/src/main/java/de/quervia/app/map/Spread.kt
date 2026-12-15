package de.quervia.app.map

import androidx.compose.ui.geometry.Offset
import de.quervia.app.planner.NameRank
import de.quervia.app.planner.StopLabel

/**
 * How the names of a whole trip shown above the list keep apart: each [least] pixels from the marks [from], such as the start and
 * the position, and from each other.
 */
internal class Spread(val from: List<Offset>, val least: Float)

/**
 * The names of [labels], whose stops lie at [at] on the screen, that keep the [spread]: the destination always, then by their
 * [NameRank] and their order each whose stop lies far enough from the marks and from every stop named before it.
 */
internal fun spreadNames(labels: List<StopLabel>, at: List<Offset>, spread: Spread): Set<Int> {
    val destination = labels.indices.lastOrNull { labels[it].rank == NameRank.DESTINATION }
    val kept = mutableListOf<Int>()
    labels.indices.sortedWith(compareBy({ it != destination }, { labels[it].rank }, { it })).forEach { i ->
        val near = spread.from + kept.map { at[it] }
        if (i == destination || near.all { (it - at[i]).getDistance() >= spread.least }) kept += i
    }
    return kept.toSet()
}
