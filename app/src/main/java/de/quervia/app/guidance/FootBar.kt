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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.quervia.app.transit.LineBand
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.bandPieceOfLegs
import de.quervia.app.transit.bandSpot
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
            // The decision on an offer stands at the thumb, above the band.
            val message = guidance.guide.message
            // Across, where the column has to give way for an open offer, the band turns compact and last goes until it is decided.
            val giveWay = if (guidance.wide && message is GuidanceMessage.Offer) layout.giveWay else OfferGiveWay.NONE
            when (message) {
                is GuidanceMessage.Offer -> OfferButtons(message.offer, guidance)
                is GuidanceMessage.Stranded -> StrandedButtons(guidance)
                else -> Unit
            }
            if (connection != null && transit != null && !giveWay.bandGone) {
                FootBand(guidance, connection, transit, compact = giveWay.bandCompact)
            }
            FootRow(guidance)
        }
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
 * The time of arrival and the three controls, in one row of the same height in every state: the arrival never wraps, its phrase
 * is shortened instead. Where the time or its phrase would not stand whole beside the controls' words (large fonts), the words
 * give way and the signs stay.
 */
@Composable
private fun FootRow(guidance: GuidanceScreen) {
    val navigationBar = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val foot = guidance.guide.foot
    val density = LocalDensity.current
    val short = guidance.wide || density.fontScale >= LARGE_FONT
    val measurer = rememberTextMeasurer(cacheSize = 0)
    val headline = Quervia.type.headline.copy(fontWeight = FontWeight.Bold)
    val open = Quervia.type.time.copy(fontWeight = FontWeight.SemiBold)
    val note = Quervia.type.note
    val small = Quervia.type.bodySmall
    BoxWithConstraints(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp + navigationBar)
    ) {
        // Measured as text, not as a composed copy of the controls, which tests and TalkBack would find a second time. Measured
        // for the widest time and word the foot can show, so the controls do not move when the minute or the state changes.
        // Above 1.3 also for the widest short phrase below the time ("noch 30 Min."), so it is never cut short beside the words.
        val room = constraints.maxWidth
        val phrases = if (density.fontScale > LARGE_FONT) SHORT_PHRASES else emptyList()
        val withWords = remember(measurer, density, room, headline, open, note, small, phrases) {
            with(density) {
                val times = ('0'..'9').map { "$it$it:$it$it" to headline } + OPEN_ARRIVAL.map { it to open } +
                    phrases.flatMap { shape -> ('0'..'9').map { shape.replace('0', it) to small } }
                val time = times.maxOf { (text, style) -> measurer.measure(text, style, maxLines = 1).size.width }
                val worded = listOf(listOf(FINISH, DONE), listOf(SOUND), listOf(STEPS)).sumOf { choices ->
                    val word = choices.maxOf { measurer.measure(it, note, maxLines = 1).size.width }
                    maxOf(CONTROL_WORDED.roundToPx(), maxOf(CONTROL_SIGN.roundToPx(), word) + CONTROL_PADDING.roundToPx() * 2)
                }
                time + worded <= room
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                // Holds the height of a time with its phrase, so a state without the phrase or "Ankunft offen" does not move the foot.
                Column(Modifier.alpha(0f).clearAndSetSemantics {}) {
                    Text("00:00", style = Quervia.type.headline, fontWeight = FontWeight.Bold, maxLines = 1)
                    Text(" ", style = Quervia.type.bodySmall, maxLines = 1)
                }
                FootArrival(foot, short)
            }
            FootControls(guidance, withWords)
        }
    }
}

/**
 * The time of arrival with one phrase below it: what remains, with a delay first. Where room is short (across, large fonts) the
 * phrase is the short one. With a ride gone for sure there is no time to give until a new connection is taken: "Ankunft offen"
 * in two lines, about as high.
 */
@Composable
private fun FootArrival(foot: GuidanceFoot, short: Boolean) {
    val colors = Quervia.colors
    if (foot.arrival == null) {
        Column(Modifier.testTag("navigationArrival").clearAndSetSemantics { contentDescription = foot.arrivalSpoken }) {
            OPEN_ARRIVAL.forEach {
                Text(
                    it,
                    style = Quervia.type.time,
                    fontWeight = FontWeight.SemiBold,
                    lineHeight = 22.sp,
                    color = colors.muted
                )
            }
        }
    } else {
        Column {
            Text(
                foot.arrivalText!!,
                style = Quervia.type.headline,
                fontWeight = FontWeight.Bold,
                // An offer not taken yet: its arrival muted, as not yet the rider's.
                color = if (foot.offered) colors.muted else colors.text,
                maxLines = 1,
                modifier = Modifier.testTag("navigationArrival").semantics { contentDescription = foot.arrivalSpoken }
            )
            (if (short) foot.remainingShort else foot.remaining)?.let {
                Text(
                    it,
                    style = Quervia.type.bodySmall,
                    color = colors.muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("navigationRemaining")
                )
            }
        }
    }
}

/**
 * "Beenden", "Ton" and "Schritte": each a sign with its word below, in the same places in every state. Without [withWords] only the
 * signs stand; the word is then the control's name.
 */
@Composable
private fun FootControls(guidance: GuidanceScreen, withWords: Boolean) {
    val foot = guidance.guide.foot
    val layout = guidance.layout
    val session = guidance.actions.session
    val muted by session.muted.collectAsStateWithLifecycle()
    val open = layout.timelineOpen
    Row(verticalAlignment = Alignment.CenterVertically) {
        FootControl(foot.finish, "stopNavigation", withWords, onClick = guidance.actions.stop) { StopSquare(it) }
        FootControl(
            SOUND,
            "muteNavigation",
            withWords,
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
            withWords,
            said = if (open) "Schritte schließen" else "Schritte zeigen",
            state = if (open) "Schritte offen" else "Schritte zu",
            onClick = { layout.timelineOpen = !open }
        ) { Icon(Glyphs.Timeline, contentDescription = null, tint = it, modifier = Modifier.size(CONTROL_SIGN)) }
    }
}

/**
 * A control of the foot: its sign over its [word] (or the sign alone, without [withWord]), at least 48 dp each way; [said] and
 * [state] for TalkBack where needed.
 */
@Composable
private fun FootControl(
    word: String,
    tag: String,
    withWord: Boolean,
    said: String? = null,
    state: String? = null,
    onClick: () -> Unit,
    sign: @Composable (Color) -> Unit
) {
    val colors = Quervia.colors
    Column(
        Modifier.testTag(tag).clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) {
                (said ?: word.takeUnless { withWord })?.let { contentDescription = it }
                state?.let { stateDescription = it }
            }
            .widthIn(min = if (withWord) CONTROL_WORDED else CONTROL_BARE).heightIn(min = 48.dp)
            .padding(horizontal = CONTROL_PADDING, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        sign(colors.text)
        if (withWord) Text(word, style = Quervia.type.note, color = colors.text, maxLines = 1, modifier = Modifier.padding(top = 2.dp))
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
private val OPEN_ARRIVAL = listOf("Ankunft", "offen")

/** The widest forms of the short phrase below the arrival: what remains, a delay at the destination, an offer's old arrival. */
private val SHORT_PHRASES = listOf("noch 000 Min.", "00${NBSP}Min. später", "statt 00:00")

private val CONTROL_WORDED = 64.dp
private val CONTROL_BARE = 56.dp
private val CONTROL_PADDING = 4.dp
private val CONTROL_SIGN = 24.dp

/** From this font scale on the phrase below the arrival is the short one. */
internal const val LARGE_FONT = 1.3f
