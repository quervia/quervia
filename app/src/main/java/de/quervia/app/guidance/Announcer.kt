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

/** [quiet]: only felt, because its words were just said with the manoeuvre before. */
internal data class Announcement(val text: String, val haptic: Haptic?, val quiet: Boolean = false)

/** Where announcements go: speech and vibration on the device, or a recorder in tests. */
internal interface Guidance {
    /** Why speech is unavailable, or null when it works. */
    val problem: String? get() = null

    /** Words are being said. Another announcement would cut them off. */
    val speaking: Boolean get() = false
    fun start() = Unit
    fun announce(announcement: Announcement, speak: Boolean)
    fun stop() = Unit
}

internal object SilentGuidance : Guidance {
    override fun announce(announcement: Announcement, speak: Boolean) = Unit
}

/**
 * How early to announce, by way of travelling. By car a heads-up comes about 30 seconds ahead, on fast roads also a first one at
 * about two kilometres, so a driver can change lanes in time; "Jetzt …" leaves a few seconds to act. On foot everything is closer,
 * as streets and turns are; [WalkAnnouncer] says how. Speeds are in metres per second, distances in metres.
 */
internal enum class Pace(val speeds: Speeds, val announcing: Announcing, val reached: Reached) {
    BICYCLE(
        Speeds(default = 4.5, min = 2.0, max = 15.0),
        Announcing(early = 100.0..300.0, now = 15.0..40.0, nowSeconds = 5.0, thenWithin = 100.0),
        Reached(destinationWayLeft = 50.0, leaps = Leaps.HELD_AT_THE_END)
    ),
    CAR(
        Speeds(default = 13.9, min = 2.0, max = 60.0),
        Announcing(early = 150.0..1000.0, now = 30.0..200.0, nowSeconds = 6.0, thenWithin = 200.0, farFrom = 20.0),
        Reached(destinationWayLeft = 50.0, leaps = Leaps.HELD_AT_THE_END)
    ),
    WALK(
        Speeds(default = 1.2, min = .7, max = 4.0),
        Announcing(early = 30.0..60.0, now = 10.0..15.0, nowSeconds = 10.0, thenWithin = 40.0),
        // Five metres are four seconds on foot: the head would show the next turn while the walker still looks for this one.
        Reached(
            manoeuvre = 0.0,
            destination = 15.0,
            rightAfter = 50.0,
            destinationWayLeft = 30.0,
            leaps = Leaps.HELD
        )
    )
}

/** Standing still counts as [min], so the distances do not shrink to nothing. */
internal class Speeds(val default: Double, val min: Double, val max: Double)

/** How far ahead the voice speaks; a manoeuvre within [thenWithin] behind another is said with it. */
internal class Announcing(
    val early: ClosedFloatingPointRange<Double>,
    val now: ClosedFloatingPointRange<Double>,
    val nowSeconds: Double,
    val thenWithin: Double,
    /** From this speed on a first heads-up comes about two kilometres ahead; null never. */
    val farFrom: Double? = null
) {
    /** How far ahead the heads-up comes at [speed]. */
    fun earlyAt(speed: Double) = (speed * EARLY_SECONDS).coerceIn(early)

    /** How far ahead "Jetzt …" comes at [speed]. */
    fun nowAt(speed: Double) = (speed * nowSeconds).coerceIn(now)

    private companion object {
        const val EARLY_SECONDS = 30.0
    }
}

/**
 * How far before its point a [manoeuvre] is passed, and how far before the end the [destination] is reached. A manoeuvre less
 * than [rightAfter] behind another one is listed as „direkt danach“. Beside the destination it is only reached with less than
 * [destinationWayLeft] of the way left, as it may lie behind a building or on the other side of a river: twice [destination]
 * leaves room for a corner just before it and for a position that lags, but not for a way around a block. [leaps]: what holds
 * for a place much farther along; without it such a place is believed at once.
 */
internal class Reached(
    val manoeuvre: Double = 5.0,
    val destination: Double = 25.0,
    val rightAfter: Double = 100.0,
    val destinationWayLeft: Double = Double.MAX_VALUE,
    val leaps: Leaps? = null
)

/**
 * When a place much farther along the way than the one where it goes on has to hold before it is believed ([RoutePlace]). Who has
 * moved [setOff] metres away from where they began, in the averaged positions, and then stays at the destination for [staysSeconds]
 * has arrived; [acrossToo] also where the position says they are across from it. There a position may be off by [strays] times its
 * accuracy where that is more than the distances for a good one.
 */
