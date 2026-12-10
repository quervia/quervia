package de.quervia.app.guidance

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import de.quervia.app.transit.LineState
import de.quervia.app.transit.TransitConnection
import de.quervia.app.ui.Quervia
import de.quervia.app.ui.inControl

/**
 * The offer below the head, on the surface: its label, the offered ride with when it leaves and whether the way there is enough,
 * the facts in muted lines, what stays as planned, when to set off; "Andere" opens the others found below it ([othersOpen]),
 * and an offer next to a trip that still runs can be put aside with "Alte behalten". [compact]: across where the offer would be
 * cut short, the label joins the ride's line, "Alte behalten" the last line, and the spacing tightens, so the whole offer stands
 * above its buttons. Where even that does not hold it at a large font, it drops [dropped] lines from the bottom: first "Bleib in
 * …", where the head says it instead ([keepToHead]), then "an … · … später", which the foot carries; never the departure.
 */
@Composable
internal fun OfferPanel(
    offer: OfferView,
    othersOpen: Boolean,
    adopt: (TransitConnection) -> Unit,
    dismiss: () -> Unit,
    compact: Boolean = false,
    dropped: Int = 0,
    keepToHead: Boolean = false
) {
    val colors = Quervia.colors
    GuidanceBlock(Modifier.testTag("replanOffer")) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = if (compact) 6.dp else 10.dp),
            verticalArrangement = Arrangement.spacedBy(if (compact) 1.dp else 3.dp)
        ) {
            if (compact) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OfferLabel(offer)
                    OfferDeparture(offer)
                }
            } else {
                OfferLabel(offer)
                OfferDeparture(offer)
            }
            OfferFacts(offer, othersOpen, adopt, dismiss, compact, dropped, keepToHead)
        }
    }
}

/**
 * Below the departure: where it leaves, what it costs, what stays, when to set off, the others while open, and "Alte behalten".
 * Across where the offer is cut short ([compact]), "Alte behalten" stands at the end of the last line, where it fits beside it.
 */
@Composable
private fun OfferFacts(
    offer: OfferView,
    othersOpen: Boolean,
    adopt: (TransitConnection) -> Unit,
    dismiss: () -> Unit,
    compact: Boolean,
    dropped: Int,
    keepToHead: Boolean
) {
    val colors = Quervia.colors
    val keepOld: @Composable () -> Unit = {
        TextButton(onClick = dismiss, modifier = Modifier.testTag("dismissReplan")) { Text("Alte behalten", color = colors.text) }
    }
    val trailing = keepOld.takeIf { offer.keepOld && compact }
    val keep = offer.keep.takeIf { dropped < 1 || !keepToHead }
    val cost = dropped < 2
    val last = offer.lastLine(keep, cost)
    offer.where?.let {
        EndingWith(trailing.takeIf { last == OfferLine.Where }) {
            Text(it, style = Quervia.type.bodySmall, color = colors.muted, modifier = Modifier.testTag("offerWhere"))
        }
    } ?: trailing.takeIf { last == OfferLine.Where }?.invoke()
    if (cost) EndingWith(trailing.takeIf { last == OfferLine.Cost }) { OfferCost(offer) }
    keep?.let {
        EndingWith(trailing.takeIf { last == OfferLine.Keep }) {
            Text(it, style = Quervia.type.bodySmall, color = colors.muted, modifier = Modifier.testTag("offerKeep"))
        }
    }
    offer.leaveBy?.let {
        EndingWith(trailing.takeIf { last == OfferLine.LeaveBy }) {
            Text(it, style = Quervia.type.bodySmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.testTag("offerLeaveBy"))
        }
    }
    if (othersOpen) offer.others.forEach { ReplanOption(it, adopt) }
    if (offer.keepOld && !compact) keepOld()
}

/** [content], with [trailing] after it on the same line where it fits beside it, else below it. */
@Composable
private fun EndingWith(trailing: (@Composable () -> Unit)?, content: @Composable () -> Unit) {
    if (trailing == null) {
        content()
    } else {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
            content()
            trailing()
        }
    }
}

