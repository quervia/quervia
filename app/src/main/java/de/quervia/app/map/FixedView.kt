package de.quervia.app.map

import androidx.compose.runtime.staticCompositionLocalOf
import de.quervia.app.data.MapPoint

/**
 * Points a map shows fixed, without gestures and without framing the route: a map inset over the trip. Passed this way, so
 * that [RouteMap]'s signature stays as it is.
 */
internal val LocalFixedView = staticCompositionLocalOf<List<MapPoint>?> { null }
