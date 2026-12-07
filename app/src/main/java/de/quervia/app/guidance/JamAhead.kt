package de.quervia.app.guidance

import de.quervia.app.data.Jam
import de.quervia.app.data.SECONDS_PER_MINUTE
import kotlin.math.ceil

internal data class JamAhead(val jam: Jam, val meters: Double)

/** Jams further ahead than this are not shown while driving; the arrival time already counts them. */
internal const val JAM_SHOWN_WITHIN = 20_000.0

/** "Stau" where traffic stands, else slow traffic, as the reports tell them apart; lower case to follow other words. */
internal fun Jam.kind() = if (standing) "Stau" else "stockender Verkehr"

/** " auf der A5", or nothing without a road. */
internal fun Jam.onRoad() = road?.let { " auf der $it" }.orEmpty()

/** The minutes it costs, rounded up as durations are. */
internal fun Jam.minutes() = ceil(delaySeconds / SECONDS_PER_MINUTE).toInt()

/** "Mit 12 Min. Stau auf der A5 und A3": what the jams on a route add, already counted in its duration; null without jams. */
internal fun routeJamsLabel(jams: List<Jam>?): String? {
    if (jams.isNullOrEmpty()) return null
    val roads = jams.mapNotNull { it.road }.distinct()
    val on = if (roads.isEmpty()) "" else " auf der " + roads.joinToString(" und ")
    return "Mit ${durationLabel(jams.sumOf { it.delaySeconds })} Stau$on"
}

/** The jam line while driving: "Stau in 4,2 km auf der A5 · +6 Min.", inside it "Stau auf der A5 · +6 Min.". */
internal fun jamLabel(ahead: JamAhead): String {
    val distance = if (ahead.meters > 0) " in ${distanceLabel(ahead.meters)}" else ""
    return "${ahead.jam.kind().replaceFirstChar { it.uppercase() }}$distance${ahead.jam.onRoad()} · +${ahead.jam.minutes()} Min."
}
