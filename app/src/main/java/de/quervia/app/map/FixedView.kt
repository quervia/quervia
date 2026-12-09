package de.quervia.app.map

import androidx.compose.runtime.staticCompositionLocalOf
import de.quervia.app.data.MapPoint

/**
 * Points a map shows fixed, without gestures and without framing the route: a map inset over the trip. Passed this way, so
 * that [RouteMap]'s signature stays as it is.
 */
internal val LocalFixedView = staticCompositionLocalOf<List<MapPoint>?> { null }

/** The tag of a fixed map's view, so that what looks for the main map passes it by. */
internal const val FIXED_MAP_TAG = "fixedMap"

/** The room a fixed map leaves around its points, in dp. */
internal const val FIXED_VIEW_PADDING_DP = 20f
