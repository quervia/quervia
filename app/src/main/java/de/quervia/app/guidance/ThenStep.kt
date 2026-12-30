package de.quervia.app.guidance

/**
 * A manoeuvre after the next one: [instruction] is the destination's name for the arrival. [rightAfter] where it follows the
 * manoeuvre listed above it so closely that both could round to the same distance ([Reached.rightAfter]).
 */
internal data class ThenStep(val turn: Turn, val instruction: String, val afterMeters: Double, val rightAfter: Boolean = false) {
    val after get() = if (rightAfter) "direkt danach" else stepDistanceLabel(afterMeters)?.let { "in $it" }

    /** "halb rechts auf Heumarkt" after "Dann ↗ in 560 m"; the arrival "am Ziel: ‹Ort›". */
    val text get() = if (turn == Turn.ARRIVE) {
        listOfNotNull("am Ziel", instruction.ifEmpty { null }).joinToString(": ")
    } else {
        instruction.replaceFirstChar { it.lowercase() }
    }
}

/**
 * The manoeuvres after the next one, each [after] metres ahead. The first one, "Dann", says how far unless that rounds to nothing;
 * below it a manoeuvre within [rightAfter] behind the one above says "direkt danach".
 */
internal fun thenSteps(
    upcoming: List<Pair<RouteStep, Double>>,
    destination: String?,
    rightAfter: Double = Pace.BICYCLE.reached.rightAfter
): List<ThenStep> = upcoming.mapIndexed { index, (step, after) ->
    val above = upcoming.getOrNull(index - 1)?.second
    ThenStep(
        step.turn,
        if (step.turn == Turn.ARRIVE) destination.orEmpty() else step.instruction(),
        after,
        rightAfter = above != null && after - above < rightAfter
    )
}

/** [distanceLabel] for a stretch or the way to something ahead; null where it would read "0 m". */
internal fun stepDistanceLabel(meters: Double): String? = if (DistanceSteps.fine(meters) > 0) distanceLabel(meters) else null
