package de.quervia.app.transit

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.quervia.app.guidance.FirstLine
import de.quervia.app.guidance.LegTimes
import de.quervia.app.guidance.TransitProgress
import de.quervia.app.guidance.TransitStage
import de.quervia.app.guidance.distanceLabel
import de.quervia.app.guidance.goal
import de.quervia.app.guidance.inViewWhenPlaced
import de.quervia.app.guidance.lineOf
import de.quervia.app.ui.Glyphs
import de.quervia.app.ui.JoinedText
import de.quervia.app.ui.Palette
import de.quervia.app.ui.Quervia
import de.quervia.app.ui.SEP
import de.quervia.app.ui.WithPalette
import de.quervia.app.ui.keepTail
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * Where the rider is in a guided connection: on leg [leg], [waiting] at the first stop of its ride, or riding before stop
 * [beforeStop] of its passed stops (their count when the stop to get off at is next). [text] is shown, [description] read aloud.
 */
internal data class TimelineHere(
    val leg: Int,
    val text: String,
    val description: String,
    val waiting: Boolean = false,
    val beforeStop: Int? = null
)

internal fun TransitProgress.here(): TimelineHere? = when (val current = stage) {
    is TransitStage.Walk -> {
        val left = current.progress?.takeIf { !it.arrived }?.remainingMeters?.let { "noch ${distanceLabel(it)}" }
        val how = when {
            current.rental != null -> "mit dem Leihrad"
            current.cycling -> "mit dem Rad"
            else -> "zu Fuß"
        }
        TimelineHere(
            current.leg,
            listOfNotNull("Du bist hier", left).joinToString(SEP),
            "Aktuell: $how ${current.goal().replaceFirstChar { it.lowercase() }}${left?.let { ", $it" }.orEmpty()}"
        )
    }
    is TransitStage.Wait -> {
        val platform = current.ride.from?.platform?.let { ", Gleis $it" }.orEmpty()
        TimelineHere(
            current.leg,
            "Du bist hier${SEP}Abfahrt ${clock(current.departure)}$platform",
            "Aktuell: an der Haltestelle${current.ride.from?.name?.let { " $it" }.orEmpty()}, ${lineOf(
                current.ride
            )} fährt um ${clock(current.departure)}$platform",
            waiting = true
        )
    }
    is TransitStage.Ride -> {
        val exit = current.ride.to?.name
        // The course says what is so: the stop to get off at is next, however far off; the head says when to get ready.
        val exitNext = current.exitNext
        val left = if (exitNext) "nächste aussteigen" else "noch ${current.stopsLeft} Halte"
        val next = if (exitNext) {
            "nächste Haltestelle aussteigen: ${exit ?: "Ausstieg"}"
        } else {
            "noch ${current.stopsLeft} Halte bis ${exit ?: "zum Ausstieg"}"
        }
        TimelineHere(
            current.leg,
            "Du bist hier$SEP$left",
            "Aktuell: Fahrt mit ${lineOf(current.ride)}, $next",
            beforeStop = current.nextStop
        )
    }
    TransitStage.Arrived -> null
}

/**
 * What the rail of one row of the vertical line band draws: a stretch [above] and [below] the row's [node]. A ride is a bar in
 * its line colour, a cycled stretch a bar in ink, a walk ink dots. A transfer is a white capsule edged in ink across the rows from
 * getting off one ride to boarding the next; inside it [above] is what runs between the two stops.
 */
internal sealed interface RailStretch {
    data object None : RailStretch
    data object Walk : RailStretch
    data object Cycle : RailStretch
    data class Ride(val line: LineColors) : RailStretch
}

internal enum class RailNode { NONE, STOP, PASSED_STOP, CAPSULE_TOP, CAPSULE_MIDDLE, CAPSULE_BOTTOM }

internal data class Rail(val above: RailStretch, val below: RailStretch = above, val node: RailNode = RailNode.NONE)

private const val HALF_TURN_DEGREES = 180f

/** Dots of a walk are spaced 2.2 times their size, centre to centre. */
private const val DOT_SPACING = 2.2f
private val RAIL_WIDTH = 28.dp
private val BAR = 6.dp
private val STOP_RADIUS = 6.dp
private val CAPSULE_RADIUS = 8.dp

