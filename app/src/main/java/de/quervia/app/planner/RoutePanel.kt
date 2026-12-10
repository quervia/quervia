package de.quervia.app.planner

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.Recovery
import de.quervia.app.guidance.LARGE_FONT
import de.quervia.app.guidance.NBSP
import de.quervia.app.guidance.distanceLabel
import de.quervia.app.guidance.durationLabel
import de.quervia.app.guidance.routeArrival
import de.quervia.app.guidance.routeClosuresLabel
import de.quervia.app.guidance.routeJamsLabel
import de.quervia.app.place.ArrivalNote
import de.quervia.app.place.HeaderPlace
import de.quervia.app.place.PlaceStatus
import de.quervia.app.place.PlaceStatusText
import de.quervia.app.place.STATUS_ICON
import de.quervia.app.place.placeStatus
import de.quervia.app.transit.PlanningZone
import de.quervia.app.transit.TravelMode
import de.quervia.app.transit.clock
import de.quervia.app.ui.BottomBar
import de.quervia.app.ui.FavoriteButton
import de.quervia.app.ui.Glyphs
import de.quervia.app.ui.Quervia
import de.quervia.app.ui.landscape
import de.quervia.app.ui.moreBelow
import de.quervia.app.ui.windowSize
import java.time.ZonedDateTime
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/**
 * The route's header: back closes the planning, the destination with "von …" below it opens the fields to change start
 * and destination, then the star and the swap. With large fonts (across above 1.3) a long destination takes two lines. In the
 * [column] beside the map "von …" stands below it with, for a [place], whether it is open; an "i" before the star opens the place view.
 */
@Composable
internal fun RouteHeader(
    state: PlannerState,
    close: () -> Unit,
    edit: () -> Unit,
    toggleFavorite: () -> Unit,
    swap: () -> Unit,
    place: HeaderPlace? = null,
    column: Boolean = false,
    regional: RegionalChoice? = null
) {
    val colors = Quervia.colors
    val destination = state.destination ?: return
    val start = state.start ?: return
    // With large fonts a long destination may take two lines rather than be cut, upright and, above 1.3, across, where the
    // column keeps its header to two lines up to there; the buttons beside it stay whole.
    val scale = LocalDensity.current.fontScale
    val lines = if (scale > (if (column) LARGE_FONT else LARGE_TYPE)) 2 else 1
    val status = place?.let { placeStatus(destination, it.arrival) }
    Surface(Modifier.fillMaxWidth().testTag("routeBar"), color = colors.surface, contentColor = colors.text) {
        Column {
            Row(
                Modifier.statusBarsPadding().heightIn(min = 64.dp).padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = close, modifier = Modifier.testTag("closeRoute")) {
                    Icon(Glyphs.Back, contentDescription = "Route schließen", tint = colors.text)
                }
                Column(
                    Modifier.weight(1f).heightIn(min = 48.dp).clickable(onClickLabel = "Start und Ziel ändern", onClick = edit)
                        .testTag("routeHeader").padding(horizontal = 4.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.Center
                ) {
                    Text(
                        destination.fieldText(),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = lines,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("routeTitle")
                    )
                    RouteFrom(start, status)
                }
                val favorite = state.saved.isFavorite(destination)
                // In the column with large type only the swap stays beside the destination; the rest moves into "⋮".
                val menu = column && LocalDensity.current.fontScale > LARGE_TYPE
                if (!menu) {
                    if (place != null) {
                        IconButton(onClick = place.open, modifier = Modifier.testTag("destinationPlace")) {
                            Icon(Glyphs.Info, contentDescription = "Ort ansehen", tint = colors.text, modifier = Modifier.size(22.dp))
                        }
                    }
                    FavoriteButton(favorite, toggleFavorite)
                }
                IconButton(onClick = swap, modifier = Modifier.testTag("swapEndpoints")) {
                    Icon(Glyphs.Swap, contentDescription = "Start und Ziel tauschen", tint = colors.text)
                }
                if (menu) HeaderMenu(HeaderMenuItems(favorite, toggleFavorite, place, regional))
            }
            HorizontalDivider(color = colors.line)
        }
    }
}

