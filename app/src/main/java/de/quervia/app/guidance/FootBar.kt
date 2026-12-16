package de.quervia.app.guidance

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.quervia.app.transit.LineBand
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.bandPieceOfLegs
import de.quervia.app.transit.bandSpot
import de.quervia.app.ui.FittingText
import de.quervia.app.ui.Glyphs
import de.quervia.app.ui.Quervia

/**
 * Fixed at the bottom edge, parted from the map by a hairline; with the course open the course's own line parts them. The band,
 * arrival and controls stand in every state, upright and across; only across above font scale 1.3, where an open offer does not
 * fit otherwise, the band goes until the offer is decided.
 */
@Composable
internal fun FootBar(guidance: GuidanceScreen) {
    val colors = Quervia.colors
    val layout = guidance.layout
    val connection = guidance.navigation.connection
    val transit = guidance.navigation.transit
    Surface(
        Modifier.fillMaxWidth().onSizeChanged { layout.foot = it.height }.testTag("guidanceFoot"),
        shape = RectangleShape,
        color = colors.surface,
        contentColor = colors.text
    ) {
        Column(Modifier.padding(start = guidance.startInset())) {
            if (!layout.timelineOpen) HorizontalDivider(color = colors.line)
            val message = guidance.guide.message
            ThumbDecision(guidance, message)
            // Across, where the column has to give way for a message, the band turns compact; above font scale 1.3 it may go
            // while the message stands, which is whole and never scrolls. The head's struck pill still shows a ride gone. It
            // turns compact as well before the departure strip's second line gives way.
            val giveWay = if (guidance.wide && message != null && !layout.timelineOpen) layout.giveWay else OfferGiveWay.NONE
            if (connection != null && transit != null && !giveWay.bandGone) {
                val forStrip = layout.strip.gaveUp(guidance.stripKey()) >= StripGiveWay.BAND_COMPACT
                FootBand(guidance, connection, transit, compact = giveWay.bandCompact || forStrip)
            }
            FootRow(guidance)
        }
    }
}

/** The decision on an offer, a dead end or, upright, a delay, at the thumb above the band. */
@Composable
private fun ThumbDecision(guidance: GuidanceScreen, message: GuidanceMessage?) {
    when (message) {
        is GuidanceMessage.Offer -> OfferButtons(message.offer, guidance)
        is GuidanceMessage.Stranded -> StrandedButtons(guidance)
        // Across it stays the last row of the column, right above the foot.
        is GuidanceMessage.Delay -> if (!guidance.wide && !guidance.layout.timelineOpen) DelayButton(guidance.actions.replan)
        else -> Unit
    }
}

/**
 * The line band of the whole connection with the rider on it, as in the list. A ride gone for sure is struck through on it and
 * what comes after dimmed, as long as no new connection is taken. [compact]: one line, without the marker of the rider above it.
 */
@Composable
private fun FootBand(guidance: GuidanceScreen, connection: TransitConnection, transit: TransitProgress, compact: Boolean) {
    val gone = transit.goneRide()
    Box(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp).testTag("guidanceBand")
    ) {
        LineBand(
            connection,
            Modifier.fillMaxWidth(),
            connection.bandSpot(transit, guidance.now).takeIf { !compact },
            gone = gone?.let { connection.bandPieceOfLegs().getOrNull(it) },
            goneText = transit.problem?.text,
            kept = guidance.navigation.replan?.takeIf { it.pending }?.replaced?.trips,
            goneCancelled = transit.problem?.cancelled == true
        )
    }
}

/**
 * The time of arrival and the three controls in one row. The controls keep their words at every font scale; the arrival takes
 * the room beside them, at least [FOOT_GAP] from the first control, so its phrase never reads as one line with "Beenden".
 */
