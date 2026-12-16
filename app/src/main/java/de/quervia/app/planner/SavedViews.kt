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
import androidx.compose.ui.layout.IntrinsicMeasurable
import androidx.compose.ui.layout.IntrinsicMeasureScope
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasurePolicy
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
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
 * field is as wide as its name, up to 160 dp, or wider where one word needs it, never beyond the visible row; the row scrolls
 * sideways and the cut last field shows that it goes on. A tap plans to the destination. The whole lists, with removing
 * and clearing, are in the search.
 */
@Composable
internal fun SavedRow(saved: SavedDestinations, choose: (Endpoint) -> Unit) {
    val entries = saved.favorites.map { it to "Favorit" } + saved.recents.filterNot(saved::isFavorite).map { it to "Zuletzt" }
    val scroll = rememberScrollState()
    BottomBar {
        BoxWithConstraints {
            val visible = maxWidth
            Row(
                Modifier.fillMaxWidth().height(IntrinsicSize.Min).navigationBarsPadding().moreAfter(scroll, Quervia.colors.surface)
                    .horizontalScroll(scroll)
                    .padding(start = 10.dp, end = 10.dp, top = 8.dp, bottom = 12.dp).testTag("savedRow"),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                for ((endpoint, kind) in entries) {
                    val (name, below) = endpoint.fieldParts()
                    SavedField(kind, name, below, visible - ROW_MARGIN * 2, "quickDestination", "Route planen") { choose(endpoint) }
                }
            }
        }
    }
}

private val ROW_MARGIN = 16.dp
private val FIELD_PADDING = 14.dp

/**
 * One field of [SavedRow]. [name] wraps at 160 dp, but a word wider than that widens the field up to [visible]; a word is
 * never broken. [below] is a second line that stands whole or not at all.
 */
@Composable
private fun SavedField(kind: String, name: String, below: String?, visible: Dp, tag: String, action: String, onClick: () -> Unit) {
    val colors = Quervia.colors
    val shape = RoundedCornerShape(12.dp)
    val titleStyle = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val longestWord = remember(name, titleStyle, density) {
        val widest = name.split(' ').maxOf { measurer.measure(it, titleStyle, softWrap = false, density = density).size.width }
        with(density) { widest.toDp() }
    }
    val cap = maxOf(160.dp, longestWord + FIELD_PADDING * 2).coerceAtMost(visible.coerceAtLeast(0.dp))
    Column(
        Modifier.widthIn(max = cap).fillMaxHeight().heightIn(min = 48.dp).clip(shape).border(1.dp, colors.control, shape)
            .clickable(
                onClickLabel = action,
                role = Role.Button,
                onClick = onClick
            ).testTag(tag).padding(horizontal = FIELD_PADDING, vertical = 6.dp),
        // Label at the top: in a row of fields as high as the tallest, the labels share a line.
        verticalArrangement = Arrangement.Top
    ) {
        Text(kind, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, color = colors.muted, maxLines = 1)
        JoinedText(
            name,
            style = titleStyle,
            color = colors.text,
            // Large fonts wrap the name to a second line before cutting it.
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        below?.let {
            WholeLine {
                Text(
                    it,
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.muted,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
    }
}

/** Places [content], one line, only where it fits the width whole; otherwise it takes no room. */
@Composable
private fun WholeLine(content: @Composable () -> Unit) {
    Layout(content, measurePolicy = WholeLinePolicy)
}

private object WholeLinePolicy : MeasurePolicy {
    override fun MeasureScope.measure(measurables: List<Measurable>, constraints: Constraints): MeasureResult {
        val placeable = measurables.single().measure(Constraints())
        return if (placeable.width > constraints.maxWidth) {
            layout(0, 0) {}
        } else {
            layout(placeable.width, placeable.height) { placeable.placeRelative(0, 0) }
        }
    }

    override fun IntrinsicMeasureScope.minIntrinsicWidth(measurables: List<IntrinsicMeasurable>, height: Int) = 0

    override fun IntrinsicMeasureScope.maxIntrinsicWidth(measurables: List<IntrinsicMeasurable>, height: Int) =
        measurables.single().maxIntrinsicWidth(height)

    override fun IntrinsicMeasureScope.minIntrinsicHeight(measurables: List<IntrinsicMeasurable>, width: Int) = measurables.single().let {
        if (it.maxIntrinsicWidth(
                Constraints.Infinity
            ) > width
        ) {
            0
        } else {
            it.minIntrinsicHeight(Constraints.Infinity)
        }
    }

    override fun IntrinsicMeasureScope.maxIntrinsicHeight(measurables: List<IntrinsicMeasurable>, width: Int) =
        minIntrinsicHeight(measurables, width)
}
