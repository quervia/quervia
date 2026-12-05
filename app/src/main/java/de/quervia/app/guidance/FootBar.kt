package de.quervia.app.guidance

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.quervia.app.transit.LineBand
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.bandPieceOfLegs
import de.quervia.app.transit.bandSpot
import de.quervia.app.ui.Glyphs
import de.quervia.app.ui.OpenMaps
import de.quervia.app.ui.inControl

/**
 * Fixed at the bottom edge, parted from the map by a hairline; with the course open the course's own line parts them. Across,
 * where a message needs the room, the [band] gives way; arrival and controls always stay.
 */
@Composable
internal fun FootBar(guidance: GuidanceScreen, band: Boolean) {
    val colors = OpenMaps.colors
    val layout = guidance.layout
    val connection = guidance.navigation.connection
    val transit = guidance.navigation.transit
    Surface(
        Modifier.fillMaxWidth().onSizeChanged { layout.foot = it.height },
        shape = RectangleShape,
        color = colors.surface,
        contentColor = colors.text
    ) {
        Column(Modifier.padding(start = guidance.startInset())) {
            if (!layout.timelineOpen) HorizontalDivider(color = colors.line)
            if (connection != null && transit != null && band) FootBand(guidance, connection, transit)
            FootRow(guidance)
        }
    }
}

/**
 * The line band of the whole connection with the rider on it, as in the list. A ride gone for sure is struck through on it and
 * what comes after dimmed, as long as no new connection is taken.
 */
@Composable
private fun FootBand(guidance: GuidanceScreen, connection: TransitConnection, transit: TransitProgress) {
    val gone = transit.goneRide()
    Box(
        Modifier.fillMaxWidth().onSizeChanged { guidance.layout.band = it.height }
            .padding(start = 16.dp, end = 16.dp, top = 12.dp).testTag("guidanceBand")
    ) {
        LineBand(
            connection,
            Modifier.fillMaxWidth(),
            connection.bandSpot(transit, guidance.now),
            gone = gone?.let { connection.bandPieceOfLegs().getOrNull(it) },
            goneText = transit.problem?.text
        )
    }
}

/** The time of arrival and the controls; the controls wrap below it rather than squeezing it into broken lines. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FootRow(guidance: GuidanceScreen) {
    val navigationBar = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    FlowRow(
        Modifier.fillMaxWidth().onSizeChanged { guidance.layout.controls = it.height }
            .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 12.dp + navigationBar),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(12.dp),
        itemVerticalAlignment = Alignment.CenterVertically
    ) {
        FootArrival(guidance.guide.foot)
        FootControls(guidance)
    }
}

/**
 * With a ride gone for sure there is no time of arrival to give until a new connection is taken. In two lines, about as high as
 * time and minutes and narrower, so the controls keep their place beside it.
 */
@Composable
private fun FootArrival(foot: GuidanceFoot) {
    val colors = OpenMaps.colors
    if (foot.arrival == null) {
        Column(Modifier.testTag("navigationArrival").clearAndSetSemantics { contentDescription = foot.arrivalSpoken }) {
            listOf("Ankunft", "offen").forEach {
                Text(it, style = OpenMaps.type.time, fontWeight = FontWeight.SemiBold, lineHeight = 22.sp, color = colors.muted)
            }
        }
    } else {
        Column {
            Text(
                foot.arrivalText!!,
                style = OpenMaps.type.headline,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.testTag("navigationArrival").semantics { contentDescription = foot.arrivalSpoken }
            )
            foot.remaining?.let {
                Text(it, style = OpenMaps.type.bodySmall, color = colors.muted, modifier = Modifier.testTag("navigationRemaining"))
            }
        }
    }
}

/** Four controls fit beside the time of arrival on a usual phone at 48 dp each, 8 dp apart; else they wrap below it. */
@Composable
private fun FootControls(guidance: GuidanceScreen) {
    val colors = OpenMaps.colors
    val foot = guidance.guide.foot
    val actions = guidance.actions
    // While a message stands with its own way to search again, the foot leaves out its own: the action once, and across arrival
    // and controls keep one row even at 1.3 times the font size.
    val messageInView = guidance.guide.message != null && !(guidance.wide && guidance.layout.timelineOpen)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (foot.timeline) TimelineButton(guidance.layout)
        if (foot.replan && !messageInView) {
            OutlinedIconButton(
                onClick = actions.replan,
                enabled = foot.replanEnabled,
                border = BorderStroke(1.dp, colors.control),
                modifier = Modifier.size(48.dp).testTag("replanTransit")
            ) {
                Icon(Glyphs.Replan, contentDescription = "Verbindung ab hier neu berechnen", tint = colors.text)
            }
        }
        MuteButton(actions.session)
        // Ending is no danger to warn of: a button with an edge like the others, not red.
        OutlinedButton(
            onClick = actions.stop,
            shape = RoundedCornerShape(24.dp),
            border = BorderStroke(1.dp, colors.control),
            contentPadding = PaddingValues(horizontal = if (guidance.wide) 10.dp else 18.dp),
            modifier = Modifier.height(48.dp).testTag("stopNavigation")
        ) {
            Text(foot.finish, style = OpenMaps.type.title.inControl(), fontWeight = FontWeight.SemiBold, color = colors.text)
        }
    }
}

/** Opens and closes the course of the connection. */
@Composable
private fun TimelineButton(layout: GuidanceLayout) {
    val colors = OpenMaps.colors
    val open = layout.timelineOpen
    OutlinedIconButton(
        onClick = { layout.timelineOpen = !layout.timelineOpen },
        border = BorderStroke(1.dp, if (open) colors.accent else colors.control),
        modifier = Modifier.size(48.dp).testTag("showTimeline").semantics { stateDescription = if (open) "Verlauf offen" else "Verlauf zu" }
    ) {
        Icon(
            Glyphs.Timeline,
            contentDescription = if (open) "Verlauf schließen" else "Verlauf der Verbindung zeigen",
            tint = if (open) colors.accent else colors.text
        )
    }
}

@Composable
private fun MuteButton(session: NavigationSession) {
    val colors = OpenMaps.colors
    val muted by session.muted.collectAsStateWithLifecycle()
    OutlinedIconButton(
        onClick = session::toggleMute,
        border = BorderStroke(1.dp, colors.control),
        modifier = Modifier.size(
            48.dp
        ).testTag("muteNavigation").semantics { stateDescription = if (muted) "Ansagen stumm" else "Ansagen an" }
    ) {
        Icon(
            if (muted) Glyphs.SpeakerOff else Glyphs.Speaker,
            contentDescription = if (muted) "Ansagen einschalten" else "Ansagen stummschalten",
            tint = colors.text
        )
    }
}
