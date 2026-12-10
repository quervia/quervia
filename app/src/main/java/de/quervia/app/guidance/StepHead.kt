package de.quervia.app.guidance

import android.app.Activity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.asColor
import de.quervia.app.transit.lineColors
import de.quervia.app.ui.FittingText
import de.quervia.app.ui.Glyphs
import de.quervia.app.ui.JoinedText
import de.quervia.app.ui.Quervia
import kotlin.math.roundToInt

/** The head's colours: in a vehicle its line's (darkened at night), with a fine edge below a very light one; else the ink banner. */
private class HeadTint(val background: Color, val content: Color, val edged: Boolean)

@Composable
private fun headTint(head: GuidanceTop): HeadTint {
    val colors = Quervia.colors
    val line = (head as? GuidanceTop.Stage)?.ride?.lineColors()?.asHead(colors.dark)
    return HeadTint(
        background = line?.background?.asColor() ?: colors.banner,
        content = line?.content?.asColor() ?: Color.White,
        edged = line?.edged(colors.dark) == true
    )
}

/**
 * The step at the top lies under the status bar, so its symbols take the colour of the head's text. Across, the status bar runs
 * over the column's surface and the map: its symbols follow the design there, as in the planning.
 */
@Composable
internal fun StatusBarSymbols(head: GuidanceTop, wide: Boolean) {
    val colors = Quervia.colors
    val view = LocalView.current
    val bars = remember(view) { (view.context as? Activity)?.window?.let { WindowCompat.getInsetsController(it, view) } }
    val barsBefore = remember(bars) { bars?.isAppearanceLightStatusBars }
    DisposableEffect(bars) {
        onDispose { if (bars != null && barsBefore != null) bars.isAppearanceLightStatusBars = barsBefore }
    }
    val darkSymbols = headTint(head).content.luminance() < .5f
    SideEffect { bars?.isAppearanceLightStatusBars = if (wide) !colors.dark else darkSymbols }
}

/**
 * The step fixed at the top edge and under the status bar: ink by day, a muted grey at night so it does not glare; in a vehicle
 * the line's colour. Across it heads the column, one size [larger] while the column leaves the rows room for it.
 */
@Composable
internal fun StepHead(guidance: GuidanceScreen, larger: Boolean) {
    val head = guidance.guide.head
    val tint = headTint(head)
    val wide = guidance.wide
    val lead = remember(guidance.layout) {
        HeadLead { lead, large ->
            guidance.layout.headLead = lead
            guidance.layout.headLarge = large
        }
    }
    Column(Modifier.fillMaxWidth().onSizeChanged { guidance.layout.head = it.height }.onPlaced(lead::head).testTag("maneuver")) {
        // Across, where the offer had to drop its "Bleib in …", the head's second line says it instead; where the column gives way
        // for a message above font scale 1.3, the head keeps only its first line, closer to its top, and a break there drops its
        // sign for the words' room: the ink banner and the struck pill still say it.
        val offer = (guidance.guide.message as? GuidanceMessage.Offer)?.offer
        val shownMessage = wide && guidance.guide.message != null && !guidance.layout.timelineOpen
        val giveWay = if (shownMessage) guidance.layout.giveWay else OfferGiveWay.NONE
        Surface(shape = RectangleShape, color = tint.background, contentColor = tint.content, modifier = Modifier.fillMaxWidth()) {
            Column(
                Modifier.then(if (wide) Modifier else Modifier.statusBarsPadding()).padding(
                    start = 16.dp + guidance.startInset(),
                    end = 16.dp,
                    top = if (giveWay.headFirstLineOnly) 4.dp else 12.dp,
                    bottom = 14.dp
                ),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                val normal = Quervia.type.display.copy(fontWeight = FontWeight.Bold)
                val largerStyle = Quervia.type.displayWide.copy(fontWeight = FontWeight.Bold)
                // Across, a large line that would wrap takes a smaller step instead: two lines of it would cost the column a row.
                // A break's words beside the pill may go down to the size of the line below, which they then replace.
                val smaller = when {
                    !wide -> emptyList()
                    giveWay.headFirstLineOnly -> listOf(Quervia.type.headline, Quervia.type.headlineSmall, Quervia.type.time)
                    else -> listOf(Quervia.type.headline, Quervia.type.headlineSmall)
                }.map { it.copy(fontWeight = FontWeight.Bold) }
                val styles = (if (larger) listOf(largerStyle, normal) else listOf(normal)) + smaller
                Box(Modifier.onPlaced(lead::main)) { HeadMain(head, styles, sign = !giveWay.headFirstLineOnly) }
                if (!giveWay.headFirstLineOnly) {
                    Box(Modifier.onPlaced(lead::line)) {
                        HeadLine(
                            head,
                            short = wide && LocalDensity.current.fontScale >= LARGE_FONT,
                            instead = offer?.keep?.takeIf { giveWay.keepInHead },
                            firstLine = lead::firstLine
                        )
                    }
                }
            }
        }
        if (tint.edged) HorizontalDivider(color = Quervia.colors.edge)
    }
}

