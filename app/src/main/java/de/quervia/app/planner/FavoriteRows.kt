package de.quervia.app.planner

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import de.quervia.app.ui.Glyphs
import de.quervia.app.ui.Quervia

/** The favourites, each with its × to remove it; the one just removed keeps its place as a row to take it back. */
@Composable
internal fun FavoriteRows(
    favorites: List<Endpoint>,
    removed: RemovedFavorite?,
    choose: (Endpoint) -> Unit,
    remove: (Endpoint) -> Unit,
    undoRemove: () -> Unit
) {
    if (favorites.isEmpty() && removed == null) {
        EmptyNote("Noch keine Favoriten. Ein gewähltes Ziel lässt sich oben mit dem Stern merken.", "noFavorites")
    }
    val shown = favorites.map { it to false }.toMutableList()
    removed?.let { shown.add(it.index.coerceAtMost(shown.size), it.endpoint to true) }
    shown.forEachIndexed { index, (favorite, gone) ->
        if (index > 0) RowLine()
        if (gone) {
            RemovedFavoriteRow(favorite, undoRemove)
        } else {
            PlaceRow(favorite.fieldText(), favorite.detail, Glyphs.StarFilled, "favorite", onClick = { choose(favorite) }) {
                IconButton(onClick = { remove(favorite) }, modifier = Modifier.testTag("removeFavorite")) {
                    Icon(Glyphs.Close, contentDescription = "${favorite.fieldText()} aus Favoriten entfernen", tint = Quervia.colors.muted)
                }
            }
        }
    }
}

/** In place of a favourite just removed: what went, and "Rückgängig" to put it back. */
@Composable
private fun RemovedFavoriteRow(favorite: Endpoint, undo: () -> Unit) {
    val colors = Quervia.colors
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("removedFavorite").padding(start = 52.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            "„${favorite.fieldText()}“ entfernt",
            style = Quervia.type.note,
            color = colors.muted,
            modifier = Modifier.weight(1f).padding(end = 12.dp, top = 8.dp, bottom = 8.dp).semantics { liveRegion = LiveRegionMode.Polite }
        )
        TextButton(
            onClick = undo,
            modifier = Modifier.heightIn(min = 48.dp).testTag("undoRemoveFavorite").semantics {
                contentDescription = "Rückgängig, ${favorite.fieldText()} wieder als Favorit"
            }
        ) {
            Text("Rückgängig", color = colors.accent)
        }
    }
}