/** About one stop row of the course, which grows with the font: the step after "Du bist hier" is scrolled into view with it. */
private val NEXT_ROW = 44.sp

private val ROW_TOP = 6.dp
private val ROW_BOTTOM = 8.dp

/**
 * The type of a stop that is boarded or left, and of its time; the rail's dot sits in the middle of its first line. The band sets
 * its lines close: without Material's line height style the space above the first and below the last line is trimmed, so a row is
 * as high as before the steps.
 */
private val StopStyle = Quervia.type.title.copy(lineHeight = 22.sp, lineHeightStyle = null)
private val StopTimeStyle = StopStyle.copy(fontWeight = FontWeight.SemiBold)

/** The type of the stops passed on the way and of the other lines, set as close. */
private val SmallStyle = Quervia.type.bodySmall.copy(lineHeight = 20.sp, lineHeightStyle = null)

/**
 * The column of the times, measured in its own type so that it grows with the font (non-linear font scaling would leave an sp width
 * too narrow at 1.3). Times with a day mark such as "(+1)" wrap below their clock time.
 */
@Composable
private fun timeColumnWidth(): Dp {
    val measurer = rememberTextMeasurer()
    val style = LocalTextStyle.current.merge(StopTimeStyle)
    val density = LocalDensity.current
    return remember(measurer, style, density) { with(density) { measurer.measure("88:88", style).size.width.toDp() + 2.dp } }
}

/**
 * The legs of [connection] as the vertical line band: times on the left, the rail with its stops in the middle, stops, lines and
 * walks on the right. The view of the chosen trip shows it, and the guidance shows it with [times] and [here], where it gives
 * the latest live times, dims what lies behind and marks where the rider is. Opening it scrolls the marker into view.
 */
@Composable
internal fun ConnectionTimeline(
    connection: TransitConnection,
    times: List<LegTimes>? = null,
    here: TimelineHere? = null,
    arrived: Boolean = false
) {
    val rides = connection.legs.indices.filter { !connection.legs[it].onStreet }
    connection.legs.forEachIndexed { i, _ ->
        val behind = arrived || (here != null && i < here.leg)
        if (!behind) {
            LegRows(connection, i, rides, times, here?.takeIf { it.leg == i }, false)
        } else {
            // Behind the rider: the words in muted, never fainter, so they stay readable; the rail is what turns grey.
            val colors = Quervia.colors
            WithPalette(colors.copy(text = colors.muted)) {
                CompositionLocalProvider(LocalBehind provides colors) {
                    Column(Modifier.testTag("legBehind")) { LegRows(connection, i, rides, times, here?.takeIf { it.leg == i }, true) }
                }
            }
        }
    }
}

/**
 * The palette around the legs behind the rider, whose words are only muted: their rail is drawn faint, and their pill keeps its
 * own ink on its grey fill.
 */
private val LocalBehind = staticCompositionLocalOf<Palette?> { null }
private const val BEHIND_RAIL_ALPHA = .45f

private fun streetStretch(leg: TransitLeg) = if (leg.cycling) RailStretch.Cycle else RailStretch.Walk

