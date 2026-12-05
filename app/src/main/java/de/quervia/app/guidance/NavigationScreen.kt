package de.quervia.app.guidance

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.quervia.app.map.MapCover
import de.quervia.app.map.RouteMap
import de.quervia.app.notificationsAllowed
import de.quervia.app.planner.PlannerState
import de.quervia.app.transit.ConnectionTimeline
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.here
import de.quervia.app.ui.COLUMN_WIDTH
import de.quervia.app.ui.Glyphs
import de.quervia.app.ui.OpenMaps
import de.quervia.app.ui.wideWindow
import java.time.Instant
import java.time.ZonedDateTime
import kotlinx.coroutines.delay

/**
 * Across, the least height left to the rows between head and foot of the guidance, about one row, before the head scrolls with
 * them: with less, e.g. at twice the font size, nothing of the rows would show. Above it the head stays and the rows scroll.
 */
private val GUIDANCE_ROWS_LEAST = 48.dp

/** Guidance along the shown route or connection; the screen stays on while it runs. */
@Composable
internal fun NavigationScreen(
    state: PlannerState,
    style: String,
    session: NavigationSession,
    stop: () -> Unit,
    replan: () -> Unit,
    adopt: (TransitConnection) -> Unit,
    dismissReplan: () -> Unit,
    searchAgain: () -> Unit,
    clock: () -> ZonedDateTime
) {
    val muted by session.muted.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val notificationsOff = remember { !notificationsAllowed(context) }
    val navigation = state.navigation ?: return
    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
    // The guidance's own clock, so that minutes to a departure agree with the stage shown; one for screen, notification and car.
    val now = navigation.transit?.at ?: clock().toInstant()
    val guide = guidanceView(navigation, muted, notificationsOff, now)
    val layout = rememberSaveable(saver = GuidanceLayout.saver) { GuidanceLayout() }
    BackHandler(enabled = layout.timelineOpen) { layout.timelineOpen = false }
    LaunchedEffect(layout.noPosition) {
        if (layout.noPosition == 0) return@LaunchedEffect
        delay(4_000)
        layout.noPosition = 0
    }
    // From 600 dp on the guidance stands as a column beside the map, which keeps the full height, as the planning does.
    val wide = wideWindow()
    val guidance =
        GuidanceScreen(navigation, guide, now, wide, layout, GuidanceActions(stop, replan, adopt, dismissReplan, searchAgain, session))
    StatusBarSymbols(guide.head, wide)
    if (wide) WideGuidance(guidance, state, style) else UprightGuidance(guidance, state, style)
}

/** What the guidance's controls do. */
internal class GuidanceActions(
    val stop: () -> Unit,
    val replan: () -> Unit,
    val adopt: (TransitConnection) -> Unit,
    val dismissReplan: () -> Unit,
    val searchAgain: () -> Unit,
    val session: NavigationSession
)

/** What the parts of the guidance screen share: the guidance, what it shows now, and how the screen is laid out. */
internal class GuidanceScreen(
    val navigation: Navigation,
    val guide: GuidanceView,
    /** The guidance's own clock. */
    val now: Instant,
    val wide: Boolean,
    val layout: GuidanceLayout,
    val actions: GuidanceActions
) {
    /** Across, the column keeps clear of a camera cut-out or the navigation buttons at its side. */
    @Composable
    fun startInset(): Dp = if (wide) {
        WindowInsets.safeDrawing.only(WindowInsetsSides.Start).asPaddingValues().calculateStartPadding(LocalLayoutDirection.current)
    } else {
        0.dp
    }
}

/** The map of the guidance, following the rider until the user moves it. */
@Composable
private fun GuidanceMap(state: PlannerState, style: String, layout: GuidanceLayout, cover: MapCover?) {
    RouteMap(
        style,
        state,
        {},
        Modifier.fillMaxSize().testTag("map"),
        saveKey = "navigation",
        follow = layout.following,
        onGesture = { layout.following = false },
        cover = cover
    )
}

/** Across: the column beside the map, with the head, the message, the rows and the foot. */
@Composable
private fun WideGuidance(guidance: GuidanceScreen, state: PlannerState, style: String) {
    val colors = OpenMaps.colors
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val columnWidth = COLUMN_WIDTH + guidance.startInset()
    val mapBars = WindowInsets.safeDrawing.only(WindowInsetsSides.End + WindowInsetsSides.Bottom).asPaddingValues()
    // The map runs under the status bar and the navigation bar; the rider sits in the lower third of what is left between them.
    val cover = MapCover(
        WindowInsets.statusBars.getTop(density).toFloat(),
        WindowInsets.navigationBars.getBottom(density).toFloat(),
        right = with(density) { mapBars.calculateEndPadding(layoutDirection).toPx() }
    )
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().padding(start = columnWidth)) {
            GuidanceMap(state, style, guidance.layout, cover)
            // In the corner of the map away from the column, as in the planning.
            if (!guidance.layout.following) {
                CenterOnRider(
                    guidance,
                    Modifier.align(Alignment.BottomEnd)
                        .padding(
                            end = mapBars.calculateEndPadding(layoutDirection) + 16.dp,
                            bottom = mapBars.calculateBottomPadding() + 16.dp
                        )
                )
            }
        }
        Row(Modifier.width(columnWidth).fillMaxHeight().background(colors.surface).testTag("guidanceColumn")) {
            // The head begins below the status bar, which keeps one colour over column and map.
            BoxWithConstraints(Modifier.weight(1f).fillMaxHeight().statusBarsPadding()) { GuidanceColumn(guidance, constraints.maxHeight) }
            VerticalDivider(color = colors.line)
        }
    }
}

