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
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import de.quervia.app.data.MapPoint
import de.quervia.app.map.FIXED_VIEW_PADDING_DP
import de.quervia.app.map.FixedView
import de.quervia.app.map.LocalFixedView
import de.quervia.app.map.LocalMapReady
import de.quervia.app.map.LocalNameCover
import de.quervia.app.map.LocalShownNames
import de.quervia.app.map.MapCover
import de.quervia.app.map.NameCover
import de.quervia.app.map.RouteMap
import de.quervia.app.map.Segment
import de.quervia.app.map.ShownNames
import de.quervia.app.map.stopTextSize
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
    place: InsetPlace?,
    onCard: (InsetMarks?) -> Unit = {}
) {
    if (main != null) InsetOnMap(state, style, inset, main, cover, place, onCard)
}

/** The side of the free map the inset takes: its left edge or its top. */
internal enum class InsetSide { LEFT, TOP }

/**
 * Where the inset stands: on [side] of the free map, with the [cover] the overview is framed under, which keeps its room; its
 * card [scale]d down where the full size would leave the route's names no room.
 */
internal data class InsetPlace(val side: InsetSide, val cover: MapCover, val scale: Float = 1f)

/**
 * Where the inset stands in the free [map] under [cover], for a route spanning [spans] (east-west and north-south, in metres):
 * on its left or its top, whichever leaves the route the larger scale. The padding on that side is the card with its margin
 * and its gap. Null where neither side holds the card and still leaves the route its strip beside it, as wide and as high as the
 * route's end [names] need and, beside a card on the left, at least half the free map's width.
 */
internal fun insetPlace(map: Size, cover: MapCover, spans: Size, spot: InsetSpot, names: Size = Size.Zero): InsetPlace? {
    val width = map.width - cover.left - cover.right
    val height = map.height - cover.top - cover.bottom
    val left = spot.margin + spot.card.width + spot.gap
    val top = spot.margin + spot.card.height + spot.gap
    fun scale(w: Float, h: Float) = minOf(w / spans.width, h / spans.height)
    val places = buildList {
        if (height >= spot.card.height + 2 * spot.margin && width - left >= maxOf(spot.beside, names.width, width / 2)) {
            add(InsetPlace(InsetSide.LEFT, cover.copy(left = cover.left + left)) to scale(width - left, height))
        }
        if (width >= spot.card.width + 2 * spot.margin && height - top >= maxOf(spot.beside, names.height)) {
            val held = cover.top + top
            add(InsetPlace(InsetSide.TOP, cover.copy(top = held, held = held)) to scale(width, height - top))
        }
    }
    return places.maxByOrNull { it.second }?.first
}

/**
 * [insetPlace] for the route through [points], in dp of the screen's density, whose end [names] need that room beside the card:
 * where the card at full size leaves them none, a smaller card, before a name would be cut. On a phone held [upright] the card
 * takes at most [UPRIGHT_SHARE] of the free map's width, however large the font.
 */
internal fun Density.routeInsetPlace(
    map: Size,
    cover: MapCover,
    points: List<MapPoint>,
    names: Size = Size.Zero,
    upright: Boolean = false
): InsetPlace? {
    if (points.isEmpty()) return null
    val most = if (upright) UPRIGHT_SHARE * (map.width - cover.left - cover.right) / INSET_WIDTH.dp.toPx() else 1f
    val across = cos(Math.toRadians((points.minOf { it.latitude } + points.maxOf { it.latitude }) / 2))
    val spans = Size(
        ((points.maxOf { it.longitude } - points.minOf { it.longitude }) * across * METERS_PER_DEGREE).toFloat(),
        ((points.maxOf { it.latitude } - points.minOf { it.latitude }) * METERS_PER_DEGREE).toFloat()
    )
    return INSET_SCALES.map { minOf(it, most) }.distinct().firstNotNullOfOrNull { scale ->
        insetPlace(map, cover, spans, insetSpot(scale), names)?.copy(scale = scale)
    }
}

