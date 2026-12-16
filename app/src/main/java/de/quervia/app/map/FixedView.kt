package de.quervia.app.map

import androidx.compose.runtime.staticCompositionLocalOf
import de.quervia.app.data.MapPoint

/**
 * Points a map shows fixed, without gestures and without framing the route: a map inset over the trip. Passed this way, so
 * that [RouteMap]'s signature stays as it is.
 */
internal val LocalFixedView = staticCompositionLocalOf<FixedView?> { null }

/**
 * A fixed map's [points] and the room it leaves above them, in dp: more than at its other sides where a title stands over its
 * top.
 */
internal data class FixedView(val points: List<MapPoint>, val top: Float = FIXED_VIEW_PADDING_DP, val bottom: Float = FIXED_VIEW_PADDING_DP)

/** The tag of a fixed map's view, so that what looks for the main map passes it by. */
internal const val FIXED_MAP_TAG = "fixedMap"

/** The room a fixed map leaves around its points, in dp: the own position's halo of 20 dp whole, and a little air. */
internal const val FIXED_VIEW_PADDING_DP = 24f
