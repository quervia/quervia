package de.quervia.app.guidance

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import de.quervia.app.transit.ConnectionTimeline
import de.quervia.app.transit.CourseRows
import de.quervia.app.transit.LocalCourseRows
import de.quervia.app.transit.here
import de.quervia.app.ui.CutRows
import de.quervia.app.ui.Glyphs
import de.quervia.app.ui.Quervia
import de.quervia.app.ui.labelColumnWidth
import de.quervia.app.ui.moreAbove
import de.quervia.app.ui.windowSize
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first

/**
 * What "Schritte" opens: on a connection its course with live times, what lies behind dimmed and where the rider is, with
 * "Andere Verbindungen" above it to search the rest of the way by hand while under way; on a street route the turns still to
 * come. Upright it opens above the bar at the bottom, at most a bit over half the screen high and, through [modifier], never over
 * the current step, so the map and the step stay in view; dragging its handle down or the close button shuts it. Across it takes
 * the whole column, from the status bar to the lower edge, the foot included. Its title and close button stand fixed at every
 * font size; upright "Andere Verbindungen" too, across it scrolls as the course's first row. What scrolls fades at both ends and
 * opens with a whole row at its top and "Du bist hier" in view, across in its upper third with the steps after it below.
 */
@Composable
internal fun StepsSheet(guidance: GuidanceScreen, modifier: Modifier) {
    val colors = Quervia.colors
    val navigation = guidance.navigation
    val connection = navigation.connection
    val foot = guidance.guide.foot
    val close = { guidance.layout.timelineOpen = false }
    val across = guidance.wide
    Surface(
        modifier.fillMaxWidth(),
        shape = if (across) RectangleShape else RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        color = colors.surface,
        border = if (across) null else BorderStroke(1.dp, colors.edge)
    ) {
        Column(Modifier.testTag("timelineSheet")) {
            val replan: @Composable () -> Unit = { if (connection != null && foot.replan) ReplanButton(guidance, close) }
            StepsSheetHead(close, handle = !across)
            if (!across) replan()
            val scroll = rememberScrollState()
            val rows = remember(scroll, across) { RowTops(scroll, upperThird = across) }
            val limit = if (across) Modifier else Modifier.heightIn(max = windowSize().height * 0.55f)
            Column(
                Modifier.weight(1f, fill = across).then(limit).moreAbove(scroll, colors.surface)
                    .then(with(rows.cut) { Modifier.moreBelowWholeLines(scroll, colors.surface) }).verticalScroll(scroll)
                    .onPlaced { rows.lane = it }.testTag("timeline")
            ) {
                if (across) replan()
                Column(Modifier.padding(horizontal = 20.dp).padding(top = COURSE_TOP)) {
                    if (connection != null) {
                        val transit = navigation.transit
                        val here = transit?.here()
                        // Scrolled to again where the rider moves on in the course, not as the metres to go count down.
                        val place = here?.let { Triple(it.leg, it.waiting, it.beforeStop) }
                        rows.ScrollTo(place)
                        CompositionLocalProvider(LocalCourseRows provides rows) {
                            ConnectionTimeline(
                                connection,
                                transit?.times?.takeIf { it.size == connection.legs.size },
                                here,
                                navigation.arrived
                            )
                        }
                    } else {
                        RouteSteps(navigation)
                    }
                }
                // Across nothing stands below it: its last row ends above the navigation bar.
                if (across) Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars))
            }
            if (!across) HorizontalDivider(color = colors.line)
        }
    }
}

/** "Andere Verbindungen", to search the rest of the way by hand. */
@Composable
private fun ReplanButton(guidance: GuidanceScreen, close: () -> Unit) {
    Box(Modifier.padding(horizontal = 20.dp).padding(bottom = 4.dp)) {
        // The search shows its result where a new connection is offered, so the steps make way for it.
        EdgeButton(REPLAN, "replanTransit", enabled = guidance.guide.foot.replanEnabled) {
            close()
            guidance.actions.replan()
        }
    }
}

