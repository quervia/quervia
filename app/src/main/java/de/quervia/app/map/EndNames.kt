package de.quervia.app.map

/**
 * The [sides] of the names [placed] on the screen with the first sides of the first and the last name, the route's ends, [gap]
 * apart where some of their sides are: MapLibre sets each name on the first of its sides that is free, and would drop the later
 * end where the earlier one took a side beside it. The first name keeps its own first choice where it can.
 */
internal fun endsApart(sides: List<List<LabelSide>>, placed: List<PlacedName>, gap: Float): List<List<LabelSide>> {
    val last = sides.lastIndex
    val apart = if (last < 1) {
        null
    } else {
        sides[0].flatMap { a -> sides[last].map { b -> a to b } }
            .firstOrNull { (a, b) -> !placed[0].box(a).inflate(gap).overlaps(placed[last].box(b)) }
    }
    return apart?.let { (first, end) ->
        sides.toMutableList().apply {
            set(0, listOf(first) + (sides[0] - first))
            set(last, listOf(end) + (sides[last] - end))
        }
    } ?: sides
}
