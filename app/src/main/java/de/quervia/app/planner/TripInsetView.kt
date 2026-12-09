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
import androidx.compose.runtime.rememberUpdatedState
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
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import de.quervia.app.data.MapPoint
import de.quervia.app.map.FIXED_VIEW_PADDING_DP
import de.quervia.app.map.LocalFixedView
import de.quervia.app.map.LocalMapReady
import de.quervia.app.map.MapCover
import de.quervia.app.map.RouteMap
import de.quervia.app.map.Segment
import de.quervia.app.ui.Quervia
import kotlin.math.cos
import kotlin.math.roundToInt
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap

/**
 * Over the map of the chosen trip: where its first or last legs are too small to read, they stand enlarged in a card „In Köln“,
 * a frame on the map marks the area it shows and a hairline joins the two. The card takes a corner of the free map that covers
 * neither the destination nor a line's pill; where no corner is free, there is no card.
 */
@Composable
internal fun BoxScope.TripInsetOverlay(
    state: PlannerState,
    style: String,
    inset: TripInset,
    main: MapLibreMap?,
    cover: MapCover?,
    side: InsetSide?,
    onCard: (InsetMarks?) -> Unit = {}
) {
    if (main != null) InsetOnMap(state, style, inset, main, cover, side, onCard)
}

/** The side of the free map the inset takes: its left edge or its top. */
internal enum class InsetSide { LEFT, TOP }

/** Where the inset stands: on [side] of the free map, with the [cover] the overview is framed under, which keeps its room. */
internal data class InsetPlace(val side: InsetSide, val cover: MapCover)

/**
 * Where the inset stands in the free [map] under [cover], for a route spanning [spans] (east-west and north-south, in metres):
 * on its left or its top, whichever leaves the route the larger scale. The padding on that side is the card with its margin
 * and its gap. Null where neither side holds the card and still leaves the route its strip beside it.
 */
internal fun insetPlace(map: Size, cover: MapCover, spans: Size, spot: InsetSpot): InsetPlace? {
    val width = map.width - cover.left - cover.right
    val height = map.height - cover.top - cover.bottom
    val left = spot.margin + spot.card.width + spot.gap
    val top = spot.margin + spot.card.height + spot.gap
    fun scale(w: Float, h: Float) = minOf(w / spans.width, h / spans.height)
    val places = buildList {
        if (height >= spot.card.height + 2 * spot.margin && width - left >= spot.beside) {
            add(InsetPlace(InsetSide.LEFT, cover.copy(left = cover.left + left)) to scale(width - left, height))
        }
        if (width >= spot.card.width + 2 * spot.margin && height - top >= spot.beside) {
            val held = cover.top + top
            add(InsetPlace(InsetSide.TOP, cover.copy(top = held, held = held)) to scale(width, height - top))
        }
    }
    return places.maxByOrNull { it.second }?.first
}

/** [insetPlace] for the route through [points], in dp of the screen's density. */
internal fun Density.routeInsetPlace(map: Size, cover: MapCover, points: List<MapPoint>): InsetPlace? {
    if (points.isEmpty()) return null
    val across = cos(Math.toRadians((points.minOf { it.latitude } + points.maxOf { it.latitude }) / 2))
    val spans = Size(
        ((points.maxOf { it.longitude } - points.minOf { it.longitude }) * across * METERS_PER_DEGREE).toFloat(),
        ((points.maxOf { it.latitude } - points.minOf { it.latitude }) * METERS_PER_DEGREE).toFloat()
    )
    return insetPlace(map, cover, spans, insetSpot())
}

private fun Density.insetSpot() = InsetSpot(
    Size(INSET_WIDTH.dp.toPx(), INSET_HEIGHT.dp.toPx()),
    INSET_MARGIN.dp.toPx(),
    MARK_ROOM.dp.toPx(),
    ROUTE_GAP.dp.toPx(),
    ROUTE_BESIDE.dp.toPx()
)

