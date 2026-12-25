package de.quervia.app.guidance

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.quervia.app.map.LocalMapObstacles
import de.quervia.app.map.LocalMapReady
import de.quervia.app.map.LocalMapStates
import de.quervia.app.map.LocalShownNames
import de.quervia.app.map.MapCover
import de.quervia.app.map.MapPlace
import de.quervia.app.map.NeedleInCorner
import de.quervia.app.map.RouteMap
import de.quervia.app.map.RouteMapState
import de.quervia.app.map.ShownNames
import de.quervia.app.map.mapObstacle
import de.quervia.app.notificationsAllowed
import de.quervia.app.planner.mapState
import de.quervia.app.transit.TransitConnection
import de.quervia.app.ui.COLUMN_WIDTH
import de.quervia.app.ui.CutRow
import de.quervia.app.ui.CutRows
import de.quervia.app.ui.Glyphs
import de.quervia.app.ui.LocalCutRows
import de.quervia.app.ui.MORE_ABOVE
import de.quervia.app.ui.Quervia
import de.quervia.app.ui.StatusBarGround
import de.quervia.app.ui.moreBelow
import de.quervia.app.ui.moreBelowFrom
import de.quervia.app.ui.wideWindow
import java.time.Instant
import java.time.ZonedDateTime
import kotlinx.coroutines.delay
import org.maplibre.android.maps.MapLibreMap

/**
 * Across, the least height left to the rows between head and foot of the guidance, about one row, before the head scrolls with
 * them: with less, e.g. at twice the font size, nothing of the rows would show. Above it the head stays and the rows scroll.
 */
private val GUIDANCE_ROWS_LEAST = 48.dp

/** Guidance along the shown route or connection; the screen stays on until the destination is reached, unless a car shows the drive. */
@Composable
internal fun NavigationScreen(
    navigation: Navigation,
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
    val view = LocalView.current
    val inCar by session.inCar.collectAsStateWithLifecycle()
    val keepOn = !navigation.arrived && !(inCar && navigation.pace == Pace.CAR)
    DisposableEffect(view, keepOn) {
        view.keepScreenOn = keepOn
        onDispose { view.keepScreenOn = false }
    }
    // The guidance's own clock, so that minutes to a departure agree with the stage shown; one for screen, notification and car.
    val now = navigation.transit?.at ?: clock().toInstant()
    val guide = guidanceView(navigation, muted, notificationsOff, now)
    val layout = rememberSaveable(saver = GuidanceLayout.saver) { GuidanceLayout() }
    val mapState = rememberSaveable(saver = RouteMapState.saver) { RouteMapState() }
    BackHandler(enabled = layout.timelineOpen) { layout.timelineOpen = false }
    LaunchedEffect(layout.noPosition) {
        if (layout.noPosition == 0) return@LaunchedEffect
        delay(4_000)
        layout.noPosition = 0
    }
    // From 600 dp on the guidance stands as a column beside the map, which keeps the full height, as the planning does.
    val wide = wideWindow()
    // In a bike mount or on a moving train a stray tap must not end the guidance; at the destination "Fertig" ends it at once.
    var askingStop by rememberSaveable { mutableStateOf(false) }
    val arrived = guide.foot.finish == DONE
    val askStop = { if (arrived) stop() else askingStop = true }
    val guidance =
        GuidanceScreen(navigation, guide, now, wide, layout, GuidanceActions(askStop, replan, adopt, dismissReplan, searchAgain, session))
    StatusBarSymbols(guide.head, wide)
    CompositionLocalProvider(LocalMapStates provides mapOf("navigation" to mapState)) {
        if (wide) WideGuidance(guidance, style) else UprightGuidance(guidance, style)
    }
    if (askingStop && !arrived) StopDialog(stop, keep = { askingStop = false })
}

