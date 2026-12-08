package de.quervia.app.planner

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import de.quervia.app.data.MapPoint
import de.quervia.app.map.LocalFixedView
import de.quervia.app.map.LocalMapReady
import de.quervia.app.map.MapCover
import de.quervia.app.map.RouteMap
import de.quervia.app.ui.Quervia
import kotlin.math.roundToInt
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap

/**
 * Over the map of the chosen trip: where its first or last legs are too small to read, they stand enlarged in a card „In Köln“,
 * a frame on the map marks the area it shows and a hairline joins the two. The card takes a corner of the free map that covers
 * neither the destination nor a line's pill; where no corner is free, there is no card.
 */
@Composable
internal fun BoxScope.TripInsetOverlay(state: PlannerState, style: String, main: MapLibreMap?, cover: MapCover?) {
    val inset = remember(state.trip) { state.trip?.inset() }
    if (inset != null && main != null) InsetOnMap(state, style, inset, main, cover)
}

@Composable
private fun BoxScope.InsetOnMap(state: PlannerState, style: String, inset: TripInset, main: MapLibreMap, cover: MapCover?) {
    // Each move of the main map moves the frame, and may move the card.
    var moves by remember { mutableIntStateOf(0) }
    DisposableEffect(main) {
        val listener = MapLibreMap.OnCameraMoveListener { moves++ }
        main.addOnCameraMoveListener(listener)
        onDispose { main.removeOnCameraMoveListener(listener) }
    }
    var size by remember { mutableStateOf(IntSize.Zero) }
    val density = LocalDensity.current
    val spot = with(density) { InsetSpot(Size(INSET_WIDTH.dp.toPx(), INSET_HEIGHT.dp.toPx()), INSET_MARGIN.dp.toPx(), MARK_ROOM.dp.toPx()) }
    val avoid = state.mapRoute.pills.map { it.at } + listOfNotNull(state.destination?.point)
    fun screen(point: MapPoint) = main.projection.toScreenLocation(LatLng(point.latitude, point.longitude)).let { Offset(it.x, it.y) }
    val frame = remember(moves, size, inset) { frameOf(inset.points).map(::screen) }
    val marks = remember(moves, size, avoid) { avoid.map(::screen) }
    val free = Rect(0f, cover?.top ?: 0f, size.width - (cover?.right ?: 0f), size.height - (cover?.bottom ?: 0f))
    val at = insetCorner(free, spot, marks, frame).takeIf { size != IntSize.Zero }
    Box(Modifier.fillMaxSize().onSizeChanged { size = it }) {
        if (at != null) {
            InsetFrame(frame, Rect(at, spot.card))
            InsetCard(state, style, inset, at)
        }
    }
}

/** The frame on the main map around the inset's area, and the hairline from its nearest corner to the card's. */
@Composable
private fun InsetFrame(frame: List<Offset>, card: Rect) {
    val ink = Quervia.colors.text
    Canvas(Modifier.fillMaxSize()) {
        val outline = Path().apply {
            moveTo(frame[0].x, frame[0].y)
            frame.drop(1).forEach { lineTo(it.x, it.y) }
            close()
        }
        drawPath(outline, ink, style = Stroke(1.5.dp.toPx()))
        val corners = listOf(card.topLeft, card.topRight, card.bottomLeft, card.bottomRight)
        val (from, to) = frame.flatMap { f -> corners.map { c -> f to c } }.minBy { (f, c) -> (f - c).getDistanceSquared() }
        drawLine(ink, from, to, strokeWidth = 1.dp.toPx())
    }
}

/** The card: the same map, fixed on the inset's area, with „In Köln“ in its corner. */
@Composable
private fun InsetCard(state: PlannerState, style: String, inset: TripInset, at: Offset) {
    val colors = Quervia.colors
    val shape = RoundedCornerShape(14.dp)
    Box(
        Modifier.offset { IntOffset(at.x.roundToInt(), at.y.roundToInt()) }.size(INSET_WIDTH.dp, INSET_HEIGHT.dp)
            .border(2.dp, colors.surface, shape).clip(shape).testTag("tripInset")
            .clearAndSetSemantics { contentDescription = "Ausschnitt: ${inset.label}" }
    ) {
        val shown = remember(state) { state.copy(recenter = null, placeView = null) }
        CompositionLocalProvider(LocalFixedView provides inset.points, LocalMapReady provides {}) {
            RouteMap(style, shown, {}, Modifier.fillMaxSize(), saveKey = "inset")
        }
        Text(
            inset.label,
            style = Quervia.type.label,
            fontWeight = FontWeight.SemiBold,
            color = colors.text,
            modifier = Modifier.padding(6.dp).background(colors.surface.copy(alpha = .85f), RoundedCornerShape(4.dp))
                .padding(horizontal = 6.dp, vertical = 1.dp).testTag("tripInsetLabel")
        )
    }
}

/** The card's size, its [margin] from the free map's edges and the [room] it keeps from a mark. */
internal class InsetSpot(val card: Size, val margin: Float, val room: Float)

/** The corners of the area the inset shows: its points with a little room around them, as the inset frames them. */
private fun frameOf(points: List<MapPoint>): List<MapPoint> {
    val south = points.minOf { it.latitude }
    val north = points.maxOf { it.latitude }
    val west = points.minOf { it.longitude }
    val east = points.maxOf { it.longitude }
    val dy = (north - south) * FRAME_ROOM
    val dx = (east - west) * FRAME_ROOM
    return listOf(
        MapPoint(north + dy, west - dx),
        MapPoint(north + dy, east + dx),
        MapPoint(south - dy, east + dx),
        MapPoint(south - dy, west - dx)
    )
}

/**
 * Where the card of [spot] stands in the [free] map: the first corner, top left, top right, bottom left, bottom right, at its
 * margin from the edges, that keeps its room clear of every mark (the destination, the pills) and leaves the [frame] in view;
 * else the first that only keeps the marks clear; null where none does.
 */
internal fun insetCorner(free: Rect, spot: InsetSpot, marks: List<Offset>, frame: List<Offset>): Offset? {
    val card = spot.card
    val left = free.left + spot.margin
    val right = free.right - spot.margin - card.width
    val top = free.top + spot.margin
    val bottom = free.bottom - spot.margin - card.height
    val corners = listOf(Offset(left, top), Offset(right, top), Offset(left, bottom), Offset(right, bottom))
        .takeIf { right >= left && bottom >= top }.orEmpty()
    fun clearOfMarks(at: Offset) = Rect(at, card).inflate(spot.room).let { box -> marks.none { box.contains(it) } }
    fun clearOfFrame(at: Offset) = Rect(at, card).let { box -> frame.none { box.contains(it) } }
    return corners.firstOrNull { clearOfMarks(it) && clearOfFrame(it) } ?: corners.firstOrNull(::clearOfMarks)
}

private const val INSET_WIDTH = 240
private const val INSET_HEIGHT = 186
private const val INSET_MARGIN = 12
private const val MARK_ROOM = 24
private const val FRAME_ROOM = 0.15
