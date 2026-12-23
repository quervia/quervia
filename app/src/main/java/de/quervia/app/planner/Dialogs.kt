package de.quervia.app.planner

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import de.quervia.app.BuildConfig
import de.quervia.app.data.endpointHint
import de.quervia.app.data.validateEndpoint
import de.quervia.app.transit.PlanningZone
import de.quervia.app.transit.TimeKind
import de.quervia.app.transit.TransitTime
import de.quervia.app.transit.dayLabel
import de.quervia.app.transit.kind
import de.quervia.app.transit.planned
import de.quervia.app.ui.Glyphs
import de.quervia.app.ui.Quervia
import de.quervia.app.ui.inControl
import de.quervia.app.ui.moreBelow
import de.quervia.app.ui.wideWindow
import de.quervia.app.ui.windowSize
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.ZonedDateTime

@Composable
internal fun EndpointDialog(current: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var value by rememberSaveable { mutableStateOf(current) }
    var error by rememberSaveable { mutableStateOf(false) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Server auswählen") }, text = {
        Column {
            Text(endpointHint(BuildConfig.DEBUG), style = Quervia.type.note.inControl(), modifier = Modifier.testTag("endpointHint"))
            OutlinedTextField(value, {
                value = it
                error = false
            }, label = { Text("Serveradresse") }, singleLine = true, isError = error)
            if (error) {
                Text(
                    "Gib die Serveradresse ohne Pfad ein, zum Beispiel https://api.quervia.de.",
                    color = MaterialTheme.colorScheme.error
                )
            }
        }
    }, confirmButton = {
        TextButton(onClick = {
            val endpoint = runCatching { validateEndpoint(value) }.getOrNull()
            if (endpoint == null) error = true else onSave(endpoint)
        }) { Text("Übernehmen") }
    }, dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } })
}

