package de.quervia.app.planner

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import de.quervia.app.ui.Quervia

/**
 * The start [text], on one line. Where the line would cut it and [plain] leaves out the own position's accuracy, the accuracy
 * goes whole and the start without it may take a second line; it is still said whole ([full]).
 */
@Composable
internal fun StartText(text: String, plain: String, full: String, style: TextStyle, modifier: Modifier) {
    var cut by remember(text) { mutableStateOf(false) }
    val wraps = cut && text != plain
    val shown = if (wraps) plain else text
    Text(
        shown,
        style = style,
        color = Quervia.colors.muted,
        maxLines = if (wraps) 2 else 1,
        softWrap = wraps,
        overflow = TextOverflow.Ellipsis,
        onTextLayout = { if (!cut && it.isLineEllipsized(0)) cut = true },
        modifier = modifier.testTag("routeFrom").semantics { if (shown != full) contentDescription = full }
    )
}
