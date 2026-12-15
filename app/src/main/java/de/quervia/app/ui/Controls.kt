package de.quervia.app.ui

import android.annotation.SuppressLint
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.coerceAtMost
import androidx.compose.ui.unit.dp
import kotlin.math.abs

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

/**
 * The height of the map over the chosen trip upright: [tripMap] while the course under the head shows its whole rows, lower, down
 * to [mapStrip], by what the course lacks for them. It grows back as the room does.
 */
internal class TripMapFit {
    private var given by mutableStateOf<Dp?>(null)

    /** The map's height, at most [full]. */
    fun height(full: Dp, least: Dp): Dp = (given ?: full).coerceAtMost(full).coerceAtLeast(least)

    /** The map's height in px as last laid out, the height against which the course measured its spare. */
    var laidOut: Int? = null

    /** The course has [spare] px beyond its whole rows, or lacks them where negative: the map gives or takes as much. */
    fun spare(spare: Float, density: Density, full: Dp, least: Dp) {
        val now = height(full, least)
        // Every row reports in the same pass against the same layout: counting from the map as laid out, not from the height already
        // asked for, keeps them from shrinking it once each.
        val base = laidOut?.let { with(density) { it.toDp() } } ?: now
        val next = (base + with(density) { spare.toDp() }).coerceAtMost(full).coerceAtLeast(least)
        if (abs((next - now).value) >= MIN_STEP) given = next
    }

    private companion object {
        const val MIN_STEP = 0.5f
    }
}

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
internal fun FittingText(
    text: String,
    styles: List<TextStyle>,
    modifier: Modifier = Modifier,
    oneLine: Boolean = false,
    onTextLayout: ((TextLayoutResult) -> Unit)? = null
) {
    val measurer = rememberTextMeasurer()
    BoxWithConstraints {
        val style = styles.firstOrNull {
            measurer.measure(text, it, constraints = Constraints(maxWidth = constraints.maxWidth)).lineCount == 1
        }
            ?: styles.last()
        // [oneLine]: where even the last style is wider than the room, the text runs out of it rather than break inside.
        Text(
            text,
            style = style,
            modifier = modifier,
            maxLines = if (oneLine) 1 else Int.MAX_VALUE,
            softWrap = !oneLine,
            onTextLayout = onTextLayout
        )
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
        border = BorderStroke(1.dp, colors.edgeOf(enabled)),
        modifier = Modifier.heightIn(min = 44.dp).testTag(tag)
    ) {
        Row(
            Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(glyph, contentDescription = null, tint = if (enabled) colors.accent else colors.control, modifier = Modifier.size(16.dp))
            Text(label, style = Quervia.type.bodySmall, fontWeight = FontWeight.Medium, maxLines = 1, color = colors.labelOf(enabled))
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