/** The room above the course's first row, inside what scrolls. */
private val COURSE_TOP = 4.dp

/**
 * Where the rows of the course begin within it, so it can open with a whole row at its top; and where "Du bist hier" lies,
 * [upperThird] in the upper third of what scrolls.
 */
private class RowTops(private val scroll: ScrollState, private val upperThird: Boolean) : CourseRows {
    private val rows = mutableMapOf<Any, LayoutCoordinates>()

    /** All that scrolls, the course and what stands above it in the sheet's scrolling part, which the rows' places are measured from. */
    var lane: LayoutCoordinates? = null

    /** The marker and the height below it to show, kept with the place of the rider it was placed for. */
    private var marker by mutableStateOf<Triple<Any?, LayoutCoordinates, Float>?>(null)
    private var place: Any? = null

    /** Whether the rider dragged the course since their place last changed. */
    private var riderDragged = false

    /** The place last scrolled to, and where that left the course. */
    private var scrolledFor: Pair<Any?, Int>? = null

    /**
     * Whether the rider scrolled the course since it was scrolled to [place]: a drag, or a value moved otherwise (TalkBack, a
     * wheel); a value it clamped as it got shorter is not theirs.
     */
    private fun riderScrolled(place: Any?): Boolean {
        val (scrolledTo, value) = scrolledFor ?: return riderDragged
        return riderDragged || scrolledTo == place && value != scroll.value && value <= scroll.maxValue
    }

    /** A row the end of the sheet would cut is not drawn until scrolled to, so no line is cut through its letters. */
    val cut = CutRows(whole = true)

    override fun placed(row: Any, at: LayoutCoordinates) {
        rows[row] = at
        cut.placed(row, at)
    }

    override fun left(row: Any) {
        rows.remove(row)
        cut.left(row)
    }

    override fun here(at: LayoutCoordinates, below: Float) {
        val now = Triple(place, at, below)
        if (now != marker) marker = now
    }

    /** Scrolls once for each new [place] of the rider, so "Du bist hier" and the row after it are in view below a whole row. */
    @Composable
    fun ScrollTo(place: Any?) {
        this.place = place
        LaunchedEffect(place) {
            riderDragged = false
            scroll.interactionSource.interactions.collect { if (it is DragInteraction.Start) riderDragged = true }
        }
        // Again where the viewport or the course's height changes, e.g. as the column across settles its sizes after the sheet
        // opened or the rows above the marker take their final lines.
        // Not once the rider has scrolled the course for this place.
        LaunchedEffect(place, scroll.viewportSize, scroll.maxValue) {
            if (riderScrolled(place)) return@LaunchedEffect
            val (_, at, below) = snapshotFlow { marker }.filterNotNull().first { it.first == place }
            val lane = lane?.takeIf { it.isAttached && at.isAttached } ?: return@LaunchedEffect
            fun topOf(row: LayoutCoordinates) = lane.localPositionOf(row, Offset.Zero).y.roundToInt()
            val top = topOf(at)
            // The top of what scrolls counts as a row's: what stands above the course, and nothing above it to fade.
            val tops = (listOf(0) + rows.values.filter { it.isAttached }.map(::topOf)).sorted()
            val viewport = scroll.viewportSize
            scroll.scrollTo(
                if (upperThird) {
                    upperThirdScroll(top, top + at.size.height, viewport, scroll.maxValue, tops)
                } else {
                    rowAlignedScroll(top, top + at.size.height + below.roundToInt(), viewport, scroll.maxValue, tops)
                }
            )
            scrolledFor = place to scroll.value
        }
    }
}

/**
 * Where the course opens, in pixels from its top: "Du bist hier" from [top] down to about a row below it at [bottom] in view in
 * a [viewport] high, scrolled no further than [max], and at its top where one of the rows begins ([tops], in order) where one
 * lies between scrolling just enough and the marker's top. Where the viewport is too low for both, the marker's top is the top.
 */
