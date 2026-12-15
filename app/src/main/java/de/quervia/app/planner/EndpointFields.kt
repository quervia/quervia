package de.quervia.app.planner

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import de.quervia.app.ui.Glyphs
import de.quervia.app.ui.Quervia

/**
 * Start and destination as fields, fixed to the top edge: while a point is still missing, or opened from the header. Back closes
 * the route while a point is missing, else it returns to the header. In the [column] beside the map the fields give way above the
 * keyboard in the order of [fieldsStage]; the stage is taken from the height this layout pass offers, so no frame shows a field
 * squeezed under its label.
 */
@Composable
internal fun EndpointFields(
    state: PlannerState,
    editing: Boolean,
    model: PlannerViewModel,
    searching: Boolean,
    open: (PointSelection) -> Unit,
    back: () -> Unit,
    column: Boolean = false
) {
    val colors = Quervia.colors
    val focused = if (searching) state.search?.target ?: state.selection else null
    val density = LocalDensity.current
    val statusBar = WindowInsets.statusBars.getTop(density)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // Heights measured at another font size or width would decide the stage wrongly.
        val heights = remember(density, constraints.maxWidth) { FieldHeights() }
        val stage = if (column && constraints.hasBoundedHeight) {
            heights.stage(constraints.maxHeight, statusBar, focused, density)
        } else {
            FieldsStage.LABELLED
        }
        val listMin = with(density) { LIST_MIN.roundToPx() }
        val room = constraints.maxHeight
        val scroll = rememberScrollState()
        Surface(Modifier.fillMaxWidth(), color = colors.surface, contentColor = colors.text) {
            Column {
                Row(
                    Modifier.statusBarsPadding().padding(start = 4.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FieldsBack(searching, editing, back)
                    val fieldsModifier = if (stage == FieldsStage.SCROLLING) {
                        Modifier.heightIn(max = with(density) { (room - statusBar - listMin).coerceAtLeast(0).toDp() })
                            .verticalScroll(scroll)
                    } else {
                        Modifier
                    }
                    Column(Modifier.weight(1f).then(fieldsModifier)) {
                        val shown = PointSelection.entries.filter { stage.shows(it, focused) }
                        for (target in shown) {
                            // Keyed, so the field typed in stays the same node, with its focus, when the other one goes.
                            key(target) {
                                if (target != shown.first()) HorizontalDivider(Modifier.padding(start = 48.dp), color = colors.line)
                                val labelled = stage == FieldsStage.LABELLED
                                SearchField(
                                    target,
                                    state.endpoint(target),
                                    state.selection == target,
                                    query = state.search?.takeIf { it.target == target }?.query,
                                    labelled = labelled,
                                    onLabelHeight = { heights.label(target, it) },
                                    modifier = Modifier.naturalHeight { heights.field(target, labelled, it) },
                                    onFocus = { open(target) },
                                    onType = { model.suggest(target, it) },
                                    onSearch = { model.search(target, it) }
                                )
                            }
                        }
                    }
                }
                HorizontalDivider(color = colors.line)
            }
        }
    }
}

@Composable
private fun FieldsBack(searching: Boolean, editing: Boolean, back: () -> Unit) {
    // While the search is a list, the arrow first closes it.
    IconButton(
        onClick = back,
        modifier = Modifier.testTag(
            when {
                searching -> "closeSearch"
                editing -> "closeEditing"
                else -> "closeRoute"
            }
        )
    ) {
        Icon(
            Glyphs.Back,
            contentDescription = when {
                searching -> "Suche schließen"
                editing -> "Zurück zur Route"
                else -> "Route schließen"
            },
            tint = Quervia.colors.text
        )
    }
}

/**
 * The fields' own heights as last measured, in px. A field is always measured at its natural height (see [naturalHeight]), so these
 * are what it needs, not what it was given; the bare height is reckoned from the labelled one until a bare field was measured.
 * Kept as state, so a height that changes decides the stage anew; it is written only when it changes, so layout does not loop.
 */
private class FieldHeights {
    val labelled = mutableStateListOf(0, 0)
    val bare = mutableStateListOf(0, 0)
    val label = mutableStateListOf(0, 0)

    fun field(target: PointSelection, labelled: Boolean, height: Int) = (if (labelled) this.labelled else bare).update(target, height)

    fun label(target: PointSelection, height: Int) = label.update(target, height)

    private fun MutableList<Int>.update(target: PointSelection, height: Int) {
        if (this[target.ordinal] != height) this[target.ordinal] = height
    }

    fun stage(room: Int, statusBar: Int, focused: PointSelection?, density: Density): FieldsStage = with(density) {
        // Before the first measurement nothing is known; the column then still has its full height.
        if (labelled.any { it == 0 }) return FieldsStage.LABELLED
        val bareOf = { i: Int ->
            bare[i].takeIf { it > 0 } ?: bareFieldHeight(labelled[i], label[i], BARE_EXTRA_PADDING.roundToPx(), FIELD_MIN.roundToPx())
        }
        val chrome = statusBar + ROW_PADDING.roundToPx() + HAIRLINE.roundToPx()
        val need = FieldsNeed(
            labelled = chrome + labelled.sum() + HAIRLINE.roundToPx(),
            bare = chrome + bareOf(0) + bareOf(1) + HAIRLINE.roundToPx(),
            focusedOnly = chrome + bareOf(focused?.ordinal ?: 0)
        )
        fieldsStage(room, need, focused != null, LIST_ROW.roundToPx(), LIST_MIN.roundToPx())
    }
}

/**
 * Measures the field at the height it needs whatever the column offers, and reports it. Without this a field given too little
 * height would be squeezed under its label, and the squeezed height would then pass for what it needs.
 */
private fun Modifier.naturalHeight(report: (Int) -> Unit) = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints.copy(maxHeight = Constraints.Infinity))
    report(placeable.height)
    layout(placeable.width, placeable.height.coerceAtMost(constraints.maxHeight)) { placeable.place(0, 0) }
}
