package de.quervia.app.map

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import de.quervia.app.data.MapPoint
import de.quervia.app.planner.MapLeg
import de.quervia.app.planner.MapRoute
import de.quervia.app.planner.NameRank
import de.quervia.app.planner.RouteLook
import de.quervia.app.planner.StopLabel
import kotlin.math.ceil
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point

/** How far a stop's name stands from its ring, in ems. */
internal const val LABEL_OFFSET = .9f

/** Which stop name the map keeps first where names collide: by its rank, then by its place in the trip. */
internal const val ORDER = "order"

/** The [NameRank] of a stop's name. */
internal const val RANK = "rank"

/** The sides a stop's name may take, as letters of [LabelSide] in the order MapLibre tries them. */
internal const val SIDES = "sides"

/** The letter of the side a stop's name tries first. */
internal const val FIRST_SIDE = "first"

/**
 * The side of its ring a stop's name stands on. MapLibre names its [anchor] by the side of the text that touches the ring: "right"
 * puts the name west of it; [x] and [y] point from the ring to the name.
 */
internal enum class LabelSide(val letter: Char, val anchor: String, val x: Float, val y: Float) {
    WEST('W', "right", -1f, 0f),
    EAST('E', "left", 1f, 0f),
    BELOW('B', "top", 0f, 1f),
    ABOVE('A', "bottom", 0f, -1f);

    companion object {
        /** Every order of every set of the [sides]: a name may turn away from its vehicle in any direction. */
        fun orders(sides: List<LabelSide> = entries): List<List<LabelSide>> =
            sides.flatMap { side -> listOf(listOf(side)) + orders(sides - side).map { listOf(side) + it } }
    }
}

/**
 * Towards the middle of the free map first, then away from it, then below and above the ring; the sides pointing along [away],
 * such as from the vehicle to the stop it runs to, before those pointing back; the side facing a card on the map, [last], after
 * all others, since the card's line to its area runs through that side.
 */
internal fun sideOrder(leansWest: Boolean, last: LabelSide? = null, away: Offset = Offset.Zero): List<LabelSide> = if (leansWest) {
    listOf(LabelSide.WEST, LabelSide.EAST, LabelSide.BELOW, LabelSide.ABOVE)
} else {
    listOf(LabelSide.EAST, LabelSide.WEST, LabelSide.BELOW, LabelSide.ABOVE)
}.sortedByDescending { it.x * away.x + it.y * away.y }.sortedBy { it == last }

/** A name of [size] beside its ring at [at] on the screen, [offset] pixels away from the ring. */
internal class PlacedName(val at: Offset, val size: Size, val offset: Float) {
    /** The box the name takes on [side] of its ring. */
    fun box(side: LabelSide): Rect {
        val left = when (side) {
            LabelSide.WEST -> at.x - offset - size.width
            LabelSide.EAST -> at.x + offset
            LabelSide.BELOW, LabelSide.ABOVE -> at.x - size.width / 2
        }
        val top = when (side) {
            LabelSide.WEST, LabelSide.EAST -> at.y - size.height / 2
            LabelSide.BELOW -> at.y + offset
            LabelSide.ABOVE -> at.y - offset - size.height
        }
        return Rect(Offset(left, top), size)
    }
}

/** A straight line on the screen, such as the hairline from the inset's card to the area it shows. */
internal data class Segment(val from: Offset, val to: Offset) {
    /** The least distance between this piece of line and [box]; none where it runs through it. */
    fun distanceTo(box: Rect): Float = if (crosses(box)) {
        0f
    } else {
        minOf(
            minOf(box.distanceTo(from), box.distanceTo(to)),
            listOf(box.topLeft, box.topRight, box.bottomLeft, box.bottomRight).minOf { distanceTo(it) }
        )
    }

    /** Whether the line runs through [box] or touches it: clipped to the box, some of it is left. */
    fun crosses(box: Rect): Boolean {
        var enter = 0f
        var leave = 1f
        val dx = to.x - from.x
        val dy = to.y - from.y
        // Each edge of the box as the line's way across it (p) and how far inside it starts (q).
        val edges = listOf(-dx to from.x - box.left, dx to box.right - from.x, -dy to from.y - box.top, dy to box.bottom - from.y)
        for ((p, q) in edges) {
            if (p == 0f) {
                if (q < 0f) return false
            } else {
                val t = q / p
                if (p < 0f) enter = maxOf(enter, t) else leave = minOf(leave, t)
            }
        }
        return enter <= leave
    }
}

