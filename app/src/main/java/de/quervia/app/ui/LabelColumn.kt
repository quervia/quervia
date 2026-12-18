package de.quervia.app.ui

import androidx.compose.material3.LocalTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp

/** Width for a column of labels in the font they are drawn in, including Android's non-linear font scaling. */
@Composable
internal fun labelColumnWidth(labels: List<String>, style: TextStyle): Dp {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val resolved = LocalTextStyle.current.merge(style)
    return remember(labels, resolved, measurer, density) {
        with(density) { (labels.maxOfOrNull { measurer.measure(it, resolved).size.width } ?: 0).toDp() }
    }
}
