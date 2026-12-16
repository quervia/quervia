package de.quervia.app.planner

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.Density
import de.quervia.app.data.MapPoint
import de.quervia.app.map.FIXED_VIEW_PADDING_DP
import de.quervia.app.map.FixedView
import de.quervia.app.map.LABEL_OFFSET
import de.quervia.app.map.POSITION_HALO_DP
import de.quervia.app.map.Segment
import de.quervia.app.map.labelSize
import de.quervia.app.map.metersBetween
import de.quervia.app.map.stopTextSize

/**
 * Where the inset stands over the map: its [card], the [pointer] from it to the area it shows, and the part of the main map
 * where no route stop is named, since the card names them: that [area] and room around it. The area's frame is drawn
 * where it is [outlined].
 */
internal data class InsetMarks(val card: Rect, val pointer: Segment, val area: Rect, val outlined: Boolean)

/**
 * The marks of a card at [card] for the [frame] of its area, with the area and [HIDDEN_AROUND] dp at [density] around it kept free
 * of names: a frame too small to see beside the marks in it, under [LEAST_FRAME] dp, or not wholly on the [map], is left out, and
 * the hairline then ends at the position's [halo] where that stands in the area, else at the area's middle as far as it lies on the
 * map.
 */
internal fun insetMarks(card: Rect, frame: List<Offset>, halo: Offset?, density: Float, map: Rect): InsetMarks {
    val area = frame.bounds.inflate(HIDDEN_AROUND * density)
    val outlined = frame.longerSide() >= LEAST_FRAME * density && frame.all { it.x in map.left..map.right && it.y in map.top..map.bottom }
    val inArea = halo?.takeIf { frame.bounds.contains(it) }
    val pointer = if (outlined) pointerLine(frame, card) else pointerTo(frame.bounds.onto(map), inArea, POSITION_HALO_DP * density, card)
    return InsetMarks(card, pointer, area, outlined)
}

/** The box around these corners. */
private val List<Offset>.bounds get() = Rect(minOf { it.x }, minOf { it.y }, maxOf { it.x }, maxOf { it.y })

/** The middle of the part of this box on the [map], or the point of the map nearest its middle where none of it is. */
private fun Rect.onto(map: Rect): Offset {
    val part = intersect(map)
    return if (part.width >= 0f && part.height >= 0f) {
        part.center
    } else {
        Offset(center.x.coerceIn(map.left, map.right), center.y.coerceIn(map.top, map.bottom))
    }
}

/**
 * The hairline to an area whose frame is not drawn: from the [card]'s corner nearest the position's [halo] centre to the halo's edge,
 * [radius] from its centre; without a position in the area to its [middle] on the map.
 */
internal fun pointerTo(middle: Offset, halo: Offset?, radius: Float, card: Rect): Segment {
    val from = card.cornerNearest(halo ?: middle)
    if (halo == null) return Segment(from, middle)
    val away = from - halo
    val length = away.getDistance()
    return Segment(from, if (length <= radius) halo else halo + away * (radius / length))
}

/** The longer side of the box around these corners. */
private fun List<Offset>.longerSide() = maxOf(maxOf { it.x } - minOf { it.x }, maxOf { it.y } - minOf { it.y })

/** The hairline from the [card]'s corner nearest the [frame]'s middle to the frame's corner nearest that. */
internal fun pointerLine(frame: List<Offset>, card: Rect): Segment {
    val from = card.cornerNearest(frame.middle())
    return Segment(from, frame.minBy { (it - from).getDistanceSquared() })
}

private fun List<Offset>.middle() = Offset(map { it.x }.average().toFloat(), map { it.y }.average().toFloat())

private fun Rect.cornerNearest(point: Offset) = listOf(topLeft, topRight, bottomLeft, bottomRight).minBy {
    (it - point).getDistanceSquared()
}

/** Where the first ride shown in the [inset] is boarded; none where the inset shows no ride's start. */
internal fun firstBoarding(route: MapRoute, inset: TripInset): MapPoint? {
    val shown = inset.points.toSet()
    return route.legs.firstOrNull { it.line != null && it.points.firstOrNull() in shown }?.points?.first()
}

/**
 * The room the inset's map keeps below its points, in dp: where the first ride is boarded at the area's southern edge, the room
 * that stop's name of [nameSize], [offset] from its ring, needs below it, so it has one side to stand on; else
 * [FIXED_VIEW_PADDING_DP].
 */
internal fun insetBottom(route: MapRoute, inset: TripInset, offset: Float, nameSize: (StopLabel) -> Size): Float {
    val south = inset.points.minOf { it.latitude }
    val span = inset.points.maxOf { it.latitude } - south
    val boarding = firstBoarding(route, inset)?.takeIf { it.latitude - south <= SOUTH_EDGE_SHARE * span }
    val label = boarding?.let { at -> route.labels.firstOrNull { metersBetween(it.at, at) < 1.0 } }
    return maxOf(FIXED_VIEW_PADDING_DP, label?.let { offset + nameSize(it).height + NAME_SPARE_DP } ?: 0f)
}

/**
 * The inset's fixed map in a card of [view] dp: its points below the title of [titleHeight] pixels, with room below as
 * [insetBottom] keeps it, the first walk long enough to read and room beside the boarding stop for its name ([readable]); none
 * where the card leaves its map no room.
 */
internal fun Density.fixedInset(inset: TripInset, route: MapRoute, titleHeight: Int, view: Size): FixedView? {
    val text = stopTextSize(fontScale)
    val regular = Paint().apply { typeface = Typeface.DEFAULT }
    val bold = Paint().apply { typeface = Typeface.DEFAULT_BOLD }
    val bottom = insetBottom(route, inset, LABEL_OFFSET * text) { labelSize(it, text, regular, bold) }
    val boarding = firstBoarding(route, inset)?.let { at -> route.labels.firstOrNull { metersBetween(it.at, at) < 1.0 } }
    val name = boarding?.let { BoardingName(it.at, labelSize(it, text, regular, bold).width / 2 + NAME_SPARE_DP) }
    val top = titleHeight.toDp().value + TITLE_EDGE + FIXED_VIEW_PADDING_DP
    return readable(FixedView(inset.points, top, bottom), view, inset.walk, name)
}

/** Within this share of the area's height from its southern edge, the stop is at that edge. */
private const val SOUTH_EDGE_SHARE = .1

/** A little room below a name at the card's edge, in dp. */
private const val NAME_SPARE_DP = 4f

// Around the frame on the main map, in dp, where it names no route stop either: the card does.
private const val HIDDEN_AROUND = 24

// Below this longer side, in dp, the frame around the inset's area is not drawn: it would be a speck among the marks in it.
private const val LEAST_FRAME = 24
