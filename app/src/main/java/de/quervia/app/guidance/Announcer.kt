package de.quervia.app.guidance

import de.quervia.app.data.Incident
import de.quervia.app.data.Jam
import de.quervia.app.data.MILLIS_PER_SECOND
import java.util.Locale

// Pause and vibration in turn, in milliseconds, as VibrationEffect.createWaveform takes them.
private val ONE_LONG = longArrayOf(0, 450)
private val TWO_SHORT = longArrayOf(0, 150, 120, 150)
private val ONE_SHORT = longArrayOf(0, 120)
private val THREE_SHORT = longArrayOf(0, 120, 100, 120, 100, 120)

/** How a turn is felt without looking: left one long pulse, right two short ones, arrival three. */
internal enum class Haptic(val pattern: LongArray) {
    LEFT(ONE_LONG),
    RIGHT(TWO_SHORT),
    AHEAD(ONE_SHORT),
    ARRIVE(THREE_SHORT)
}

internal data class Announcement(val text: String, val haptic: Haptic?)

/** Where announcements go: speech and vibration on the device, or a recorder in tests. */
internal interface Guidance {
    /** Why speech is unavailable, or null when it works. */
    val problem: String? get() = null
    fun start() = Unit
    fun announce(announcement: Announcement, speak: Boolean)
    fun stop() = Unit
}

internal object SilentGuidance : Guidance {
    override fun announce(announcement: Announcement, speak: Boolean) = Unit
}

/**
 * How early to announce, by vehicle. By car a heads-up comes about 30 seconds ahead, on fast roads also a first one at about
 * two kilometres, so a driver can change lanes in time; "Jetzt …" leaves a few seconds to act. Speeds are in metres per second,
 * distances in metres.
 */
internal enum class Pace(
    val defaultSpeed: Double,
    val maxSpeed: Double,
    val early: ClosedFloatingPointRange<Double>,
    val now: ClosedFloatingPointRange<Double>,
    val nowSeconds: Double,
    val thenWithin: Double,
    /** From this speed on a first heads-up comes at [farMeters]; null never. */
    val farFrom: Double?,
    val farMeters: Double = 2000.0
) {
    BICYCLE(
        defaultSpeed = 4.5,
        maxSpeed = 15.0,
        early = 100.0..300.0,
        now = 15.0..40.0,
        nowSeconds = 5.0,
        thenWithin = 100.0,
        farFrom = null
    ),
    CAR(
        defaultSpeed = 13.9,
        maxSpeed = 60.0,
        early = 150.0..1000.0,
        now = 30.0..200.0,
        nowSeconds = 6.0,
        thenWithin = 200.0,
        farFrom = 20.0
    )
}

/**
 * Decides what to say while riding: a heads-up some seconds before each turn and "Jetzt …" just before it, each at most
 * once per turn. The distances grow with the measured speed, so a fast rider is warned earlier.
 */
