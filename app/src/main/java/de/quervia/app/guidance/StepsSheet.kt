package de.quervia.app.guidance

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ScrollState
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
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
import de.quervia.app.ui.Glyphs
import de.quervia.app.ui.Quervia
import de.quervia.app.ui.moreBothWays
import de.quervia.app.ui.windowSize
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first

/**
 * What "Schritte" opens above the bar at the bottom: on a connection its course with live times, what lies behind dimmed and
 * where the rider is, with "Andere Verbindungen" above it to search the rest of the way by hand while under way; on a street
 * route the turns still to come. At most a bit over half the screen high and, through [modifier], never over the current step,
 * so the map and the step stay in view; dragging its handle down or the close button shuts it. Its title, close button and
 * "Andere Verbindungen" stand fixed at every font size; only the course below them scrolls, fading at both ends, and opens with
 * "Du bist hier" in view and a whole row at its top.
 */
@Composable
internal fun StepsSheet(guidance: GuidanceScreen, modifier: Modifier) {
    val colors = Quervia.colors
    val navigation = guidance.navigation
    val connection = navigation.connection
    val foot = guidance.guide.foot
    val close = { guidance.layout.timelineOpen = false }
    val height = windowSize().height * 0.55f
    Surface(
        modifier.fillMaxWidth(),
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        color = colors.surface,
        border = BorderStroke(1.dp, colors.edge)
    ) {
        Column(Modifier.testTag("timelineSheet")) {
            // Measured at its whole height, also where the column cuts it, so the column knows to give the course its whole height.
            Column(Modifier.wrapContentHeight(Alignment.Top, unbounded = true).onSizeChanged { guidance.layout.sheetTop = it.height }) {
                StepsSheetHead(close)
                if (connection != null && foot.replan) {
                    Box(Modifier.padding(horizontal = 20.dp).padding(bottom = 4.dp)) {
                        // The search shows its result where a new connection is offered, so the steps make way for it.
                        EdgeButton(REPLAN, "replanTransit", enabled = foot.replanEnabled) {
                            close()
                            guidance.actions.replan()
                        }
                    }
                }
            }
            val scroll = rememberScrollState()
            Column(
                Modifier.weight(1f, fill = false).heightIn(max = height).moreBothWays(scroll, colors.surface).verticalScroll(scroll)
                    .padding(horizontal = 20.dp).padding(top = COURSE_TOP).testTag("timeline")
            ) {
                if (connection != null) {
                    val transit = navigation.transit
                    val here = transit?.here()
                    // Scrolled to again where the rider moves on in the course, not as the metres to go count down.
                    val place = here?.let { Triple(it.leg, it.waiting, it.beforeStop) }
                    val inset = with(LocalDensity.current) { COURSE_TOP.roundToPx() }
                    val rows = remember(scroll, inset) { RowTops(scroll, inset) }
                    rows.ScrollTo(place)
                    CompositionLocalProvider(LocalCourseRows provides rows) {
                        Column(Modifier.onPlaced { rows.content = it }) {
                            ConnectionTimeline(
                                connection,
                                transit?.times?.takeIf { it.size == connection.legs.size },
                                here,
                                navigation.arrived
                            )
                        }
                    }
                } else {
                    RouteSteps(navigation)
                }
            }
            HorizontalDivider(color = colors.line)
        }
    }
}

/** The room above the course's first row, inside what scrolls. */
private val COURSE_TOP = 4.dp

/** Where the rows of the course begin within it, so it can open with a whole row at its top; and where "Du bist hier" lies. */
private class RowTops(private val scroll: ScrollState, private val inset: Int) : CourseRows {
    private val rows = mutableMapOf<Any, LayoutCoordinates>()

    /** The course's content, which the rows' places are measured from. */
    var content: LayoutCoordinates? = null

    /** The marker and the height below it to show, kept with the place of the rider it was placed for. */
    private var marker by mutableStateOf<Triple<Any?, LayoutCoordinates, Float>?>(null)
    private var place: Any? = null

    override fun placed(row: Any, at: LayoutCoordinates) {
        rows[row] = at
    }

    override fun left(row: Any) {
        rows.remove(row)
    }

    override fun here(at: LayoutCoordinates, below: Float) {
        val now = Triple(place, at, below)
        if (now != marker) marker = now
    }

    /** Scrolls once for each new [place] of the rider, so "Du bist hier" and the row after it are in view below a whole row. */
    @Composable
    fun ScrollTo(place: Any?) {
        this.place = place
        // Again where the viewport changes, e.g. as the column across settles its sizes after the sheet opened.
        LaunchedEffect(place, scroll.viewportSize) {
            val (_, at, below) = snapshotFlow { marker }.filterNotNull().first { it.first == place }
            val content = content?.takeIf { it.isAttached && at.isAttached } ?: return@LaunchedEffect
            fun topOf(row: LayoutCoordinates) = content.localPositionOf(row, Offset.Zero).y.roundToInt()
            val top = topOf(at)
            val tops = rows.values.filter { it.isAttached }.map(::topOf).sorted()
            // The rows lie [inset] below the top of what scrolls.
            val to = rowAlignedScroll(top, top + at.size.height + below.roundToInt(), scroll.viewportSize, scroll.maxValue - inset, tops)
            // At the course's start nothing lies above: no fade over its first row.
            scroll.scrollTo(if (to == 0) 0 else to + inset)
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

/** The top of the steps: a handle to drag them away, their title and a button that closes them. */
@Composable
private fun StepsSheetHead(close: () -> Unit) {
    val colors = Quervia.colors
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
        Box(Modifier.size(width = 36.dp, height = 4.dp).background(colors.line, RoundedCornerShape(2.dp)))
    }
    Row(Modifier.padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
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

/** The turns of a street route still to come: the next one and those after it, each with its distance and instruction. */
@Composable
private fun RouteSteps(navigation: Navigation) {
    val progress = navigation.progress
    val steps = progress?.let { listOf(it.next to it.metersToNext) + it.upcoming.map { (step, after) -> step to it.metersToNext + after } }
        ?: navigation.route.steps.map { it to it.meters }
    steps.forEach { (step, meters) ->
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics(mergeDescendants = true) {},
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(Glyphs.turn(step.turn), contentDescription = null, modifier = Modifier.size(20.dp))
            Text(distanceLabel(meters), style = Quervia.type.body, fontWeight = FontWeight.Bold, modifier = Modifier.width(72.dp))
            Text(
                if (step.turn == Turn.ARRIVE) navigation.destination ?: "Ziel" else step.instruction(),
                style = Quervia.type.body,
                modifier = Modifier.weight(1f)
            )
        }
    }
}
