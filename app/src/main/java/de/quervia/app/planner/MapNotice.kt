package de.quervia.app.planner

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import de.quervia.app.ui.Panel
import de.quervia.app.ui.Quervia

/** The notes on walking and on the own position in the column beside the map. */
@Composable
internal fun ColumnNotices(planner: Planner, modifier: Modifier) {
    val state = planner.state
    state.walkNotice?.let { MapNotice(it, "walkNotice", planner.model::dismissWalkNotice, modifier) }
    state.locationNotice?.let { MapNotice(it, "locationNotice", planner.model::dismissLocationNotice, modifier) }
}

/** A short note over the map or in the column, until "OK". */
@Composable
internal fun MapNotice(notice: String, tag: String, dismiss: () -> Unit, modifier: Modifier = Modifier) {
    val colors = Quervia.colors
    Panel(modifier) {
        Row(Modifier.padding(start = 14.dp, end = 4.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            // It comes with an answer from the service or the device, not with a tap, so a screen reader says it by itself.
            Text(
                notice,
                Modifier.weight(1f).testTag(tag).semantics { liveRegion = LiveRegionMode.Polite },
                style = Quervia.type.note
            )
            TextButton(onClick = dismiss, modifier = Modifier.testTag("dismiss-$tag")) { Text("OK", color = colors.accent) }
        }
    }
}
