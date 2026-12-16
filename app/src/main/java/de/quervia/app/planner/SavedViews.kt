package de.quervia.app.planner

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.quervia.app.data.SavedDestinations
import de.quervia.app.ui.BottomBar
import de.quervia.app.ui.Glyphs
import de.quervia.app.ui.JoinedText
import de.quervia.app.ui.Quervia
import de.quervia.app.ui.moreAfter

/**
 * Across, the saved destinations stand as rows in the column below the search, favourites first, then the recent ones; a tap
 * plans to the destination. Without any, a quiet line says how to begin.
 */
@Composable
internal fun SavedColumn(saved: SavedDestinations, choose: (Endpoint) -> Unit, modifier: Modifier) {
    val colors = Quervia.colors
    val recents = saved.recents.filterNot(saved::isFavorite)
    val any = saved.favorites.isNotEmpty() || recents.isNotEmpty()
    Column(
        modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 12.dp)
            .then(if (any) Modifier.testTag("savedRow") else Modifier)
    ) {
        if (!any) {
            Text(
                "Ziel suchen oder auf die Karte tippen.",
                color = colors.muted,
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.padding(16.dp).testTag("startHint")
            )
        }
        for ((caption, entries, tag) in listOf(
            Triple("Favoriten", saved.favorites, "savedFavorites"),
            Triple("Zuletzt", recents, "savedRecents")
        )) {
            if (entries.isEmpty()) continue
            Column(Modifier.testTag(tag)) {
                ListCaption(caption)
                entries.forEachIndexed { index, endpoint ->
                    if (index > 0) RowLine()
                    PlaceRow(
                        endpoint.fieldText(),
                        endpoint.detail,
                        if (caption == "Favoriten") Glyphs.StarFilled else Glyphs.Recent,
                        "quickDestination",
                        onClick = { choose(endpoint) }
                    )
                }
            }
        }
    }
}

/**
 * Favourites, then the recent destinations, at the thumb on the start screen, in the form of the mode switch's fields. Each
 * field is as wide as its name, up to 160 dp; the row scrolls sideways and the cut last field shows that it goes on. A tap plans to
 * the destination. The whole lists, with removing and clearing, are in the search.
 */
@Composable
internal fun SavedRow(saved: SavedDestinations, choose: (Endpoint) -> Unit) {
    val entries = saved.favorites.map { it to "Favorit" } + saved.recents.filterNot(saved::isFavorite).map { it to "Zuletzt" }
    val scroll = rememberScrollState()
    BottomBar {
        Row(
            Modifier.fillMaxWidth().height(IntrinsicSize.Min).navigationBarsPadding().moreAfter(scroll, Quervia.colors.surface)
                .horizontalScroll(scroll)
                .padding(start = 10.dp, end = 10.dp, top = 8.dp, bottom = 12.dp).testTag("savedRow"),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            for ((endpoint, kind) in entries) {
                SavedField(
                    kind,
                    endpoint.fieldText(),
                    "quickDestination",
                    "Route planen"
                ) { choose(endpoint) }
            }
        }
    }
}

@Composable
private fun SavedField(kind: String, name: String, tag: String, action: String, onClick: () -> Unit) {
    val colors = Quervia.colors
    val shape = RoundedCornerShape(12.dp)
    Column(
        Modifier.widthIn(max = 160.dp).fillMaxHeight().heightIn(min = 48.dp).clip(shape).border(1.dp, colors.control, shape)
            .clickable(
                onClickLabel = action,
                role = Role.Button,
                onClick = onClick
            ).testTag(tag).padding(horizontal = 14.dp, vertical = 6.dp),
        // Label at the top: in a row of fields as high as the tallest, the labels share a line.
        verticalArrangement = Arrangement.Top
    ) {
        Text(kind, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, color = colors.muted, maxLines = 1)
        JoinedText(
            name,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            color = colors.text,
            // Large fonts wrap the name to a second line before cutting it.
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}