/** The column across, [total] pixels high: a message stands fixed below the head, the rows scroll between head and foot. */
@Composable
private fun GuidanceColumn(guidance: GuidanceScreen, total: Int) {
    val layout = guidance.layout
    val density = LocalDensity.current
    val space = ColumnSpace(total, least = with(density) { GUIDANCE_ROWS_LEAST.toPx() }, hairline = with(density) { 1.dp.roundToPx() })
    val fit = space.fit(layout, ride = guidance.navigation.transit?.stage is TransitStage.Ride, hasMessage = guidance.guide.message != null)
    val key = total to density.fontScale
    // Read here, so that each step of settling composes the column again and the next step follows in the same frame.
    val larger = layout.largerHead
    val compact = layout.compactMessage
    SideEffect { layout.settle(key, fit) }
    val inset = guidance.startInset()
    // Where the rows would get less than about a row, e.g. at twice the font size, the head scrolls with them; the foot with
    // arrival and "Beenden" always stays. With a message the head stays and the rows give way instead.
    if (fit.tight) {
        Column(Modifier.fillMaxSize()) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).testTag("guidanceRows")) {
                StepHead(guidance, larger)
                ColumnRows(guidance, fit, Modifier.padding(start = inset))
            }
            FootBar(guidance, fit.band)
        }
        return
    }
    GuidanceStack(
        head = { StepHead(guidance, larger) },
        // Only where even the message alone is higher than its room does it scroll, within itself.
        message = {
            if (fit.messageShown) {
                Column(Modifier.verticalScroll(rememberScrollState()).padding(start = inset).testTag("guidanceMessage")) {
                    Column(Modifier.onSizeChanged { layout.message = it.height }) { GuidanceMessageBlock(guidance, compact) }
                }
            }
        },
        // Between head and foot the rows scroll, e.g. with the stops in the vehicle; head and foot stay. The course opens in the
        // same place.
        rows = {
            if (layout.timelineOpen && guidance.navigation.connection != null) {
                ColumnRows(guidance, fit, Modifier.fillMaxSize().padding(start = inset))
            } else {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = inset).testTag("guidanceRows")) {
                    if (!fit.rowsGiveWay) ColumnRows(guidance, fit, Modifier)
                }
            }
        },
        foot = { FootBar(guidance, fit.band) }
    )
}

/** The rows of the column, or the course in their place while it is open. */
@Composable
private fun ColumnRows(guidance: GuidanceScreen, fit: ColumnFit, modifier: Modifier) {
    val layout = guidance.layout
    val navigation = guidance.navigation
    val connection = navigation.connection
    if (layout.timelineOpen && connection != null) {
        Column(modifier) {
            // In the stack the course takes what the rows leave; scrolling with the head it takes its own height.
            TimelineSheet(
                connection,
                navigation.transit,
                navigation.arrived,
                if (fit.tight) Modifier else Modifier.weight(1f, fill = false)
            ) { layout.timelineOpen = false }
        }
    } else {
        Column(modifier.onSizeChanged { layout.rows = it.height }) { GuidanceRows(guidance, fit.room, withMessage = false) }
    }
}

/** Upright: head and rows over the map, the foot at the bottom edge, and the course between them while it is open. */
@Composable
private fun UprightGuidance(guidance: GuidanceScreen, state: PlannerState, style: String) {
    val layout = guidance.layout
    val connection = guidance.navigation.connection
    Box(Modifier.fillMaxSize()) {
        GuidanceMap(
            state,
            style,
            layout,
            MapCover(layout.head.toFloat(), layout.foot.toFloat()).takeIf { layout.head > 0 && layout.foot > 0 }
        )
        Column(Modifier.fillMaxWidth().onSizeChanged { layout.overlay = it.height }) {
            StepHead(guidance, larger = false)
            GuidanceRows(guidance, Int.MAX_VALUE, withMessage = true)
        }
        // With the course open, the bottom stops below the current step, also with large fonts or in landscape.
        val belowOverlay = if (layout.timelineOpen) {
            Modifier.padding(
                top = with(LocalDensity.current) { layout.overlay.toDp() }
            )
        } else {
            Modifier
        }
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().then(belowOverlay)) {
            if (!layout.following) CenterOnRider(guidance, Modifier.align(Alignment.End).padding(end = 16.dp, bottom = 16.dp))
            // Only once the space below the current step is known, so the marker is scrolled into the final view (also after rotating).
            if (layout.timelineOpen && connection != null && layout.overlay > 0) {
                TimelineSheet(connection, guidance.navigation.transit, guidance.navigation.arrived, Modifier.weight(1f, fill = false)) {
                    layout.timelineOpen = false
                }
            }
            FootBar(guidance, band = true)
        }
    }
}

