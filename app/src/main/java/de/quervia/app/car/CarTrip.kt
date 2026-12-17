package de.quervia.app.car

import androidx.annotation.DrawableRes
import androidx.car.app.model.CarIcon
import androidx.car.app.model.DateTimeWithZone
import androidx.car.app.model.Distance
import androidx.car.app.navigation.model.Destination
import androidx.car.app.navigation.model.Maneuver
import androidx.car.app.navigation.model.RoutingInfo
import androidx.car.app.navigation.model.Step
import androidx.car.app.navigation.model.TravelEstimate
import androidx.car.app.navigation.model.Trip
import de.quervia.app.R
import de.quervia.app.data.MINUTES_PER_HOUR
import de.quervia.app.data.SECONDS_PER_MINUTE
import de.quervia.app.guidance.DistanceSteps
import de.quervia.app.guidance.Navigation
import de.quervia.app.guidance.NavigationProgress
import de.quervia.app.guidance.RouteStep
import de.quervia.app.guidance.Turn
import de.quervia.app.guidance.distanceLabel
import de.quervia.app.guidance.guidanceView
import de.quervia.app.guidance.then
import de.quervia.app.guidance.withJunction
import java.time.ZonedDateTime
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

/*
 * How a car navigation reads on the car display. Android Auto draws only its own templates, so the navigation is handed over
 * as manoeuvres, distances and estimates; the texts are the same as on the phone. Pure functions, checked on the JVM.
 */

/** Android Auto's manoeuvre for a turn. Germany drives on the right: roundabouts run counter-clockwise, U-turns go to the left. */
internal fun maneuverType(step: RouteStep): Int = when (step.turn) {
    Turn.DEPART -> Maneuver.TYPE_DEPART
    Turn.CONTINUE -> Maneuver.TYPE_STRAIGHT
    Turn.SLIGHT_LEFT -> Maneuver.TYPE_TURN_SLIGHT_LEFT
    Turn.LEFT -> Maneuver.TYPE_TURN_NORMAL_LEFT
    Turn.SHARP_LEFT -> Maneuver.TYPE_TURN_SHARP_LEFT
    Turn.SLIGHT_RIGHT -> Maneuver.TYPE_TURN_SLIGHT_RIGHT
    Turn.RIGHT -> Maneuver.TYPE_TURN_NORMAL_RIGHT
    Turn.SHARP_RIGHT -> Maneuver.TYPE_TURN_SHARP_RIGHT
    Turn.UTURN -> Maneuver.TYPE_U_TURN_LEFT
    Turn.ROUNDABOUT -> if (roundaboutExit(step) != null) Maneuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CCW else Maneuver.TYPE_ROUNDABOUT_ENTER_CCW
    Turn.KEEP_LEFT -> Maneuver.TYPE_KEEP_LEFT
    Turn.KEEP_RIGHT -> Maneuver.TYPE_KEEP_RIGHT
    Turn.ARRIVE -> Maneuver.TYPE_DESTINATION
}

private const val MAX_ROUNDABOUT_EXIT = 99

/** The exit to take in a roundabout; Android Auto counts from 1 and refuses anything else. */
internal fun roundaboutExit(step: RouteStep): Int? = step.exit?.trim()?.toIntOrNull()
    ?.takeIf { step.turn == Turn.ROUNDABOUT && it in 1..MAX_ROUNDABOUT_EXIT }

/** The arrow drawn for a turn, the same shape the car display shows next to the instruction. */
@DrawableRes
internal fun turnIcon(turn: Turn): Int = when (turn) {
    Turn.DEPART -> R.drawable.ic_turn_depart
    Turn.CONTINUE -> R.drawable.ic_turn_straight
    Turn.SLIGHT_LEFT -> R.drawable.ic_turn_slight_left
    Turn.LEFT -> R.drawable.ic_turn_left
    Turn.SHARP_LEFT -> R.drawable.ic_turn_sharp_left
    Turn.SLIGHT_RIGHT -> R.drawable.ic_turn_slight_right
    Turn.RIGHT -> R.drawable.ic_turn_right
    Turn.SHARP_RIGHT -> R.drawable.ic_turn_sharp_right
    Turn.UTURN -> R.drawable.ic_turn_uturn
    Turn.ROUNDABOUT -> R.drawable.ic_turn_roundabout
    Turn.KEEP_LEFT -> R.drawable.ic_turn_keep_left
    Turn.KEEP_RIGHT -> R.drawable.ic_turn_keep_right
    Turn.ARRIVE -> R.drawable.ic_turn_arrive
}

