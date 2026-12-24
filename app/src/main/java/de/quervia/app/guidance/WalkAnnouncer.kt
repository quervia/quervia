package de.quervia.app.guidance

import de.quervia.app.data.MILLIS_PER_SECOND

/**
 * What to say on foot. As on a bicycle each manoeuvre gets a heads-up and "Jetzt …", but on foot a few seconds are a few metres and
 * manoeuvres often lie closer together than their announcements take to say:
 * - One that follows closely is named with the one before it ("Jetzt links abbiegen, dann in 20 Metern rechts abbiegen"). Right
 *   behind it, it is then only felt.
 * - "Jetzt …" waits for the walker to be past the manoeuvre before, and for the words before to end, but never so long that it
 *   comes too late.
 * - A heads-up is left out where "Jetzt …" follows soon.
 * - "Ziel erreicht." waits for nothing, as it ends the guidance.
 * - Going straight on is passed over: what comes after it is announced as early as anything else. Stairs are always said.
 */
internal class WalkAnnouncer(private val intro: String, initialSpeed: Double?, private val clock: () -> Long) : TurnAnnouncer {
    private val distances = Pace.WALK.announcing
    private val meter = SpeedMeter(Pace.WALK, initialSpeed, clock)
    override val speed get() = meter.speed

    /** Manoeuvres whose heads-up was given or is not needed, those said as "Jetzt …", and those named as right behind another. */
    private val prepared = mutableSetOf<RouteStep>()
    private val said = mutableSetOf<RouteStep>()
    private val rightBehind = mutableSetOf<RouteStep>()
    private var started = false
    private var arrived = false

    /** The manoeuvre ahead with its distance from the end of the route, and how far it lies behind the one before it. */
    private var current: Pair<RouteStep, Double>? = null
    private var gap = Double.MAX_VALUE
    private var talkingUntil = 0L

    /** A manoeuvre and how far ahead it is. */
    private data class Ahead(val step: RouteStep, val meters: Double)

    override fun next(progress: NavigationProgress): Announcement? {
        meter.measure(progress.remainingMeters)
        if (progress.arrived) return if (arrived) null else Announcement("Ziel erreicht.", Haptic.ARRIVE).also { arrived = true }
        val ahead = manoeuvres(progress)
        return ahead.firstOrNull()?.let { say(it, ahead.getOrNull(1), progress.remainingMeters) }
    }

    private fun say(next: Ahead, then: Ahead?, remaining: Double): Announcement? {
        follow(next, remaining)
        val announcement = when {
            !started -> opening(next, then)
            next.step.turn == Turn.ARRIVE -> null
            else -> now(next, then) ?: headsUp(next)
        }
        started = true
        if (announcement?.quiet == false) talkingUntil = clock() + (speechSeconds(announcement.text) * MILLIS_PER_SECOND).toLong()
        return announcement
    }

    /** All that is still to do, the destination last. */
    private fun manoeuvres(progress: NavigationProgress): List<Ahead> =
        (listOf(progress.next to 0.0) + progress.upcoming).filter { (step, _) -> !step.goesOn }
            .map { (step, after) -> Ahead(step, progress.metersToNext + after) }

    private fun follow(next: Ahead, remaining: Double) {
        if (current?.first == next.step) return
        val fromEnd = remaining - next.meters
        gap = current?.let { (_, before) -> before - fromEnd } ?: Double.MAX_VALUE
        current = next.step to fromEnd
    }

    private fun opening(next: Ahead, then: Ahead?): Announcement {
        if (next.step.turn == Turn.ARRIVE) return Announcement("$intro Dem Weg zum Ziel folgen.", null)
        return now(next, then)?.let { it.copy(text = "$intro ${it.text}") }
            ?: Announcement("$intro In ${spokenDistance(next.meters)} ${spoken(next.step)}.", null).also {
                // The same words again a few steps later would say nothing new.
                if (next.meters <= 2 * early) prepared += next.step
            }
    }

    private fun now(next: Ahead, then: Ahead?): Announcement? {
        val step = next.step
        return when {
            step in said || next.meters > nowFrom(step) -> null
            step in rightBehind -> Announcement("Jetzt ${spoken(step)}.", haptic(step.turn), quiet = true).also { said += step }
            clock() < talkingUntil && next.meters > LATEST_NOW -> null
            else -> {
                said += step
                prepared += step
                Announcement("Jetzt ${spoken(step)}${then?.let { following(next, it) }.orEmpty()}.", haptic(step.turn))
            }
        }
    }

    /**
     * What follows closely behind [next], as the end of its words. The destination is not named there: it is reached a few steps
     * before its point, and "Ziel erreicht." would cut the words off.
     */
    private fun following(next: Ahead, then: Ahead): String {
        val after = then.meters - next.meters
        if (after > distances.thenWithin || then.step.turn == Turn.ARRIVE) return ""
        prepared += then.step
        if (after <= RIGHT_BEHIND) rightBehind += then.step
        return ", dann ${if (after > SAME_CORNER) "in ${spokenDistance(after)} " else ""}${spoken(then.step)}"
    }

    private fun headsUp(next: Ahead): Announcement? {
        val step = next.step
        val due = step !in prepared && next.meters <= early && next.meters >= nowFrom(step) + BEFORE_NOW
        if (!due || clock() < talkingUntil) return null
        prepared += step
        return Announcement("In ${spokenDistance(next.meters)} ${spoken(step)}.", null)
    }

    private val early get() = (speed * EARLY_SECONDS).coerceIn(distances.early)

    /** How far before [step] its "Jetzt …" is due: past the manoeuvre before it, where "Jetzt rechts" would send the walker wrong. */
    private fun nowFrom(step: RouteStep) =
        minOf(if (step in rightBehind) LATEST_NOW else (speed * distances.nowSeconds).coerceIn(distances.now), gap * SHARE_OF_GAP)

    private companion object {
        const val EARLY_SECONDS = 30.0

        /** Closer than this, "Jetzt …" no longer waits for the words before it. */
        const val LATEST_NOW = 5.0

        /** A manoeuvre this close behind another needs no words of its own: they would follow the other's without a pause. */
        const val RIGHT_BEHIND = 10.0

        /** Up to here two manoeuvres look like one corner; farther apart the distance keeps the walker from turning too early. */
        const val SAME_CORNER = 15.0

        /** "Jetzt …" comes on this last share of the way from the manoeuvre before. */
        const val SHARE_OF_GAP = .6

        /** A heads-up closer than this to its "Jetzt …" would only be said twice. */
        const val BEFORE_NOW = 15.0
    }
}

/** About how long a German voice takes to say [text]. */
internal fun speechSeconds(text: String) = SPEECH_START_SECONDS + text.length / LETTERS_PER_SECOND

private const val SPEECH_START_SECONDS = .5
private const val LETTERS_PER_SECOND = 14.0