@Composable
private fun LegRows(
    connection: TransitConnection,
    index: Int,
    rides: List<Int>,
    times: List<LegTimes>?,
    here: TimelineHere?,
    behind: Boolean
) {
    val colors = Quervia.colors
    val leg = connection.legs[index]
    val day = connection.departure
    val now = times?.getOrNull(index)
    val last = index == connection.legs.lastIndex
    if (leg.onStreet) {
        // Between two rides the street belongs to the transfer and runs inside its capsule.
        val inTransfer = rides.any { it < index } && rides.any { it > index }
        val stretch = streetStretch(leg)
        val rail = if (inTransfer) Rail(stretch, node = RailNode.CAPSULE_MIDDLE) else Rail(stretch)
        val rental = leg.rental?.takeIf { leg.cycling }
        when {
            rental != null -> RentalLegRow(leg, rental, last, here, rail)
            leg.cycling -> BandRow(rail, railTag = "streetRail") {
                val to = leg.to?.label(leg.mode)?.let { " zu $it" } ?: if (last) " zum Ziel" else ""
                JoinedText(
                    "Rad ${unbroken(
                        minutes(leg.departure.until(leg.arrival, ChronoUnit.SECONDS))
                    )}$SEP${unbroken(distanceLabel(leg.meters))}$to",
                    style = SmallStyle,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.text,
                    modifier = Modifier.testTag("cycleLeg")
                )
                // The bicycle stays where the ride after it starts; the planner knows no parkings, so none is named.
                if (connection.rides.isNotEmpty() && !last) {
                    Text(
                        "Rad an der Haltestelle abstellen",
                        style = SmallStyle,
                        color = colors.muted,
                        modifier = Modifier.padding(top = 2.dp).testTag("bicycleParking")
                    )
                }
                here?.let { HereMarker(it) }
            }
            else -> BandRow(rail, railTag = "streetRail") {
                // A walk to a rental bicycle ends at its station, which is no stop.
                val pickUp = connection.legs.getOrNull(index + 1)?.takeIf { it.rented }?.rental
                val to = leg.to?.label(
                    leg.mode
                )?.let { " zu $it" } ?: pickUp?.let { r -> r.pickUp?.let { " zur Leihradstation $it" } ?: " zum Leihrad" }
                    ?: if (last) " zum Ziel" else ""
                JoinedText(
                    walkLine(leg.departure.until(leg.arrival, ChronoUnit.SECONDS), leg.meters, to),
                    style = SmallStyle,
                    color = colors.muted
                )
                here?.let { HereMarker(it) }
            }
        }
        return
    }
    val ride = RailStretch.Ride(leg.lineColors())
    val boardedAfterRide = rides.any { it < index }
    val leftBeforeRide = rides.any { it > index }
    val before = if (index == 0 || boardedAfterRide) RailStretch.None else streetStretch(connection.legs[index - 1])
    val after = if (last || leftBeforeRide) RailStretch.None else streetStretch(connection.legs[index + 1])
    if (here?.waiting == true) {
        BandRow(if (boardedAfterRide) Rail(RailStretch.None, node = RailNode.CAPSULE_MIDDLE) else Rail(before)) {
            HereMarker(here)
        }
    }
    StopRow(
        Rail(before, ride, if (boardedAfterRide) RailNode.CAPSULE_BOTTOM else RailNode.STOP),
        now?.departure ?: leg.departure,
        if (now != null) now.departureDelay else leg.departureDelay,
        day,
        "ab",
        leg.from?.label(leg.mode) ?: "Start",
        connection.live,
        leg.cancelled
    )
    BandRow(Rail(ride), railTag = "rideRail") {
        val vehicle = modeLabel(leg.mode)
        val line = if (leg.lineLabel == vehicle) vehicle else "$vehicle ${leg.lineLabel}"
        val said = listOfNotNull(line, leg.headsign?.let { "Richtung $it" }).joinToString(" · ")
        // Read as before: the vehicle, its line and where it goes; the pill shows the line as in the list.
        // The pill stands at the first line of the direction, as in the head, not at the middle of the lines it wraps to.
        val words = remember { FirstLine() }
        Row(
            Modifier.testTag("rideLine").clearAndSetSemantics { text = AnnotatedString(said) },
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            val unmuted = LocalBehind.current
            Box(Modifier.alignBy(FirstLine.Beside)) {
                if (unmuted != null) {
                    WithPalette(unmuted) { LinePill(leg, state = LineState.BEHIND) }
                } else {
                    LinePill(leg, state = leg.ownState())
                }
            }
            leg.headsign?.let {
                Text(
                    keepTail("Richtung $it"),
                    style = SmallStyle,
                    color = colors.muted,
                    onTextLayout = words::laidOut,
                    modifier = Modifier.weight(1f, fill = false).alignBy(FirstLine.Centre).then(words.line)
                )
            }
        }
    }
    PassedStops(leg, ride, now?.stops, day, here, behind)
    StopRow(
        Rail(ride, after, if (leftBeforeRide) RailNode.CAPSULE_TOP else RailNode.STOP),
        now?.arrival ?: leg.arrival,
        if (now != null) now.arrivalDelay else leg.arrivalDelay,
        day,
        "an",
        leg.to?.label(leg.mode) ?: "Ziel",
        connection.live,
        leg.cancelled
    )
    connection.transferAfter(leg)?.let { planned ->
        // During guidance the transfer is as long as the live times leave it.
        val next = (index + 1 until connection.legs.size).firstOrNull { !connection.legs[it].onStreet }
        val seconds = next?.let { n ->
            times?.getOrNull(
                n
            )?.departure
        }?.let { now?.arrival?.until(it, ChronoUnit.SECONDS) } ?: planned.seconds
        val transfer = planned.copy(seconds = seconds)
        val walk = if (planned.walkSeconds > 0) ", davon ${minutes(planned.walkSeconds)} Fußweg" else ""
        BandRow(Rail(RailStretch.None, node = RailNode.CAPSULE_MIDDLE)) {
            val tight = transfer.tight()
            val shown = transferText(seconds, planned.walkSeconds, tight)
            val said = "Umstieg${planned.at?.let { " in ${it.name}" }.orEmpty()}: ${minutes(seconds)}$walk" + if (tight) ", knapp" else ""
            // A tight transfer says why: the minutes it leaves against the walk in them, with the sign, never in colour alone.
            Row(
                Modifier.testTag("transferTime").clearAndSetSemantics {
                    text = AnnotatedString(shown)
                    contentDescription = said
                },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (tight) Icon(Glyphs.Alert, contentDescription = null, tint = colors.transfer, modifier = Modifier.size(18.dp))
                Text(
                    shown,
                    style = SmallStyle,
                    fontWeight = FontWeight.Bold,
                    color = if (tight) colors.transfer else colors.text
                )
            }
        }
    }
}