private fun Density.insetSpot(scale: Float = 1f) = InsetSpot(
    Size(INSET_WIDTH.dp.toPx() * scale, INSET_HEIGHT.dp.toPx() * scale),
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
    place: InsetPlace?,
    onCard: (InsetMarks?) -> Unit
) {
    val scale = place?.scale ?: 1f
    val view = Size(INSET_WIDTH * scale, INSET_HEIGHT * scale)
    // Frame and card are placed where the main map comes to rest, so the card does not jump from corner to corner under the finger.
    var rests by remember { mutableIntStateOf(0) }
    DisposableEffect(main) {
        val idle = MapLibreMap.OnCameraIdleListener { rests++ }
        main.addOnCameraIdleListener(idle)
        onDispose { main.removeOnCameraIdleListener(idle) }
    }
    var size by remember { mutableStateOf(IntSize.Zero) }
    val density = LocalDensity.current
    val spot = with(density) { insetSpot(scale) }
    val avoid = state.mapRoute.pills.map { it.at } + listOfNotNull(state.destination?.point)
    fun screen(point: MapPoint) = main.projection.toScreenLocation(LatLng(point.latitude, point.longitude)).let { Offset(it.x, it.y) }
    // The card's map keeps its points below the title „In Köln“ in its corner, the own position's halo included.
    val measurer = rememberTextMeasurer()
    val titleStyle = Quervia.type.label.copy(fontWeight = FontWeight.SemiBold)
    val fixed = remember(inset, density, titleStyle) {
        val title = measurer.measure(inset.label, titleStyle)
        FixedView(inset.points, with(density) { title.size.height.toDp().value } + TITLE_EDGE + FIXED_VIEW_PADDING_DP)
    }
    val frame = remember(rests, size, fixed) {
        frameOf(fixed, view, FIXED_VIEW_PADDING_DP).map(::screen)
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
    val textPx = stopTextSize(density.fontScale) * density.density
    val names = remember(rests, size, state.mapRoute, textPx) { endNames(state.mapRoute, textPx, ::screen) }
    val at = insetCorner(free, spot, marks, frame, InsetBeside(place?.side, route, names)).takeIf { size != IntSize.Zero }
    val area = hiddenAround(frame, HIDDEN_AROUND * density.density)
    val placed = at?.let { Rect(it, spot.card) }?.let { InsetMarks(it, pointerLine(frame, it), area) }
    val latestOnCard by rememberUpdatedState(onCard)
    DisposableEffect(placed) {
        latestOnCard(placed)
        onDispose { latestOnCard(null) }
    }
    Box(Modifier.fillMaxSize().onSizeChanged { size = it }) {
        placed?.let {
            InsetFrame(frame, it.pointer, it.area)
            InsetCard(state, style, inset, fixed, view, it.card.topLeft)
        }
    }
}

/**
 * The frame on the main map around the inset's area, and the [pointer] from the card to it ([pointerLine]); [hidden] is where the
 * main map names no route stop.
 */
@Composable
private fun InsetFrame(frame: List<Offset>, pointer: Segment, hidden: Rect) {
    val ink = Quervia.colors.text
    Canvas(
        Modifier.fillMaxSize().semantics {
            insetPointer = pointer
            insetHidden = hidden
        }
    ) {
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

/** Where the main map names no route stop, in the overlay's pixels, for tests. */
internal val InsetHidden = SemanticsPropertyKey<Rect>("InsetHidden")
private var SemanticsPropertyReceiver.insetHidden by InsetHidden

/**
 * Where the stop names stand in the card, in the card's pixels, for tests that check they keep clear of its title; none until the
 * card's map has set them.
 */
internal val InsetNames = SemanticsPropertyKey<List<Rect>?>("InsetNames")
private var SemanticsPropertyReceiver.insetNames by InsetNames

/**
 * Where the inset stands over the map: its [card], the [pointer] from it to the area it shows, and the part of the main map
 * where no route stop is named, since the card names them: that [area] and [HIDDEN_AROUND] around it.
 */
internal data class InsetMarks(val card: Rect, val pointer: Segment, val area: Rect)

/** The box around the [frame]'s corners, grown by [around] on each side. */
private fun hiddenAround(frame: List<Offset>, around: Float) =
    Rect(frame.minOf { it.x }, frame.minOf { it.y }, frame.maxOf { it.x }, frame.maxOf { it.y }).inflate(around)

/** The hairline from the [card]'s corner nearest the [frame]'s middle to the frame's corner nearest that. */
internal fun pointerLine(frame: List<Offset>, card: Rect): Segment {
    val middle = Offset(frame.map { it.x }.average().toFloat(), frame.map { it.y }.average().toFloat())
    val from = listOf(card.topLeft, card.topRight, card.bottomLeft, card.bottomRight).minBy { (it - middle).getDistanceSquared() }
    return Segment(from, frame.minBy { (it - from).getDistanceSquared() })
}

/** The card: the same map, fixed on the inset's area, with „In Köln“ in its corner. */
@Composable
private fun InsetCard(state: PlannerState, style: String, inset: TripInset, fixed: FixedView, view: Size, at: Offset) {
    val colors = Quervia.colors
    val shape = RoundedCornerShape(14.dp)
    val names = remember { ShownNames() }
    Box(
        Modifier.offset { IntOffset(at.x.roundToInt(), at.y.roundToInt()) }.size(view.width.dp, view.height.dp)
            .border(2.dp, colors.surface, shape).clip(shape).testTag("tripInset")
            .clearAndSetSemantics {
                contentDescription = "Ausschnitt: ${inset.label}"
                insetNames = names.boxes
            }
    ) {
        val shown = remember(state) { state.copy(recenter = null, placeView = null) }
        // The title is no part of the map: its names keep to the map below it, whole or left out.
        val density = LocalDensity.current
        val cover = NameCover(MapCover(top = with(density) { (fixed.top - FIXED_VIEW_PADDING_DP).dp.toPx() }, bottom = 0f))
        CompositionLocalProvider(
            LocalFixedView provides fixed,
            LocalMapReady provides {},
            LocalNameCover provides cover,
            LocalShownNames provides names
        ) {
            RouteMap(style, shown, {}, Modifier.fillMaxSize(), saveKey = "inset")
        }
        Text(
            inset.label,
            style = Quervia.type.label,
            fontWeight = FontWeight.SemiBold,
            color = colors.text,
            modifier = Modifier.padding(TITLE_MARGIN.dp).background(colors.surface.copy(alpha = .85f), RoundedCornerShape(4.dp))
                .padding(horizontal = 6.dp, vertical = TITLE_PADDING.dp).testTag("tripInsetLabel")
        )
    }
}

/**
 * The card's size, its [margin] from the free map's edges and the [room] it keeps from a mark; the [gap] between it and the
 * route framed beside it, and the least room the route needs [beside] it.
 */
internal class InsetSpot(val card: Size, val margin: Float, val room: Float, val gap: Float = 0f, val beside: Float = 0f)

/**
 * The corners of the area the inset shows: its points fitted with [padding] at the sides and below and the [FixedView.top] room
 * above into a map of [view]'s size, as the fixed map frames them, so the frame is as wide and as high as what the card shows.
 */
private fun frameOf(fixed: FixedView, view: Size, padding: Float): List<MapPoint> {
    val points = fixed.points
    val south = points.minOf { it.latitude }
    val north = points.maxOf { it.latitude }
    val west = points.minOf { it.longitude }
    val east = points.maxOf { it.longitude }
    val across = cos(Math.toRadians((south + north) / 2))
    // Degrees of latitude per dp of the card, east-west distances counted as on the ground.
    val perDp = maxOf((east - west) * across / (view.width - 2 * padding), (north - south) / (view.height - padding - fixed.top))
    val halfHigh = perDp * view.height / 2
    val halfWide = perDp * view.width / 2 / across
    // The points stand in the middle of the room below the title, so the area reaches further north than south.
    val middleLat = (south + north) / 2 + perDp * (fixed.top - padding) / 2
    val middleLon = (west + east) / 2
    return listOf(
        MapPoint(middleLat + halfHigh, middleLon - halfWide),
        MapPoint(middleLat + halfHigh, middleLon + halfWide),
        MapPoint(middleLat - halfHigh, middleLon + halfWide),
        MapPoint(middleLat - halfHigh, middleLon - halfWide)
    )
}

private const val INSET_WIDTH = 240
private const val INSET_HEIGHT = 186
private const val INSET_MARGIN = 12

// The card's sizes tried in turn; smaller than this its map would be too small to read, except upright, where the route's room
// beside it comes first.
private val INSET_SCALES = listOf(1f, .85f, .7f)

private const val UPRIGHT_SHARE = .4f

// Around the title „In Köln“ in the card's corner: its margin from the card's edge and its own padding above and below.
private const val TITLE_MARGIN = 6
private const val TITLE_PADDING = 1
private const val TITLE_EDGE = TITLE_MARGIN + 2f * TITLE_PADDING
private const val MARK_ROOM = 24

// Around the frame on the main map, in dp, where it names no route stop either: the card does.
private const val HIDDEN_AROUND = 24

// Between the card and the route framed beside it.
private const val ROUTE_GAP = 16

private const val METERS_PER_DEGREE = 111_320.0

// A phone upright keeps about 140 dp beside the card; less than this would squeeze the route into a line.
private const val ROUTE_BESIDE = 96
