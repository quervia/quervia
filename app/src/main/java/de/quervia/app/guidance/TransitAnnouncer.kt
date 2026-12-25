package de.quervia.app.guidance

import de.quervia.app.data.SECONDS_PER_MINUTE
import de.quervia.app.transit.NO_LIVE
import de.quervia.app.transit.ON_TIME
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.TransitLeg
import de.quervia.app.transit.clock
import java.time.Instant
import kotlin.math.abs
import kotlin.math.roundToInt

/** How a ride runs where it leaves, as said after the time: "5 Minuten später", "pünktlich", or "ohne Live-Daten" where not known. */
internal fun spokenDelay(seconds: Long?): String {
    val minutes = seconds?.let { (it.toDouble() / SECONDS_PER_MINUTE).roundToInt() }
    return when {
        minutes == null -> NO_LIVE
        minutes == 0 -> ON_TIME
        else -> "${spokenDuration(abs(minutes))} ${if (minutes > 0) "später" else "früher"}"
    }
}

/** The ride leaving [at], and how it runs by its [delay], null where that is not known. */
private fun TransitLeg.departingText(at: Instant, delay: Long?): String {
    val platform = from?.platform?.let { ", Gleis $it" }.orEmpty()
    val towards = headsign?.let { " Richtung $it" }.orEmpty()
    return "${lineOf(this)}$towards$platform um ${clock(at)}, ${spokenDelay(delay)}"
}

/** The first ride of the connection as said, e.g. "Stadtbahn 16 Richtung Thielenbruch, Gleis 2 um 17:40, pünktlich". */
internal fun TransitConnection.firstRideText(): String? = rides.firstOrNull()?.let { it.departingText(it.departure, it.departureDelay) }

/**
 * Says each change of stage once: walking to a stop, waiting, the stops to ride, getting off, problems ahead. [opening] goes
 * before the first of them, so a new connection is said in one go with what to do now.
 */
internal class TransitAnnouncer(private var opening: String? = null, private val clock: () -> Long = System::currentTimeMillis) {
    private var said: String? = null
    private var problem: String? = null
    private val walks = mutableMapOf<Int, Announcer>()

    /** What was said last at each stop and in each vehicle: a stage that comes back unchanged is no news. */
    private val saidAt = mutableMapOf<String, String>()

    fun next(progress: TransitProgress): Announcement? {
        val news = progress.problem?.text?.takeIf { it != problem }
        val stage = progress.stage
        val key = stage.key
        return when {
            news != null -> Announcement(news, Haptic.ARRIVE).also { problem = news }
            key != said -> entered(progress, key)
            else -> (stage as? TransitStage.Walk)?.let(::turn)
        }
    }

    private val TransitStage.key get() = when (this) {
        is TransitStage.Walk -> if (away != null) "away$leg" else "walk$leg"
        is TransitStage.Wait -> "wait$leg"
        is TransitStage.Ride -> when {
            exitSoon -> if (again) "again$leg" else "soon$leg"
            getOffNext -> "off$leg"
            else -> "ride$leg"
        }
        TransitStage.Arrived -> "arrived"
    }

    private fun entered(progress: TransitProgress, key: String): Announcement? {
        val stage = progress.stage
        val back = stage is TransitStage.Walk && stage.away == null && said == "away${stage.leg}"
        said = key
        val announcement = when (stage) {
            // Back on the way of the same walk, its opening is not said again.
            is TransitStage.Walk -> if (back) Announcement("Wieder auf dem geplanten Weg.", null) else stage.announcement(progress)
            is TransitStage.Wait -> Announcement("${stage.ride.departingText(stage.departure, progress.boarding?.departureDelay)}.", null)
            is TransitStage.Ride -> stage.announcement()
            TransitStage.Arrived -> Announcement("Ziel erreicht.", Haptic.ARRIVE)
        }
        return if (isOld(stage, key, announcement.text)) null else opened(announcement)
    }

    /** Notes that [text] is said at [stage]; true where it is no news there. */
    private fun isOld(stage: TransitStage, key: String, text: String): Boolean {
        val before = saidAt.put(key, text)
        // Told to get off at a stop the ride reaches later than thought, the rider is only told again when it does.
        val behind = stage is TransitStage.Ride && !stage.exitSoon && "soon${stage.leg}" in saidAt
        return (stage is TransitStage.Wait || stage is TransitStage.Ride) && before == text || behind
    }

    private fun opened(announcement: Announcement): Announcement {
        val first = opening ?: return announcement
        opening = null
        return announcement.copy(text = "$first ${announcement.text}")
    }

    /** Off the way its turns no longer fit; they are said again once the rider is back on it. */
    private fun turn(stage: TransitStage.Walk): Announcement? = stage.progress?.takeIf { stage.away == null }
        ?.let { walks.getOrPut(stage.leg) { Announcer("", clock = clock) }.next(it) }
        // The walk ends at a stop or the destination; that is announced by the stage, not as "Ziel erreicht".
        ?.takeIf { it.haptic != Haptic.ARRIVE }
        ?.let { it.copy(text = it.text.trim()) }
}

private fun TransitStage.Walk.announcement(progress: TransitProgress): Announcement {
    val departure = ride?.let { it.departingText(departure ?: it.departure, progress.boarding?.departureDelay) }
    return Announcement(
        when {
            away != null -> "Abseits des geplanten Wegs. ${goal()}, ${spokenDistance(away)} Luftlinie."
            pickUp != null -> "Zu Fuß ${pickUp.pickUp?.let { "zur Leihradstation $it" } ?: "zum Leihrad"}. " +
                "Dort ${pickUp.system?.let { "ein Rad von $it" } ?: "ein Leihrad"} ausleihen."
            rental != null -> (
                rental.dropOff?.let { "Mit dem Leihrad zur Station $it. Rad dort zurückgeben" }
                    ?: "Mit dem Leihrad weiter. Rad ${rental.giveBack}"
                ) + ", dann ${departure ?: "zu Fuß zum Ziel"}."
            else -> toRide(departure)
        },
        null
    )
}

/** On foot or with the own bicycle to the stop of the ride said as [departure], or to the destination without one. */
private fun TransitStage.Walk.toRide(departure: String?): String {
    val stop = "zur Haltestelle ${ride?.from?.name ?: "der nächsten Fahrt"}"
    return when {
        departure == null -> if (cycling) "Mit dem Rad zum Ziel." else "Zu Fuß zum Ziel."
        cycling -> "Mit dem Rad $stop. Rad dort abstellen, dann $departure."
        else -> "${if (transfer) "Umsteigen. " else ""}Zu Fuß $stop. $departure."
    }
}

private fun TransitStage.Ride.announcement(): Announcement {
    val exit = ride.to?.name
    return when {
        exitSoon -> Announcement("Jetzt aussteigen: ${exit ?: "Ausstieg"}.", Haptic.ARRIVE)
        getOffNext -> Announcement("Nächste Haltestelle aussteigen: ${exit ?: "Ausstieg"}.", Haptic.ARRIVE)
        exitNext -> Announcement("Nächster Halt: ${exit ?: "Ausstieg"}.", null)
        else -> Announcement("$stopsLeft Halte bis ${exit ?: "zum Ausstieg"}.", null)
    }
}