/** Jetzt, Abfahrt or Ankunft bis with date and 24-hour time in [PlanningZone]; invalid local times stay in the dialog. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TimeDialog(current: TransitTime, now: ZonedDateTime, onDismiss: () -> Unit, onChoose: (TimeKind, LocalDateTime) -> String?) {
    val today = now.withZoneSameInstant(PlanningZone).toLocalDate()
    val initial = current.planned?.toLocalDateTime() ?: now.withZoneSameInstant(PlanningZone).toLocalDateTime()
    // Saveable: a switch to the dark design recreates the activity, and the open choice must not fall back to "Jetzt".
    var kind by rememberSaveable { mutableStateOf(current.kind) }
    var date by rememberSaveable { mutableStateOf(initial.toLocalDate()) }
    val time = rememberTimePickerState(initialHour = initial.hour, initialMinute = initial.minute, is24Hour = true)
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    var pickDate by rememberSaveable { mutableStateOf(false) }
    val choose = { day: LocalDate ->
        date = day
        error = null
    }
    val window = windowSize()
    val wide = wideWindow() &&
        window.width > window.height &&
        window.height >= 400.dp &&
        LocalDensity.current.fontScale <= 1f &&
        LocalActivity.current?.isInMultiWindowMode != true
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = if (wide) Modifier.width(560.dp) else Modifier,
        properties = DialogProperties(usePlatformDefaultWidth = !wide),
        title = { Text("Reisezeit für ÖPNV") },
        text = {
            TimeDialogContent {
                TimeLayout(wide, if (kind == TimeKind.NOW) null else time) {
                    TimeChoices(kind, spacious = wide && kind == TimeKind.NOW) {
                        kind = it
                        error = null
                    }
                    if (kind != TimeKind.NOW) DayChoice(today, date, choose, wide, pick = { pickDate = true })
                }
                error?.let {
                    Text(
                        it,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(top = 8.dp).testTag("timeError")
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                error = onChoose(kind, date.atTime(time.hour, time.minute))
            }, modifier = Modifier.testTag("confirmTime")) { Text("Übernehmen") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } }
    )
    if (pickDate) PickDateDialog(date, choose, close = { pickDate = false })
}

@Composable
private fun TimeDialogContent(content: @Composable ColumnScope.() -> Unit) {
    val scroll = rememberScrollState()
    Box {
        Column(
            Modifier.moreBelow(scroll, AlertDialogDefaults.containerColor).verticalScroll(scroll).testTag("timeDialog"),
            content = content
        )
        // The fade alone disappears when the viewport ends in the gap between controls.
        if (scroll.canScrollForward) {
            Icon(
                Glyphs.ChevronDown,
                contentDescription = null,
                tint = Quervia.colors.muted,
                modifier = Modifier.align(Alignment.BottomCenter).offset(y = 16.dp).size(20.dp).testTag("moreTimeChoices")
            )
        }
    }
}

/** The three mode rows and both date controls set the minimum height even when only the modes are shown. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TimeLayout(wide: Boolean, time: TimePickerState?, choices: @Composable () -> Unit) {
    if (wide) {
        Row(Modifier.fillMaxWidth().heightIn(min = 180.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(Modifier.weight(1f).semantics { isTraversalGroup = true }) { choices() }
            if (time != null) {
                Column(Modifier.width(220.dp).semantics { isTraversalGroup = true }) { ClockInput(time) }
            }
        }
    } else {
        choices()
        if (time != null) ClockInput(time)
    }
}

@Composable
private fun TimeChoices(kind: TimeKind, spacious: Boolean, select: (TimeKind) -> Unit) {
    for (option in TimeKind.entries) {
        Row(
            Modifier.fillMaxWidth().selectable(selected = kind == option, role = Role.RadioButton) { select(option) }
                .padding(vertical = if (spacious) 14.dp else 2.dp).testTag(option.tag),
            verticalAlignment = Alignment.CenterVertically
        ) {
            RadioButton(selected = kind == option, onClick = null)
            Text(option.label)
        }
    }
    if (kind == TimeKind.NOW) {
        Text(
            "Plant ab der aktuellen Uhrzeit (Berliner Zeit).",
            style = Quervia.type.note.inControl(),
            color = Quervia.colors.muted
        )
    }
}

@Composable
private fun DayChoice(today: LocalDate, date: LocalDate, choose: (LocalDate) -> Unit, wide: Boolean, pick: () -> Unit) {
    if (!wide) Text("Datum", fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 8.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        FilterChip(
            selected = date == today,
            onClick = { choose(today) },
            label = { Text("Heute") },
            modifier = Modifier.testTag("dayToday")
        )
        FilterChip(
            selected = date == today.plusDays(1),
            onClick = { choose(today.plusDays(1)) },
            label = { Text("Morgen") },
            modifier = Modifier.testTag("dayTomorrow")
        )
    }
    TextButton(onClick = pick, modifier = Modifier.testTag("pickDate")) { Text("${dayLabel(date, year = true)} · anderes Datum wählen") }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ClockInput(time: TimePickerState) {
    Text("Uhrzeit (Berliner Zeit)", fontWeight = FontWeight.Bold, modifier = Modifier.padding(vertical = 8.dp))
    // Material requests focus for the selected field on composition and again when switching fields.
    // Cancel only the initial request, leaving taps, keyboard traversal and the move to minutes intact.
    val focus = remember {
        var initial = true
        Modifier.focusProperties {
            onEnter = {
                if (initial && requestedFocusDirection == FocusDirection.Enter) cancelFocusChange()
                initial = false
            }
        }.focusGroup()
    }
    TimeInput(time, focus.keepHourOnTouch(time).testTag("timeInput"))
    Text(
        "Wähle eine Zeit innerhalb des Fahrplans.",
        style = Quervia.type.label.inControl(),
        color = Quervia.colors.muted
    )
}

/**
 * Material moves on to the minutes on any edit that leaves two digits in the hour field, and the cursor that a first touch
 * sets counts as one: the user who taps the hour to type it would type the minutes. A touch that starts on the hour field
 * therefore keeps the hour selected; typing and the keyboard's "next" still move on.
 */
@OptIn(ExperimentalMaterial3Api::class)
private fun Modifier.keepHourOnTouch(time: TimePickerState) = pointerInput(time) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        // Material lays out hour, separator and minutes from left to right, both fields equally wide.
        if (down.position.x < size.width / 2 && time.selection == TimePickerSelectionMode.Hour) {
            do {
                val event = awaitPointerEvent(PointerEventPass.Final)
                time.selection = TimePickerSelectionMode.Hour
            } while (event.changes.any { it.pressed })
        }
    }
}

/** The calendar for another day. It works on UTC midnight millis; only the calendar date is taken from it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PickDateDialog(date: LocalDate, choose: (LocalDate) -> Unit, close: () -> Unit) {
    val picker = rememberDatePickerState(initialSelectedDateMillis = date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
    DatePickerDialog(onDismissRequest = close, confirmButton = {
        TextButton(onClick = {
            picker.selectedDateMillis?.let { choose(Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate()) }
            close()
        }, modifier = Modifier.testTag("confirmDate")) { Text("OK") }
    }, dismissButton = { TextButton(onClick = close) { Text("Abbrechen") } }) {
        DatePicker(picker)
    }
}
