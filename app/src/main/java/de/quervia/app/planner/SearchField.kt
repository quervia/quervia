package de.quervia.app.planner

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import de.quervia.app.ui.Glyphs
import de.quervia.app.ui.Quervia

private val PointSelection.fieldTag get() = if (this == PointSelection.START) "startField" else "destinationField"

private const val MAX_SEARCH_LENGTH = 200

@Composable
internal fun SearchField(
    target: PointSelection,
    endpoint: Endpoint?,
    active: Boolean,
    pill: Boolean = false,
    crowdable: Boolean = false,
    query: String? = null,
    shown: String? = null,
    onFocus: () -> Unit,
    onType: (String) -> Unit,
    onSearch: (String) -> Unit
) {
    val colors = Quervia.colors
    val label = target.label
    val tag = target.fieldTag
    // The place view replaces the bar for a while; coming back to the hits, the field shows what was searched.
    // [shown] names the place open below the field; when it closes, the field shows the search again.
    var value by rememberSaveable(endpoint, shown, stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(endpoint?.fieldText() ?: shown ?: query.orEmpty()))
    }
    val text = value.text
    TakeOutsideQuery(query, free = endpoint == null && shown == null, text) { value = TextFieldValue(it, TextRange(it.length)) }
    // Tapping a field that holds a chosen point selects its text, so typing replaces it; the tap's own cursor comes after.
    var selectOnFocus by remember { mutableStateOf(false) }
    val keyboard = LocalSoftwareKeyboardController.current
    val searchable = text.trim().length >= 2
    val submit = {
        if (searchable) {
            keyboard?.hide()
            onSearch(text)
        }
    }
    TextField(
        value = value,
        onValueChange = { next ->
            val typed = searchText(next.text)
            value = typedValue(next, typed, text, selectOnFocus)
            selectOnFocus = false
            if (typed != text) onType(typed)
        },
        modifier = Modifier.fillMaxWidth().testTag(tag).onFocusChanged {
            if (it.isFocused) {
                onFocus()
                if (endpoint != null && text.isNotEmpty()) {
                    value = value.copy(selection = TextRange(0, text.length))
                    selectOnFocus = true
                }
            } else {
                selectOnFocus = false
            }
        },
        label = { Text(fieldLabel(target, active, pill, text.isEmpty()), Modifier.whileKeyboardCrowds(crowdable, show = false)) },
        placeholder = { FieldHint(target, crowdable) },
        // The start screen's bar draws the magnifier or the back arrow beside the field.
        leadingIcon = if (pill) null else ({ EndpointDot(target, active) }),
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { submit() }),
        trailingIcon = {
            if (pill && !searchable) return@TextField
            IconButton(onClick = submit, enabled = searchable, modifier = Modifier.testTag("${tag}Search")) {
                Icon(Glyphs.Search, contentDescription = "$label suchen", tint = if (searchable) colors.text else colors.line)
            }
        },
        colors = TextFieldDefaults.colors(
            focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
            focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
            focusedLabelColor = colors.accent, unfocusedLabelColor = colors.muted, cursorColor = colors.accent,
            focusedTextColor = colors.text, unfocusedTextColor = colors.text
        )
    )
}

@Composable
private fun FieldHint(target: PointSelection, crowdable: Boolean) {
    Box {
        Text("Adresse, Ort oder Haltestelle", Modifier.whileKeyboardCrowds(crowdable, show = false))
        Text(target.label, Modifier.whileKeyboardCrowds(crowdable, show = true), maxLines = 1)
    }
}

/**
 * Across at large type the keyboard leaves less room than two labelled fields need: with it open, the field loses the label above
 * its text and an empty one names itself in the hint instead. Decided while measuring, so no frame shows the squeezed label.
 */
@Composable
private fun Modifier.whileKeyboardCrowds(crowdable: Boolean, show: Boolean): Modifier {
    val keyboard = WindowInsets.ime
    return layout { measurable, constraints ->
        val crowded = crowdable && keyboard.getBottom(this) > 0
        if (crowded == show) {
            val placeable = measurable.measure(constraints)
            layout(placeable.width, placeable.height) { placeable.place(0, 0) }
        } else {
            layout(0, 0) {}
        }
    }
}

/** What is searched for: the typed text without control characters, at most [MAX_SEARCH_LENGTH] characters. */
internal fun searchText(raw: String) = raw.filterNot(Char::isISOControl).take(MAX_SEARCH_LENGTH)

/**
 * What the field holds after an edit to [next], whose text cleaned is [typed]. The tap on a field whose text was just selected
 * ([selectOnFocus]) keeps the selection, so typing replaces the chosen point; a cleaned text puts the cursor at its end.
 */
internal fun typedValue(next: TextFieldValue, typed: String, before: String, selectOnFocus: Boolean): TextFieldValue = when {
    selectOnFocus && typed == before -> next.copy(selection = TextRange(0, before.length))
    typed == next.text -> next
    else -> TextFieldValue(typed, TextRange(typed.length))
}

/** The field's label; the start screen's bar ([pill]) keeps its question while typing. */
internal fun fieldLabel(target: PointSelection, active: Boolean, pill: Boolean, empty: Boolean) = when {
    active -> "${target.label} · Suche oder Karte"
    pill || target == PointSelection.DESTINATION && empty -> "Wohin?"
    else -> target.label
}

/** The start's ring or the destination's dot before the field, in the accent while the field is the one being chosen. */
@Composable
private fun EndpointDot(target: PointSelection, active: Boolean) {
    val dot = if (active) Quervia.colors.accent else Quervia.colors.muted
    Box(
        Modifier.size(12.dp).then(
            if (target == PointSelection.DESTINATION) {
                Modifier.background(dot, RoundedCornerShape(6.dp))
            } else {
                Modifier.border(2.dp, dot, RoundedCornerShape(6.dp))
            }
        )
    )
}

/**
 * A search started from outside a [free] field (a navigation request from another app) brings its text along; a typed
 * search is the field's own [text], trimmed, and changes nothing.
 */
@Composable
private fun TakeOutsideQuery(query: String?, free: Boolean, text: String, take: (String) -> Unit) {
    LaunchedEffect(query) {
        if (free && query != null && query != text.trim()) take(query)
    }
}