private const val NO_LIVE = "ohne Live-Daten"

/**
 * "Umstieg 9 Min."; tight, why: "Umstieg knapp: 11 Min. für 10 Min. Fußweg", or "Umstieg knapp: 2 Min." without a walk. Each
 * number stays with its unit.
 */
internal fun transferText(seconds: Long, walkSeconds: Long, tight: Boolean) = when {
    !tight -> "Umstieg ${unbroken(minutes(seconds))}"
    walkSeconds > 0 -> "Umstieg knapp: ${unbroken(minutes(seconds))} für ${unbroken(minutes(walkSeconds))} Fußweg"
    else -> "Umstieg knapp: ${unbroken(minutes(seconds))}"
}

/** The stops of a ride up to the one to get off at, which counts, as the guidance counts them: "1 Halt", "4 Halte". */
internal fun stopsLabel(leg: TransitLeg) = (leg.stops.size + 1).let { if (it == 1) "1 Halt" else "$it Halte" }

/**
 * A stop where a ride is boarded ([verb] "ab") or left ("an"): the live time on the left with the timetable time struck through below
 * it when they differ, the stop with its platform on the right, then how punctual the ride is there. Read aloud as one line, as
 * before: a struck-through time would sound like a second departure.
 */
@Composable
private fun StopRow(rail: Rail, time: Instant, delay: Long?, day: Instant, verb: String, place: String, live: Boolean, cancelled: Boolean) {
    val colors = Quervia.colors
    val late = delay?.takeIf {
        !cancelled
    }?.let { seconds -> delayLabel(seconds)?.let { label -> label to clock(time.minusSeconds(seconds), day) } }
    val shown = clock(time, day)
    // Without live data that is a note below the stop, not a state beside it.
    val unknown = !cancelled && late == null && delay == null && live
    val status: Pair<String, SpanStyle>? = when {
        // State is a word; the red stays for the head of a break.
        cancelled -> "fällt aus" to SpanStyle(color = colors.text, fontWeight = FontWeight.Bold)
        late != null -> late.first to SpanStyle(color = colors.text, fontWeight = FontWeight.Bold)
        delay != null -> ON_TIME to SpanStyle(color = colors.muted)
        unknown -> NO_LIVE to SpanStyle(color = colors.muted)
        else -> null
    }
    val said = listOfNotNull(late?.second, shown).joinToString(" ") + " $verb $place" + status?.let { "$SEP${it.first}" }.orEmpty()
    val description = when {
        cancelled -> "$verb $place, fällt aus, laut Fahrplan $shown"
        late != null -> "$shown $verb $place, ${late.first}, laut Fahrplan ${late.second}"
        else -> null
    }
    BandRow(
        rail,
        center = 11.sp,
        modifier = Modifier.testTag("stopTime").clearAndSetSemantics {
            text = AnnotatedString(said)
            description?.let { contentDescription = it }
        },
        time = {
            Text(
                shown,
                style = StopTimeStyle,
                textAlign = TextAlign.End,
                color = if (cancelled) colors.muted else colors.text,
                textDecoration = if (cancelled) TextDecoration.LineThrough else null
            )
            late?.let {
                Text(
                    it.second,
                    style = SmallStyle,
                    textAlign = TextAlign.End,
                    color = colors.muted,
                    textDecoration = TextDecoration.LineThrough
                )
            }
        }
    ) {
        JoinedText(
            buildAnnotatedString {
                withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(place) }
                status?.takeIf { !unknown }?.let { (text, style) -> withStyle(style) { append("$SEP$text") } }
            },
            style = StopStyle,
            color = colors.text
        )
        if (unknown) Text(NO_LIVE, style = Quervia.type.note, color = colors.muted)
    }
}