/**
 * Where the route's names may stand on the screen: whole on the [free] map, never over [keepClear], such as a card on it, nor
 * over one of the [obstacles], such as the position with its halo or a control laid over the map, nor across one of the [lines]
 * drawn over the map; the side facing that card, [last], is tried last. Over [hidden], such as the area a card shows enlarged, no
 * name stands and no stop in it is named. What else stands on the map, [around] it, the names keep clear of too.
 */
internal class NameRoom(
    val free: Rect,
    val keepClear: Rect? = null,
    val lines: List<Segment> = emptyList(),
    val last: LabelSide? = null,
    val hidden: Rect? = null,
    val around: NamesAround = NamesAround()
) {
    fun withLines(more: List<Segment>) = NameRoom(free, keepClear, lines + more, last, hidden, around)

    fun around(more: NamesAround) = NameRoom(free, keepClear, lines, last, hidden, more)
}

/**
 * What stands on the map besides the route that its names keep clear of: the [obstacles], such as a control laid over the map,
 * and the position's [halo], each grown by its clearance; and where the map shows a whole trip above the list, the [spread] they
 * keep apart.
 */
internal class NamesAround(val obstacles: List<Rect> = emptyList(), val spread: Spread? = null, val halo: Rect? = null) {
    /** Without the halo: the stop acted at next keeps its name though the rider stands at it. */
    fun withoutHalo() = NamesAround(obstacles, spread)
}

/**
 * Of the sides in [order], those on which [name] lies whole in the [room]; none where it fits nowhere, and the name is then left
 * out rather than cut.
 */
internal fun fittingSides(name: PlacedName, order: List<LabelSide>, room: NameRoom): List<LabelSide> = order.filter { side ->
    val box = name.box(side)
    val free = room.free
    box.left >= free.left &&
        box.top >= free.top &&
        box.right <= free.right &&
        box.bottom <= free.bottom &&
        room.keepClear?.overlaps(box) != true &&
        room.hidden?.overlaps(box) != true &&
        room.around.obstacles.none { it.overlaps(box) } &&
        room.around.halo?.overlaps(box) != true &&
        room.lines.none { it.crosses(box) }
}

/**
 * The size of a name as MapLibre sets it: each of its [lines] broken where MapLibre may break it, after a space, a hyphen, a
 * slash or a middle dot, into as few lines as keep each within [maxWidth], as even as possible; [lineHeight] apart. [measure]
 * gives the width of a piece of text.
 */
internal fun wrappedSize(lines: List<String>, measure: (String) -> Float, maxWidth: Float, lineHeight: Float): Size {
    val set = lines.flatMap { balanced(it, measure, maxWidth) }
    return Size(set.maxOfOrNull { measure(it.trim()) } ?: 0f, set.size * lineHeight)
}

private fun balanced(line: String, measure: (String) -> Float, maxWidth: Float): List<String> {
    val whole = measure(line)
    if (whole <= maxWidth) return listOf(line)
    // Pieces of the line that end where it may break.
    val pieces = Regex("""[^ \-/·]*[ \-/·]*""").findAll(line).map { it.value }.filter { it.isNotEmpty() }.toList()
    val count = ceil(whole / maxWidth).toInt()
    val target = whole / count
    // The least badness of setting the first i pieces, and where its last line began: each line as close to the target as it can.
    val badness = DoubleArray(pieces.size + 1) { Double.MAX_VALUE }.also { it[0] = 0.0 }
    val from = IntArray(pieces.size + 1)
    for (end in 1..pieces.size) {
        for (start in 0 until end) {
            if (badness[start] == Double.MAX_VALUE) continue
            val width = measure(pieces.subList(start, end).joinToString("").trim())
            val cost = badness[start] + (width - target).toDouble().let { it * it }
            if (cost < badness[end]) {
                badness[end] = cost
                from[end] = start
            }
        }
    }
    val set = mutableListOf<String>()
    var end = pieces.size
    while (end > 0) {
        set += pieces.subList(from[end], end).joinToString("")
        end = from[end]
    }
    return set.reversed()
}

/**
 * The size of [label]'s name at [textPx], measured with the system's sans serif in [regular] or, for the next stop, [bold]. MapLibre
 * draws it in Noto Sans, which runs a little wider: [NOTO_WIDER] makes room for that, and [NAME_EDGE_EM] around it for the halo and
 * a little to spare. MapLibre breaks lines at ten ems and sets them 1.2 ems apart.
 */
internal fun labelSize(label: StopLabel, textPx: Float, regular: Paint, bold: Paint): Size {
    val paint = (if (label.next) bold else regular).apply { textSize = textPx }
    val text = wrappedSize(label.lines, { paint.measureText(it) * NOTO_WIDER }, MAX_WIDTH_EM * textPx, LINE_HEIGHT_EM * textPx)
    val edge = 2 * NAME_EDGE_EM * textPx
    return Size(text.width + edge, text.height + edge)
}

