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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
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
import androidx.compose.ui.graphics.drawscope.clipRect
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
import de.quervia.app.map.LabelSide
import de.quervia.app.map.LocalFixedView
import de.quervia.app.map.LocalMapReady
import de.quervia.app.map.LocalNameCover
import de.quervia.app.map.LocalShownNames
import de.quervia.app.map.MapCover
import de.quervia.app.map.MapPlace
import de.quervia.app.map.NameCover
import de.quervia.app.map.RouteMap
import de.quervia.app.map.Segment
import de.quervia.app.map.ShownNames
import de.quervia.app.map.metersBetween
import de.quervia.app.map.stopTextSize
import de.quervia.app.ui.Quervia
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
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
    onCard: (InsetMarks?) -> Unit = {},
    onUnnamed: () -> Unit = {}
) {
    if (main != null) InsetOnMap(state, style, inset, main, cover, place, onCard, onUnnamed)
}

/** The side of the free map the inset takes, its left edge or its top, and on which side of a stop a name would stand towards it. */
internal enum class InsetSide(val facing: LabelSide) { LEFT(LabelSide.WEST), TOP(LabelSide.ABOVE) }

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
    return placeAtFirst(INSET_SCALES.map { minOf(it, most) }.distinct(), map, cover, routeSpans(points), names)
}

/** The first of the card's [scales] that has room beside the route of [spans] and its [names]. */
private fun Density.placeAtFirst(scales: List<Float>, map: Size, cover: MapCover, spans: Size, names: Size): InsetPlace? =
    scales.firstNotNullOfOrNull { scale -> insetPlace(map, cover, spans, insetSpot(scale), names)?.copy(scale = scale) }

/** How far the route through [points] spans across and up, in metres. */
private fun routeSpans(points: List<MapPoint>): Size {
    val across = cos(Math.toRadians((points.minOf { it.latitude } + points.maxOf { it.latitude }) / 2))
    return Size(
        ((points.maxOf { it.longitude } - points.minOf { it.longitude }) * across * METERS_PER_DEGREE).toFloat(),
        ((points.maxOf { it.latitude } - points.minOf { it.latitude }) * METERS_PER_DEGREE).toFloat()
    )
}

/**
 * The inset's place on a phone held [upright] or not, grown once a card left out the name of where its first ride is boarded: to
 * the next larger size from there.
 */
@Stable
internal class InsetGrowth(private val upright: Boolean) {
    /** The size at which a card left out that name; none until one did. */
    var above by mutableStateOf<Float?>(null)
        private set

    /** Whether no size is left that might name that stop: the card is not drawn. */
    val ended get() = above.let { it != null && it >= INSET_SCALES.max() }

    /** Whether the card stands at [place]: not once grown past the sizes that have room, nor past the largest. */
    fun shows(place: InsetPlace?) = !ended && (place != null || above == null)

    /**
     * Where the card stands on [map] under [cover], for the route through [points] whose end [names] need room beside it: as
     * [routeInsetPlace] places it, or above [above] the next larger of its sizes that has room, past the share it keeps upright;
     * none once no size is left ([ended]).
     */
    fun place(density: Density, map: Size, cover: MapCover, points: List<MapPoint>, names: Size): InsetPlace? = with(density) {
        val least = above ?: return routeInsetPlace(map, cover, points, names, upright)
        if (points.isEmpty()) return null
        placeAtFirst(INSET_SCALES.filter { it > least }.sorted(), map, cover, routeSpans(points), names)
    }

