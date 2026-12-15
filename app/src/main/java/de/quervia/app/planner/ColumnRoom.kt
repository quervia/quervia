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
import de.quervia.app.ui.fadeAfter

/**
 * In the column at large fonts the open start and destination fields leave the route's panel hardly any height: what would stand
 * fixed above it then scrolls with it.
 */
@Composable
internal fun fieldsCrowdTheColumn(state: PlannerState): Boolean =
    state.bar == PlannerBar.FIELDS && LocalDensity.current.fontScale > LARGE_FONT

/** In the [column] beside the map at large fonts a fixed head would leave what follows it hardly a row, so there it scrolls along. */
@Composable
internal fun headScrollsIn(column: Boolean): Boolean = column && LocalDensity.current.fontScale > LARGE_FONT

internal enum class StartButtonSpot { NONE, IN_SCROLL, AT_FOOT }

/**
 * In the column above font scale 1.3 a fixed "Begleiten" would leave the route too little height for its duration, distance and
 * arrival, so it scrolls with the route there.
 */
@Composable
internal fun startButtonSpot(route: Boolean, column: Boolean): StartButtonSpot = when {
    !route -> StartButtonSpot.NONE
    column && LocalDensity.current.fontScale > LARGE_FONT -> StartButtonSpot.IN_SCROLL
    else -> StartButtonSpot.AT_FOOT
}

@Composable
internal fun ColumnChips(planner: Planner, modifier: Modifier) {
    val scroll = rememberScrollState()
    Row(
        Modifier.fillMaxWidth().fadeAfter(scroll).horizontalScroll(scroll).then(modifier),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) { QuickChips(planner) }
}