@Composable
private fun FootRow(guidance: GuidanceScreen) {
    val navigationBar = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val foot = guidance.guide.foot
    val density = LocalDensity.current
    val short = guidance.wide || density.fontScale >= LARGE_FONT
    val measurer = rememberTextMeasurer()
    val note = Quervia.type.note
    val time = Quervia.type.time.copy(fontWeight = FontWeight.Bold)
    val open = Quervia.type.bodySmall
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // Where the phrase below the arrival would lose a part, or the time at its smallest size or "Ankunft offen" would not
        // stand whole, the controls first move together, down to 8 dp between their words, and only for the time give up their
        // padding: the time never breaks and the words stay.
        val controls = with(density) {
            ControlFit.entries.associateWith { each ->
                listOf(foot.finish, SOUND, STEPS).sumOf { word ->
                    val wordWidth = measurer.measure(word, note, density = density.upToLargeFont()).size.width
                    maxOf(each.least.roundToPx(), wordWidth + 2 * each.padding.roundToPx())
                } + ROW_PADDING.roundToPx() + FOOT_GAP.roundToPx()
            }
        }
        val timeWidth = (foot.arrivalText?.let { measurer.measure(it, time) } ?: measurer.measure(OPEN_ARRIVAL, open)).size.width
        val phraseWidth = foot.remainingChoices(short).firstOrNull()
            ?.let { measurer.measure(it, open, density = density.upToLargeFont(), softWrap = false).size.width } ?: 0
        val room = { each: ControlFit -> constraints.maxWidth - controls.getValue(each) }
        val fit = when {
            room(ControlFit.USUAL) >= maxOf(timeWidth, phraseWidth) -> ControlFit.USUAL
            room(ControlFit.TIGHT) >= timeWidth -> ControlFit.TIGHT
            else -> ControlFit.BARE
        }
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp + navigationBar),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(Modifier.weight(1f).padding(end = FOOT_GAP)) {
                // Holds the height of a time with its phrase, so a state without the phrase or "Ankunft offen" does not move the
                // foot.
                Column(Modifier.alpha(0f).clearAndSetSemantics {}) {
                    Text("00:00", style = Quervia.type.headline, fontWeight = FontWeight.Bold, maxLines = 1)
                    Text(" ", style = Quervia.type.bodySmall, maxLines = 1)
                }
                FootArrival(foot, short)
            }
            FootControls(guidance, fit)
        }
    }
}

/** How close the three controls stand: [least] wide each, with [padding] at both sides of the word. */
private enum class ControlFit(val least: Dp, val padding: Dp) {
    USUAL(CONTROL_WIDTH, CONTROL_PADDING),

    /** Together, 8 dp between their words. */
    TIGHT(CONTROL_LEAST, CONTROL_PADDING),

    /** Without padding, only for the time. */
    BARE(CONTROL_LEAST, 0.dp)
}

/**
 * The time of arrival with one phrase below it: what remains, with a delay first. Where room is short (across, large fonts) the
 * phrase is the short one. With a ride gone for sure there is no time to give until a new connection is taken: "Ankunft offen"
 * on one line, set as the phrase.
 */
@Composable
private fun FootArrival(foot: GuidanceFoot, short: Boolean) {
    val colors = Quervia.colors
    if (foot.arrival == null) {
        Text(
            OPEN_ARRIVAL,
            style = Quervia.type.bodySmall,
            color = colors.muted,
            maxLines = 1,
            modifier = Modifier.testTag("navigationArrival").semantics { contentDescription = foot.arrivalSpoken }
        )
    } else {
        Column {
            // An offer not taken yet: its arrival muted, as not yet the rider's.
            val color = if (foot.offered) colors.muted else colors.text
            // The time stays whole in one line: at large fonts beside the controls' words it takes a smaller size.
            FittingText(
                foot.arrivalText!!,
                listOf(Quervia.type.headline, Quervia.type.headlineSmall, Quervia.type.time).map {
                    it.copy(fontWeight = FontWeight.Bold, color = color)
                },
                Modifier.testTag("navigationArrival").semantics { contentDescription = foot.arrivalSpoken },
                oneLine = true
            )
            foot.remainingChoices(short).takeIf { it.isNotEmpty() }?.let { FootRemaining(it, foot.remaining ?: it.first()) }
        }
    }
}

/**
 * The phrase below the time, in one line: like the controls' words it grows with the system font only up to [LARGE_FONT]. The
 * first of [choices] that fits stands; where none fits, the next smaller size is tried, and at the smallest the last choice
 * stands. TalkBack hears [said].
 */