internal class Announcer(
    private val intro: String = "Navigation gestartet.",
    private val pace: Pace = Pace.BICYCLE,
    /** A replanned route goes on at the speed already measured, so the far heads-up is not lost while it is measured again. */
    initialSpeed: Double? = null,
    private val clock: () -> Long = System::currentTimeMillis
) {
    private val done = mutableSetOf<Pair<RouteStep, Stage>>()
    private val warnedJams = mutableSetOf<Jam>()
    private val warnedIncidents = mutableSetOf<Incident>()
    private var started = false
    private var arrived = false
    private var last: Pair<Long, Double>? = null
    var speed = initialSpeed ?: pace.defaultSpeed
        private set

    private enum class Stage { FAR, EARLY, NOW }

    fun next(progress: NavigationProgress): Announcement? {
        measureSpeed(progress.remainingMeters)
        if (progress.arrived) return if (arrived) null else Announcement("Ziel erreicht.", Haptic.ARRIVE).also { arrived = true }
        val step = progress.next
        val early = (speed * EARLY_SECONDS).coerceIn(pace.early)
        val now = (speed * pace.nowSeconds).coerceIn(pace.now)
        val far = pace.farFrom?.takeIf { speed >= it }?.let { pace.farMeters }
        val silent = step.turn == Turn.CONTINUE || step.turn == Turn.DEPART
        if (!started) {
            started = true
            if (step.turn == Turn.ARRIVE) return Announcement("$intro Dem Weg zum Ziel folgen.", null)
            if (progress.metersToNext <= early) done += step to Stage.EARLY
            // The speed is not known yet at the start; whether the far heads-up is due is decided when the turn comes near.
            if (progress.metersToNext <= pace.farMeters) done += step to Stage.FAR
            return Announcement("$intro In ${spokenDistance(progress.metersToNext)} ${spoken(step)}.", null)
        }
        // Without a turn to prepare for, a jam or an incident ahead is the only thing to say.
        if (silent || step.turn == Turn.ARRIVE) return trafficWarning(progress)
        if (progress.metersToNext <= now && done.add(step to Stage.NOW)) {
            done += step to Stage.EARLY
            done += step to Stage.FAR
            val then = progress.then
                ?.takeIf { (progress.thenAfterMeters ?: Double.MAX_VALUE) <= pace.thenWithin && it.turn != Turn.CONTINUE }
            // Named as "dann …", the following turn needs no heads-up of its own.
            then?.let {
                done += it to Stage.EARLY
                done += it to Stage.FAR
            }
            val text = "Jetzt ${spoken(step)}" + (
                then?.let {
                    if (it.turn == Turn.ARRIVE) ", dann ist das Ziel erreicht" else ", dann ${spoken(it)}"
                }.orEmpty()
                )
            return Announcement("$text.", haptic(step.turn))
        }
        trafficWarning(progress)?.let { return it }
        if (progress.metersToNext in now..early && done.add(step to Stage.EARLY)) {
            done += step to Stage.FAR
            return Announcement("In ${spokenDistance(progress.metersToNext)} ${spoken(step)}.", null)
        }
        if (far != null &&
            progress.metersToNext in early..far &&
            progress.metersToNext >= far - FAR_WINDOW &&
            done.add(
                step to Stage.FAR
            )
        ) {
            return Announcement("In ${spokenDistance(progress.metersToNext)} ${spoken(step)}.", null)
        }
        return null
    }

    /**
     * Once per jam, when it is at most [Pace.farMeters] ahead: what it is, where and what it costs; else once per closure,
     * roadworks or accident in the same reach: what it is and where.
     */
    private fun trafficWarning(progress: NavigationProgress): Announcement? = jamWarning(progress) ?: incidentWarning(progress)

    private fun jamWarning(progress: NavigationProgress): Announcement? {
        val ahead = progress.nextJam?.takeIf { it.meters <= pace.farMeters && warnedJams.add(it.jam) } ?: return null
        val minutes = ahead.jam.minutes()
        val cost = if (minutes == 1) "etwa eine Minute" else "etwa $minutes Minuten"
        return Announcement("In ${spokenDistance(ahead.meters)} ${ahead.jam.kind()}${ahead.jam.onRoad()}, $cost länger.", null)
    }

    private fun incidentWarning(progress: NavigationProgress): Announcement? {
        val ahead = progress.nextIncident?.takeIf { it.meters <= pace.farMeters && warnedIncidents.add(it.incident) } ?: return null
        return Announcement("In ${spokenDistance(ahead.meters)} ${ahead.incident.what()}${ahead.incident.onRoad()}.", null)
    }

    private fun measureSpeed(remaining: Double) {
        val time = clock()
        last?.let { (then, before) ->
            val seconds = (time - then) / MILLIS_PER_SECOND.toDouble()
            if (seconds >= 1) {
                val measured = ((before - remaining) / seconds).coerceIn(0.0, pace.maxSpeed)
                speed = (speed * SPEED_KEPT + measured * SPEED_MEASURED).coerceAtLeast(2.0)
            }
        }
        last = time to remaining
    }

    private companion object {
        const val EARLY_SECONDS = 30.0

        /** The far heads-up only right at its distance: a turn first seen 1.2 km ahead gets the 30-second one, not a late "far" one. */
        const val FAR_WINDOW = 500.0

        /** Each new measurement moves the speed only part of the way, so one jumpy fix does not move the announcements. */
        const val SPEED_KEPT = .7
        const val SPEED_MEASURED = .3
    }
}

private val ORDINALS = listOf("erste", "zweite", "dritte", "vierte", "fünfte", "sechste", "siebte", "achte")

/** The instruction as it is spoken: lower-case start to follow "In 200 Metern" or "Jetzt", exits as words. */
internal fun spoken(step: RouteStep): String {
    val ordinal = step.exit?.toIntOrNull()?.let { ORDINALS.getOrNull(it - 1) }
    val text = when {
        step.turn == Turn.ROUNDABOUT && ordinal != null -> "Im Kreisverkehr die $ordinal Ausfahrt${step.onto()}"
        // Spoken, two destinations of a sign are enough; the junction comes last, like on the overhead sign before it.
        step.turn == Turn.KEEP_LEFT || step.turn == Turn.KEEP_RIGHT -> {
            val towards = step.destinations(2).takeIf { it.isNotEmpty() }?.let { " Richtung ${it.joinToString(" und ")}" }.orEmpty()
            val junction = step.junctionLabel()?.let { if (it.startsWith("Ausfahrt")) ", $it" else ", am $it" }.orEmpty()
            (if (step.turn == Turn.KEEP_LEFT) "Links halten" else "Rechts halten") + step.onto() + towards + junction
        }
        else -> step.instruction()
    }
    return text.replaceFirstChar { it.lowercase(Locale.GERMANY) }
}

internal fun spokenDistance(meters: Double): String = when {
    meters < DistanceSteps.FINE_BELOW_METERS -> "${maxOf(DistanceSteps.FINE_METERS, DistanceSteps.fine(meters))} Metern"
    meters < DistanceSteps.COARSE_BELOW_METERS -> "${DistanceSteps.coarse(meters)} Metern"
    else -> DistanceSteps.tenthsOfKilometer(meters).let { tenths ->
        val kilometers = tenths / DistanceSteps.TENTHS_PER_KILOMETER
        val tenth = tenths % DistanceSteps.TENTHS_PER_KILOMETER
        when {
            tenths == DistanceSteps.TENTHS_PER_KILOMETER -> "einem Kilometer"
            tenth == 0 -> "$kilometers Kilometern"
            else -> "$kilometers,$tenth Kilometern"
        }
    }
}

private fun haptic(turn: Turn) = when (turn) {
    Turn.SLIGHT_LEFT, Turn.LEFT, Turn.SHARP_LEFT, Turn.KEEP_LEFT -> Haptic.LEFT
    Turn.SLIGHT_RIGHT, Turn.RIGHT, Turn.SHARP_RIGHT, Turn.KEEP_RIGHT -> Haptic.RIGHT
    else -> Haptic.AHEAD
}