private const val NOTO_WIDER = 1.1f
private const val MAX_WIDTH_EM = 10f
private const val LINE_HEIGHT_EM = 1.2f
private const val NAME_EDGE_EM = .25f

/**
 * The sides each name of the route may take in the [room], by the names' order, each leaning towards the free map's middle
 * first; [place] puts a name beside its ring on the screen.
 */
internal fun MapRoute.labelSides(
    place: (StopLabel) -> PlacedName,
    room: NameRoom,
    course: RouteCourse = RouteCourse()
): List<List<LabelSide>> = labels.map { label ->
    val name = place(label)
    val away = course.vehicle?.takeIf { label.next }?.let { name.at - it } ?: Offset.Zero
    val order = sideOrder(leansWest = name.at.x > room.free.center.x, room.last, away)
    // No name on the route: neither across a walk, whose dots would run through its letters, nor across a ride, its own track
    // included, nor over a mark of the route other than its own ring: a stop's ring, the destination's dot, the vehicle. Where no
    // side is free, the name gives way; the stop acted at next keeps its name, giving up first the rides, then, standing at it, the
    // position's halo, and only where no side is left the marks; never the walks.
    if (room.hidden?.contains(name.at) == true) return@map emptyList()
    fun offMarks(sides: List<LabelSide>) = sides.filter { side ->
        val box = name.box(side)
        // A mark centred within its own ring of the stop is the stop's: its ring, or the rider standing at it.
        course.marks.none { (it.center - name.at).getDistance() > it.width / 2 && it.overlaps(box) }
    }
    val strict = offMarks(fittingSides(name, order, room.withLines(course.walks + course.rides)))
    if (strict.isNotEmpty() || !label.next) {
        strict
    } else {
        val offRides = fittingSides(name, order, room.withLines(course.walks))
        val offHalo by lazy { fittingSides(name, order, room.around(room.around.withoutHalo()).withLines(course.walks)) }
        offMarks(offRides).ifEmpty { offMarks(offHalo) }.ifEmpty { offRides }.ifEmpty { offHalo }
    }
}

/**
 * The route on the screen, which no stop's name lies on: the [walks], dotted, the [rides] and the [marks] of its stops, ends and
 * vehicle; and the [vehicle] riding to the stop acted at next, whose side that name turns away from.
 */
internal class RouteCourse(
    val walks: List<Segment> = emptyList(),
    val rides: List<Segment> = emptyList(),
    val vehicle: Offset? = null,
    val marks: List<Rect> = emptyList()
)

/** Whether a stretch of the route is walked. */
internal val RouteLook.walked get() = this == RouteLook.WALK || this == RouteLook.WALKED || this == RouteLook.OFFERED_WALK

/**
 * The map's room for the route's stop names: the free map under [cover], and a card over it such as the trip's inset to
 * [keepClear] of, with the [lines] drawn from it, on the side [last] of the names where it stands; [hidden] where the map names
 * no route stop, such as around the area the card shows. Passed this way, so that
 * [RouteMap]'s signature stays as it is.
 */
@Immutable
internal data class NameCover(
    val cover: MapCover?,
    val keepClear: Rect? = null,
    val lines: List<Segment> = emptyList(),
    val last: LabelSide? = null,
    val hidden: Rect? = null
) {
    /** The room on a map view of [width] x [height] pixels; none before it is laid out. */
    fun room(width: Int, height: Int): NameRoom? = if (width <= 0 || height <= 0) {
        null
    } else {
        val free = Rect(cover?.left ?: 0f, cover?.top ?: 0f, width - (cover?.right ?: 0f), height - (cover?.bottom ?: 0f))
        NameRoom(free, keepClear, lines, last, hidden)
    }
}

/**
 * The room a map's caller gives the route's stop names; without it they keep to the map's free part under its cover. It changes
 * with the controls and the card, so it is read where it is used.
 */
internal val LocalNameCover = compositionLocalOf<NameCover?> { null }

/**
 * Where the route's stop names stand on the map, in pixels of the map, so that a note laid over it can keep clear of them; also
 * the ring of the stop acted at next. None until the map has set them in a room.
 */
internal class ShownNames {
    var boxes by mutableStateOf<List<Rect>?>(null)

    /** The stops whose names the map has set; none until it has set them in a room. */
    var named by mutableStateOf<List<MapPoint>?>(null)
}

