package de.quervia.app.transit

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import de.quervia.app.ui.Quervia

internal val PunctualityStyle = Quervia.type.bodySmall.copy(fontWeight = FontWeight.Bold)

/** The right column of a list once any of its rows has live data, holding every label it shows, "pünktlich" among them. */
internal data class LiveColumn(val labels: List<String>)

/** Null while no connection has live data, so the bands take the whole width. */
internal fun liveColumnOf(connections: List<TransitConnection>): LiveColumn? =
    connections.mapNotNull { it.punctuality()?.text }.takeIf { it.isNotEmpty() }?.let { LiveColumn((listOf(ON_TIME) + it).distinct()) }

/**
 * The column's width: its widest label in the row's own type, so "12 Min. später" or "120 Min. später" stays whole and the
 * bands keep what a shorter label leaves. A width in sp would not grow with the font: Android scales large sp values less than
 * small ones (non-linear font scaling), and at 1.3 the text no longer fitted.
 */
@Composable
internal fun punctualityWidth(column: LiveColumn): Dp {
    val measurer = rememberTextMeasurer()
    val style = LocalTextStyle.current.merge(PunctualityStyle)
    val density = LocalDensity.current
    return remember(measurer, style, density, column) {
        with(density) { column.labels.maxOf { measurer.measure(it, style).size.width }.toDp() + 2.dp }
    }
}

@Composable
internal fun PunctualityLabel(connection: TransitConnection, column: LiveColumn) {
    val colors = Quervia.colors
    val punctuality = connection.punctuality()
    Text(
        punctuality?.text.orEmpty(),
        style = PunctualityStyle,
        textAlign = TextAlign.End,
        maxLines = 1,
        softWrap = false,
        // A delay is a word, not an alarm: the red is for a break in the guidance's head.
        color = if (punctuality?.late == true) colors.text else colors.muted,
        modifier = Modifier.padding(start = 10.dp).width(punctualityWidth(column)).testTag("punctuality")
            // Read out in full: which rides the live data cover.
            .semantics { connection.liveSummary()?.let { contentDescription = it } }
    )
}