/** In a vehicle the colour and the line's number say enough; on foot and by bicycle the symbol tells how. */
private fun headGlyph(head: GuidanceTop): ImageVector? = when (head) {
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
    is GuidanceTop.Break -> null
}

/** The symbol and the large line of the head: the distance, the stage, or where the guidance stands. */
@Composable
private fun HeadMain(head: GuidanceTop, large: List<TextStyle>, sign: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        headGlyph(head)?.let { Icon(it, contentDescription = null, modifier = Modifier.size(40.dp)) }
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
            is GuidanceTop.Break -> BreakMain(head, large, sign)
        }
    }
}

/** The line below: the instruction, the destination reached, or the vehicle and its line; on a break [instead] where given. */
@Composable
private fun HeadLine(head: GuidanceTop, short: Boolean, instead: String?, firstLine: (Float) -> Unit) {
    val measured = { text: TextLayoutResult -> firstLine(if (text.lineCount > 0) text.getLineBottom(0) else 0f) }
    when (head) {
        is GuidanceTop.Break -> JoinedText(
            instead ?: if (short && head.cancelled) head.short else head.line,
            style = Quervia.type.time,
            fontWeight = FontWeight.Medium,
            onTextLayout = measured,
            modifier = Modifier.testTag("maneuverText")
        )
        // The pill reads out as the vehicle and its line, the text after it on its own.
        is GuidanceTop.Stage -> if (head.line.isNotEmpty()) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                head.ride?.let { HeadPill(it) }
                JoinedText(
                    head.line,
                    style = Quervia.type.time,
                    fontWeight = FontWeight.Medium,
                    onTextLayout = measured,
                    modifier = Modifier.testTag("maneuverText")
                )
            }
        }
        GuidanceTop.Waiting -> Unit
        is GuidanceTop.Arrived -> head.destination?.let {
            JoinedText(it, style = Quervia.type.time, fontWeight = FontWeight.Medium, onTextLayout = measured)
        }
        is GuidanceTop.Step -> Text(
            head.instruction,
            style = Quervia.type.time,
            fontWeight = FontWeight.Medium,
            onTextLayout = measured,
            modifier = Modifier.testTag("maneuverText")
        )
    }
}

/**
 * Below the head, rows on the surface instead of cards over the map: what comes then, and what the rider should know. Across, the
 * stops in the vehicle stand one below the other, in the [room] the other rows leave between head and foot. Upright the message
 * stands among the rows ([withMessage]); across it stands fixed below the head, outside the rows that scroll.
 */
@Composable
internal fun GuidanceRows(guidance: GuidanceScreen, room: Int, withMessage: Boolean) {
    val navigation = guidance.navigation
    val layout = guidance.layout
    val transit = navigation.transit
    val then = guidance.guide.then
    if (transit != null && navigation.connection != null) {
        if (!navigation.arrived) TransitRows(guidance, navigation.connection, transit, room)
    } else if (then.isNotEmpty()) {
        ThenRow(then.first())
        // Across the column has room for the way on: the following steps and the destination, as rows.
        if (guidance.wide && then.size > 1) {
            GuidanceRow { Text("Weiter, ab hier", style = Quervia.type.note, color = Quervia.colors.muted) }
            then.drop(1).forEach { ThenRow(it, lead = false) }
        }
    }
    if (guidance.guide.notificationsOff) {
        GuidanceRow {
            Text(
                "Benachrichtigungen sind aus: Die Navigation läuft auch bei ausgeschaltetem Bildschirm weiter, " +
                    "zeigt sich dann aber nicht in der Statusleiste.",
                style = Quervia.type.bodySmall,
                modifier = Modifier.testTag("notificationsOff")
            )
        }
    }
    if (withMessage) GuidanceMessageBlock(guidance, compact = false)
    // What keeps the guidance from working as it should is a warning: no position, off the route, no voice.
    guidance.guide.warnings.forEach { WarningRow(it, "navigationNotice") }
    if (layout.noPosition > 0) WarningRow("Gerade kein Standort.", "noPositionNotice")
}