/**
 * One row of the vertical line band: the [time] column, the [rail] and the [content]. The rail's stop sits in the middle of the first
 * line, whose half height is [center].
 */
@Composable
private fun BandRow(
    rail: Rail,
    modifier: Modifier = Modifier,
    center: TextUnit = 10.sp,
    railTag: String? = null,
    time: @Composable ColumnScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit
) {
    val colors = Quervia.colors
    val density = LocalDensity.current
    val nodeAt = with(density) { ROW_TOP.toPx() + center.toPx() }
    val rows = LocalCourseRows.current
    val row = remember { Any() }
    DisposableEffect(rows) { onDispose { rows?.left(row) } }
    val placed = if (rows == null) Modifier else Modifier.onPlaced { rows.placed(row, it) }
    Row(modifier.then(placed).fillMaxWidth().height(IntrinsicSize.Min).testTag("courseRow")) {
        Column(Modifier.width(timeColumnWidth()).padding(top = ROW_TOP), horizontalAlignment = Alignment.End, content = time)
        Canvas(
            Modifier.width(RAIL_WIDTH).fillMaxHeight().then(if (railTag != null) Modifier.testTag(railTag) else Modifier)
                .then(if (LocalBehind.current != null) Modifier.alpha(BEHIND_RAIL_ALPHA) else Modifier)
        ) {
            drawRail(rail, nodeAt, colors)
        }
        Column(Modifier.weight(1f).padding(top = ROW_TOP, bottom = ROW_BOTTOM), content = content)
    }
}

private fun DrawScope.drawRail(rail: Rail, nodeAt: Float, colors: Palette) {
    val x = size.width / 2
    val y = nodeAt.coerceAtMost(size.height)
    val capsule = CAPSULE_RADIUS.toPx()
    val edge = 2.dp.toPx()
    fun capsuleSides(from: Float, to: Float) {
        drawRect(colors.surface, Offset(x - capsule, from), Size(capsule * 2, to - from))
        drawLine(colors.text, Offset(x - capsule + edge / 2, from), Offset(x - capsule + edge / 2, to), edge)
        drawLine(colors.text, Offset(x + capsule - edge / 2, from), Offset(x + capsule - edge / 2, to), edge)
    }
    fun capsuleEnd(top: Boolean) {
        drawCircle(colors.surface, capsule, Offset(x, y))
        val r = capsule - edge / 2
        drawArc(
            colors.text,
            if (top) HALF_TURN_DEGREES else 0f,
            HALF_TURN_DEGREES,
            false,
            Offset(x - r, y - r),
            Size(r * 2, r * 2),
            style = Stroke(edge)
        )
    }
    when (rail.node) {
        RailNode.NONE -> drawStretch(rail.above, 0f, size.height, colors)
        RailNode.STOP -> {
            drawStretch(rail.above, 0f, y, colors)
            drawStretch(rail.below, y, size.height, colors)
            val r = STOP_RADIUS.toPx()
            val ring = 2.5.dp.toPx()
            drawCircle(colors.surface, r, Offset(x, y))
            drawCircle(colors.text, r - ring / 2, Offset(x, y), style = Stroke(ring))
        }
        RailNode.PASSED_STOP -> {
            drawStretch(rail.above, 0f, size.height, colors)
            // In the colour of the line number on it, which stands out on every line colour: white on magenta, black on yellow.
            val dot = (rail.above as? RailStretch.Ride)?.line?.content?.asColor() ?: colors.surface
            drawCircle(dot, 2.dp.toPx(), Offset(x, y))
        }
        RailNode.CAPSULE_TOP -> {
            drawStretch(rail.above, 0f, y - capsule, colors)
            capsuleSides(y, size.height)
            capsuleEnd(top = true)
        }
        RailNode.CAPSULE_MIDDLE -> {
            capsuleSides(0f, size.height)
            drawStretch(rail.above, 0f, size.height, colors)
        }
        RailNode.CAPSULE_BOTTOM -> {
            capsuleSides(0f, y)
            capsuleEnd(top = false)
            drawStretch(rail.below, y + capsule, size.height, colors)
        }
    }
}