@Composable
private fun BoxScope.InsetOnMap(
    state: PlannerState,
    style: String,
    inset: TripInset,
    main: MapLibreMap,
    cover: MapCover?,
    side: InsetSide?,
    onCard: (InsetMarks?) -> Unit
) {
    // Frame and card are placed where the main map comes to rest, so the card does not jump from corner to corner under the finger.
    var rests by remember { mutableIntStateOf(0) }
    DisposableEffect(main) {
        val idle = MapLibreMap.OnCameraIdleListener { rests++ }
        main.addOnCameraIdleListener(idle)
        onDispose { main.removeOnCameraIdleListener(idle) }
    }
    var size by remember { mutableStateOf(IntSize.Zero) }
    val density = LocalDensity.current
    val spot = with(density) { insetSpot() }
    val avoid = state.mapRoute.pills.map { it.at } + listOfNotNull(state.destination?.point)
    fun screen(point: MapPoint) = main.projection.toScreenLocation(LatLng(point.latitude, point.longitude)).let { Offset(it.x, it.y) }
    val frame = remember(rests, size, inset) {
        frameOf(inset.points, Size(INSET_WIDTH.toFloat(), INSET_HEIGHT.toFloat()), FIXED_VIEW_PADDING_DP).map(::screen)
    }
    val marks = remember(rests, size, avoid) { avoid.map(::screen) }
    val route = remember(rests, size, state.mapRoute) {
        state.mapRoute.legs.flatMap { it.points }.takeIf { it.isNotEmpty() }?.map(::screen)?.let { at ->
            Rect(at.minOf { it.x }, at.minOf { it.y }, at.maxOf { it.x }, at.maxOf { it.y })
        }
    }
    val free = Rect(
        cover?.left ?: 0f,
        cover?.top ?: 0f,
        size.width - (cover?.right ?: 0f),
        size.height - (cover?.bottom ?: 0f)
    )
    val at = insetCorner(free, spot, marks, frame, InsetBeside(side, route)).takeIf { size != IntSize.Zero }
    val placed = at?.let { Rect(it, spot.card) }?.let { InsetMarks(it, pointerLine(frame, it)) }
    val latestOnCard by rememberUpdatedState(onCard)
    DisposableEffect(placed) {
        latestOnCard(placed)
        onDispose { latestOnCard(null) }
    }
    Box(Modifier.fillMaxSize().onSizeChanged { size = it }) {
        if (at != null && placed != null) {
            InsetFrame(frame, placed.pointer)
            InsetCard(state, style, inset, at)
        }
    }
}

/**
 * The frame on the main map around the inset's area, and the hairline from the card's corner nearest that area to the frame's
 * corner nearest it, so the line stays short and on the card's side of the route.
 */
@Composable
private fun InsetFrame(frame: List<Offset>, pointer: Segment) {
    val ink = Quervia.colors.text
    Canvas(Modifier.fillMaxSize().semantics { insetPointer = pointer }) {
        val outline = Path().apply {
            moveTo(frame[0].x, frame[0].y)
            frame.drop(1).forEach { lineTo(it.x, it.y) }
            close()
        }
        drawPath(outline, ink, style = Stroke(1.5.dp.toPx()))
        drawLine(ink, pointer.from, pointer.to, strokeWidth = 1.dp.toPx())
    }
}

/** The hairline drawn from the inset's card, in the overlay's pixels, for tests that check what it crosses. */
internal val InsetPointer = SemanticsPropertyKey<Segment>("InsetPointer")
private var SemanticsPropertyReceiver.insetPointer by InsetPointer

/** Where the inset stands over the map: its [card] and the [pointer] from it to the area it shows. */
internal data class InsetMarks(val card: Rect, val pointer: Segment)

