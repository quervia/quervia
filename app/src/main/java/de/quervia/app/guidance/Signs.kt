package de.quervia.app.guidance

/** Signs list destinations separated by commas or semicolons; a few are enough to recognise the sign. */
internal fun RouteStep.destinations(limit: Int): List<String> =
    towards?.split(',', ';')?.map { it.trim() }?.filter { it.isNotEmpty() }?.distinct()?.take(limit).orEmpty()

/** Motorway interchanges are named as such ("Kreuz Köln-Ost"), every other junction is an exit. */
internal fun RouteStep.junctionLabel(): String? = junction?.let {
    if (it.startsWith("Kreuz") || it.startsWith("Dreieck") || it.startsWith("Autobahn")) it else "Ausfahrt $it"
}

/**
 * The first place the signs name, whole: a sign's "Bergisch Gladbach - Refrath" is the town and its district, of which the town
 * is enough to read at a glance.
 */
internal fun RouteStep.firstPlace(): String? = destinations(limit = 1).firstOrNull()?.substringBefore(" - ")?.trim()?.ifEmpty { null }

/** The junction a keep-left or keep-right names on screen, as the voice does; other turns do not show one. */
internal fun RouteStep.shownJunction(): String? = junctionLabel()?.takeIf { turn == Turn.KEEP_LEFT || turn == Turn.KEEP_RIGHT }

/**
 * The instruction with the junction after it, where one line has to hold both: "Links halten auf die A 4 Richtung Olpe – Kreuz
 * Köln-Ost".
 */
internal fun RouteStep.withJunction(onFoot: Boolean = false): String = instruction(onFoot) + shownJunction()?.let { " – $it" }.orEmpty()
