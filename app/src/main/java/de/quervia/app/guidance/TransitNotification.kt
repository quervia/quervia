package de.quervia.app.guidance

import de.quervia.app.transit.clock
import de.quervia.app.transit.delayWords
import java.time.Instant

/** Title and second line of the notification while a connection is guided. */
internal fun transitNotification(transit: TransitProgress, destination: String?, at: Instant): Pair<String, String> {
    val ending = "Ankunft ca. ${clock(transit.arrival)}${destination?.let { " · $it" }.orEmpty()}"
    val title = transit.problem?.shown ?: transit.title(at)
    return title to listOfNotNull(transit.runs(), ending).joinToString(" · ")
}

/**
 * How the ride of the current stage runs, for the notification: "12: 5 Min. später", "12: pünktlich", "12: ohne Live-Daten"; in the
 * vehicle where it is left. None on the last walk and with a ride gone, which the title names.
 */
private fun TransitProgress.runs(): String? {
    val stage = stage
    val (ride, delay) = when (stage) {
        is TransitStage.Walk -> stage.ride to boarding?.departureDelay
        is TransitStage.Wait -> stage.ride to boarding?.departureDelay
        is TransitStage.Ride -> stage.ride to times.getOrNull(stage.leg)?.arrivalDelay
        TransitStage.Arrived -> null to null
    }
    return ride?.takeIf { problem == null }?.let { "${it.lineLabel}: ${delayWords(delay).replace(NBSP, ' ')}" }
}

private fun TransitProgress.title(at: Instant): String = when (val stage = stage) {
    is TransitStage.Walk -> stage.away?.let { "${distanceLabel(it)} · ${stage.goal()}" }
        ?: stage.progress?.takeIf { !it.arrived }?.let { "${distanceLabel(it.metersToNext)} · ${it.next.instruction()}" }
        ?: stage.goal()
    // As in the head on the phone: "in 4 Min.", "jetzt" in the last minute.
    is TransitStage.Wait -> listOfNotNull(
        "${lineOf(stage.ride)} um ${clock(stage.departure)}",
        stage.ride.from?.platform?.let { "Gleis $it" },
        untilDeparture(at, stage.departure).replace(NBSP, ' ')
    ).joinToString(" · ")
    is TransitStage.Ride -> stage.title()
    TransitStage.Arrived -> "Ziel erreicht"
}

private fun TransitStage.Ride.title(): String {
    val exit = ride.to?.name
    return when {
        exitSoon -> "Jetzt aussteigen: ${exit.orEmpty()}".trim()
        getOffNext -> "Nächste Haltestelle aussteigen: ${exit.orEmpty()}".trim()
        exitNext -> "$NEXT_STOP: ${exit ?: "Ausstieg"}"
        else -> "Noch $stopsLeft Halte bis ${exit ?: "zum Ausstieg"}"
    }
}