/** The room a map's caller keeps for its notes over the map; the map tells it where its names stand. */
internal val LocalShownNames = compositionLocalOf<ShownNames?> { null }

/** Half the room a stop's ring takes on the map, in dp: it does not grow with the font. */
private const val RING_DP = 10f

/**
 * Sets each stop name of the route on a side of its ring where it lies whole in the map's room, or leaves it out: MapLibre itself
 * only keeps names apart from each other and lets them run off the map or under a card. Sets the names only when that changes.
 */
internal class RouteNames(private val names: ShownNames? = null, private val density: Float = 1f) {
    private var fitted: Pair<List<List<LabelSide>>, List<StopLabel>>? = null
    private val regular = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.DEFAULT }
    private val bold = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.DEFAULT_BOLD }

    /** The next [fit] sets the names whatever they were: the route has changed. */
    fun reset() {
        fitted = null
    }

    /** The size of [label]'s name at [textPx], as the map sets it. */
    fun sizeOf(label: StopLabel, textPx: Float): Size = labelSize(label, textPx, regular, bold)

    /**
     * The room the names of where [route]'s rides begin and end need at [textPx]: the widest and the highest of them, with
     * [edge] around them on each side.
     */
    fun endsRoom(route: MapRoute, textPx: Float, edge: Float): Size {
        val sizes = route.endLabels.map { sizeOf(it, textPx) }
        return if (sizes.isEmpty()) Size.Zero else Size(sizes.maxOf { it.width } + 2 * edge, sizes.maxOf { it.height } + 2 * edge)
    }

    /** Where the names last set stand on the screen, with the ring of the stop acted at next; none before they are fitted. */
    var boxes: List<Rect> = emptyList()
        private set

    fun fit(style: Style, map: MapLibreMap, route: MapRoute, room: NameRoom?, textPx: Float) {
        val (shown, placed, sides) = if (room == null) {
            Fitted(route, emptyList(), route.labels.map { sideOrder(leansWest = false) })
        } else {
            fitIn(room, map, route, textPx)
        }
        boxes = room?.let { shownBoxes(shown, placed, sides) }.orEmpty()
        names?.boxes = room?.let { boxes }
        names?.named = room?.let { shown.labels.filterIndexed { i, _ -> sides.getOrNull(i)?.isNotEmpty() == true }.map { it.at } }
        val set = sides to shown.labels
        if (set == fitted) return
        fitted = set
        setLabels(style, shown, sides)
    }

    /** The route's names fitted into [room]: the route they are set for, where they stand and the sides each may take. */
    private fun fitIn(room: NameRoom, map: MapLibreMap, route: MapRoute, textPx: Float): Fitted {
        fun screen(point: MapPoint) = map.projection.toScreenLocation(LatLng(point.latitude, point.longitude)).let { Offset(it.x, it.y) }
        fun placedOf(r: MapRoute) = r.labels.map { PlacedName(screen(it.at), sizeOf(it, textPx), LABEL_OFFSET * textPx) }
        val placed = placedOf(route)
        val course = courseOf(map, route, placed, ::screen)
        val gap = 2 * LABEL_PADDING * density
        fun sidesOf(r: MapRoute, at: List<PlacedName>): List<List<LabelSide>> {
            val byLabel = r.labels.zip(at).toMap()
            val fitting = besideNext(r, at, endsApart(r.labelSides(byLabel::getValue, room, course), at, gap), gap)
            // Above the list only the names that keep apart, of those that fit.
            val spread = room.around.spread?.let { spreadNames(r.labels, at.map { it.at }, it) { i -> fitting[i].isNotEmpty() } }
            return fitting.mapIndexed { i, sides -> if (spread == null || i in spread) sides else emptyList() }
        }
        val fitting = Fitted(route, placed, sidesOf(route, placed))
        // In a vehicle the stop where the next ride is boarded, where it lies on the free map, comes before „Aussteigen“: the stop
        // to get off at gives that line up first, and keeps its name where the two still cannot stand.
        val shorter = route.takeIf { !boardingNamed(it, placed, fitting.sides, room.free) }?.withoutAction()?.takeIf { it != route }
            ?.let { r -> placedOf(r).let { at -> Fitted(r, at, sidesOf(r, at)) } }
        return shorter ?: fitting
    }

    /** The route's lines in view on the screen, and its marks: the names' stops, every ride's rings, start, destination, vehicle. */
    private fun courseOf(map: MapLibreMap, route: MapRoute, placed: List<PlacedName>, screen: (MapPoint) -> Offset): RouteCourse {
        val (walks, rides) = route.legs.partition { it.look.walked }
        // Only what lies in view: a tilted camera mirrors the ground behind it onto the screen.
        val seen = map.seenArea()
        fun List<MapLeg>.segments() = flatMap { leg -> seen.pieces(leg.points).flatMap { it.map(screen).zipWithNext(::Segment) } }
        val vehicle = route.vehicle?.let { screen(it.at) }
        val ring = RING_DP * density
        val rings = route.legs.filter { it.line != null && it.points.size >= 2 }.flatMap { listOf(it.points.first(), it.points.last()) }
        val ends = listOfNotNull(route.legs.firstOrNull()?.points?.firstOrNull(), route.legs.lastOrNull()?.points?.lastOrNull())
        val marks = (placed.map { it.at } + (rings + ends).distinct().filter(seen::contains).map(screen) + listOfNotNull(vehicle))
            .map { Rect(it, ring) }
        return RouteCourse(walks.segments(), rides.segments(), vehicle, marks)
    }

    /** Where the names just set stand on the screen, and the ring of the stop acted at next, for what else lies on the map. */
    private fun shownBoxes(route: MapRoute, placed: List<PlacedName>, sides: List<List<LabelSide>>): List<Rect> =
        route.labels.flatMapIndexed { i, label ->
            val side = sides.getOrNull(i)?.firstOrNull() ?: return@flatMapIndexed emptyList()
            val name = placed[i]
            listOf(name.box(side)) + listOfNotNull(Rect(name.at, RING_DP * density).takeIf { label.next })
        }
}