private fun DrawScope.drawStretch(stretch: RailStretch, from: Float, to: Float, colors: Palette) {
    if (to <= from) return
    val x = size.width / 2
    val bar = BAR.toPx()
    when (stretch) {
        RailStretch.None -> Unit
        RailStretch.Cycle -> drawRect(colors.text, Offset(x - bar / 2, from), Size(bar, to - from))
        is RailStretch.Ride -> {
            // A line colour that would vanish in the surface gets a fine edge, as its pill in the list.
            if (stretch.line.edged(colors.dark)) {
                val edge = 1.dp.toPx()
                drawRect(colors.edge, Offset(x - bar / 2 - edge, from), Size(bar + edge * 2, to - from))
            }
            drawRect(stretch.line.background.asColor(), Offset(x - bar / 2, from), Size(bar, to - from))
        }
        RailStretch.Walk -> {
            val dot = 2.6.dp.toPx()
            if (to - from < dot) return
            drawLine(
                colors.text,
                Offset(x, from + dot / 2),
                Offset(x, to - dot / 2),
                strokeWidth = dot,
                cap = StrokeCap.Round,
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(0f, dot * DOT_SPACING))
            )
        }
    }
}

/**
 * For a sheet that opens the course itself at "Du bist hier" and at a whole row: learns where each row is placed, and where the
 * marker is with the height of about a row [below] it that should show too.
 */
internal interface CourseRows {
    fun placed(row: Any, at: LayoutCoordinates)

    fun left(row: Any)

    fun here(at: LayoutCoordinates, below: Float)
}

internal val LocalCourseRows = staticCompositionLocalOf<CourseRows?> { null }

/**
 * "Du bist hier": a filled dot like the position on the map, with what is next. The sheet scrolls it into view when it opens,
 * with about a row below it, so the step after it shows as well.
 */
@Composable
private fun HereMarker(here: TimelineHere) {
    val colors = Quervia.colors
    val rows = LocalCourseRows.current
    val below = with(LocalDensity.current) { NEXT_ROW.toPx() }
    val inView = if (rows == null) {
        Modifier.inViewWhenPlaced(Unit, below = NEXT_ROW)
    } else {
        Modifier.onPlaced { rows.here(it, below) }
    }
    Row(
        Modifier.padding(vertical = 4.dp).then(inView).background(colors.accent, RoundedCornerShape(14.dp))
            .padding(
                horizontal = 10.dp,
                vertical = 6.dp
            ).testTag("hereMarker").clearAndSetSemantics { contentDescription = here.description },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(Modifier.size(12.dp).background(colors.onAccent, CircleShape).padding(2.dp).background(colors.accent, CircleShape))
        JoinedText(here.text, color = colors.onAccent, style = Quervia.type.bodySmall, fontWeight = FontWeight.Bold)
    }
}

/**
 * The stops a ride passes between boarding and getting off, folded behind "N Halte". On the ride the rider is on they are open,
 * the passed ones greyed, with the marker before the next one.
 */
