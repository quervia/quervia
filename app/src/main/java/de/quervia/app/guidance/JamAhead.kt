package de.quervia.app.guidance

import de.quervia.app.data.Jam
import de.quervia.app.data.SECONDS_PER_MINUTE
import kotlin.math.ceil

internal data class JamAhead(val jam: Jam, val meters: Double)

/** Jams and other traffic reports further ahead than this are not shown while driving. */
internal const val TRAFFIC_SHOWN_WITHIN = 20_000.0

/** "Stau" where traffic stands, else slow traffic, as the reports tell them apart; lower case to follow other words. */
internal fun Jam.kind() = if (standing) "Stau" else "stockender Verkehr"

internal fun Jam.onRoad() = onRoad(road)

/** " auf der A5", or nothing without a road. */
internal fun onRoad(road: String?) = road?.let { " auf der $it" }.orEmpty()

/** " auf der A5 und A3" for the distinct roads, or nothing without any. */
internal fun onRoads(roads: List<String?>) =
    roads.filterNotNull().distinct().let { if (it.isEmpty()) "" else " auf der " + it.joinToString(" und ") }

/** " in 4,2 km" while it is still ahead, nothing once there or where that would read "0 m". */
internal fun inDistance(meters: Double) = stepDistanceLabel(meters)?.let { " in $it" }.orEmpty()

/** The minutes it costs, rounded up as durations are. */
internal fun Jam.minutes() = ceil(delaySeconds / SECONDS_PER_MINUTE).toInt()

/** "Mit 12 Min. Stau auf der A5 und A3": what the jams on a route add, already counted in its duration; null without jams. */
internal fun routeJamsLabel(jams: List<Jam>?): String? {
    if (jams.isNullOrEmpty()) return null
    return "Mit ${durationLabel(jams.sumOf { it.delaySeconds })} Stau${onRoads(jams.map { it.road })}"
}

/** The jam line while driving: "Stau in 4,2 km auf der A5 · 6 Min. länger", inside it "Stau auf der A5 · 6 Min. länger". */
internal fun jamLabel(ahead: JamAhead): String = "${ahead.jam.kind().replaceFirstChar { it.uppercase() }}${inDistance(
    ahead.meters
)}${ahead.jam.onRoad()} · ${durationMinutes(ahead.jam.minutes())} länger"

/** Seen from [traveled] metres along the route. */
internal fun Jam.aheadOf(traveled: Double) = JamAhead(this, maxOf(0.0, fromMeters - traveled))

/** Seen from [traveled] metres along the route. */
