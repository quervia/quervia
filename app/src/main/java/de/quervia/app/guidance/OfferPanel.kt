package de.quervia.app.guidance

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import de.quervia.app.transit.LineState
import de.quervia.app.transit.TransitConnection
import de.quervia.app.ui.CutRow
import de.quervia.app.ui.JoinedText
import de.quervia.app.ui.Quervia
import de.quervia.app.ui.SEP

/**
 * The offer below the head, on the surface: its label, the offered ride with when it leaves and whether the way there is enough,
 * the facts in muted lines, what stays as planned, when to set off; "Andere" opens the others found below it ([othersOpen]),
 * and an offer next to a trip that still runs can be put aside with "Alte behalten". [compact]: across where the offer would be
 * cut short, the label joins the ride's line, "Alte behalten" the last line, and the spacing tightens, so the whole offer stands
 * above its buttons. Where even that does not hold it at a large font, it gives up what [giveWay] says: lines from the bottom,
 * and above font scale 1.3 its label where that would wrap its first line; never its first line or its departure.
 */
@Composable
internal fun OfferPanel(
    offer: OfferView,
    othersOpen: Boolean,
    adopt: (TransitConnection) -> Unit,
    dismiss: () -> Unit,
    compact: Boolean = false,
    giveWay: OfferGiveWay = OfferGiveWay.NONE
) {
    val colors = Quervia.colors
    GuidanceBlock(Modifier.testTag("replanOffer")) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = if (compact) 6.dp else 10.dp),
            verticalArrangement = Arrangement.spacedBy(if (compact) 1.dp else 3.dp)
        ) {
            if (compact) {
                // The verdict stays on the ride's line: where both do not fit beside the label, the dashed pill says it alone.
                LabelBeside(labelMayGo = true, label = { OfferLabel(offer) }) { OfferDeparture(offer) }
            } else {
                OfferLabel(offer)
                OfferDeparture(offer)
            }
            OfferFacts(offer, othersOpen, adopt, dismiss, compact, giveWay)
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
    giveWay: OfferGiveWay
) {
    val colors = Quervia.colors
    val keepOld: @Composable () -> Unit = {
        TextButton(onClick = dismiss, modifier = Modifier.testTag("dismissReplan")) { Text("Alte behalten", color = colors.text) }
    }
    val trailing = keepOld.takeIf { offer.keepOld && compact }
    val keep = offer.keep.takeIf { giveWay.keepShown }
    val cost = giveWay.costShown
    val leaveBy = offer.leaveBy.takeIf { !giveWay.factsDropped }
    val last = offer.lastLine(keep, cost, leaveBy != null)
    // Across, where the message scrolls, a line its end would cut is not drawn until scrolled to.
    offer.place?.takeIf { it.text != null }?.let {
        CutRow {
            EndingWith(trailing.takeIf { last == OfferLine.Where }) {
                // Short of height, the walk there, and last how the ride runs, stay only on a line the stop leaves room on.
                val (stop, rest) = it.parts(giveWay, button = trailing != null && last == OfferLine.Where)
                JoinedText(
                    stop.orEmpty(),
                    style = Quervia.type.bodySmall,
                    color = colors.muted,
                    spare = rest,
                    // What the line gives up of how the ride runs is still read out.
                    modifier = Modifier.testTag("offerWhere").then(
                        if (giveWay.stateMayGo) Modifier.semantics { contentDescription = it.text.orEmpty() } else Modifier
                    )
                )
            }
        }
    } ?: trailing.takeIf { last == OfferLine.Where }?.invoke()
    if (cost) CutRow { EndingWith(trailing.takeIf { last == OfferLine.Cost }) { OfferCost(offer) } }
    keep?.let {
        CutRow {
            EndingWith(trailing.takeIf { last == OfferLine.Keep }) {
                JoinedText(it, style = Quervia.type.bodySmall, color = colors.muted, modifier = Modifier.testTag("offerKeep"))
            }
        }
    }
    leaveBy?.let {
        CutRow {
            EndingWith(trailing.takeIf { last == OfferLine.LeaveBy }) {
                JoinedText(
                    it,
                    style = Quervia.type.bodySmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.testTag("offerLeaveBy")
                )
            }
        }
    }
    if (othersOpen) offer.others.forEach { CutRow { ReplanOption(it, adopt) } }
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
    JoinedText(offer.label, style = Quervia.type.label, color = Quervia.colors.muted, modifier = Modifier.testTag("offerLabel"))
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

/**
 * "an 11:05 · 11 Min. später · dann [RB48]": the further new rides as offered pills. "dann" and its pills never part: beside the
 * cost where all of it fits one line, else on a line of their own below it, without the dot.
 */
@Composable
private fun OfferCost(offer: OfferView) {
    val muted = Quervia.colors.muted
    val small = Quervia.type.bodySmall
    val tagged = Modifier.testTag("offerCost").semantics(mergeDescendants = true) {}
    if (offer.then.isEmpty()) {
        JoinedText(offer.cost, tagged, style = small, color = muted)
        return
    }
    Layout(
        content = {
            JoinedText(offer.cost, style = small, color = muted)
            // The joint as JoinedText sets it between the facts, spaces included, so both dots of the line stand alike.
            Text(SEP, style = small, color = muted, modifier = Modifier.testTag("offerThenJoint").clearAndSetSemantics {})
            // "dann" holds on to the first pill; further pills wrap after it where the line is too short.
            FlowRow(
                Modifier.testTag("offerThen"),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("dann", style = small, color = muted)
                    RidePill(offer.then.first(), LineState.OFFERED)
                }
                offer.then.drop(1).forEach { RidePill(it, LineState.OFFERED) }
            }
        },
        modifier = tagged
    ) { measurables, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val (cost, dot, then) = measurables.map { it.measure(loose) }
        val thenWidth = measurables[2].maxIntrinsicWidth(constraints.maxHeight)
        val beside = measurables[0].maxIntrinsicWidth(constraints.maxHeight) + dot.width + thenWidth <= constraints.maxWidth
        val height = if (beside) maxOf(cost.height, then.height) else cost.height + then.height
        layout(if (beside) cost.width + dot.width + then.width else constraints.maxWidth, height) {
            if (beside) {
                cost.placeRelative(0, (height - cost.height) / 2)
                dot.placeRelative(cost.width, (height - dot.height) / 2)
                then.placeRelative(cost.width + dot.width, (height - then.height) / 2)
            } else {
                cost.placeRelative(0, 0)
                then.placeRelative(0, cost.height)
            }
        }
    }
}

