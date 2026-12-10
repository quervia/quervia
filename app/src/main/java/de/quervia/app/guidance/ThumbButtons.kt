@file:Suppress("MatchingDeclarationName") // Named after the buttons; ThumbFit is only how they are laid out.

package de.quervia.app.guidance

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import de.quervia.app.ui.Quervia
import de.quervia.app.ui.inControl

/** What the filled button says and whether it stands above the other one instead of beside it. */
internal data class ThumbFit(val label: String, val stacked: Boolean)

/**
 * [main] beside the side button where both fit in [row], else [short] beside it, else the two stacked, [main] again where it
 * fits the whole [row] alone. [width] is a label's button width; [beside] is the room the side button and the gap before it take.
 */
internal fun thumbFit(main: String, short: String, beside: Int, row: Int, width: (String) -> Int): ThumbFit = when {
    width(main) + beside <= row -> ThumbFit(main, stacked = false)
    width(short) + beside <= row -> ThumbFit(short, stacked = false)
    else -> ThumbFit(if (width(main) <= row) main else short, stacked = true)
}

/** Where the column has no height to spare: [short] beside the side button however tight the row, instead of stacked. */
internal fun ThumbFit.neverStacked(short: String) = if (stacked) ThumbFit(short, stacked = false) else this

/**
 * The two buttons at the thumb: [main] filled, [side] with an edge. Short of room the filled one says [short], and where even
 * that does not fit beside the other they stack, the filled one on top, so no label is cut. [neverStacked]: they stay side by
 * side, the filled one as wide as its label needs and the other taking the rest.
 */
@Composable
internal fun ThumbButtons(
    main: String,
    mainTag: String,
    onMain: () -> Unit,
    side: String,
    sideTag: String,
    sideEnabled: Boolean,
    short: String = main,
    sideState: String? = null,
    neverStacked: Boolean = false,
    onSide: () -> Unit
) {
    val colors = Quervia.colors
    val style = Quervia.type.title.inControl().copy(fontWeight = FontWeight.SemiBold)
    val measurer = rememberTextMeasurer()
    val direction = LocalLayoutDirection.current
    BoxWithConstraints(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp)) {
        // Before the two stack, they try side by side with a narrower inset: a taller column costs more than a tighter button.
        val (fit, padding) = with(LocalDensity.current) {
            fun fitWith(padding: PaddingValues): ThumbFit {
                val inset = (padding.calculateLeftPadding(direction) + padding.calculateRightPadding(direction)).roundToPx()
                val width = { label: String -> measurer.measure(label, style, maxLines = 1).size.width + inset }
                return thumbFit(main, short, width(side) + GAP.roundToPx(), constraints.maxWidth, width)
            }
            val usual = fitWith(ButtonDefaults.ContentPadding)
            val tight = if (usual.stacked) fitWith(TIGHT) else usual
            when {
                !usual.stacked -> usual to ButtonDefaults.ContentPadding
                !tight.stacked -> tight to TIGHT
                neverStacked -> usual.neverStacked(short) to TIGHT
                else -> usual to ButtonDefaults.ContentPadding
            }
        }
        val filled = @Composable { modifier: Modifier ->
            Button(
                onClick = onMain,
                shape = RoundedCornerShape(28.dp),
                colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = colors.onAccent),
                contentPadding = padding,
                modifier = modifier.heightIn(min = 56.dp).testTag(mainTag)
            ) { Text(fit.label, style = style) }
        }
        val edged = @Composable { modifier: Modifier ->
            OutlinedButton(
                onClick = onSide,
                enabled = sideEnabled,
                shape = RoundedCornerShape(28.dp),
                border = BorderStroke(1.dp, colors.edgeOf(sideEnabled)),
                contentPadding = padding,
                modifier = modifier.heightIn(min = 56.dp).testTag(sideTag)
                    .then(if (sideState != null) Modifier.semantics { stateDescription = sideState } else Modifier)
            ) { Text(side, style = style, color = colors.labelOf(sideEnabled)) }
        }
        if (fit.stacked) {
            Column(verticalArrangement = Arrangement.spacedBy(GAP)) {
                filled(Modifier.fillMaxWidth())
                edged(Modifier.fillMaxWidth())
            }
        } else if (neverStacked && fit.label != main) {
            Row(horizontalArrangement = Arrangement.spacedBy(GAP)) {
                filled(Modifier)
                edged(Modifier.weight(1f))
            }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(GAP)) {
                filled(Modifier.weight(1f))
                edged(Modifier)
            }
        }
    }
}

private val GAP = 8.dp
private val TIGHT = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