/**
 * "von …" below the destination, on one line. With a [status] of the destination's place it follows after " · " where the start
 * fits beside it whole, if need be without its accuracy ("± 10 m"); else the status takes a line of its own below, so the start
 * is never cut for it (on its own line too it drops the accuracy before it would be cut). Only where even that line is too
 * short does "Schließt um …" drop when the user gets there.
 */
@Composable
private fun RouteFrom(start: Endpoint, status: PlaceStatus?) {
    val colors = Quervia.colors
    val style = MaterialTheme.typography.bodySmall
    val full = "von ${start.fieldText()}"
    val fromText = @Composable { text: String, modifier: Modifier, laidOut: (TextLayoutResult) -> Unit ->
        Text(
            text,
            style = style,
            color = colors.muted,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            onTextLayout = laidOut,
            modifier = modifier.testTag("routeFrom").semantics { if (text != full) contentDescription = full }
        )
    }
    if (status == null) return fromText(full, Modifier) {}
    // Without the own position's accuracy ("± 10 m").
    val plain = "von ${start.fieldText().substringBefore(" · ±")}"
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val dot = "$NBSP· "
        val (shown, beside, said) = remember(
            full,
            dot,
            status.short,
            status.shortest,
            status.closed,
            constraints.maxWidth,
            style,
            density
        ) {
            fun width(text: String, bold: Boolean = false) = measurer.measure(
                text,
                if (bold) style.copy(fontWeight = FontWeight.SemiBold) else style,
                maxLines = 1,
                softWrap = false
            ).size.width
            val icon = if (status.closed) 0 else with(density) { (STATUS_ICON + 4.dp).roundToPx() }
            val besideRoom = constraints.maxWidth - width(dot) - icon
            val (beside, said) = fromBeside(listOf(full, plain), status, besideRoom, constraints.maxWidth - icon, ::width)
            Triple(beside ?: if (width(full) <= constraints.maxWidth) full else plain, beside != null, said)
        }
        if (beside) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                // Should the measure above be off by a few pixels, the start gives way and the state stays whole.
                fromText(shown, Modifier.weight(1f, fill = false)) {}
                Text(dot, style = style, color = colors.muted, maxLines = 1, softWrap = false)
                PlaceStatusText(status, style, maxLines = 1, oneLine = said)
            }
        } else {
            // The measure above can differ from the laid-out text by a few pixels; a start the line still cuts drops its accuracy.
            var cut by remember(shown) { mutableStateOf(false) }
            Column {
                fromText(if (cut) plain else shown, Modifier) { if (it.isLineEllipsized(0)) cut = true }
                PlaceStatusText(status, style, maxLines = 1, oneLine = said)
            }
        }
    }
}

/**
 * The start to show beside the [status] and the status's words: the first of [starts] (whole, then shorter) that fits in
 * [besideRoom] next to the short status; null where none fits and the status takes its own line, where only a status wider
 * than [lineRoom] drops to its shortest words.
 */
private fun fromBeside(
    starts: List<String>,
    status: PlaceStatus,
    besideRoom: Int,
    lineRoom: Int,
    width: (String, Boolean) -> Int
): Pair<String?, String> {
    val room = besideRoom - width(status.short, true)
    val beside = starts.firstOrNull { width(it, false) <= room }
    return beside to if (beside != null || width(status.short, true) <= lineRoom) status.short else status.shortest
}

/**
 * Start and destination as fields, fixed to the top edge: while a point is still missing, or opened from the header. Back closes
 * the route while a point is missing, else it returns to the header.
 */
