package de.quervia.app.planner

/** How much of start and destination stands in the column above the keyboard, from all of it down to the field typed in. */
internal enum class FieldsStage { LABELLED, BARE, FOCUSED_ONLY, SCROLLING }

/** Heights in px a stage needs: the bar's own edges and lines, both fields with and without their labels, the field typed in. */
internal data class FieldsNeed(val labelled: Int, val bare: Int, val focusedOnly: Int)

/**
 * The give-way order above the keyboard: first the labels, then the field not typed in, and only where not even the field typed in
 * and [listMin] of the list fit does the field scroll with the list. [row] is one whole row of the list below the fields. Without a
 * [focused] field nothing is typed, so no list needs room and both fields stay.
 */
internal fun fieldsStage(room: Int, need: FieldsNeed, focused: Boolean, row: Int, listMin: Int): FieldsStage {
    val list = if (focused) row else 0
    return when {
        need.labelled + list <= room -> FieldsStage.LABELLED
        need.bare + list <= room -> FieldsStage.BARE
        !focused -> FieldsStage.SCROLLING
        need.focusedOnly + listMin <= room -> FieldsStage.FOCUSED_ONLY
        else -> FieldsStage.SCROLLING
    }
}

/**
 * A field without its label is as high as the field with it, less the label and the label's narrower padding: the text field puts
 * 8 dp above and below a labelled text and 16 dp around a bare one. Never lower than the field's minimum.
 */
internal fun bareFieldHeight(labelled: Int, label: Int, extraPadding: Int, minimum: Int) = maxOf(minimum, labelled - label + extraPadding)