/** "Zur Position": same place, shape, symbol and name as the button in the planner; it turns following the rider back on. */
@Composable
private fun CenterOnRider(guidance: GuidanceScreen, modifier: Modifier) {
    val colors = OpenMaps.colors
    val located = guidance.navigation.shownPosition != null
    Surface(
        onClick = { if (located) guidance.layout.following = true else guidance.layout.noPosition++ },
        modifier = modifier.size(52.dp).testTag("centerOnPosition"),
        shape = RoundedCornerShape(26.dp),
        color = colors.surface,
        border = BorderStroke(1.dp, colors.control)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(Glyphs.Locate, contentDescription = "Karte auf meinen Standort", tint = if (located) colors.accent else colors.text)
        }
    }
}

/**
 * The column of the guidance across: [head] at the top, [message] fixed below it, [foot] at the bottom at its whole height,
 * and [rows] in what is left between them. Head and foot are measured before the message, so the message never pushes the foot
 * off the screen; only what does not fit of the message itself is cut, and its content scrolls.
 */
@Composable
private fun GuidanceStack(
    head: @Composable () -> Unit,
    message: @Composable () -> Unit,
    rows: @Composable () -> Unit,
    foot: @Composable () -> Unit
) {
    androidx.compose.ui.layout.Layout(
        listOf(head, message, rows, foot),
        Modifier.fillMaxSize()
    ) { parts, constraints ->
        val heads = parts[0]
        val messages = parts[1]
        val rest = parts[2]
        val feet = parts[3]
        val width = constraints.maxWidth
        val total = constraints.maxHeight
        fun upTo(height: Int) = Constraints(minWidth = width, maxWidth = width, minHeight = 0, maxHeight = height.coerceAtLeast(0))
        val top = heads.map { it.measure(upTo(total)) }
        var used = top.sumOf { it.height }
        val bottom = feet.map { it.measure(upTo(total - used)) }
        used += bottom.sumOf { it.height }
        val fixed = messages.map { it.measure(upTo(total - used)) }
        used += fixed.sumOf { it.height }
        val left = (total - used).coerceAtLeast(0)
        val between = rest.map {
            it.measure(Constraints(minWidth = width, maxWidth = width, minHeight = left, maxHeight = left))
        }
        layout(width, total) {
            var y = 0
            (top + fixed + between).forEach {
                it.place(0, y)
                y += it.height
            }
            var footY = total - bottom.sumOf { it.height }
            bottom.forEach {
                it.place(0, footY)
                footY += it.height
            }
        }
    }
}

/**
 * The course of the accompanied connection above the bar at the bottom: live times, what lies behind dimmed, and where
 * the rider is. At most a bit over half the screen high and, through [modifier], never over the current step, so the map and
 * the step stay in view; dragging its handle down or the close button shuts it.
 */
@Composable
private fun TimelineSheet(
    connection: TransitConnection,
    transit: TransitProgress?,
    arrived: Boolean,
    modifier: Modifier,
    close: () -> Unit
) {
    val colors = OpenMaps.colors
    val density = LocalDensity.current
    val height = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp.dp * 0.55f
    var dragged by remember { mutableStateOf(0f) }
    Surface(
        modifier.fillMaxWidth(),
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        color = colors.surface,
        border = BorderStroke(1.dp, colors.edge)
    ) {
        Column(Modifier.testTag("timelineSheet")) {
            Box(
                Modifier.fillMaxWidth().height(20.dp).draggable(
                    rememberDraggableState { dragged += it },
                    Orientation.Vertical,
                    onDragStopped = {
                        if (dragged > with(density) { 48.dp.toPx() }) close()
                        dragged = 0f
                    }
                ),
                contentAlignment = Alignment.Center
            ) {
                Box(Modifier.size(width = 36.dp, height = 4.dp).background(colors.line, RoundedCornerShape(2.dp)))
            }
            Row(Modifier.padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Verlauf",
                    style = OpenMaps.type.time,
                    fontWeight = FontWeight.Bold,
                    color = colors.text,
                    modifier = Modifier.weight(
                        1f
                    ).semantics {
                        heading()
                    }
                )
                IconButton(onClick = close, modifier = Modifier.testTag("closeTimeline")) {
                    Icon(Glyphs.Close, contentDescription = "Verlauf schließen", tint = colors.text)
                }
            }
            Column(
                Modifier.weight(
                    1f,
                    fill = false
                ).heightIn(
                    max = height
                ).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(top = 4.dp).testTag("timeline")
            ) {
                ConnectionTimeline(connection, transit?.times?.takeIf { it.size == connection.legs.size }, transit?.here(), arrived)
            }
            HorizontalDivider(color = colors.line)
        }
    }
}
