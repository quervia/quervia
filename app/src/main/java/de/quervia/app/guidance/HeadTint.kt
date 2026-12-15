package de.quervia.app.guidance

import androidx.compose.ui.graphics.Color
import de.quervia.app.transit.asColor
import de.quervia.app.transit.lineColors
import de.quervia.app.ui.Palette

/**
 * The head's colours: riding in a vehicle its line's (darkened at night), with a fine edge below a very light one; else, waiting for
 * the ride too, the ink banner of [palette].
 */
internal class HeadTint(val background: Color, val content: Color, val edged: Boolean)

internal fun headTint(head: GuidanceTop, palette: Palette): HeadTint {
    val line = (head as? GuidanceTop.Stage)?.takeIf { it.riding }?.ride?.lineColors()?.asHead(palette.dark)
    return HeadTint(
        background = line?.background?.asColor() ?: palette.banner,
        content = line?.content?.asColor() ?: Color.White,
        edged = line?.edged(palette.dark) == true
    )
}
