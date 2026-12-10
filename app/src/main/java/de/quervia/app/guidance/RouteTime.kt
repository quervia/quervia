package de.quervia.app.guidance

import de.quervia.app.data.SECONDS_PER_MINUTE
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit
import kotlin.math.ceil

/** The started minutes [durationLabel] shows for [seconds]. */
internal fun shownMinutes(seconds: Double) = ceil(seconds / SECONDS_PER_MINUTE).toInt()

/**
 * When a route leaving at [start] arrives, as shown beside its duration: the minute shown for the start plus the minutes
 * [durationLabel] shows, so the two always add up („25 Min. · an 10:25“ from 10:00).
 */
internal fun routeArrival(start: ZonedDateTime, seconds: Double): ZonedDateTime =
    start.truncatedTo(ChronoUnit.MINUTES).plusMinutes(shownMinutes(seconds).toLong())
