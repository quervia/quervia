package de.quervia.app.guidance

import de.quervia.app.data.MILLIS_PER_SECOND

/**
 * What to say on foot. As on a bicycle each manoeuvre gets a heads-up and "Jetzt …", but on foot a few seconds are a few metres and
 * manoeuvres often lie closer together than their announcements take to say. So what has to hold for any steps at any speed is that
 * each manoeuvre is named before it is reached, in its order, and that no words cut off others without need:
 * - One that follows closely is named with the one before it ("Jetzt links abbiegen, dann in 20 Metern rechts abbiegen"), and so is
 *   every further one that would have no time for words of its own ([WalkSentences]). Right behind another it is then only felt.
 * - "Jetzt …" waits for the walker to be past the manoeuvre before, and for the words before to end. It cuts them off only where a
 *   manoeuvre would else be reached without having been named.
 * - A heads-up is left out where "Jetzt …" follows soon.
 * - The arrival ends the guidance, so it waits for nothing. What is still to do before the destination is said with it.
 * - Going straight on is passed over: what comes after it is announced as early as anything else. Stairs are always said.
 * - Words nobody heard, as the sound was off, do not count as said.
 */
internal class WalkAnnouncer(private val intro: String, initialSpeed: Double?, private val clock: () -> Long) : TurnAnnouncer {
    private val distances = Pace.WALK.announcing
    private val meter = SpeedMeter(Pace.WALK, initialSpeed, clock)
    private val sentences = WalkSentences(distances.thenWithin)
    override val speed get() = meter.speed

    /** Manoeuvres that were named or need no heads-up, those said as "Jetzt …" or settled with another, and those felt. */
    private val prepared = mutableSetOf<RouteStep>()
    private val said = mutableSetOf<RouteStep>()
    private val rightBehind = mutableSetOf<RouteStep>()
    private val felt = mutableSetOf<RouteStep>()
    private var started = false
    private var arrived = false

    /** The words being said name the destination, so the arrival need not cut them off. */
    private var destinationNamed = false

    /** The manoeuvre ahead with its distance from the end of the route, and how far it lies behind the one before it. */
    private var current: Pair<RouteStep, Double>? = null
    private var gap = Double.MAX_VALUE
    private var talkingUntil = 0L

    private val pace = FastestPace(initialSpeed, clock)
    private val hurry get() = maxOf(speed, pace.fastest)

    override fun next(progress: NavigationProgress, heard: Boolean, talking: Boolean): Announcement? {
        meter.measure(progress.remainingMeters)
        pace.measure(progress.remainingMeters)
        val ahead = progress.ahead.filter { (step, _) -> !step.goesOn }.map { (step, meters) -> Ahead(step, meters) }
        follow(ahead.first(), progress.remainingMeters)
        val announcement = when {
            progress.arrived -> arrival(ahead)
            !started -> opening(ahead, heard)
            else -> now(ahead, "", heard) ?: headsUp(ahead.first(), heard)
        }
        started = true
        if (heard && announcement?.quiet == false) talkingUntil = clock() + (speechSeconds(announcement.text) * MILLIS_PER_SECOND).toLong()
        return announcement
    }

    private fun follow(next: Ahead, remaining: Double) {
        if (current?.first == next.step) return
        val fromEnd = remaining - next.meters
        gap = current?.let { (_, before) -> before - fromEnd } ?: Double.MAX_VALUE
        current = next.step to fromEnd
    }

    /** With "Ziel erreicht." the guidance ends, so what is not said yet or would be cut off is said with it. */
    private fun arrival(ahead: List<Ahead>): Announcement? {
        if (arrived) return null
        arrived = true
        val left = ahead.dropLast(1)
        val talking = clock() < talkingUntil
        val settled = left.all { it.step in said || it.step in rightBehind }
        return when {
            talking && destinationNamed -> Announcement(ARRIVED, Haptic.ARRIVE, quiet = true)
            left.isEmpty() || (settled && !talking) -> Announcement(ARRIVED, Haptic.ARRIVE)
            else -> Announcement(lastSentence(left, distances.now.endInclusive), Haptic.ARRIVE)
        }
    }

    private fun opening(ahead: List<Ahead>, heard: Boolean): Announcement {
        val next = ahead.first()
        if (next.step.turn == Turn.ARRIVE) return Announcement("$intro Dem Weg zum Ziel folgen.", null)
        return now(ahead, "$intro ", heard) ?: run {
            val named = sentences.opening(ahead, intro, hurry)
            // The same words again a few steps later would say nothing new.
            if (heard) prepared += named.drop(1).map { it.step } + listOfNotNull(next.step.takeIf { next.meters <= 2 * early })
            Announcement("$intro ${headsUpSentence(named)}", null)
        }
    }

