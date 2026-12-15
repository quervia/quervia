package de.quervia.app.guidance

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.RowScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Measured
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import de.quervia.app.ui.FittingText
import kotlin.math.roundToInt

/** The head's large [text] in the first of [styles] it fits, its first line where [words] tells the sign and pill beside it. */
@Composable
internal fun RowScope.FirstLineText(text: String, styles: List<TextStyle>, words: FirstLine, modifier: Modifier) {
    Box(Modifier.alignBy(words.centre)) { FittingText(text, styles, modifier, onTextLayout = words::laidOut) }
}

/**
 * The vertical centre of a text's first line, which a sign or a pill beside the text shares: where the words wrap, the further
 * lines run on below the first, not around the sign.
 */
internal class FirstLine {
    private var y = 0

    fun laidOut(text: TextLayoutResult) {
        y = if (text.lineCount > 0) ((text.getLineTop(0) + text.getLineBottom(0)) / 2).roundToInt() else 0
    }

    /** For the words: the centre of their first line, from their own layout. */
    val centre: (Measured) -> Int = { y }

    companion object {
        /** A sign or a pill beside the words: its own centre. */
        val Beside: (Measured) -> Int = { it.measuredHeight / 2 }
    }
}
