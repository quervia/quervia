package de.quervia.app.ui

import android.annotation.SuppressLint
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp

/** The column beside the map across: as wide as the phone upright. */
internal val COLUMN_WIDTH = 360.dp

/** Whether the window is wide enough for the column beside the map: the phone across, a tablet, an unfolded phone. */
@Composable
internal fun wideWindow() = windowSize().width >= 600.dp

/** The height of the map above the list of connections; lower when the phone lies on its side, so the list keeps room. */
@Composable
internal fun mapStrip() = if (landscape()) 96.dp else 160.dp

/** The map over the chosen trip: about 40 % of the screen upright; across as low as the strip, so the trip keeps room. */
@Composable
internal fun tripMap() = if (landscape()) mapStrip() else windowSize().height * 0.4f

/** Header, panel and switch share a low screen with the map; across, each of them must leave it room. */
@Composable
internal fun landscape() = windowSize().run { width > height }

/**
 * The app window's size as the layout was tuned for it. Below Android 15 Configuration leaves the system bars out, while
 * LocalWindowInfo counts them: sheets would grow and a small phone across would get the column.
 */
@SuppressLint("ConfigurationScreenWidthHeight") // The size without the system bars is wanted, see above.
@Composable
internal fun windowSize(): DpSize = LocalConfiguration.current.run { DpSize(screenWidthDp.dp, screenHeightDp.dp) }

/** A surface fixed to the screen's edge: a hairline separates it from what lies above, no shadow. */
@Composable
internal fun BottomBar(content: @Composable ColumnScope.() -> Unit) {
    Surface(Modifier.fillMaxWidth(), color = Quervia.colors.surface, contentColor = Quervia.colors.text) {
        Column {
            HorizontalDivider(color = Quervia.colors.line)
            content()
        }
    }
}

/**
 * [text] in the first of [styles] it fits in one line with, else in the last: across, the head of the guidance is a size larger
 * where the column has the room, and keeps the size of the upright head where the larger one would break the line.
 */
@Composable
internal fun FittingText(text: String, styles: List<TextStyle>, modifier: Modifier = Modifier) {
    val measurer = rememberTextMeasurer()
    BoxWithConstraints {
        val style = styles.firstOrNull {
            measurer.measure(text, it, constraints = Constraints(maxWidth = constraints.maxWidth)).lineCount == 1
        }
            ?: styles.last()
        Text(text, style = style, modifier = modifier)
    }
}

@Composable
internal fun Panel(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Surface(
        modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = Quervia.colors.surface,
        border = BorderStroke(1.dp, Quervia.colors.edge),
        content = content
    )
}

@Composable
internal fun QuickChip(label: String, glyph: ImageVector, tag: String, enabled: Boolean = true, onClick: () -> Unit) {
    val colors = Quervia.colors
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(20.dp),
        color = colors.surface,
        border = BorderStroke(1.dp, colors.control),
        modifier = Modifier.heightIn(min = 44.dp).testTag(tag)
    ) {
        Row(
            Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(glyph, contentDescription = null, tint = colors.accent, modifier = Modifier.size(16.dp))
            Text(label, style = Quervia.type.bodySmall, fontWeight = FontWeight.Medium, maxLines = 1, color = colors.text)
        }
    }
}

@Composable
internal fun FavoriteButton(favorite: Boolean, toggle: () -> Unit) {
    val colors = Quervia.colors
    IconButton(
        onClick = toggle,
        modifier = Modifier.testTag("toggleFavorite")
            .semantics { stateDescription = if (favorite) "als Favorit gespeichert" else "kein Favorit" }
    ) {
        Icon(
            if (favorite) Glyphs.StarFilled else Glyphs.Star,
            contentDescription = if (favorite) "Favorit entfernen" else "Ziel merken",
            tint = colors.text,
            modifier = Modifier.size(22.dp)
        )
    }
}

/**
 * Over the end of a scrolling column a fade of 16 dp to [color] while more lies below, so a row cut by the button or bar under
 * it reads as "more below", not as a broken layout. Goes before the scroll modifier, so it lies over the viewport.
 */
internal fun Modifier.moreBelow(scroll: ScrollState, color: Color) = drawWithContent {
    drawContent()
    if (scroll.canScrollForward) {
        val fade = MORE_BELOW.toPx()
        drawRect(
            Brush.verticalGradient(listOf(color.copy(alpha = 0f), color), startY = size.height - fade, endY = size.height),
            Offset(0f, size.height - fade),
            Size(size.width, fade)
        )
    }
}

private val MORE_BELOW = 16.dp