/** A route's names as fitted: the [route] they are set for, where they stand ([placed]) and the [sides] each may take. */
private data class Fitted(val route: MapRoute, val placed: List<PlacedName>, val sides: List<List<LabelSide>>)

/**
 * The sides a stop's name tries, by the letters of [SIDES] each name carries: only those on which it lies whole on the free map.
 * MapLibre turns a name to another of them only where it would cover another name; a name with no side is not set at all.
 */
internal fun labelAnchors(): Expression {
    // Every branch of a "match" must have the same type, and a literal array's type holds its length: each list of sides is
    // filled up to all four with its last side, which MapLibre then only tries again.
    fun offsets(sides: List<LabelSide>) = (sides + List(LabelSide.entries.size - sides.size) { sides.last() })
        .joinToString(", ") { "\"${it.anchor}\", [${it.x * LABEL_OFFSET}, ${it.y * LABEL_OFFSET}]" }
    val keys = LabelSide.orders()
    val cases = keys.joinToString(", ") { sides -> "\"${sides.key()}\", [\"literal\", [${offsets(sides)}]]" }
    return Expression.raw("""["match", ["get", "$SIDES"], $cases, ["literal", [${offsets(sideOrder(false))}]]]""")
}

private fun List<LabelSide>.key() = joinToString("") { it.letter.toString() }

/** The side a [SIDES] key names first. */
internal fun firstSide(key: String): LabelSide? = LabelSide.entries.firstOrNull { it.letter == key.firstOrNull() }

/** Sets the stop names of [route], each with the sides in [sides] by the names' order; a name with none is left out. */
internal fun setLabels(style: Style, route: MapRoute, sides: List<List<LabelSide>>) {
    val ends = route.endLabels
    style.getSourceAs<GeoJsonSource>(ROUTE_LABELS)?.setGeoJson(
        FeatureCollection.fromFeatures(
            route.labels.mapIndexedNotNull { i, label ->
                val shown = sides.getOrElse(i) { sideOrder(false) }.takeIf { it.isNotEmpty() } ?: return@mapIndexedNotNull null
                Feature.fromGeometry(Point.fromLngLat(label.at.longitude, label.at.latitude)).also {
                    it.addStringProperty(LABEL_NAME, label.text)
                    label.platform?.let { platform -> it.addStringProperty(LABEL_PLATFORM, platform) }
                    label.action?.let { action -> it.addStringProperty(LABEL_ACTION, action) }
                    it.addBooleanProperty("next", label.next)
                    it.addBooleanProperty(END, label in ends)
                    it.addNumberProperty(ORDER, label.rank.ordinal * route.labels.size + i)
                    it.addStringProperty(RANK, label.rank.name)
                    it.addStringProperty(SIDES, shown.key())
                    it.addStringProperty(FIRST_SIDE, shown.first().letter.toString())
                }
            }.toTypedArray()
        )
    )
}

/** The names of where the route's rides begin and end: its first and its last; on board a stop only passed is no end. */
internal val MapRoute.endLabels: List<StopLabel> get() =
    listOfNotNull(labels.firstOrNull()?.takeIf { it.rank != NameRank.PASSED }, labels.lastOrNull()).distinct()