internal enum class Leaps(val staysSeconds: Int, val setOff: Double, val strays: Double, val acrossToo: Boolean) {
    /**
     * Only behind the last turn, where a leap would end the guidance too early and costs no turn. The stay is longer than most
     * traffic lights are red: the way there may pass one across from the destination. Nobody parks so near to it for anything else,
     * so it needs no other condition. Nine positions in ten stray no farther than this.
     */
    HELD_AT_THE_END(staysSeconds = 60, setOff = 0.0, strays = 1.5, acrossToo = true),

    /** Everywhere. The averages are so far apart after about ten metres of walking, but not by a straying position. */
    HELD(staysSeconds = 40, setOff = 6.0, strays = 0.0, acrossToo = false)
}

/** Decides what to say along a street route, at most one thing per position. */
internal interface TurnAnnouncer {
    /** The speed measured so far, in metres per second. */
    val speed: Double

    /**
     * Measures the speed from [progress] at the time [now] also where nothing may be said: away from the route, where nobody gets
     * along it, and while other words are being said. On foot the slowest and the fastest are close together.
     */
    fun measure(progress: NavigationProgress, now: Long) = Unit

    /**
     * [heard]: the sound is on, so what is said now can count as said. [talking]: its first words are still being said, so a manoeuvre
     * they named is only felt.
     */
    fun next(progress: NavigationProgress, heard: Boolean = true, talking: Boolean = false): Announcement?
}

/** The announcer for a street route travelled at [pace]; the other parameters as in [Announcer]. */
internal fun turnAnnouncer(pace: Pace, intro: String = GUIDANCE_STARTED, initialSpeed: Double? = null, clock: () -> Long): TurnAnnouncer =
    when (pace) {
        Pace.WALK -> WalkAnnouncer(intro, initialSpeed, clock)
        Pace.BICYCLE, Pace.CAR -> Announcer(intro, pace, initialSpeed, clock)
    }

private const val GUIDANCE_STARTED = "Navigation gestartet."

/** Measures the speed along the route from what remains of it. */
internal class SpeedMeter(private val pace: Pace, initial: Double?, private val clock: () -> Long) {
    private var last: Pair<Long, Double>? = null
    var speed = initial ?: pace.speeds.default
        private set

    fun measure(remaining: Double, time: Long = clock()) {
        val (then, before) = last ?: (time to remaining).also { last = it }
        val seconds = (time - then) / MILLIS_PER_SECOND.toDouble()
        // Positions often come a little sooner than a second apart; the older one stays until one is far enough from it.
        if (seconds < 1) return
        val measured = ((before - remaining) / seconds).coerceIn(0.0, pace.speeds.max)
        speed = (speed * SPEED_KEPT + measured * SPEED_MEASURED).coerceAtLeast(pace.speeds.min)
        last = time to remaining
    }

    private companion object {
        /** Each new measurement moves the speed only part of the way, so one jumpy fix does not move the announcements. */
        const val SPEED_KEPT = .7
        const val SPEED_MEASURED = .3
    }
}

/**
 * Decides what to say while riding: a heads-up some seconds before each turn and "Jetzt …" just before it, each at most
 * once per turn. The distances grow with the measured speed, so a fast rider is warned earlier.
 */