internal fun rowAlignedScroll(top: Int, bottom: Int, viewport: Int, max: Int, tops: List<Int>): Int {
    // Where the marker and the row below it do not both fit, the marker itself stays whole at the top.
    val least = (bottom - viewport).coerceIn(0, top.coerceAtLeast(0))
    return tops.firstOrNull { it in least..minOf(top, max) } ?: minOf(least, max)
}

/**
 * Where the course opens across, in pixels from its top: "Du bist hier" from [top] to [bottom] in the upper third of a [viewport]
 * high, with as much as can be of what lies before it above, at the top of one of the rows ([tops], in order), scrolled no
 * further than [max], and there to the last row's top within it where the marker stays whole below it. A marker higher than
 * the third keeps its top at the top.
 */
internal fun upperThirdScroll(top: Int, bottom: Int, viewport: Int, max: Int, tops: List<Int>): Int {
    val least = (bottom - viewport / UPPER_PART).coerceIn(0, top.coerceAtLeast(0))
    val wanted = tops.firstOrNull { it in least..top } ?: top
    if (wanted <= max) return wanted
    // Where the course ends before, it stops at the last row's top it reaches, so no row is cut at the top, unless that row
    // is so high the marker would leave the viewport: then the course's end.
    val third = viewport / UPPER_PART
    return tops.lastOrNull { it <= max && bottom - it <= viewport && (top - it <= third || top - max > third) } ?: max.coerceAtLeast(0)
}

/** The part of the course, from its top, "Du bist hier" opens in across: a third. */
private const val UPPER_PART = 3

/** The top of the steps: upright a [handle] to drag them away, their title and a button that closes them. */
@Composable
private fun StepsSheetHead(close: () -> Unit, handle: Boolean) {
    val colors = Quervia.colors
    if (handle) SheetHandle(close)
    Row(
        Modifier.padding(start = 20.dp, end = 8.dp, top = if (handle) 0.dp else 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            "Schritte",
            style = Quervia.type.time,
            fontWeight = FontWeight.Bold,
            color = colors.text,
            modifier = Modifier.weight(
                1f
            ).semantics {
                heading()
            }
        )
        IconButton(onClick = close, modifier = Modifier.testTag("closeTimeline")) {
            Icon(Glyphs.Close, contentDescription = "Schritte schließen", tint = colors.text)
        }
    }
}

/** The handle at the top of the sheet upright: dragged down far enough, it closes the sheet. */
@Composable
private fun SheetHandle(close: () -> Unit) {
    val density = LocalDensity.current
    var dragged by remember { mutableFloatStateOf(0f) }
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
        Box(Modifier.size(width = 36.dp, height = 4.dp).background(Quervia.colors.line, RoundedCornerShape(2.dp)))
    }
}

/** The turns of a street route still to come: the next one and those after it, each with its distance and instruction. */
@Composable
private fun RouteSteps(navigation: Navigation) {
    val progress = navigation.progress
    val steps = progress?.let { listOf(it.next to it.metersToNext) + it.upcoming.map { (step, after) -> step to it.metersToNext + after } }
        ?: navigation.route.steps.map { it to it.meters }
    // Tabular digits keep the column stable across fixes, including routes longer than the kilometre template.
    val labels = remember(navigation.route.meters) { listOf("888 m", "88,8 km", distanceLabel(navigation.route.meters)) }
    val distanceWidth = labelColumnWidth(labels, Quervia.type.body.copy(fontWeight = FontWeight.Bold))
    steps.forEach { (step, meters) ->
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics(mergeDescendants = true) {},
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(Glyphs.turn(step.turn), contentDescription = null, modifier = Modifier.size(20.dp))
            Text(distanceLabel(meters), style = Quervia.type.body, fontWeight = FontWeight.Bold, modifier = Modifier.width(distanceWidth))
            Text(
                if (step.turn == Turn.ARRIVE) {
                    navigation.destination ?: "Ziel"
                } else {
                    step.withJunction(
                        onFoot = navigation.pace == Pace.WALK
                    )
                },
                style = Quervia.type.body,
                modifier = Modifier.weight(1f)
            )
        }
    }
}
