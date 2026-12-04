package de.quervia.app

import java.time.Duration
import java.time.ZonedDateTime

/**
 * What the navigation notification shows beyond its two lines (#165), for Android's Live Update card on the lock screen:
 * [chip] is the short text for the status bar chip, [segments] the whole trip as a bar with [progress] up to their sum, and
 * [points] the boardings of a connection on that bar. All in the same unit: meters on a street route, seconds on a connection.
 */
data class LiveCard(val chip: String?, val segments: List<LiveSegment>, val points: List<Int>, val progress: Int) {
    val max get() = segments.sumOf { it.length }
}

/** A stretch of the bar; [ride] is in a vehicle, else on foot or by bicycle. */
data class LiveSegment(val length: Int, val ride: Boolean)

/** The card for [navigation] at [now]; the bar never runs backwards within a stage and never past its end. */
fun liveCard(navigation: Navigation, now: ZonedDateTime): LiveCard {
    val connection = navigation.connection
    val transit = navigation.transit
    if (connection != null && transit != null) return transitCard(connection, transit, now)
    val total = navigation.route.meters.toInt().coerceAtLeast(1)
    val progress = navigation.progress
    val done = when {
        progress == null -> 0
        progress.arrived -> total
        else -> (total - progress.remainingMeters.toInt()).coerceIn(0, total)
    }
    val chip = when {
        navigation.routeNotice != null || progress == null -> null
        progress.arrived -> "Ziel"
        else -> distanceLabel(progress.metersToNext)
    }
    return LiveCard(chip, listOf(LiveSegment(total, ride = false)), emptyList(), done)
}

private fun transitCard(connection: TransitConnection, transit: TransitProgress, now: ZonedDateTime): LiveCard {
    // Planned durations: a delay must not make the stretches behind the rider grow or shrink under the moving mark.
    val segments = connection.legs.map { LiveSegment(Duration.between(it.departure, it.arrival).seconds.toInt().coerceAtLeast(MIN_LEG_SECONDS), !it.onStreet) }
    val starts = segments.runningFold(0) { at, segment -> at + segment.length }
    val points = segments.indices.filter { segments[it].ride }.map { starts[it] }
    fun within(leg: Int, share: Double) = starts[leg] + (segments[leg].length * share.coerceIn(0.0, 1.0)).toInt()
    val (done, chip) = when (val stage = transit.stage) {
        is TransitStage.Walk -> {
            val walk = stage.progress?.takeIf { !it.arrived }
            val length = connection.legs[stage.leg].meters
            within(stage.leg, if (walk == null || length <= 0.0) 0.0 else 1 - walk.remainingMeters / length) to
                walk?.let { distanceLabel(it.metersToNext) }
        }
        is TransitStage.Wait -> starts[stage.leg] to
            Duration.between(now.toInstant(), stage.departure).toMinutes().let { if (it < 1) "jetzt" else "$it Min." }
        is TransitStage.Ride -> {
            val stops = stage.ride.stops.size + 1
            within(stage.leg, 1 - stage.stopsLeft.toDouble() / stops) to
                if (stage.getOffNext) "Aussteigen" else "${stage.stopsLeft} Halte"
        }
        TransitStage.Arrived -> starts.last() to "Ziel"
    }
    return LiveCard(chip.takeIf { transit.problem == null }, segments, points, done)
}

/** A short leg, like a walk across the platform, still shows as a stretch of its own. */
private const val MIN_LEG_SECONDS = 60
