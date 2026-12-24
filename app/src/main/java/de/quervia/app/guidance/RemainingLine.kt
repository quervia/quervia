package de.quervia.app.guidance

import de.quervia.app.transit.delayLabel
import de.quervia.app.ui.SEP
import java.time.Duration
import java.time.Instant

/**
 * What may stand below the arrival, longest first: the whole phrase, then its short form, which keeps what matters most ("statt
 * 10:54" of an offer, the delay of a late trip), then that form without its last parts ("noch 23 Min." without the distance by car).
 * Where the layout is short only the short form and its shortenings. A part is never broken: "noch" stays with its number.
 */
internal fun GuidanceFoot.remainingChoices(short: Boolean): List<String> {
    val parts = (remainingShort ?: remaining)?.split(SEP).orEmpty()
    val shortened = (parts.size downTo 1).map { parts.take(it).joinToString(SEP) }
    return (listOfNotNull(remaining.takeUnless { short }) + shortened).distinct()
}

internal data class Remaining(val full: String, val short: String = full, val spoken: String = full)

/**
 * What remains below the time of arrival: the delay at the destination ("10 Min. später") and how long or far it is still
 * ("noch 34 Min." on a connection, "noch 1 Std. 42 Min. · 29,2 km" by bicycle, by car or on foot); none with a ride gone for sure.
 */
internal fun remaining(navigation: Navigation, at: Instant): Remaining? {
    val transit = navigation.transit
    val connection = navigation.connection
    return when {
        transit?.goneRide() != null -> null
        navigation.arrived -> Remaining("angekommen")
        transit != null -> {
            val minutes = shownMinutes(maxOf(0L, Duration.between(at, transit.arrival).seconds).toDouble())
            val late = connection?.let { transit.lateAtDestination(it) }?.let(::delayLabel)
            val time = "noch ${durationMinutes(minutes, NBSP)}"
            Remaining(
                listOfNotNull(late, time).joinToString(SEP),
                late ?: time,
                listOfNotNull(late, "noch ${spokenDuration(minutes)}").joinToString(SEP)
            )
        }
        else -> {
            val meters = distanceLabel(navigation.progress?.remainingMeters ?: navigation.route.meters)
            val seconds = navigation.progress?.remainingSeconds ?: navigation.route.travelSeconds
            val minutes = shownMinutes(seconds)
            val space = when (navigation.pace) {
                Pace.CAR -> ' '
                Pace.BICYCLE, Pace.WALK -> NBSP
            }
            val time = durationMinutes(minutes, space)
            Remaining("noch $time$SEP$meters", spoken = "noch ${spokenDuration(minutes)}$SEP$meters")
        }
    }
}