/**
 * The rows of a connection on its way: the stage's row, and across the steps after it ("Danach"). Where room is short across, the
 * "Danach" rows go first, then the strip's second line.
 */
@Composable
private fun TransitRows(guidance: GuidanceScreen, connection: TransitConnection, transit: TransitProgress, room: Int) {
    val layout = guidance.layout
    val wide = guidance.wide
    Column {
        // Only the stage's row: the "Danach" rows below it give way before it does.
        // Without a notice in the row, none counts in it: a height from an earlier stage would let the rows come back too early.
        if (stageHoldNotice(connection, transit, guidance.navigation.offeredRide()) == null) SideEffect { layout.rowNotice = 0 }
        Column(Modifier.onSizeChanged { layout.firstRow = it.height }) {
            TransitStageRow(
                connection,
                transit,
                guidance.now,
                // The stops and the strip's second line may take all the room but the other rows': the steps after them give way first.
                StageRoom(
                    vertical = wide,
                    stopsRoom = room - (layout.rows - layout.stops - layout.later),
                    stopsHeight = { layout.stops = it },
                    detailRoom = if (wide) room - (layout.rows - layout.detail - layout.later) else Int.MAX_VALUE,
                    detailHeight = { layout.detail = it },
                    notice = NoticeForm(
                        short = wide && (LocalDensity.current.fontScale >= LARGE_FONT || layout.squeezed),
                        compact = wide && layout.squeezed,
                        height = { layout.rowNotice = it }
                    )
                ),
                offered = guidance.navigation.offeredRide()
            )
        }
        // With a ride ahead gone for sure the steps after it would not happen at their times: no "Danach" until a new connection.
        if (wide && transit.goneRide() == null) {
            transit.stage.laterFrom(connection)?.let { from ->
                WholeOrNothing(room - (layout.rows - layout.later), { layout.later = it }) {
                    LaterRows(laterSteps(connection, transit.times, from))
                }
            }
        }
    }
}

/**
 * The turn after the next one, however far ("Dann ↗ in 560 m halb rechts auf Heumarkt"), or the destination when no turn
 * follows; across the rows after it without "Dann".
 */
@Composable
private fun ThenRow(step: ThenStep, lead: Boolean = true) {
    GuidanceRow(Modifier.then(if (lead) Modifier.testTag("thenManeuver") else Modifier).semantics(mergeDescendants = true) {}) {
        if (lead) Text("Dann", style = Quervia.type.body, color = Quervia.colors.muted)
        Icon(Glyphs.turn(step.turn), contentDescription = null, modifier = Modifier.size(20.dp))
        Text(step.after, style = Quervia.type.body, fontWeight = FontWeight.Bold)
        Text(step.text, style = Quervia.type.body, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun WarningRow(text: String, tag: String) {
    GuidanceRow {
        Text(
            text,
            style = Quervia.type.bodySmall,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.testTag(tag)
        )
    }
}

/**
 * Where the head's first line of words ends, from the head's top: the bottom of the first line below the large one, or of the
 * large one where there is none, and of the large one itself. Across, a head that has to scroll keeps at least this much in view.
 */
private class HeadLead(private val report: (lead: Int, large: Int) -> Unit) {
    private var head: LayoutCoordinates? = null
    private var main: LayoutCoordinates? = null
    private var line: LayoutCoordinates? = null
    private var lineBottom = 0f

    fun head(at: LayoutCoordinates) {
        head = at
        update()
    }

    fun main(at: LayoutCoordinates) {
        main = at
        update()
    }

    fun line(at: LayoutCoordinates) {
        line = at
        update()
    }

    fun firstLine(bottom: Float) {
        lineBottom = bottom
    }

    private fun update() {
        val head = head?.takeIf { it.isAttached } ?: return
        val main = main?.takeIf { it.isAttached }
        val line = line?.takeIf { it.isAttached && it.size.height > 0 && lineBottom > 0f }
        val large = main?.let { head.localPositionOf(it, Offset(0f, it.size.height.toFloat())).y } ?: return
        val end = line?.let { head.localPositionOf(it, Offset(0f, lineBottom)).y } ?: large
        report(end.roundToInt(), large.roundToInt())
    }
}
