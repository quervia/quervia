package de.quervia.app.map

import android.content.Context
import androidx.compose.ui.geometry.Rect
import androidx.core.content.res.ResourcesCompat
import de.quervia.app.R
import de.quervia.app.planner.MapRoute
import de.quervia.app.planner.RoutePill

/** The pills hanging at the stop acted at next: the line to board there. */
internal fun MapRoute.boardingPills(): List<RoutePill> {
    val next = labels.firstOrNull { it.next } ?: return emptyList()
    return pills.filter { it.atStop && metersBetween(it.at, next.at) < SAME_STOP_METERS }
}

/**
 * Where the line to board at the stop acted at next hangs, relative to that stop's ring, in pixels; null without one. The stop's
 * name keeps clear of it.
 */
internal fun MapRoute.boardingPillBox(context: Context): Rect? {
    val densityDpi = context.resources.displayMetrics.densityDpi
    val typeface = ResourcesCompat.getFont(context, R.font.barlow_semicondensed_bold)
    val below = PILL_BELOW * context.resources.displayMetrics.density
    return boardingPills().map { pillSize(densityDpi, it.label, typeface) }.maxByOrNull { it.width }?.let {
        Rect(-it.width / 2, below, it.width / 2, below + it.height)
    }
}

/** How close a pill hangs to a stop's ring to be that stop's. */
private const val SAME_STOP_METERS = 30.0