@Composable
private fun FootRemaining(choices: List<String>, said: String) {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current.upToLargeFont()
    BoxWithConstraints {
        val room = constraints.maxWidth
        val styles = listOf(Quervia.type.bodySmall, Quervia.type.note, Quervia.type.label)
        val (text, style) = remember(choices, room, styles, density) {
            styles.firstNotNullOfOrNull { style ->
                choices.firstOrNull { measurer.measure(it, style, density = density, softWrap = false).size.width <= room }
                    ?.let { it to style }
            } ?: (choices.last() to styles.last())
        }
        CompositionLocalProvider(LocalDensity provides density) {
            Text(
                text,
                style = style,
                color = Quervia.colors.muted,
                maxLines = 1,
                softWrap = false,
                // TalkBack hears the whole phrase, also where the line keeps only its short form or the layout is short.
                modifier = Modifier.testTag("navigationRemaining").semantics { contentDescription = said }
            )
        }
    }
}

/** "Beenden", "Ton" and "Schritte": each a sign with its word below, in the same places in every state. */
@Composable
private fun FootControls(guidance: GuidanceScreen, fit: ControlFit) {
    val foot = guidance.guide.foot
    val layout = guidance.layout
    val session = guidance.actions.session
    val muted by session.muted.collectAsStateWithLifecycle()
    val open = layout.timelineOpen
    Row(verticalAlignment = Alignment.CenterVertically) {
        FootControl(foot.finish, "stopNavigation", fit, onClick = guidance.actions.stop) { StopSquare(it) }
        FootControl(
            SOUND,
            "muteNavigation",
            fit,
            // The visible word leads the name, so voice control finds it by what it shows.
            said = if (muted) "Ton, Ansagen einschalten" else "Ton, Ansagen stummschalten",
            state = if (muted) "Ansagen stumm" else "Ansagen an",
            onClick = session::toggleMute
        ) {
            Icon(
                if (muted) Glyphs.SpeakerOff else Glyphs.Speaker,
                contentDescription = null,
                tint = it,
                modifier = Modifier.size(CONTROL_SIGN)
            )
        }
        FootControl(
            STEPS,
            "showTimeline",
            fit,
            said = if (open) "Schritte schließen" else "Schritte zeigen",
            state = if (open) "Schritte offen" else "Schritte zu",
            onClick = { layout.timelineOpen = !open }
        ) { Icon(Glyphs.Timeline, contentDescription = null, tint = it, modifier = Modifier.size(CONTROL_SIGN)) }
    }
}

/**
 * A control of the foot: its sign over its [word], at least 48 dp each way; [said] and [state] for TalkBack where needed. The word
 * grows with the system font only up to [LARGE_FONT], as the system's own bars do, so the three stay beside the arrival.
 */
@Composable
private fun FootControl(
    word: String,
    tag: String,
    fit: ControlFit,
    said: String? = null,
    state: String? = null,
    onClick: () -> Unit,
    sign: @Composable (Color) -> Unit
) {
    val colors = Quervia.colors
    val density = LocalDensity.current.upToLargeFont()
    Column(
        Modifier.testTag(tag).clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) {
                said?.let { contentDescription = it }
                state?.let { stateDescription = it }
            }
            .widthIn(min = fit.least).heightIn(min = CONTROL_LEAST)
            .padding(horizontal = fit.padding, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        sign(colors.text)
        CompositionLocalProvider(LocalDensity provides density) {
            Text(word, style = Quervia.type.note, color = colors.text, maxLines = 1, modifier = Modifier.padding(top = 2.dp))
        }
    }
}

/** The sign of "Beenden": a filled square with rounded corners, as the stop of a player. */
@Composable
private fun StopSquare(color: Color) {
    Box(Modifier.size(CONTROL_SIGN), contentAlignment = Alignment.Center) {
        Box(Modifier.size(15.dp).background(color, RoundedCornerShape(3.dp)))
    }
}

private const val SOUND = "Ton"
private const val STEPS = "Schritte"
private const val OPEN_ARRIVAL = "Ankunft offen"

private val CONTROL_WIDTH = 64.dp
private val CONTROL_PADDING = 4.dp

/** The least a finger needs, each way. */
private val CONTROL_LEAST = 48.dp

/** Between the arrival with its phrase and the first control. */
private val FOOT_GAP = 16.dp

/** The foot row's padding at its start and end. */
private val ROW_PADDING = 24.dp
private val CONTROL_SIGN = 24.dp

/** From this font scale on the phrase below the arrival is the short one. */
internal const val LARGE_FONT = 1.3f

/** This density with the system font grown at most to [LARGE_FONT]: for short labels in bars, as the system's own bars do. */
internal fun Density.upToLargeFont() = Density(density, minOf(fontScale, LARGE_FONT))
