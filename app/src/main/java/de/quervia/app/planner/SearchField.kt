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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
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
    modifier: Modifier = Modifier,
    pill: Boolean = false,
    query: String? = null,
    shown: String? = null,
    labelled: Boolean = true,
    onLabelHeight: (Int) -> Unit = {},
    onFocus: () -> Unit,
    onType: (String) -> Unit,
    onSearch: (String) -> Unit
) {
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
    var focused by remember { mutableStateOf(false) }
    val keyboard = LocalSoftwareKeyboardController.current
    val interrupted = LocalInterruptedKeyboard.current
    KeepKeyboard(focused)
    val searchable = text.trim().length >= 2
    val submit = {
        if (searchable) {
            interrupted.wanted = false
            keyboard?.hide()
            onSearch(text)
        }
    }
    val change = { next: TextFieldValue ->
        val typed = searchText(next.text)
        value = typedValue(next, typed, text, selectOnFocus)
        selectOnFocus = false
        if (typed != text) onType(typed)
    }
    TextField(
        value = value,
        onValueChange = change,
        modifier = modifier.fillMaxWidth().testTag(tag).onFocusChanged {
            focused = it.isFocused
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
        label = labelSlot(labelled, fieldLabel(target, active, pill, text.isEmpty()), onLabelHeight),
        placeholder = { Text("Adresse, Ort oder Haltestelle") },
        // The start screen's bar draws the magnifier or the back arrow beside the field.
        leadingIcon = if (pill) null else ({ EndpointDot(target, active) }),
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { submit() }),
        trailingIcon = {
            FieldActions(
                tag,
                target.label,
                searchable,
                { change(TextFieldValue()) }.takeIf { focused && text.isNotEmpty() },
                submit.takeIf { !pill || searchable }
            )
        },
        colors = fieldColors()
    )
}

/**
 * "×" while the focused field holds text, which empties it in one tap as deleting every character would, and the magnifier
 * where [search] is offered.
 */
@Composable
private fun FieldActions(tag: String, label: String, searchable: Boolean, clear: (() -> Unit)?, search: (() -> Unit)?) {
    val colors = Quervia.colors
    Row(verticalAlignment = Alignment.CenterVertically) {
        clear?.let {
            IconButton(onClick = it, modifier = Modifier.testTag("${tag}Clear")) {
                Icon(Glyphs.Close, contentDescription = "Eingabe löschen", tint = colors.muted)
            }
        }
        search?.let {
            IconButton(onClick = it, enabled = searchable, modifier = Modifier.testTag("${tag}Search")) {
                Icon(Glyphs.Search, contentDescription = "$label suchen", tint = if (searchable) colors.text else colors.line)
            }
        }
    }
}

@Composable
private fun fieldColors(): TextFieldColors {
    val colors = Quervia.colors
    return TextFieldDefaults.colors(
        focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
        focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
        focusedLabelColor = colors.accent, unfocusedLabelColor = colors.muted, cursorColor = colors.accent,
        focusedTextColor = colors.text, unfocusedTextColor = colors.text
    )
}

/** Without the label the field keeps no room for it: the label node and its height are gone, not just hidden. */
private fun labelSlot(labelled: Boolean, label: String, onHeight: (Int) -> Unit): (@Composable () -> Unit)? =
    if (labelled) ({ Text(label, Modifier.onSizeChanged { onHeight(it.height) }) }) else null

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