@Composable
internal fun EndpointFields(
    state: PlannerState,
    editing: Boolean,
    model: PlannerViewModel,
    searching: Boolean,
    open: (PointSelection) -> Unit,
    back: () -> Unit
) {
    val colors = Quervia.colors
    Surface(Modifier.fillMaxWidth(), color = colors.surface, contentColor = colors.text) {
        Column {
            Row(
                Modifier.statusBarsPadding().padding(start = 4.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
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
                        tint = colors.text
                    )
                }
                Column(Modifier.weight(1f)) {
                    for (target in PointSelection.entries) {
                        if (target == PointSelection.DESTINATION) HorizontalDivider(Modifier.padding(start = 48.dp), color = colors.line)
                        SearchField(
                            target,
                            state.endpoint(target),
                            state.selection == target,
                            query = state.search?.takeIf { it.target == target }?.query,
                            onFocus = { open(target) },
                            onType = { model.suggest(target, it) },
                            onSearch = { model.search(target, it) }
                        )
                    }
                }
            }
            HorizontalDivider(color = colors.line)
        }
    }
}

/**
 * Bicycle or car: the duration large with distance and arrival below it, the row with "Hinweise", which fold out in place, and
 * "Begleiten" fixed at the foot, which no note pushes away. While start or destination is [choosing], it says how to choose it
 * instead. In the [column] beside the map the first steps of the route follow the facts.
 */
@Composable
internal fun RoutePanel(
    state: PlannerState,
    choosing: Boolean,
    model: PlannerViewModel,
    navigate: (Int?) -> Unit,
    changeTime: () -> Unit,
    edit: () -> Unit,
    settings: () -> Unit,
    modifier: Modifier = Modifier,
    top: (@Composable () -> Unit)? = null,
    arrivalInLine: Boolean = false,
    scroll: ScrollState = rememberScrollState(),
    column: Boolean = false
) {
    val colors = Quervia.colors
    var panelHeight by remember { mutableIntStateOf(0) }
    var firstStepsTop by remember { mutableIntStateOf(0) }
    val height = panelLimit(column)
    val frame: @Composable (@Composable ColumnScope.() -> Unit) -> Unit = { content ->
        if (column) {
            Surface(modifier.fillMaxWidth(), color = colors.surface, contentColor = colors.text) {
                Column(content = content)
            }
        } else {
            BottomBar(content)
        }
    }
    val route = state.route.takeIf { !choosing && !state.loading && state.error == null }
    frame {
        Column(Modifier.fillMaxWidth().heightIn(max = height)) {
            // In the column the panel fills the room above the switch, so "Begleiten" stands at its foot even when the route
            // is short.
            Column(
                Modifier.fillMaxWidth().weight(1f, fill = column).onSizeChanged {
                    panelHeight = it.height
                }.moreBelow(scroll, colors.surface).verticalScroll(scroll).padding(horizontal = 16.dp).padding(top = 14.dp)
                    .testTag("routePanel")
            ) {
                top?.invoke()
                when {
                    choosing -> {
                        // For bus and train the time and an expired timetable already matter before both points are set.
                        if (state.mode == TravelMode.TRANSIT) TransitHeader(state, model.now(), model::setRegionalOnly, changeTime)
                        Text(
                            "${state.selection.label} suchen oder auf die Karte tippen.",
                            Modifier.testTag("selectionHint"),
                            color = colors.muted,
                            style = MaterialTheme.typography.bodyLarge
                        )
                    }
                    state.loading -> {
                        LinearProgressIndicator(Modifier.fillMaxWidth(), color = colors.accent, trackColor = colors.track)
                        Text("Route wird berechnet …", Modifier.padding(vertical = 12.dp).testTag("routeLoading"), color = colors.muted)
                    }
                    state.error != null -> PlanningFailure(state.error!!, retry = model::retry, changeTime = changeTime, edit = edit)
                    route != null -> RouteResult(state, route, model.now(), arrivalInLine)
                }
                RouteNotes(state, model, settings, panelHeight = { panelHeight })
                if (route != null && column) {
                    // In view below them: the panel's height less where they begin, below its top padding.
                    val top = with(LocalDensity.current) { 14.dp.roundToPx() }
                    Box(Modifier.onPlaced { firstStepsTop = top + it.positionInParent().y.roundToInt() }) {
                        FirstSteps(route.steps, room = panelHeight - firstStepsTop)
                    }
                }
            }
            if (route != null) StartButton(navigate)
        }
    }
}