/** A break with nothing found to replace it: why, above "Erneut suchen" and "Andere Wege". */
@Composable
internal fun StrandedPanel(failure: String, compact: Boolean = false) {
    GuidanceRow(compact = compact) {
        Text(failure, style = Quervia.type.body, fontWeight = FontWeight.SemiBold, modifier = Modifier.testTag("replanFailure"))
    }
}

/** At the thumb, above the band: "‹Linie› nehmen", the screen's one filled button, and "Andere" with an edge. */
@Composable
internal fun OfferButtons(offer: OfferView, guidance: GuidanceScreen) {
    val layout = guidance.layout
    ThumbButtons(
        main = offer.take,
        short = offer.takeShort,
        mainTag = "takeOffer",
        onMain = {
            layout.closeOthers()
            guidance.actions.session.takeOffer()
        },
        side = "Andere",
        sideTag = "otherOffers",
        sideEnabled = offer.others.isNotEmpty(),
        sideState = if (layout.othersOpen(offer)) "offen" else "zu",
        neverStacked = guidance.wide && layout.giveWay.buttonsBeside,
        onSide = { layout.toggleOthers(offer) }
    )
}

/** The one label for leaving transit for bicycle or car, wherever the guidance offers it. */
internal const val OTHER_WAYS = "Andere Wege"

/**
 * With nothing found: "Erneut suchen", and "Andere Wege", which ends the guidance and opens the planning to the same destination
 * from here, where bicycle and car stand beside transit. "Beenden" stays in the foot.
 */
@Composable
internal fun StrandedButtons(guidance: GuidanceScreen) {
    ThumbButtons(
        main = "Erneut suchen",
        mainTag = "replanConnection",
        onMain = { guidance.actions.session.searchAgain() },
        side = OTHER_WAYS,
        sideTag = "otherWays",
        sideEnabled = true,
        onSide = guidance.actions.searchAgain
    )
}
