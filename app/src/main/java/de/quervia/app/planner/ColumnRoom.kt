package de.quervia.app.planner

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import de.quervia.app.guidance.LARGE_FONT

/**
 * In the column above 1.3 the open start and destination fields leave the route's panel hardly any height: what would stand
 * fixed above or below it then scrolls with it.
 */
@Composable
internal fun fieldsCrowdTheColumn(state: PlannerState) = (state.editing || !state.complete) && LocalDensity.current.fontScale > LARGE_FONT

/** Where "Begleiten" stands, if there is a route: fixed at the panel's foot, or in what scrolls where the column is crowded. */
internal class StartPlace(val inScroll: Boolean, val atFoot: Boolean)

@Composable
internal fun startPlace(state: PlannerState, route: Boolean, column: Boolean): StartPlace {
    val scrolls = column && fieldsCrowdTheColumn(state)
    return StartPlace(inScroll = route && scrolls, atFoot = route && !scrolls)
}

@Composable
internal fun ColumnChips(planner: Planner, modifier: Modifier) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).then(modifier),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) { QuickChips(planner) }
}