@Composable
private fun StopDialog(stop: () -> Unit, keep: () -> Unit) {
    AlertDialog(
        onDismissRequest = keep,
        title = { Text("Begleitung beenden?") },
        text = { Text("Die Ansagen hören auf, und du kommst zurück zur Planung.") },
        confirmButton = { TextButton(onClick = stop, modifier = Modifier.testTag("confirmStop")) { Text(FINISH) } },
        dismissButton = { TextButton(onClick = keep, modifier = Modifier.testTag("keepGuiding")) { Text("Weiter begleiten") } },
        modifier = Modifier.testTag("stopDialog")
    )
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
private fun GuidanceMap(guidance: GuidanceScreen, style: String, cover: MapCover?, chipTop: Float) {
    val layout = guidance.layout
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    // The chip at the map's edge keeps clear of the stop names the map sets.
    val names = remember { ShownNames() }
    CompositionLocalProvider(LocalMapReady provides { map = it }, LocalShownNames provides names) {
        MapPlace(Modifier.fillMaxSize().testTag("map")) { modifier ->
            RouteMap(
                style,
                guidance.navigation.mapState(),
                {},
                modifier,
                saveKey = "navigation",
                follow = layout.following,
                onGesture = { layout.following = false },
                cover = cover
            )
        }
    }
    // Where an offered ride leaves out of view, a chip at the edge of the map points there.
    val offer = (guidance.guide.message as? GuidanceMessage.Offer)?.offer
    CompositionLocalProvider(LocalShownNames provides names) {
        EdgeChip(map, offer?.chip, chipTop, cover?.bottom ?: layout.foot.toFloat(), cover?.right ?: 0f)
    }
    // Below the head; a tap ends the following as a finger on the map does.
    NeedleInCorner(map, chipTop, cover?.right) { layout.following = false }
}

/** Across: the column beside the map, with the head, the message, the rows and the foot. */
@Composable
private fun WideGuidance(guidance: GuidanceScreen, style: String) {
    val colors = Quervia.colors
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val columnWidth = COLUMN_WIDTH + guidance.startInset()
    val mapBars = WindowInsets.safeDrawing.only(WindowInsetsSides.End + WindowInsetsSides.Bottom).asPaddingValues()
    // The map runs under the status bar and the navigation bar; the rider sits in the lower third of what is left between them.
    // The status bar's ground fades out below it: no stop name stands in that fade.
    val fade = with(density) { MORE_ABOVE.toPx() }
    val cover = MapCover(
        WindowInsets.statusBars.getTop(density).toFloat() + fade,
        WindowInsets.navigationBars.getBottom(density).toFloat(),
        right = with(density) { mapBars.calculateEndPadding(layoutDirection).toPx() },
        fade = fade
    )
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().padding(start = columnWidth)) {
            GuidanceMap(guidance, style, cover, cover.top)
            StatusBarGround()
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

/**
 * The column across, [total] pixels high: the head at the top, the rows below it, the message below them and the foot at the
 * bottom, in the order they stand upright. The message never scrolls away; the rows scroll between head and message.
 */
@Composable
internal fun GuidanceColumn(guidance: GuidanceScreen, total: Int) {
    val layout = guidance.layout
    val density = LocalDensity.current
    val space = with(density) { ColumnSpace(total, least = GUIDANCE_ROWS_LEAST.toPx()) }
    val message = guidance.guide.message
    val fit = space.fit(
        layout,
        ride = guidance.navigation.transit?.stage is TransitStage.Ride,
        hasMessage = message != null,
        offer = message is GuidanceMessage.Offer
    )
    val key = total to density.fontScale
    // Read here, so that each step of settling composes the column again and the next step follows in the same frame.
    val larger = layout.largerHead
    val compact = layout.compactMessage
    val compactHead = layout.compactHead
    val giveWay = layout.giveWay
    val order = GiveWayOrder.of(density.fontScale > LARGE_FONT, guidance.guide.head, message)
    val owner = message?.let { order.owner(it, guidance.navigation.transit?.stage) }
    SideEffect { layout.settle(key, fit, owner, order) }
    val inset = guidance.startInset()
    // "Schritte" takes the whole column, the foot included, so it shows more rows than the column it covers.
    if (layout.timelineOpen) {
        StepsSheet(guidance, Modifier.fillMaxSize().padding(start = inset))
        return
    }
    // Where not even the first row fits, e.g. at twice the font size, the head scrolls within itself and keeps at least its first
    // line of words. Without a message the rows below it take what they need above that; where the message stands cut
    // short however settled, the message is measured before the head. The head never vanishes, and the message, arrival and
    // "Beenden" stay.
    val headLeast = minOf(layout.head, maxOf(with(density) { GUIDANCE_ROWS_LEAST.roundToPx() }, layout.headLead))
    GuidanceStack(
        head = {
            if (fit.tight) {
                val scroll = rememberScrollState()
                // The head's first line of words keeps its full strength: the fade, where any, lies below it.
                Column(Modifier.moreBelowFrom(scroll, Quervia.colors.surface) { layout.headLead.toFloat() }.verticalScroll(scroll)) {
                    StepHead(guidance, larger, compactHead)
                }
            } else {
                StepHead(guidance, larger, compactHead)
            }
        },
        headLeast = if (fit.tight) headLeast else null,
        // Without a message the first row may take the head down to its large line, never further.
        headLeastForRows = if (fit.tight && !fit.messageShown) minOf(headLeast, layout.headLarge.takeIf { it > 0 } ?: headLeast) else null,
        // Between head and message the rows scroll, e.g. with the stops in the vehicle.
        rows = {
            val scroll = rememberScrollState()
            Column(Modifier.fillMaxWidth().moreBelow(scroll, Quervia.colors.surface).verticalScroll(scroll).testTag("guidanceRows")) {
                if (!fit.rowsGiveWay) {
                    Column(Modifier.padding(start = inset).onSizeChanged { layout.rows = it.height }) {
                        GuidanceRows(guidance, fit.room, withMessage = false)
                    }
                }
            }
        },
        message = { if (fit.messageShown) ColumnMessage(guidance, fit, compact, giveWay, inset) },
        foot = { FootBar(guidance) }
    )
}

/**
 * Across, the message below the rows: it takes its whole height before the rows get any; only where even it alone is higher than
 * the column does it scroll, within itself, once it has tightened ([compact]) and given up what it can ([giveWay]).
 */
@Composable
private fun ColumnMessage(guidance: GuidanceScreen, fit: ColumnFit, compact: Boolean, giveWay: OfferGiveWay, inset: Dp) {
    val scroll = rememberScrollState()
    // Where it scrolls, a line its end would cut is not drawn until scrolled to, rather than faded through its letters.
    val cut = remember { CutRows(whole = true) }
    Column(
        with(cut) { Modifier.moreBelowWholeLines(scroll, Quervia.colors.surface) }.verticalScroll(scroll).padding(start = inset)
            .testTag("guidanceMessage")
    ) {
        CompositionLocalProvider(LocalCutRows provides cut) {
            // The step this message is composed with, not the one the column may have moved on to before it is laid out.
            val step = guidance.layout.offerDropped
            Column(Modifier.onSizeChanged { guidance.layout.measuredMessage(it.height, step, compact) }) {
                // The notice belongs to the first row, so it stands above the message as it does there; short of room, and from font
                // scale 1.3 on, it keeps its first sentence. Squeezed for the departure, the notice and a delay tighten as well.
                val held = guidance.navigation.heldTransfer()?.takeIf { fit.rowsGiveWay }
                if (held == null) {
                    SideEffect { guidance.layout.notice = 0 }
                } else {
                    CutRow {
                        Box(Modifier.onSizeChanged { guidance.layout.notice = it.height }) {
                            HoldRow(
                                held,
                                short = giveWay.walkMayGo || LocalDensity.current.fontScale >= LARGE_FONT || guidance.layout.squeezed,
                                compact = guidance.layout.squeezed
                            )
                        }
                    }
                }
                GuidanceMessageBlock(guidance, compact || held != null && guidance.layout.squeezed, giveWay)
            }
        }
    }
}

/** Upright: head and rows over the map, the foot at the bottom edge, and the course between them while it is open. */
@Composable
private fun UprightGuidance(guidance: GuidanceScreen, style: String) {
    val layout = guidance.layout
    val connection = guidance.navigation.connection
    Box(Modifier.fillMaxSize()) {
        GuidanceMap(
            guidance,
            style,
            // The rows below the head lie over the map as well: the free map begins under them.
            MapCover(layout.overlay.toFloat(), layout.foot.toFloat()).takeIf { layout.head > 0 && layout.foot > 0 },
            chipTop = layout.overlay.toFloat()
        )
        Column(Modifier.fillMaxWidth().onSizeChanged { layout.overlay = it.height }.testTag("guidanceOverlay")) {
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
            if (layout.timelineOpen && layout.overlay > 0) StepsSheet(guidance, Modifier.weight(1f, fill = false))
            FootBar(guidance)
        }
    }
}

/** "Zur Position": same place, shape, symbol and name as the button in the planner; it turns following the rider back on. */
@Composable
private fun CenterOnRider(guidance: GuidanceScreen, modifier: Modifier) {
    val colors = Quervia.colors
    val located = guidance.navigation.shownPosition != null
    Surface(
        onClick = { if (located) guidance.layout.following = true else guidance.layout.noPosition++ },
        modifier = modifier.size(52.dp).mapObstacle(LocalMapObstacles.current).testTag("centerOnPosition"),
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
 * The column of the guidance across: [head] at the top, [foot] at the bottom at its whole height, [message] at its whole height
 * above the foot's room, and [rows] in what is left between head and message, the message standing right below them. The foot
 * is measured first, then head and message, so nothing above ever pushes the foot off the screen or squeezes it. With
 * [headLeast] the message is measured before the head, leaving the head at least that much. With [headLeastForRows] the rows
 * are measured before the head as well: they take what they need above that much, and the head keeps [headLeast] where they
 * leave it, else just that much.
 */
@Composable
private fun GuidanceStack(
    head: @Composable () -> Unit,
    headLeast: Int?,
    headLeastForRows: Int?,
    rows: @Composable () -> Unit,
    message: @Composable () -> Unit,
    foot: @Composable () -> Unit
) {
    Layout(
        listOf(head, rows, message, foot),
        Modifier.fillMaxSize()
    ) { parts, constraints ->
        val width = constraints.maxWidth
        val total = constraints.maxHeight
        fun upTo(height: Int) = Constraints(minWidth = width, maxWidth = width, minHeight = 0, maxHeight = height.coerceAtLeast(0))
        val bottom = parts[3].map { it.measure(upTo(total)) }
        var used = bottom.sumOf { it.height }
        var top: List<Placeable> = emptyList()
        var between: List<Placeable> = emptyList()
        val fixed: List<Placeable>
        fun measureTop() {
            top = parts[0].map { it.measure(upTo(total - used)) }
            used += top.sumOf { it.height }
        }
        fun measureBetween(least: Int = 0) {
            between = parts[1].map { it.measure(upTo(total - used - least)) }
            used += between.sumOf { it.height }
        }
        if (headLeast == null) {
            measureTop()
            fixed = parts[2].map { it.measure(upTo(total - used)) }
            used += fixed.sumOf { it.height }
            measureBetween()
        } else {
            fixed = parts[2].map { it.measure(upTo(total - used - headLeast)) }
            used += fixed.sumOf { it.height }
            if (headLeastForRows != null) {
                measureBetween(least = headLeastForRows)
                val left = total - used
                top = parts[0].map { it.measure(upTo(if (left >= headLeast) left else headLeastForRows)) }
                used += top.sumOf { it.height }
            } else {
                measureTop()
                measureBetween()
            }
        }
        layout(width, total) {
            var y = 0
            (top + between + fixed).forEach {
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
