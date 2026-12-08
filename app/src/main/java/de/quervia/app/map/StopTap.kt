package de.quervia.app.map

import androidx.compose.runtime.staticCompositionLocalOf
import de.quervia.app.data.MapPoint

/** What a tap on a stop symbol does; without it a stop opens like any other place. */
internal val LocalStopTap = staticCompositionLocalOf<((String, MapPoint) -> Unit)?> { null }
