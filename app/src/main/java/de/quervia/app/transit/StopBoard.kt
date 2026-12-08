package de.quervia.app.transit

import de.quervia.app.data.MapPoint
import java.time.Instant
import org.json.JSONArray
import org.json.JSONObject

/** Which stop to ask the own service about: by the service's own id, or by the name and point of a stop on the map or in search. */
internal sealed interface StopRef {
    data class Id(val id: String) : StopRef
    data class Named(val name: String?, val point: MapPoint) : StopRef
}

/** A line that serves a stop. [service] tells trains apart (LONG_DISTANCE, REGIONAL, SUBURBAN); colours as 0xRRGGBB or null. */
internal data class StopLine(val line: String?, val mode: String, val service: String?, val color: Int?, val textColor: Int?) {
    val label: String get() = line ?: modeLabel(mode)
}

/**
 * One departure. [scheduled] is the timetable's time; [expected] is set only when [live], from the operator's realtime data,
 * and never for a [cancelled] departure. [platform] is the live one where known, otherwise the timetable's.
 */
internal data class Departure(
    val line: StopLine,
    val headsign: String?,
    val scheduled: Instant,
    val expected: Instant?,
    val live: Boolean,
    val platform: String?,
    val cancelled: Boolean,
    val trip: String?,
    val stopId: String?
) {
    /** The time to show: the expected one when there is live data, otherwise the timetable's. */
    val time: Instant get() = expected ?: scheduled
}

/**
 * The next departures of a stop and the lines that leave there in the next hours, in the order a rider reads them. [live]: the
 * service had fresh realtime data; without it every departure is the timetable's.
 */
internal data class StopDepartures(
    val name: String?,
    val id: String,
    val live: Boolean,
    val departures: List<Departure>,
    val lines: List<StopLine>
)

internal fun parseStopDepartures(json: JSONObject): StopDepartures {
    val stop = json.getJSONObject("stop")
    val departures = json.getJSONArray("departures")
    val lines = json.getJSONArray("lines")
    return StopDepartures(
        name = stop.text("name"),
        id = stop.getString("id"),
        live = json.optBoolean("live", false),
        departures = (0 until departures.length()).map { index ->
            val item = departures.getJSONObject(index)
            val live = item.optBoolean("live", false)
            val cancelled = item.optBoolean("cancelled", false)
            Departure(
                line = stopLine(item),
                headsign = item.text("headsign"),
                scheduled = Instant.ofEpochMilli(item.getLong("scheduled")),
                // Only a live, running departure has an expected time; anything else would pass the timetable off as live.
                expected = item.text("expected")?.takeIf { live && !cancelled }?.let { Instant.ofEpochMilli(item.getLong("expected")) },
                live = live,
                platform = item.text("platform"),
                cancelled = cancelled,
                trip = item.text("trip"),
                stopId = item.text("stop")
            )
        },
        lines = parseStopLines(lines)
    )
}

/** The lines of a stop as the service lists them; none where it lists none. */
internal fun parseStopLines(lines: JSONArray?): List<StopLine> =
    if (lines == null) emptyList() else (0 until lines.length()).map { stopLine(lines.getJSONObject(it)) }

/** The nearest stop of a place: its name, point, straight distance in metres and lines. */
internal data class NearStop(val name: String, val point: MapPoint, val meters: Int, val lines: List<StopLine>)

internal fun parseNearStop(json: JSONObject?): NearStop? = json?.let {
    NearStop(
        it.getString("name").trim().also { name -> require(name.isNotEmpty()) },
        MapPoint(it.getDouble("lat"), it.getDouble("lon")),
        it.getInt("meters"),
        parseStopLines(it.optJSONArray("lines"))
    )
}

private fun stopLine(json: JSONObject) = StopLine(
    line = json.text("line"),
    mode = json.getString("mode"),
    service = json.text("service"),
    color = parseLineColor(json.text("color")),
    textColor = parseLineColor(json.text("textColor"))
)

private fun JSONObject.text(key: String) = if (!has(key) || isNull(key)) null else get(key).toString().trim().takeIf { it.isNotEmpty() }
