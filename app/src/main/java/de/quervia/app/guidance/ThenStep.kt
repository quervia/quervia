package de.quervia.app.guidance

/**
 * A manoeuvre after the next one: [instruction] is the destination's name for the arrival. [rightAfter] where it follows the
 * manoeuvre listed above it within [RIGHT_AFTER_METERS]: both would round to the same distance.
 */
internal data class ThenStep(val turn: Turn, val instruction: String, val afterMeters: Double, val rightAfter: Boolean = false) {
    val after get() = if (rightAfter) "direkt danach" else "in ${distanceLabel(afterMeters)}"

    /** "halb rechts auf Heumarkt" after "Dann ↗ in 560 m"; the arrival "am Ziel: ‹Ort›". */
    val text get() = if (turn == Turn.ARRIVE) {
        listOfNotNull("am Ziel", instruction.ifEmpty { null }).joinToString(": ")
    } else {
        instruction.replaceFirstChar { it.lowercase() }
    }
}

/**
 * The manoeuvres after the next one, each [after] metres ahead. The first one, "Dann", always says how far; below it a manoeuvre
 * close behind the one above says "direkt danach".
 */
internal fun thenSteps(upcoming: List<Pair<RouteStep, Double>>, destination: String?): List<ThenStep> =
    upcoming.mapIndexed { index, (step, after) ->
        val above = upcoming.getOrNull(index - 1)?.second
        ThenStep(
            step.turn,
            if (step.turn == Turn.ARRIVE) destination.orEmpty() else step.instruction(),
            after,
            rightAfter = above != null && after - above < RIGHT_AFTER_METERS
        )
    }

internal const val RIGHT_AFTER_METERS = 100.0
