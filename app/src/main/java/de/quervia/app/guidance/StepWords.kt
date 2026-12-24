package de.quervia.app.guidance

/**
 * Where the step leads: the street by name, else the road the signs name ("auf die A 3"), else the kind of way without a name
 * („auf den Radweg“, „auf den Weg“, and „, weiter auf dem Radweg“ when the same kind of way goes on after a turn).
 */
internal fun RouteStep.onto(): String = ontoNamedStairs() ?: street?.let { " auf $it" } ?: (towardsRef ?: ref)?.let { " auf die $it" }
    ?: wayName()?.let { if (sameWay) ", weiter auf ${it.on}" else " auf ${it.onto}" }.orEmpty()

/** Stairs with a street name: „auf die Kieseltreppe“ where the name says so itself, else „über die Treppe auf Augustastraße“. */
private fun RouteStep.ontoNamedStairs(): String? = street?.takeIf { way == Way.STAIRS }?.let {
    if (it.endsWith("treppe", ignoreCase = true)) " auf die $it" else " über die Treppe auf $it"
}

/** A kind of way as the steps name it: moving [onto] it („den Radweg“) and staying [on] it („dem Radweg“). */
private class WayName(val onto: String, val on: String)

/** The kind of way a rider can tell apart; service roads and other roads without a name are not named. */
private fun RouteStep.wayName(): WayName? = when (way) {
    Way.CYCLEWAY -> WayName("den Radweg", "dem Radweg")
    Way.PATH, Way.TRACK -> WayName("den Weg", "dem Weg")
    Way.STAIRS -> WayName("die Treppe", "der Treppe")
    Way.SERVICE, Way.ROAD, null -> null
}

/**
 * What to do, in one short line: the manoeuvre, where it leads and at a fork of the signs only their first place ("Links halten auf
 * die A 4 Richtung Olpe"). The junction stands on a line of its own ([junctionLabel]); further places only the voice says.
 * [onFoot] a start without a street reads „Losgehen“.
 */
internal fun RouteStep.instruction(onFoot: Boolean = false): String = when (turn) {
    Turn.DEPART -> start(onFoot)
    Turn.CONTINUE -> straightOn()
    Turn.ROUNDABOUT -> (exit?.let { "Im Kreisverkehr $it. Ausfahrt" } ?: "In den Kreisverkehr") + onto()
    Turn.KEEP_LEFT, Turn.KEEP_RIGHT -> MANOEUVRES.getValue(turn) + onto() + firstPlace()?.let { " Richtung $it" }.orEmpty()
    Turn.SLIGHT_LEFT, Turn.LEFT, Turn.SHARP_LEFT, Turn.SLIGHT_RIGHT, Turn.RIGHT, Turn.SHARP_RIGHT, Turn.UTURN ->
        MANOEUVRES.getValue(turn) + onto()
    Turn.ARRIVE -> "Zum Ziel"
}

private val MANOEUVRES = mapOf(
    Turn.SLIGHT_LEFT to "Leicht links",
    Turn.LEFT to "Links abbiegen",
    Turn.SHARP_LEFT to "Scharf links",
    Turn.SLIGHT_RIGHT to "Leicht rechts",
    Turn.RIGHT to "Rechts abbiegen",
    Turn.SHARP_RIGHT to "Scharf rechts",
    Turn.UTURN to "Wenden",
    Turn.KEEP_LEFT to "Links halten",
    Turn.KEEP_RIGHT to "Rechts halten"
)

private fun RouteStep.start(onFoot: Boolean): String {
    val on = onto()
    return if (on.isNotEmpty()) {
        "Los$on"
    } else if (onFoot) {
        "Losgehen"
    } else {
        "Losfahren"
    }
}

private fun RouteStep.straightOn(): String {
    val on = onto()
    val same = wayName()?.takeIf { sameWay }
    return when {
        on.isEmpty() -> "Geradeaus weiter"
        same != null -> "Weiter auf ${same.on}"
        else -> "Weiter$on"
    }
}