internal class Announcer(
    private val intro: String = GUIDANCE_STARTED,
    pace: Pace = Pace.BICYCLE,
    /** A replanned route goes on at the speed already measured, so the far heads-up is not lost while it is measured again. */
    private val initialSpeed: Double? = null,
    clock: () -> Long = System::currentTimeMillis
) : TurnAnnouncer {
    private val ahead = pace.announcing
    private val done = mutableSetOf<Pair<RouteStep, Stage>>()
    private val warnedJams = mutableSetOf<Jam>()
    private val warnedIncidents = mutableSetOf<Incident>()
    private var started = false
    private var arrived = false

    /** The manoeuvres the first words name. */
    private var opened = emptyList<RouteStep>()
    private val meter = SpeedMeter(pace, initialSpeed, clock)
    override val speed get() = meter.speed

    override fun measure(progress: NavigationProgress, now: Long) = meter.measure(progress.remainingMeters, now)

    private enum class Stage { FAR, EARLY, NOW }

    private val early get() = ahead.earlyAt(speed)
    private val now get() = ahead.nowAt(speed)

    override fun next(progress: NavigationProgress, heard: Boolean, talking: Boolean): Announcement? {
        meter.measure(progress.remainingMeters)
        return when {
            progress.arrived -> if (arrived) null else Announcement("Ziel erreicht.", Haptic.ARRIVE).also { arrived = true }
            !started -> opening(progress).also { started = true }
            talking && progress.next in opened -> now(progress)?.copy(quiet = true)
            // Without a turn to prepare for, a jam or an incident ahead is the only thing to say.
            progress.next.goesOn || progress.next.turn == Turn.ARRIVE -> trafficWarning(progress)
            else -> now(progress) ?: trafficWarning(progress) ?: headsUp(progress)
        }
    }

    private fun opening(progress: NavigationProgress): Announcement {
        val step = progress.next
        if (step.turn == Turn.ARRIVE) return Announcement("$intro Dem Weg zum Ziel folgen.", null)
        // On a replanned route the rider is moving: "In 20 Metern …" would be over only behind the turn.
        val due = if (initialSpeed != null && !step.goesOn) now(progress) else null
        opened = listOfNotNull(step, progress.then?.takeIf { due != null && it to Stage.EARLY in done })
        return due?.let { it.copy(text = "$intro ${it.text}") } ?: run {
            if (progress.metersToNext <= early) done += step to Stage.EARLY
            // The speed is not known yet at the start; whether the far heads-up is due is decided when the turn comes near.
            if (progress.metersToNext <= FAR_METERS) done += step to Stage.FAR
            Announcement("$intro In ${spokenDistance(progress.metersToNext)} ${spoken(step)}.", null)
        }
    }

    private fun now(progress: NavigationProgress): Announcement? {
        val step = progress.next
        if (progress.metersToNext > now || !done.add(step to Stage.NOW)) return null
        prepared(step)
        val then = progress.then?.takeIf { (progress.thenAfterMeters ?: Double.MAX_VALUE) <= ahead.thenWithin && !it.goesOn }
        // Named as "dann …", the following turn needs no heads-up of its own.
        then?.let(::prepared)
        val following = then?.let { if (it.turn == Turn.ARRIVE) ", dann ist das Ziel erreicht" else ", dann ${spoken(it)}" }.orEmpty()
        return Announcement("Jetzt ${spoken(step)}$following.", haptic(step.turn))
    }

    private fun prepared(step: RouteStep) {
        done += step to Stage.EARLY
        done += step to Stage.FAR
    }

    private fun headsUp(progress: NavigationProgress): Announcement? {
        val step = progress.next
        val stage = headsUpAt(progress.metersToNext)
        if (stage == null || !done.add(step to stage)) return null
        done += step to Stage.FAR
        return Announcement("In ${spokenDistance(progress.metersToNext)} ${spoken(step)}.", null)
    }

    private fun headsUpAt(meters: Double): Stage? {
        val far = ahead.farFrom?.takeIf { speed >= it }?.let { FAR_METERS }
        return when {
            meters in now..early -> Stage.EARLY
            far != null && meters in maxOf(early, far - FAR_WINDOW)..far -> Stage.FAR
            else -> null
        }
    }

    /**
     * Once per jam, when it is at most [FAR_METERS] ahead: what it is, where and what it costs; else once per closure,
     * roadworks or accident in the same reach: what it is and where.
     */
    private fun trafficWarning(progress: NavigationProgress): Announcement? = jamWarning(progress) ?: incidentWarning(progress)

    private fun jamWarning(progress: NavigationProgress): Announcement? {
        val next = progress.nextJam?.takeIf { it.meters <= FAR_METERS && warnedJams.add(it.jam) } ?: return null
        val minutes = next.jam.minutes()
        val cost = "etwa ${spokenDuration(minutes)}"
        return Announcement("In ${spokenDistance(next.meters)} ${next.jam.kind()}${next.jam.onRoad()}, $cost länger.", null)
    }

    private fun incidentWarning(progress: NavigationProgress): Announcement? {
        val next = progress.nextIncident?.takeIf { it.meters <= FAR_METERS && warnedIncidents.add(it.incident) } ?: return null
        return Announcement("In ${spokenDistance(next.meters)} ${next.incident.what()}${next.incident.onRoad()}.", null)
    }

    private companion object {
        /** How far ahead the first heads-up on fast roads comes, and at most a jam or an incident is told. */
        const val FAR_METERS = 2_000.0

        /** The far heads-up only right at its distance: a turn first seen 1.2 km ahead gets the 30-second one, not a late "far" one. */
        const val FAR_WINDOW = 500.0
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

internal fun haptic(turn: Turn) = when (turn) {
    Turn.SLIGHT_LEFT, Turn.LEFT, Turn.SHARP_LEFT, Turn.KEEP_LEFT -> Haptic.LEFT
    Turn.SLIGHT_RIGHT, Turn.RIGHT, Turn.SHARP_RIGHT, Turn.KEEP_RIGHT -> Haptic.RIGHT
    else -> Haptic.AHEAD
}