/**
 * A distance in the same steps as on the phone ([de.quervia.app.guidance.distanceLabel]): 10 m, then 50 m, from 1 km on
 * tenths of a kilometre.
 */
internal fun carDistance(meters: Double): Distance = when {
    meters < DistanceSteps.FINE_BELOW_METERS -> Distance.create(max(0, DistanceSteps.fine(meters)).toDouble(), Distance.UNIT_METERS)
    meters < DistanceSteps.COARSE_BELOW_METERS -> Distance.create(DistanceSteps.coarse(meters).toDouble(), Distance.UNIT_METERS)
    else -> Distance.create(
        DistanceSteps.tenthsOfKilometer(meters) / DistanceSteps.TENTHS_PER_KILOMETER.toDouble(),
        Distance.UNIT_KILOMETERS_P1
    )
}

/** The road a step leads onto as the car display names it: the street, else its number. */
internal fun carRoad(step: RouteStep): String? = step.street ?: step.towardsRef ?: step.ref

internal fun carStep(step: RouteStep, icon: (Turn) -> CarIcon?): Step {
    val maneuver = Maneuver.Builder(maneuverType(step)).apply {
        roundaboutExit(step)?.let { setRoundaboutExitNumber(it) }
        icon(step.turn)?.let { setIcon(it) }
    }.build()
    return Step.Builder(step.withJunction()).setManeuver(maneuver).apply { carRoad(step)?.let { setRoad(it) } }.build()
}

/** The routing card: the next manoeuvre with its distance, and the one right after it when it follows closely. */
internal fun routingInfo(progress: NavigationProgress, icon: (Turn) -> CarIcon?): RoutingInfo = RoutingInfo.Builder()
    .setCurrentStep(carStep(progress.next, icon), carDistance(progress.metersToNext))
    .apply { progress.then?.takeIf { !progress.arrived }?.let { setNextStep(carStep(it, icon)) } }
    .build()

/** Remaining distance and time to [meters] ahead, at the pace the navigation expects for the rest of the route. */
private fun estimate(progress: NavigationProgress, meters: Double, now: ZonedDateTime): TravelEstimate {
    val seconds = if (progress.remainingMeters > 0) progress.remainingSeconds * meters / progress.remainingMeters else 0.0
    val at = now.plusSeconds(seconds.roundToInt().toLong())
    return TravelEstimate.Builder(carDistance(meters), DateTimeWithZone.create(at)).setRemainingTimeSeconds(carSeconds(seconds)).build()
}

/** Android Auto writes durations itself and rounds down; whole minutes rounded up keep it at the phone's "Min.". */
internal fun carSeconds(seconds: Double): Long = ceil(seconds / SECONDS_PER_MINUTE).toLong() * SECONDS_PER_MINUTE

internal fun destinationEstimate(progress: NavigationProgress, now: ZonedDateTime): TravelEstimate = estimate(
    progress,
    progress.remainingMeters,
    now
)

/**
 * What Android Auto passes on to the car's own displays, such as the cluster behind the steering wheel: the next step and
 * the destination with their estimates. Null until the first position, and for anything that is not a car navigation.
 */
internal fun carTrip(navigation: Navigation, now: ZonedDateTime, icon: (Turn) -> CarIcon?): Trip? {
    // While a new route is planned the old steps are wrong; Android Auto takes a loading trip only without steps.
    if (navigation.routeNotice != null) return Trip.Builder().setLoading(true).build()
    val progress = navigation.progress ?: return null
    val destination = Destination.Builder().setName(navigation.destination ?: "Ziel").build()
    return Trip.Builder()
        .addStep(carStep(progress.next, icon), estimate(progress, progress.metersToNext, now))
        .addDestination(destination, destinationEstimate(progress, now))
        .apply { carRoad(progress.next)?.let { setCurrentRoad(it) } }
        .build()
}

/** Everything the car screen shows, as the phone would write it; the screen is sent again only when this changes. */
internal fun carScreenContent(navigation: Navigation?, muted: Boolean, now: ZonedDateTime): List<Any?> {
    val progress = navigation?.progress
    return listOf(
        navigation == null, navigation?.pace, navigation?.arrived, navigation?.routeNotice, navigation?.destination, muted,
        progress?.next, progress?.then?.takeIf { !progress.arrived }, progress?.let { distanceLabel(it.metersToNext) },
        progress?.let { distanceLabel(it.remainingMeters) },
        navigation?.let {
            guidanceView(
                it,
                muted,
                notificationsOff = false,
                now.toInstant()
            ).foot.arrival
        }?.let { at -> at.hour * MINUTES_PER_HOUR + at.minute }
    )
}
