package de.quervia.app.map

import org.maplibre.android.style.expressions.Expression

/** A route stop's name without its further lines, the [LABEL_PLATFORM] below it and the [LABEL_ACTION] below that. */
internal const val LABEL_NAME = "name"
internal const val LABEL_PLATFORM = "platform"
internal const val LABEL_ACTION = "action"

/**
 * A route stop's name as MapLibre sets it: the name, the platform on a line of its own in the regular weight, then what to do
 * there in the name's weight. No line starts with a separator.
 */
internal fun stopNameText(): Expression {
    fun line(key: String) = """["case", ["has", "$key"], ["concat", "\n", ["get", "$key"]], ""]"""
    val regular = """{"text-font": ["literal", ["Noto Sans Regular"]]}"""
    return Expression.raw("""["format", ["get", "$LABEL_NAME"], {}, ${line(LABEL_PLATFORM)}, $regular, ${line(LABEL_ACTION)}, {}]""")
}
