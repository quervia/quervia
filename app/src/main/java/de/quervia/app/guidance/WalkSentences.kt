package de.quervia.app.guidance

import java.util.Locale

/** A manoeuvre and how far ahead it is. */
internal data class Ahead(val step: RouteStep, val meters: Double)

/**
 * Manoeuvres named in one sentence. The [wordless] among them have no time for words of their own, those [rightBehind] another need
 * none. [short]: said in few words; [destination]: how far ahead it is where nothing is left to do before it.
 */
internal class Chain(
    val steps: List<Ahead>,
    val wordless: List<RouteStep>,
    val rightBehind: List<RouteStep>,
    val destination: Double?,
    val short: Boolean
)

/** Which manoeuvres one sentence on foot names; the next one within [thenWithin] metres behind another always. */
internal class WalkSentences(private val thenWithin: Double) {
    /**
     * What "Jetzt …" names together, the next manoeuvre first: the one after it where it is close, and on from there each one that
     * could not be named in time by words of its own, for a walker at [speed] metres per second. [lead] is said before.
     */
    fun chain(ahead: List<Ahead>, lead: String, speed: Double): Chain {
        val todo = ahead.takeWhile { it.step.turn != Turn.ARRIVE }
        val named = mutableListOf(todo.first())
        val wordless = mutableListOf<RouteStep>()
        for (then in todo.drop(1)) {
            val alone = !hasWords(named, then, lead, speed)
            val close = named.size == 1 && then.meters - named.last().meters <= thenWithin
            if (alone || close) named += then
            if (!alone) break
            wordless += then.step
        }
        val rightBehind = named.zipWithNext().takeWhile { (before, then) -> then.meters - before.meters <= RIGHT_BEHIND }
        val destination = ahead.getOrNull(named.size)?.takeIf { it.step.turn == Turn.ARRIVE }?.meters
        // In full the words would end only behind the last of them.
        val short = named.size > 2 || speechSeconds(lead + nowSentence(named, short = false)) > named.last().meters / speed
        return Chain(named, wordless, rightBehind.map { (_, then) -> then.step }, destination, short)
    }

    /** What the first words after [intro] name: the next manoeuvre, and those behind it if it comes too soon for words of its own. */
    fun opening(ahead: List<Ahead>, intro: String, speed: Double): List<Ahead> {
        val next = ahead.first()
        val until = speechSeconds("$intro ${headsUpSentence(listOf(next))}")
        if (until + POSITION_SECONDS + needed(next) <= next.meters / speed) return listOf(next)
        val chain = chain(ahead, "$intro ", speed)
        return chain.steps.filter { it == next || it.step in chain.wordless }
    }

    /**
     * Whether [then] can be said by itself after [named]: far enough behind the last of them, and with time left once the walker is
     * past that one and the sentence with all of them, begun with [lead], has ended.
     */
    private fun hasWords(named: List<Ahead>, then: Ahead, lead: String, speed: Double): Boolean {
        val before = named.last().meters
        val from = maxOf(speechSeconds(lead + nowSentence(named + then)), before / speed) + POSITION_SECONDS
        return then.meters - before > RIGHT_BEHIND && from + needed(then) <= then.meters / speed
    }

    private fun needed(next: Ahead) = speechSeconds("Jetzt ${words(next.step, short = true)}")

    private companion object {
        /** A manoeuvre this close behind another needs no words of its own: they would follow the other's without a pause. */
        const val RIGHT_BEHIND = 10.0

        /** Words begin with a position, and there is one about every second. */
        const val POSITION_SECONDS = 1.0
    }
}

/** "Jetzt rechts abbiegen, dann links abbiegen."; a start on stairs is "Los auf die Treppe". */
internal fun nowSentence(steps: List<Ahead>, short: Boolean = steps.size > 2, destination: Boolean = false): String =
    now(steps, short) + following(steps, short) + end(destination)

/** "In 40 Metern rechts abbiegen." */
internal fun headsUpSentence(steps: List<Ahead>) = inMeters(steps) + following(steps, steps.size > 2) + end(destination = false)

/** The last words: what is still to do before the destination, from [now] metres ahead on with how far it is. */
internal fun lastSentence(steps: List<Ahead>, now: Double) =
    (if (steps.first().meters <= now) now(steps, steps.size > 2) else inMeters(steps)) +
        following(steps, steps.size > 2) + end(destination = true)

private fun now(steps: List<Ahead>, short: Boolean): String {
    val first = steps.first().step
    val words = words(first, short && steps.size > 1)
    return if (first.turn == Turn.DEPART) words.replaceFirstChar { it.titlecase(Locale.GERMANY) } else "Jetzt $words"
}

private fun inMeters(steps: List<Ahead>) = "In ${spokenDistance(steps.first().meters)} ${words(steps.first().step, short = steps.size > 2)}"

private fun following(steps: List<Ahead>, short: Boolean) = steps.zipWithNext().mapIndexed { index, (before, then) ->
    val after = then.meters - before.meters
    val distance = if (after > SAME_CORNER) "in ${spokenDistance(after)} " else ""
    ", dann $distance${words(then.step, short && index < steps.size - 2)}"
}.joinToString("")

private fun end(destination: Boolean) = if (destination) ", dann ist das Ziel erreicht." else "."

/** Where time is short, as with three and more in one sentence, only the last is said in full: "rechts, dann links abbiegen auf …". */
private fun words(step: RouteStep, short: Boolean) = if (short) {
    spoken(step.copy(street = null, way = step.way.takeIf { it == Way.STAIRS })).replace(" abbiegen", "")
} else {
    spoken(step)
}

/** Up to here two manoeuvres look like one corner; farther apart the distance keeps the walker from turning too early. */
private const val SAME_CORNER = 15.0

/** About how long a German voice takes to say [text]. */
internal fun speechSeconds(text: String) = SPEECH_START_SECONDS + text.length / LETTERS_PER_SECOND

private const val SPEECH_START_SECONDS = .5
private const val LETTERS_PER_SECOND = 14.0
