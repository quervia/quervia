package de.quervia.app.guidance

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.quervia.app.map.MapCover
import de.quervia.app.map.RouteMap
import de.quervia.app.notificationsAllowed
import de.quervia.app.planner.PlannerState
import de.quervia.app.transit.ConnectionTimeline
import de.quervia.app.transit.LineBand
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.asColor
import de.quervia.app.transit.bandPieceOfLegs
import de.quervia.app.transit.bandSpot
import de.quervia.app.transit.here
import de.quervia.app.transit.lineColors
import de.quervia.app.ui.COLUMN_WIDTH
import de.quervia.app.ui.FittingText
import de.quervia.app.ui.Glyphs
import de.quervia.app.ui.OpenMaps
import de.quervia.app.ui.inControl
import de.quervia.app.ui.wideWindow
import java.time.ZonedDateTime
import kotlinx.coroutines.delay

/**
 * Across, the least height left to the rows between head and foot of the guidance, about one row, before the head scrolls with
 * them: with less, e.g. at twice the font size, nothing of the rows would show. Above it the head stays and the rows scroll.
 */
private val GUIDANCE_ROWS_LEAST = 48.dp

/** Guidance along the shown route or connection; the screen stays on while it runs. */
@OptIn(ExperimentalLayoutApi::class)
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
    val colors = OpenMaps.colors
    val navigation = state.navigation ?: return
    val progress = navigation.progress
    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
    val transit = navigation.transit
    // The guidance's own clock, so that minutes to a departure agree with the stage shown; one for screen, notification and car.
    val now = transit?.at ?: clock().toInstant()
    val guide = guidanceView(navigation, muted, notificationsOff, now)
    // In a vehicle the head takes the colour of its line, else it is the ink banner.
    val head = guide.head
    val headRide = (head as? GuidanceTop.Stage)?.ride
    val headLine = headRide?.lineColors()
    val headColor = headLine?.background?.asColor() ?: colors.banner
    val onHead = headLine?.content?.asColor() ?: Color.White
    // The step at the top lies under the status bar, so its symbols take the colour of the head's text.
    val bars =
        remember(
            view
        ) { (view.context as? android.app.Activity)?.window?.let { androidx.core.view.WindowCompat.getInsetsController(it, view) } }
    val barsBefore = remember(bars) { bars?.isAppearanceLightStatusBars }
    DisposableEffect(bars) {
        onDispose { if (bars != null && barsBefore != null) bars.isAppearanceLightStatusBars = barsBefore }
    }
    val darkSymbols = onHead.luminance() < .5f
    // Across, the status bar runs over the column's surface and the map: its symbols follow the design there, as in the planning.
    val wideStatus = wideWindow()
    SideEffect { bars?.isAppearanceLightStatusBars = if (wideStatus) !colors.dark else darkSymbols }
    val navigationBar = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    // Off once the user moves the map; only "Zur Position" turns it back on, never a timer.
    var following by rememberSaveable { mutableStateOf(true) }
    var noPosition by remember { mutableStateOf(0) }
    // The course of the connection with "Du bist hier"; the map stays visible above it.
    var timelineOpen by rememberSaveable { mutableStateOf(false) }
    BackHandler(enabled = timelineOpen) { timelineOpen = false }
    var overlayHeight by remember { mutableStateOf(0) }
    // The step at the top and the bar at the bottom: the camera keeps the rider in the map between them.
    var headHeight by remember { mutableStateOf(0) }
    var footHeight by remember { mutableStateOf(0) }
    // Across, the head is a size larger, unless in this column (its height and the font size) that leaves the rows too little room;
    // then it keeps the upright size. Only ever from larger to upright for one column, so the sizes never take turns.
    var columnKey by remember { mutableStateOf<Any?>(null) }
    var uprightHeadFor by remember { mutableStateOf<Any?>(null) }
    // Across, where the message would be cut short in this column, its spacing tightens; once per column, so it never takes turns.
    var compactMessageFor by remember { mutableStateOf<Any?>(null) }
    val compactMessage = columnKey != null && compactMessageFor == columnKey
    val largerHead = columnKey == null || uprightHeadFor != columnKey
    LaunchedEffect(noPosition) {
        if (noPosition == 0) return@LaunchedEffect
        delay(4_000)
        noPosition = 0
    }
    // From 600 dp on the guidance stands as a column beside the map, which keeps the full height, as the planning does.
    val wide = wideWindow()
    val density = androidx.compose.ui.platform.LocalDensity.current
    val layoutDirection = androidx.compose.ui.platform.LocalLayoutDirection.current
    val startSide = WindowInsets.safeDrawing.only(WindowInsetsSides.Start)
    val startInset = startSide.asPaddingValues().calculateStartPadding(layoutDirection)
    // The step fixed at the top edge and under the status bar: ink by day, a muted grey at night so it does not glare; in
    // a vehicle the line's colour, with a fine edge below a very light one. Across it heads the column, one size larger.
    val headBlock: @Composable () -> Unit = {
        Column(Modifier.fillMaxWidth().onSizeChanged { headHeight = it.height }.testTag("maneuver")) {
            Surface(shape = RectangleShape, color = headColor, contentColor = onHead, modifier = Modifier.fillMaxWidth()) {
                Column(
                    Modifier.then(
                        if (wide) Modifier else Modifier.statusBarsPadding()
                    ).padding(start = 16.dp + if (wide) startInset else 0.dp, end = 16.dp, top = 12.dp, bottom = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    val normal = OpenMaps.type.display.copy(fontWeight = FontWeight.Bold)
                    val larger = OpenMaps.type.displayWide.copy(fontWeight = FontWeight.Bold)
                    val large = if (wide && largerHead) listOf(larger, normal) else listOf(normal)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        // In a vehicle the colour and the line's number say enough; on foot and by bicycle the symbol tells how.
                        val glyph = when (head) {
                            GuidanceTop.Waiting -> Glyphs.Locate
                            is GuidanceTop.Arrived -> Glyphs.turn(head.turn)
                            is GuidanceTop.Step -> Glyphs.turn(head.turn)
                            is GuidanceTop.Stage -> when (head.symbol) {
                                null -> null
                                StageSymbol.ARRIVE -> Glyphs.Arrive
                                StageSymbol.BICYCLE -> Glyphs.Bicycle
                                // On foot to the stop: a person walking, not the symbol of "Zur Position".
                                StageSymbol.WALK -> Glyphs.Walk
                            }
                        }
                        glyph?.let { Icon(it, contentDescription = null, modifier = Modifier.size(40.dp)) }
                        when (head) {
                            is GuidanceTop.Stage -> FittingText(
                                head.large,
                                large,
                                Modifier.testTag("maneuverDistance")
                                    .then(head.spoken?.let { spoken -> Modifier.semantics { contentDescription = spoken } } ?: Modifier)
                            )
                            GuidanceTop.Waiting -> Text(
                                "Warte auf Standort …",
                                style = MaterialTheme.typography.headlineSmall,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.testTag("maneuverText")
                            )
                            is GuidanceTop.Arrived -> Text(
                                "Ziel erreicht",
                                style = MaterialTheme.typography.headlineMedium,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.testTag("maneuverText")
                            )
                            is GuidanceTop.Step -> FittingText(head.distance, large, Modifier.testTag("maneuverDistance"))
                        }
                    }
                    when (head) {
                        // The pill reads out as the vehicle and its line, the text after it on its own.
                        is GuidanceTop.Stage -> if (head.line.isNotEmpty()) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                headRide?.let { HeadPill(it) }
                                Text(
                                    head.line,
                                    style = OpenMaps.type.time,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.testTag("maneuverText")
                                )
                            }
                        }
                        GuidanceTop.Waiting -> Unit
                        is GuidanceTop.Arrived -> head.destination?.let {
                            Text(
                                it,
                                style = OpenMaps.type.time,
                                fontWeight = FontWeight.Medium
                            )
                        }
                        is GuidanceTop.Step -> Text(
                            head.instruction,
                            style = OpenMaps.type.time,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.testTag("maneuverText")
                        )
                    }
                }
            }
            if (headLine?.edged(colors.dark) == true) HorizontalDivider(color = colors.edge)
        }
    }
    // Below it, rows on the surface instead of cards over the map: what comes then, and what the rider should know. Across, the
    // stops in the vehicle stand one below the other, in the room the other rows leave between head and foot.
    var rowsHeight by remember { mutableIntStateOf(0) }
    var stopsHeight by remember { mutableIntStateOf(0) }
    // The height of the first row, the departure or what comes then: across it gives way whole or stands whole.
    var firstRowHeight by remember { mutableIntStateOf(0) }
    // What went wrong with the connection, or that it arrives later, and what to do about it. Upright it stands among the rows;
    // across it stands fixed below the head, outside the rows that scroll.
    val hasMessage = guide.message != null
    val message: @Composable () -> Unit = {
        when (val shown = guide.message) {
            is GuidanceMessage.Replan -> ReplanPanel(shown, replan, adopt, dismissReplan, searchAgain, compact = wide && compactMessage)
            is GuidanceMessage.Delay -> DelayRow(shown.seconds, searching = false, replan = replan)
            null -> Unit
        }
    }
    val rows: @Composable (Int, Boolean) -> Unit = { room, withMessage ->
        val then = guide.then
        if (transit != null && navigation.connection != null) {
            if (!navigation.arrived) {
                Column(Modifier.onSizeChanged { firstRowHeight = it.height }) {
                    TransitStageRow(
                        navigation.connection,
                        transit,
                        now,
                        vertical = wide,
                        stopsRoom = room - (rowsHeight - stopsHeight),
                        stopsHeight = { stopsHeight = it }
                    )
                }
            }
        } else if (then != null) {
            GuidanceRow(Modifier.testTag("thenManeuver").semantics(mergeDescendants = true) {}) {
                Text("Dann", style = OpenMaps.type.body, fontWeight = FontWeight.Medium)
                Icon(Glyphs.turn(then.turn), contentDescription = then.instruction, modifier = Modifier.size(20.dp))
                Text(then.after, style = OpenMaps.type.body, fontWeight = FontWeight.Medium)
            }
        }
        if (guide.notificationsOff) {
            GuidanceRow {
                Text(
                    "Benachrichtigungen sind aus: Die Navigation läuft auch bei ausgeschaltetem Bildschirm weiter, " +
                        "zeigt sich dann aber nicht in der Statusleiste.",
                    style = OpenMaps.type.bodySmall,
                    modifier = Modifier.testTag("notificationsOff")
                )
            }
        }
        if (withMessage) message()
        // What keeps the guidance from working as it should is a warning: no position, off the route, no voice.
        guide.warnings.forEach { notice ->
            GuidanceRow {
                Text(
                    notice,
                    style = OpenMaps.type.bodySmall,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.warn,
                    modifier = Modifier.testTag("navigationNotice")
                )
            }
        }
        if (noPosition > 0) {
            GuidanceRow {
                Text(
                    "Gerade kein Standort.",
                    style = OpenMaps.type.bodySmall,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.warn,
                    modifier = Modifier.testTag("noPositionNotice")
                )
            }
        }
    }
    // Same place, shape, symbol and name as the button in the planner.
    val centerButton: @Composable (Modifier) -> Unit = { modifier ->
        Surface(
            onClick = { if (navigation.shownPosition != null) following = true else noPosition++ },
            modifier = modifier.size(52.dp).testTag("centerOnPosition"),
            shape = RoundedCornerShape(26.dp),
            color = colors.surface,
            border = BorderStroke(1.dp, colors.control)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    Glyphs.Locate,
                    contentDescription = "Karte auf meinen Standort",
                    tint = if (navigation.shownPosition != null) colors.accent else colors.text
                )
            }
        }
    }
    val connection = navigation.connection
    // Fixed at the bottom edge, parted from the map by a hairline; with the course open the course's own line parts them.
    // Across, where a message needs the room, the band gives way; arrival and controls always stay.
    var bandHeight by remember { mutableIntStateOf(0) }
    var messageHeight by remember { mutableIntStateOf(0) }
    var controlsHeight by remember { mutableIntStateOf(0) }
    val foot: @Composable (Boolean) -> Unit = { band ->
        Surface(
            Modifier.fillMaxWidth().onSizeChanged {
                footHeight = it.height
            },
            shape = RectangleShape,
            color = colors.surface,
            contentColor = colors.text
        ) {
            Column(Modifier.padding(start = if (wide) startInset else 0.dp)) {
                if (!timelineOpen) HorizontalDivider(color = colors.line)
                // The line band of the whole connection with the rider on it, as in the list.
                // A ride gone for sure is struck through on it and what comes after dimmed, as long as no new connection is taken.
                val gone = transit?.goneRide()
                if (connection != null && transit != null && band) {
                    Box(
                        Modifier.fillMaxWidth().onSizeChanged {
                            bandHeight = it.height
                        }.padding(start = 16.dp, end = 16.dp, top = 12.dp).testTag("guidanceBand")
                    ) {
                        LineBand(
                            connection,
                            Modifier.fillMaxWidth(),
                            connection.bandSpot(transit, now),
                            gone = gone?.let { connection.bandPieceOfLegs().getOrNull(it) },
                            goneText = transit.problem?.text
                        )
                    }
                }
                // The controls wrap below the time of arrival rather than squeezing it into broken lines.
                FlowRow(
                    Modifier.fillMaxWidth().onSizeChanged {
                        controlsHeight = it.height
                    }.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 12.dp + navigationBar),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    itemVerticalAlignment = Alignment.CenterVertically
                ) {
                    // With a ride gone for sure there is no time of arrival to give until a new connection is taken.
                    // In two lines, about as high as time and minutes and narrower, so the controls keep their place beside it.
                    val footView = guide.foot
                    if (footView.arrival == null) {
                        Column(Modifier.testTag("navigationArrival").clearAndSetSemantics { contentDescription = footView.arrivalSpoken }) {
                            listOf("Ankunft", "offen").forEach {
                                Text(
                                    it,
                                    style = OpenMaps.type.time,
                                    fontWeight = FontWeight.SemiBold,
                                    lineHeight = 22.sp,
                                    color = colors.muted
                                )
                            }
                        }
                    } else {
                        Column {
                            Text(
                                footView.arrivalText!!,
                                style = OpenMaps.type.headline,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.testTag("navigationArrival").semantics { contentDescription = footView.arrivalSpoken }
                            )
                            footView.remaining?.let {
                                Text(
                                    it,
                                    style = OpenMaps.type.bodySmall,
                                    color = colors.muted,
                                    modifier = Modifier.testTag("navigationRemaining")
                                )
                            }
                        }
                    }
                    // Four controls fit beside the time of arrival on a usual phone at 48 dp each, 8 dp apart; else they wrap below it.
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (guide.foot.timeline) {
                            OutlinedIconButton(
                                onClick = { timelineOpen = !timelineOpen },
                                border = BorderStroke(1.dp, if (timelineOpen) colors.accent else colors.control),
                                modifier = Modifier.size(
                                    48.dp
                                ).testTag(
                                    "showTimeline"
                                ).semantics { stateDescription = if (timelineOpen) "Verlauf offen" else "Verlauf zu" }
                            ) {
                                Icon(
                                    Glyphs.Timeline,
                                    contentDescription = if (timelineOpen) "Verlauf schließen" else "Verlauf der Verbindung zeigen",
                                    tint = if (timelineOpen) colors.accent else colors.text
                                )
                            }
                        }
                        // While a message stands with its own way to search again, the foot leaves out its own: the action once, and
                        // across arrival and controls keep one row even at 1.3 times the font size.
                        if (guide.foot.replan && !(hasMessage && !(wide && timelineOpen))) {
                            OutlinedIconButton(
                                onClick = replan,
                                enabled = guide.foot.replanEnabled,
                                border = BorderStroke(1.dp, colors.control),
                                modifier = Modifier.size(48.dp).testTag("replanTransit")
                            ) {
                                Icon(Glyphs.Replan, contentDescription = "Verbindung ab hier neu berechnen", tint = colors.text)
                            }
                        }
                        OutlinedIconButton(
                            onClick = session::toggleMute,
                            border = BorderStroke(1.dp, colors.control),
                            modifier = Modifier.size(48.dp).testTag("muteNavigation")
                                .semantics { stateDescription = if (muted) "Ansagen stumm" else "Ansagen an" }
                        ) {
                            Icon(
                                if (muted) Glyphs.SpeakerOff else Glyphs.Speaker,
                                contentDescription = if (muted) "Ansagen einschalten" else "Ansagen stummschalten",
                                tint = colors.text
                            )
                        }
                        // Ending is no danger to warn of: a button with an edge like the others, not red.
                        OutlinedButton(
                            onClick = stop,
                            shape = RoundedCornerShape(24.dp),
                            border = BorderStroke(1.dp, colors.control),
                            contentPadding = PaddingValues(horizontal = if (wide) 10.dp else 18.dp),
                            modifier = Modifier.height(48.dp).testTag("stopNavigation")
                        ) {
                            Text(
                                guide.foot.finish,
                                style = OpenMaps.type.title.inControl(),
                                fontWeight = FontWeight.SemiBold,
                                color = colors.text
                            )
                        }
                    }
                }
            }
        }
    }
    if (wide) {
        val columnWidth = COLUMN_WIDTH + startInset
        val mapBars = WindowInsets.safeDrawing.only(WindowInsetsSides.End + WindowInsetsSides.Bottom).asPaddingValues()
        // The map runs under the status bar and the navigation bar; the rider sits in the lower third of what is left between them.
        val topPx = WindowInsets.statusBars.getTop(density).toFloat()
        val bottomPx = WindowInsets.navigationBars.getBottom(density).toFloat()
        val endPx = with(density) { mapBars.calculateEndPadding(layoutDirection).toPx() }
        Box(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize().padding(start = columnWidth)) {
                RouteMap(
                    style,
                    state,
                    {},
                    Modifier.fillMaxSize().testTag("map"),
                    saveKey = "navigation",
                    follow = following,
                    onGesture = { following = false },
                    cover = MapCover(topPx, bottomPx, right = endPx)
                )
                // In the corner of the map away from the column, as in the planning.
                if (!following) {
                    centerButton(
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
                BoxWithConstraints(Modifier.weight(1f).fillMaxHeight().statusBarsPadding()) {
                    val total = constraints.maxHeight
                    val least = with(density) { GUIDANCE_ROWS_LEAST.toPx() }
                    // A message stands fixed below the head. Head, message with its buttons, arrival and "Beenden" always
                    // stay in view; where the height does not hold everything, the band above the controls gives way where that lets
                    // the first row (the departure) stand whole, else that row gives way and the band stays where it fits. No row is
                    // left half in view.
                    val bareFoot = controlsHeight + with(density) { 1.dp.roundToPx() }
                    val messageShown = hasMessage && !timelineOpen
                    val firstRow = if (transit?.stage is TransitStage.Ride) {
                        (least * 2).toInt()
                    } else {
                        firstRowHeight.takeIf { it > 0 } ?: least.toInt()
                    }
                    val fixedPart = headHeight + messageHeight
                    val band = !messageShown ||
                        fixedPart + bareFoot + bandHeight + firstRow <= total ||
                        (fixedPart + bareFoot + firstRow > total && fixedPart + bareFoot + bandHeight <= total)
                    val rowsGiveWay = messageShown && fixedPart + bareFoot + (if (band) bandHeight else 0) + firstRow > total
                    val shownMessage = if (messageShown) minOf(messageHeight, (total - headHeight - footHeight).coerceAtLeast(0)) else 0
                    val room = total - headHeight - footHeight - shownMessage
                    val measured = Modifier.onSizeChanged { rowsHeight = it.height }
                    // Where that would be less than about a row, e.g. at twice the font size, the head scrolls with the rows; the foot with
                    // arrival and "Beenden" always stays. With a message the head stays and the rows give way instead.
                    val tight = !hasMessage && room < least
                    // With less than about two rows the head first gives up its larger size.
                    val short = room < least * 2
                    val key = constraints.maxHeight to density.fontScale
                    SideEffect {
                        if (columnKey != key) {
                            columnKey = key
                        } else if (short && largerHead && headHeight > 0 && footHeight > 0) {
                            uprightHeadFor = key
                        } else if (
                            messageShown &&
                            !compactMessage &&
                            headHeight > 0 &&
                            footHeight > 0 &&
                            headHeight + footHeight + messageHeight > total
                        ) {
                            compactMessageFor = key
                        }
                    }
                    if (tight) {
                        Column(Modifier.fillMaxSize()) {
                            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).testTag("guidanceRows")) {
                                headBlock()
                                if (timelineOpen && connection != null) {
                                    Column(Modifier.padding(start = startInset)) {
                                        TimelineSheet(connection, navigation.transit, navigation.arrived, Modifier) { timelineOpen = false }
                                    }
                                } else {
                                    Column(measured.padding(start = startInset)) { rows(room, false) }
                                }
                            }
                            foot(band)
                        }
                    } else {
                        GuidanceStack(
                            head = headBlock,
                            // Only where even the message alone is higher than its room does it scroll, within itself.
                            message = {
                                if (messageShown) {
                                    Column(
                                        Modifier.verticalScroll(
                                            rememberScrollState()
                                        ).padding(start = startInset).testTag("guidanceMessage")
                                    ) {
                                        Column(Modifier.onSizeChanged { messageHeight = it.height }) { message() }
                                    }
                                }
                            },
                            // Between head and foot the rows scroll, e.g. with the stops in the vehicle; head and foot stay.
                            // The course opens in the same place.
                            rows = {
                                if (timelineOpen && connection != null) {
                                    Column(Modifier.fillMaxSize().padding(start = startInset)) {
                                        TimelineSheet(
                                            connection,
                                            navigation.transit,
                                            navigation.arrived,
                                            Modifier.weight(1f, fill = false)
                                        ) { timelineOpen = false }
                                    }
                                } else {
                                    Column(
                                        Modifier.fillMaxSize().verticalScroll(
                                            rememberScrollState()
                                        ).padding(start = startInset).testTag("guidanceRows")
                                    ) {
                                        if (!rowsGiveWay) Column(measured) { rows(room, false) }
                                    }
                                }
                            },
                            foot = { foot(band) }
                        )
                    }
                }
                VerticalDivider(color = colors.line)
            }
        }
        return
    }
    Box(Modifier.fillMaxSize()) {
        RouteMap(
            style,
            state,
            {},
            Modifier.fillMaxSize().testTag("map"),
            saveKey = "navigation",
            follow = following,
            onGesture = { following = false },
            cover = MapCover(headHeight.toFloat(), footHeight.toFloat()).takeIf { headHeight > 0 && footHeight > 0 }
        )
        Column(Modifier.fillMaxWidth().onSizeChanged { overlayHeight = it.height }) {
            headBlock()
            rows(Int.MAX_VALUE, true)
        }
        // With the course open, the bottom stops below the current step, also with large fonts or in landscape.
        val belowOverlay = if (timelineOpen) Modifier.padding(top = with(density) { overlayHeight.toDp() }) else Modifier
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().then(belowOverlay)) {
            if (!following) centerButton(Modifier.align(Alignment.End).padding(end = 16.dp, bottom = 16.dp))
            // Only once the space below the current step is known, so the marker is scrolled into the final view (also after rotating).
            if (timelineOpen && connection != null && overlayHeight > 0) {
                TimelineSheet(
                    connection,
                    navigation.transit,
                    navigation.arrived,
                    Modifier.weight(1f, fill = false)
                ) {
                    timelineOpen = false
                }
            }
            foot(true)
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
    ) { (heads, messages, rest, feet), constraints ->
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
    val density = androidx.compose.ui.platform.LocalDensity.current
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