@Composable
private fun PassedStops(leg: TransitLeg, ride: RailStretch, times: List<Instant>?, day: Instant, here: TimelineHere?, behind: Boolean) {
    val colors = Quervia.colors
    val riding = here?.beforeStop
    val rail = Rail(ride)
    if (leg.stops.isEmpty()) {
        if (here != null && riding != null) BandRow(rail) { HereMarker(here) }
        return
    }
    var open by rememberSaveable(riding != null) { mutableStateOf(riding != null) }
    val count = stopsLabel(leg)
    BandRow(rail) {
        Row(
            Modifier.heightIn(
                min = 40.dp
            ).fillMaxWidth().clickable(onClickLabel = if (open) "Halte ausblenden" else "Halte zeigen") { open = !open }
                .testTag("stopsToggle").semantics(mergeDescendants = true) { stateDescription = if (open) "aufgeklappt" else "zugeklappt" },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(count, style = SmallStyle, color = colors.muted)
            Icon(
                if (open) Glyphs.ChevronUp else Glyphs.ChevronDown,
                contentDescription = null,
                tint = colors.muted,
                modifier = Modifier.size(16.dp)
            )
        }
    }
    if (!open) {
        if (here != null && riding != null) BandRow(rail) { HereMarker(here) }
        return
    }
    Column(Modifier.testTag("passedStops")) {
        leg.stops.forEachIndexed { k, stop ->
            if (here != null && riding == k) BandRow(rail) { HereMarker(here) }
            val passed = behind || (riding != null && k < riding)
            val time = clock(times?.getOrNull(k) ?: stop.arrival, day)
            val name = stop.name ?: "Halt"
            val tone = if (passed) colors.muted else colors.text
            BandRow(
                Rail(ride, node = RailNode.PASSED_STOP),
                modifier = Modifier.testTag(if (passed) "stopPassed" else "stopAhead").clearAndSetSemantics {
                    text = AnnotatedString("$time $name")
                    if (passed) stateDescription = "vorbei"
                },
                time = { Text(time, style = SmallStyle, textAlign = TextAlign.End, color = tone) }
            ) {
                Text(name, style = SmallStyle, color = tone)
            }
        }
        if (here != null && riding == leg.stops.size) BandRow(rail) { HereMarker(here) }
    }
}

/** A ride with a rental bicycle: where to pick it up and leave it, and the operator's own page or app to rent it. */
@Composable
private fun RentalLegRow(leg: TransitLeg, rental: Rental, last: Boolean, here: TimelineHere?, rail: Rail) {
    val colors = Quervia.colors
    val uri = LocalUriHandler.current
    val to = rental.dropOff?.let { " zur Station $it" } ?: leg.to?.label(leg.mode)?.let { " zu $it" } ?: if (last) " zum Ziel" else ""
    BandRow(rail, railTag = "streetRail") {
        Column(Modifier.testTag("rentalLeg")) {
            JoinedText(
                "${if (rental.electric) "Leih-E-Bike" else "Leihrad"} ${minutes(
                    leg.departure.until(leg.arrival, ChronoUnit.SECONDS)
                )}$SEP${distanceLabel(leg.meters)}$to",
                style = SmallStyle,
                fontWeight = FontWeight.SemiBold,
                color = colors.text
            )
            val where = "${rental.pickUp?.let { "an $it ausleihen" } ?: "ausleihen"}, ${rental.giveBack}"
            Text(
                "${rental.system ?: "Leihrad"}: $where",
                style = SmallStyle,
                color = colors.muted,
                modifier = Modifier.padding(top = 2.dp).testTag("rentalWhere")
            )
            rental.link?.let { link ->
                TextButton(onClick = {
                    runCatching {
                        uri.openUri(link)
                    }
                }, contentPadding = PaddingValues(0.dp), modifier = Modifier.heightIn(min = 48.dp).testTag("rentalLink")) {
                    Text(
                        "${rental.system ?: "Leihrad"} öffnen",
                        style = SmallStyle,
                        color = colors.accent,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
            here?.let { HereMarker(it) }
        }
    }
}

/** "Fußweg 5 Min. · 110 m zu Zollstockgürtel": the length in the steps of [distanceLabel]; a number never breaks from its unit. */
internal fun walkLine(seconds: Long, meters: Double, to: String) =
    "Fußweg ${unbroken(minutes(seconds))}$SEP${unbroken(distanceLabel(meters))}$to"