/**
 * Upright the panel may take half the screen; across, the map would be left a sliver, so it stops at a quarter. In the
 * [column] beside the map it takes the column's height below the header.
 */
@Composable
private fun panelLimit(column: Boolean): Dp = if (column) Dp.Infinity else windowSize().height * (if (landscape()) 0.25f else 0.55f)

/** The bicycle or car route: the duration, below it distance and arrival, by car that the time knows no traffic. */
@Composable
private fun RouteResult(state: PlannerState, route: BicycleRoute, now: ZonedDateTime, arrivalInLine: Boolean) {
    val colors = Quervia.colors
    val arrival = routeArrival(now, route.travelSeconds).withZoneSameInstant(PlanningZone)
    Text(
        durationLabel(route.travelSeconds),
        style = Quervia.type.display,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.testTag("routeDuration")
    )
    Row(Modifier.padding(top = 2.dp)) {
        Text(
            distanceLabel(route.meters),
            style = MaterialTheme.typography.bodyLarge,
            color = colors.muted,
            modifier = Modifier.testTag("routeDistance")
        )
        // Long car routes can end the next day.
        Text(
            " ·\u00A0an ${clock(arrival.toInstant(), now.toInstant())}",
            style = MaterialTheme.typography.bodyLarge,
            color = colors.muted,
            modifier = Modifier.testTag("routeArrival")
        )
        // Said until the time of a car route takes in the traffic; with jams known, their line says what it does take in.
        if (state.mode == TravelMode.CAR && route.jams == null) {
            Text(
                " ·\u00A0ohne Verkehrslage",
                style = MaterialTheme.typography.bodyLarge,
                color = colors.muted,
                modifier = Modifier.testTag("routeTraffic")
            )
        }
    }
    for ((label, tag) in listOf(routeJamsLabel(route.jams) to "routeJams", routeClosuresLabel(route.incidents) to "routeClosures")) {
        label?.let {
            Text(it, style = MaterialTheme.typography.bodyLarge, color = colors.warn, modifier = Modifier.padding(top = 2.dp).testTag(tag))
        }
    }
    // The line to the place says it instead, where it is shown.
    if (!arrivalInLine) ArrivalNote(state.destination, arrival.toInstant())
}