    /** Tells that the card at [place] left out the name of where its first ride is boarded, or was too small to draw. */
    fun unnamed(place: InsetPlace?) {
        val scale = place?.scale ?: return
        if (above.let { it == null || it < scale }) above = scale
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
    onCard: (InsetMarks?) -> Unit,
    onUnnamed: () -> Unit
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
    val avoid = state.mapRoute.pills.map { it.at } + listOfNotNull(state.mapRoute.destinationMark(state.destination?.point))
    fun screen(point: MapPoint) = main.projection.toScreenLocation(LatLng(point.latitude, point.longitude)).let { Offset(it.x, it.y) }
    // The card's map keeps its points below the title „In Köln“ in its corner, the own position's halo included.
    val measurer = rememberTextMeasurer()
    val titleStyle = Quervia.type.label.copy(fontWeight = FontWeight.SemiBold)
    val fixed = remember(inset, density, titleStyle, state.mapRoute, view) {
        with(density) { fixedInset(inset, state.mapRoute, measurer.measure(inset.label, titleStyle).size.height, view) }
    }
    // A card too small for its map, or for its walk to be read, gives way to the next larger size, or to none.
    val latestOnSmall by rememberUpdatedState(onUnnamed)
    LaunchedEffect(fixed == null, view) { if (fixed == null) latestOnSmall() }
    if (fixed == null) return
    val frame = remember(rests, size, fixed) {
        frameOf(fixed, view, FIXED_VIEW_PADDING_DP).map(::screen)
    }
    val marks = remember(rests, size, avoid) { avoid.map(::screen) }
    val onScreen = remember(rests, size, state.mapRoute) { state.mapRoute.legs.map { it.points.map(::screen) } }
    val route = remember(onScreen) { onScreen.flatten().takeIf { it.isNotEmpty() }?.bounds }
    val lines = remember(onScreen) { onScreen.flatMap { it.zipWithNext(::Segment) } }
    // The part of the map its cover leaves free.
    val free = (cover ?: MapCover(0f, 0f)).let { Rect(it.left, it.top, size.width - it.right, size.height - it.bottom) }
    val textPx = stopTextSize(density.fontScale) * density.density
    val names = remember(rests, size, state.mapRoute, textPx) { endNames(state.mapRoute, textPx, ::screen) }
    val at = insetCorner(free, spot, marks, frame, InsetBeside(place?.side, route, names, lines)).takeIf { size != IntSize.Zero }
    val own = state.position?.takeUnless { it.approximate }?.point
    val halo = remember(rests, size, own) { own?.let(::screen) }
    val placed = at?.let { insetMarks(Rect(it, spot.card), frame, density.density, free, PointerAround(halo, lines, spot.room)) }
    val latestOnCard by rememberUpdatedState(onCard)
    DisposableEffect(placed) {
        latestOnCard(placed)
        onDispose { latestOnCard(null) }
    }
    Box(Modifier.fillMaxSize().onSizeChanged { size = it }) {
        placed?.let {
            InsetFrame(frame.takeIf { _ -> it.outlined }, it.pointer, it.area, free)
            InsetCard(state, style, inset, fixed, view, it.card.topLeft, onUnnamed)
        }
    }
}

/**
 * The frame on the main map around the inset's area, and the [pointer] from the card to it ([pointerLine]); [hidden] is where the
 * main map names no route stop. Neither runs beyond the [free] map, over the bars around it.
 */
@Composable
private fun InsetFrame(frame: List<Offset>?, pointer: Segment, hidden: Rect, free: Rect) {
    val ink = Quervia.colors.text
    Canvas(
        Modifier.fillMaxSize().semantics {
            insetPointer = pointer
            insetHidden = hidden
            insetFrame = frame
        }
    ) {
        clipRect(free.left, free.top, free.right, free.bottom) {
            if (frame != null) {
                val outline = Path().apply {
                    moveTo(frame[0].x, frame[0].y)
                    frame.drop(1).forEach { lineTo(it.x, it.y) }
                    close()
                }
                drawPath(outline, ink, style = Stroke(POINTER_WIDTH.dp.toPx()))
            }
            drawLine(ink, pointer.from, pointer.to, strokeWidth = POINTER_WIDTH.dp.toPx())
        }
    }
}

/** The frame drawn around the inset's area on the main map, in the overlay's pixels; null where it is too small to draw. */
internal val InsetFrameDrawn = SemanticsPropertyKey<List<Offset>?>("InsetFrameDrawn")
private var SemanticsPropertyReceiver.insetFrame by InsetFrameDrawn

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

/** The card: the same map, fixed on the inset's area, with „In Köln“ in its corner. */
@Composable
private fun InsetCard(
    state: PlannerState,
    style: String,
    inset: TripInset,
    fixed: FixedView,
    view: Size,
    at: Offset,
    onUnnamed: () -> Unit
) {
    val colors = Quervia.colors
    val shape = RoundedCornerShape(14.dp)
    val names = remember { ShownNames() }
    // The card names at least where its first ride is boarded; told once the names have rested where it does not.
    val boarding = remember(state.mapRoute, inset) { firstBoarding(state.mapRoute, inset) }
    val latestOnUnnamed by rememberUpdatedState(onUnnamed)
    val named = names.named
    LaunchedEffect(named, boarding, view) {
        if (named == null || boarding == null) return@LaunchedEffect
        delay(NAMES_REST_MS)
        if (named.none { metersBetween(it, boarding) < 1.0 }) latestOnUnnamed()
    }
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
            MapPlace(Modifier.fillMaxSize()) { modifier -> RouteMap(style, shown, {}, modifier, saveKey = "inset") }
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

/** How long the card's names rest before it counts which of them are set: its map moves to its area first. */
private const val NAMES_REST_MS = 600L

/**
 * The card's size, its [margin] from the free map's edges and the [room] it and its hairline keep from a mark; the [gap] between
 * it and the route framed beside it, and the least room the route needs [beside] it.
 */
internal class InsetSpot(val card: Size, val margin: Float, val room: Float, val gap: Float = 0f, val beside: Float = 0f)

/**
 * The corners of the area the inset shows: its points fitted with [padding] at the sides, [FixedView.bottom] below and the
 * [FixedView.top] room above into a map of [view]'s size, as the fixed map frames them, so the frame is as wide and as high as
 * what the card shows.
 */
private fun frameOf(fixed: FixedView, view: Size, padding: Float): List<MapPoint> {
    val points = fixed.points
    val south = points.minOf { it.latitude }
    val north = points.maxOf { it.latitude }
    val west = points.minOf { it.longitude }
    val east = points.maxOf { it.longitude }
    val across = cos(Math.toRadians((south + north) / 2))
    // Degrees of latitude per dp of the card, east-west distances counted as on the ground.
    val perDp = maxOf(
        (east - west) * across / (view.width - 2 * padding),
        (north - south) / (view.height - fixed.bottom - fixed.top)
    )
    val halfHigh = perDp * view.height / 2
    val halfWide = perDp * view.width / 2 / across
    // The points stand in the middle of the room below the title, so the area reaches further north than south.
    val middleLat = (south + north) / 2 + perDp * (fixed.top - fixed.bottom) / 2
    val middleLon = (west + east) / 2
    return listOf(
        MapPoint(middleLat + halfHigh, middleLon - halfWide),
        MapPoint(middleLat + halfHigh, middleLon + halfWide),
        MapPoint(middleLat - halfHigh, middleLon + halfWide),
        MapPoint(middleLat - halfHigh, middleLon - halfWide)
    )
}

// Frame and hairline alike: thinner, the hairline is lost on the map's streets.
private const val POINTER_WIDTH = 1.5f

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
internal const val TITLE_EDGE = TITLE_MARGIN + 2f * TITLE_PADDING
private const val MARK_ROOM = 24

// Between the card and the route framed beside it.
private const val ROUTE_GAP = 16

private const val METERS_PER_DEGREE = 111_320.0

// A phone upright keeps about 140 dp beside the card; less than this would squeeze the route into a line.
private const val ROUTE_BESIDE = 96