@Composable
private fun OfferLabel(offer: OfferView) {
    Text(offer.label, style = Quervia.type.label, color = Quervia.colors.muted, modifier = Modifier.testTag("offerLabel"))
}

/**
 * The offered ride's pill, when it leaves as the largest text, and the state at the right edge; where the line holds no more
 * (large fonts), the state goes below it, so the time stands whole.
 */
@Composable
private fun OfferDeparture(offer: OfferView) {
    FlowRow(
        Modifier.fillMaxWidth().testTag("offerDeparture").semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        itemVerticalAlignment = Alignment.CenterVertically
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            offer.ride?.let { RidePill(it, LineState.OFFERED) }
            Text(
                offer.countdown ?: "Zu Fuß",
                style = Quervia.type.headlineSmall,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                modifier = Modifier.testTag("offerCountdown")
            )
        }
        offer.tight?.let { Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) { StripState(it) } }
    }
}

/** "an 11:05 · 11 Min. später · dann [RB48]": the further new rides as offered pills. */
@Composable
private fun OfferCost(offer: OfferView) {
    FlowRow(
        Modifier.testTag("offerCost").semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        itemVerticalAlignment = Alignment.CenterVertically
    ) {
        Text(offer.cost, style = Quervia.type.bodySmall, color = Quervia.colors.muted)
        if (offer.then.isNotEmpty()) {
            Text("${DOT.trim()} dann", style = Quervia.type.bodySmall, color = Quervia.colors.muted)
            offer.then.forEach { RidePill(it, LineState.OFFERED) }
        }
    }
}

/** A break with nothing found to replace it: why, above "Erneut suchen" and "Beenden". */
@Composable
internal fun StrandedPanel(failure: String) {
    GuidanceRow {
        Text(failure, style = Quervia.type.body, fontWeight = FontWeight.SemiBold, modifier = Modifier.testTag("replanFailure"))
    }
}

/** At the thumb, above the band: "‹Linie› nehmen", the screen's one filled button, and "Andere" with an edge. */
@Composable
internal fun OfferButtons(offer: OfferView, guidance: GuidanceScreen) {
    val layout = guidance.layout
    ThumbButtons(
        main = offer.take,
        mainTag = "takeOffer",
        onMain = {
            layout.closeOthers()
            guidance.actions.session.takeOffer()
        },
        side = "Andere",
        sideTag = "otherOffers",
        sideEnabled = offer.others.isNotEmpty(),
        sideState = if (layout.othersOpen(offer)) "offen" else "zu",
        onSide = { layout.toggleOthers(offer) }
    )
}

/** With nothing found: "Erneut suchen" and "Beenden". */
@Composable
internal fun StrandedButtons(guidance: GuidanceScreen) {
    ThumbButtons(
        main = "Erneut suchen",
        mainTag = "replanConnection",
        onMain = { guidance.actions.session.searchAgain() },
        side = "Beenden",
        sideTag = "strandedStop",
        sideEnabled = true,
        onSide = guidance.actions.stop
    )
}

@Composable
private fun ThumbButtons(
    main: String,
    mainTag: String,
    onMain: () -> Unit,
    side: String,
    sideTag: String,
    sideEnabled: Boolean,
    sideState: String? = null,
    onSide: () -> Unit
) {
    val colors = Quervia.colors
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Button(
            onClick = onMain,
            shape = RoundedCornerShape(28.dp),
            colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = colors.onAccent),
            modifier = Modifier.weight(1f).heightIn(min = 56.dp).testTag(mainTag)
        ) { Text(main, style = Quervia.type.title.inControl(), fontWeight = FontWeight.SemiBold, maxLines = 1) }
        OutlinedButton(
            onClick = onSide,
            enabled = sideEnabled,
            shape = RoundedCornerShape(28.dp),
            border = BorderStroke(1.dp, colors.edgeOf(sideEnabled)),
            modifier = Modifier.heightIn(min = 56.dp).testTag(sideTag)
                .then(if (sideState != null) Modifier.semantics { stateDescription = sideState } else Modifier)
        ) {
            val label = colors.labelOf(sideEnabled)
            Text(side, style = Quervia.type.title.inControl(), fontWeight = FontWeight.SemiBold, color = label, maxLines = 1)
        }
    }
}