/** "Begleiten", the screen's one filled button, directly above the mode switch. */
@Composable
private fun StartButton(navigate: (Int?) -> Unit) {
    Button(
        onClick = { navigate(null) },
        shape = RoundedCornerShape(26.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp).padding(top = 10.dp).heightIn(min = 52.dp)
            .testTag("startNavigation")
    ) {
        Icon(Glyphs.Go, contentDescription = null, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(10.dp))
        Text("Begleiten", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
    }
}

/**
 * "Hinweise", folded out below the route: recalculating and the data's state. [panelHeight] is the panel's current height, read
 * when the notes are placed.
 */
@Composable
private fun RouteNotes(state: PlannerState, model: PlannerViewModel, settings: () -> Unit, panelHeight: () -> Int) {
    val colors = Quervia.colors
    // Keyed, so the notes stay open when a rotation moves the panel between the layouts.
    var notesOpen by rememberSaveable(key = "routeNotes") { mutableStateOf(false) }
    // Opened by a tap, the notes are scrolled into view: across, the panel is low and they would fold out below its edge, with
    // nothing to see but the arrow turning. Notes that a new screen keeps open leave the panel where it was.
    val notesTapped = remember { booleanArrayOf(false) }
    val notesView = remember { BringIntoViewRequester() }
    var toggleHeight by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    // The row below a hairline: facts of the way at the left where the route has them, "Hinweise" at the right.
    HorizontalDivider(Modifier.padding(top = 12.dp), color = colors.line)
    Row(Modifier.fillMaxWidth().testTag("routeFacts"), horizontalArrangement = Arrangement.End) {
        TextButton(
            onClick = {
                notesOpen = !notesOpen
                notesTapped[0] = notesOpen
            },
            modifier = Modifier.heightIn(min = 48.dp).onSizeChanged { toggleHeight = it.height }.testTag("routeNotes")
                .semantics { stateDescription = if (notesOpen) "aufgeklappt" else "zugeklappt" },
            contentPadding = PaddingValues(horizontal = 0.dp),
            colors = ButtonDefaults.textButtonColors(contentColor = colors.text)
        ) {
            Text("Hinweise", style = Quervia.type.bodySmall, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.width(4.dp))
            Icon(if (notesOpen) Glyphs.ChevronUp else Glyphs.ChevronDown, contentDescription = null, modifier = Modifier.size(18.dp))
        }
    }
    // Asked once they are placed: before that the request finds no bounds and nothing scrolls. "Hinweise" comes into
    // view with them and stays at the top where the notes are higher than the panel. Where it would take more than half of
    // the panel, e.g. across with a large font, the notes come first and it scrolls away above them.
    if (notesOpen) {
        Column(
            Modifier.fillMaxWidth()
                .bringIntoViewRequester(notesView).onPlaced { notes ->
                    if (notesTapped[0]) {
                        notesTapped[0] = false
                        val panel = panelHeight()
                        val top = if (panel == 0 || 2 * toggleHeight <= panel) -toggleHeight else 0
                        val bottom = if (panel == 0) notes.size.height else minOf(notes.size.height, top + panel)
                        scope.launch {
                            notesView.bringIntoView(
                                Rect(0f, top.toFloat(), notes.size.width.toFloat(), bottom.toFloat())
                            )
                        }
                    }
                }
        ) {
            if (state.complete && state.error?.recovery != Recovery.RETRY) {
                OutlinedButton(
                    onClick = model::retry,
                    enabled = !state.loading,
                    shape = RoundedCornerShape(26.dp),
                    border = BorderStroke(1.dp, colors.edgeOf(!state.loading)),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("planRoute")
                ) {
                    Text("Route neu berechnen", color = colors.labelOf(!state.loading))
                }
            }
            SheetFooter(state, model.now(), settings, about = model::openAbout)
        }
    }
}

/** Font scale above which the header and the line above the connections make room: 1.3 and up, not 1.15. */
internal const val LARGE_TYPE = 1.15f

/** "Nur Nahverkehr" as the header's menu offers it: whether it is [on], and the switch. */
internal class RegionalChoice(val on: Boolean, val set: (Boolean) -> Unit)

/** What the header's "⋮" holds: the place view, the star and "Nur Nahverkehr", where each is offered. */
private class HeaderMenuItems(val favorite: Boolean, val toggleFavorite: () -> Unit, val place: HeaderPlace?, val regional: RegionalChoice?)

@Composable
private fun HeaderMenu(items: HeaderMenuItems) {
    val colors = Quervia.colors
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(
            onClick = { open = true },
            modifier = Modifier.testTag("headerMore").semantics { stateDescription = if (open) "offen" else "zu" }
        ) {
            Icon(Glyphs.More, contentDescription = "Weitere Optionen", tint = colors.text, modifier = Modifier.size(22.dp))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, containerColor = colors.surface) {
            items.place?.let { place ->
                DropdownMenuItem(
                    text = { Text("Ort ansehen") },
                    onClick = {
                        open = false
                        place.open()
                    },
                    modifier = Modifier.testTag("destinationPlace")
                )
            }
            DropdownMenuItem(
                text = { Text(if (items.favorite) "Favorit entfernen" else "Ziel merken") },
                onClick = {
                    open = false
                    items.toggleFavorite()
                },
                modifier = Modifier.testTag("toggleFavorite")
            )
            items.regional?.let { regional ->
                DropdownMenuItem(
                    text = { Text("Nur Nahverkehr") },
                    trailingIcon = if (regional.on) {
                        { Icon(Glyphs.Check, contentDescription = null, modifier = Modifier.size(18.dp)) }
                    } else {
                        null
                    },
                    onClick = {
                        open = false
                        regional.set(!regional.on)
                    },
                    modifier = Modifier.testTag("regionalOnly").semantics {
                        role = Role.Switch
                        toggleableState = ToggleableState(regional.on)
                    }
                )
            }
        }
    }
}