    private fun now(ahead: List<Ahead>, lead: String, heard: Boolean): Announcement? {
        val next = ahead.first()
        val step = next.step
        if (step.turn == Turn.ARRIVE || step in said || next.meters > nowFrom(step)) return null
        val chain = sentences.chain(ahead, lead, hurry)
        // Not so where others behind this one would be reached unnamed if it were not said again.
        val named = step in prepared && chain.wordless.all { it in prepared }
        return when {
            waits(next, named) -> null
            named && (step in rightBehind || clock() < talkingUntil) -> felt(step, quiet = true).also { said += step }
            !heard && step in felt -> null
            else -> say(chain, lead, heard)
        }
    }

    /** Whether the words before may go on; what is right behind another needs no words and so need not wait. */
    private fun waits(next: Ahead, named: Boolean): Boolean {
        val latest = if (named) LATEST_NOW else maxOf(LATEST_NOW, hurry * LATEST_SECONDS)
        return clock() < talkingUntil && next.meters > latest && !(named && next.step in rightBehind)
    }

    private fun say(chain: Chain, lead: String, heard: Boolean): Announcement {
        val step = chain.steps.first().step
        val reached = Pace.WALK.reached.destination + STRAIGHTER + hurry * speechSeconds(lead + nowSentence(chain.steps, chain.short))
        val destination = chain.destination?.let { it <= reached } == true
        if (heard) {
            said += step
            prepared += chain.steps.map { it.step }
            rightBehind += chain.rightBehind
            destinationNamed = destination
        }
        return felt(step, quiet = false).copy(text = lead + nowSentence(chain.steps, chain.short, destination))
    }

    /** The announcement of [step] alone; it is felt only once, also when it has to be said again. */
    private fun felt(step: RouteStep, quiet: Boolean) =
        Announcement("Jetzt ${spoken(step)}.", haptic(step.turn).takeIf { felt.add(step) }, quiet)

    private fun headsUp(next: Ahead, heard: Boolean): Announcement? {
        val step = next.step
        val due = heard &&
            step.turn != Turn.ARRIVE &&
            step !in prepared &&
            next.meters <= early &&
            next.meters >= nowFrom(step) + BEFORE_NOW
        if (!due || clock() < talkingUntil) return null
        prepared += step
        return Announcement(headsUpSentence(listOf(next)), null)
    }

    private val early get() = distances.earlyAt(speed)

    /**
     * How far before [step] its "Jetzt …" is due: past the manoeuvre before it, where "Jetzt rechts" would send the walker wrong,
     * and not so late that the next position is already behind it.
     */
    private fun nowFrom(step: RouteStep) = if (step in rightBehind) {
        minOf(LATEST_NOW, maxOf(gap * SHARE_OF_GAP, hurry))
    } else {
        minOf(distances.nowAt(speed), maxOf(gap * SHARE_OF_GAP, hurry * LATEST_SECONDS))
    }

    private companion object {
        const val ARRIVED = "Ziel erreicht."

        /** Closer than this a manoeuvre named before is only felt when the words before it are still being said. */
        const val LATEST_NOW = 5.0

        /** A manoeuvre not named yet is named at least this long before it: until the next position, and "Jetzt rechts abbiegen". */
        const val LATEST_SECONDS = 2.5

        /** About so much shorter than the way left is the straight line to the destination, which may end the walk as well. */
        const val STRAIGHTER = 5.0

        /** "Jetzt …" comes on this last share of the way from the manoeuvre before. */
        const val SHARE_OF_GAP = .6

        /** A heads-up closer than this to its "Jetzt …" would only be said twice. */
        const val BEFORE_NOW = 15.0
    }
}

/**
 * How fast the walker may be at most now, in metres per second: as between the last two positions, not evened out, so a runner is
 * known with the second one. Before that a brisk walk.
 */
private class FastestPace(initial: Double?, private val clock: () -> Long) {
    private var last: Pair<Long, Double>? = null
    var fastest = initial ?: BRISK
        private set

    fun measure(remaining: Double) {
        val time = clock()
        val (then, before) = last ?: (time to remaining).also { last = it }
        val seconds = (time - then) / MILLIS_PER_SECOND.toDouble()
        if (seconds < 1) return
        fastest = ((before - remaining) / seconds).coerceAtMost(Pace.WALK.speeds.max)
        last = time to remaining
    }

    private companion object {
        const val BRISK = 2.0
    }
}
