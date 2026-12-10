package de.quervia.app.guidance

import androidx.compose.runtime.Composable
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import de.quervia.app.ui.Quervia

/**
 * The sizes the head's large line may take, the first that keeps it on one line. Across, a line that would wrap takes a smaller
 * step instead: two lines of it would cost the column a row. [alone], without the line below it, it may go down to that line's size.
 */
@Composable
internal fun largeLineStyles(wide: Boolean, larger: Boolean, compact: Boolean, alone: Boolean): List<TextStyle> {
    val type = Quervia.type
    return listOfNotNull(
        type.displayWide.takeIf { larger && !compact },
        type.display.takeIf { !compact },
        type.headline.takeIf { wide },
        type.headlineSmall.takeIf { wide },
        type.time.takeIf { wide && alone }
    ).map { it.copy(fontWeight = FontWeight.Bold) }
}
