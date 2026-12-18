package de.quervia.app.planner

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import de.quervia.app.ui.JoinedText
import de.quervia.app.ui.Quervia

/** How the own position's name and its accuracy are joined in the start ("Mein Standort · Genauigkeit ca. 10 m"). */
private const val JOINT = " · "

/**
 * The start [text]: the own position's accuracy, where [text] has it beyond [plain], stands only where it takes no line of its
 * own, else it goes whole; the start wraps at its joints before anything is cut. It is said whole ([full]) either way.
 */
@Composable
internal fun StartText(text: String, plain: String, full: String, style: TextStyle, modifier: Modifier) {
    val accuracy = text.removePrefix(plain).removePrefix(JOINT).takeIf { text != plain && it.isNotEmpty() }
    JoinedText(
        if (accuracy != null) plain else text,
        style = style,
        color = Quervia.colors.muted,
        spare = accuracy,
        spareJoint = JOINT,
        modifier = modifier.testTag("routeFrom").semantics { if (full != plain) contentDescription = full }
    )
}