/** The hairline from the [card]'s corner nearest the [frame]'s middle to the frame's corner nearest that. */
internal fun pointerLine(frame: List<Offset>, card: Rect): Segment {
    val middle = Offset(frame.map { it.x }.average().toFloat(), frame.map { it.y }.average().toFloat())
    val from = listOf(card.topLeft, card.topRight, card.bottomLeft, card.bottomRight).minBy { (it - middle).getDistanceSquared() }
    return Segment(from, frame.minBy { (it - from).getDistanceSquared() })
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

/**
 * The card's size, its [margin] from the free map's edges and the [room] it keeps from a mark; the [gap] between it and the
 * route framed beside it, and the least room the route needs [beside] it.
 */
internal class InsetSpot(val card: Size, val margin: Float, val room: Float, val gap: Float = 0f, val beside: Float = 0f)

/**
 * The corners of the area the inset shows: its points fitted with [padding] into a map of [view]'s size, as the fixed map frames
 * them, so the frame is as wide and as high as what the card shows.
 */
private fun frameOf(points: List<MapPoint>, view: Size, padding: Float): List<MapPoint> {
    val south = points.minOf { it.latitude }
    val north = points.maxOf { it.latitude }
    val west = points.minOf { it.longitude }
    val east = points.maxOf { it.longitude }
    val across = cos(Math.toRadians((south + north) / 2))
    // Degrees of latitude per dp of the card, east-west distances counted as on the ground.
    val perDp = maxOf((east - west) * across / (view.width - 2 * padding), (north - south) / (view.height - 2 * padding))
    val halfHigh = perDp * view.height / 2
    val halfWide = perDp * view.width / 2 / across
    val (middleLat, middleLon) = (south + north) / 2 to (west + east) / 2
    return listOf(
        MapPoint(middleLat + halfHigh, middleLon - halfWide),
        MapPoint(middleLat + halfHigh, middleLon + halfWide),
        MapPoint(middleLat - halfHigh, middleLon + halfWide),
        MapPoint(middleLat - halfHigh, middleLon - halfWide)
    )
}

/** The side of the free map the card takes, or null for any corner, and the bounding box of the route on the screen. */
internal class InsetBeside(val side: InsetSide?, val route: Rect?)

/**
 * Where the card of [spot] stands in the [free] map: in a corner on the side it takes [beside] the route (any corner where it
 * takes none), at its margin from the edges, the one farthest from the route's bounding box first. Of those the first that
 * keeps its room clear of every mark (the destination, the pills) and does not overlap the [frame]; else the first that only
 * keeps the marks clear; null where none does.
 */
internal fun insetCorner(
    free: Rect,
    spot: InsetSpot,
    marks: List<Offset>,
    frame: List<Offset>,
    beside: InsetBeside = InsetBeside(null, null)
): Offset? {
    val card = spot.card
    val left = free.left + spot.margin
    val right = free.right - spot.margin - card.width
    val top = free.top + spot.margin
    val bottom = free.bottom - spot.margin - card.height
    val route = beside.route
    val sided = when (beside.side) {
        InsetSide.LEFT -> listOf(Offset(left, top), Offset(left, bottom))
        InsetSide.TOP -> listOf(Offset(left, top), Offset(right, top))
        null -> listOf(Offset(left, top), Offset(right, top), Offset(left, bottom), Offset(right, bottom))
    }
    val corners = sided.takeIf { right >= left && bottom >= top }.orEmpty()
        .sortedByDescending { at -> route?.let { (Rect(at, card).center - it.center).getDistanceSquared() } ?: 0f }
    fun clearOfMarks(at: Offset) = Rect(at, card).inflate(spot.room).let { box -> marks.none { box.contains(it) } }
    val framed = frame.takeIf { it.isNotEmpty() }?.let { corners ->
        Rect(corners.minOf { it.x }, corners.minOf { it.y }, corners.maxOf { it.x }, corners.maxOf { it.y })
    }
    fun clearOfFrame(at: Offset) = framed == null || !Rect(at, card).overlaps(framed)
    return corners.firstOrNull { clearOfMarks(it) && clearOfFrame(it) } ?: corners.firstOrNull(::clearOfMarks)
}

private const val INSET_WIDTH = 240
private const val INSET_HEIGHT = 186
private const val INSET_MARGIN = 12
private const val MARK_ROOM = 24

// Between the card and the route framed beside it.
private const val ROUTE_GAP = 16

private const val METERS_PER_DEGREE = 111_320.0

// A phone upright keeps about 140 dp beside the card; less than this would squeeze the route into a line.
private const val ROUTE_BESIDE = 96
