package de.quervia.app.guidance

import de.quervia.app.data.Incident
import de.quervia.app.data.Incidents

internal data class IncidentAhead(val incident: Incident, val meters: Double)

private val KINDS = mapOf(
    "accident" to "Unfall",
    "unprotectedAccidentArea" to "Unfallstelle",
    "brokenDownVehicle" to "Pannenfahrzeug",
    "vehicleInDifficulty" to "Pannenfahrzeug",
    "objectOnTheRoad" to "Gegenstand auf der Fahrbahn",
    "clearanceWork" to "Bergungsarbeiten",
    "roadworks" to "Baustelle",
    "resurfacingWork" to "Baustelle",
    "maintenanceWork" to "Baustelle",
    "grassCutting" to "Baustelle",
    "installation" to "Baustelle"
)

/** "Vollsperrung", "Baustelle", "Unfall": what the report is, in a word or two; "Behinderung" for kinds the app does not name. */
internal fun Incident.what() = if (closed) "Vollsperrung" else KINDS[kind] ?: "Behinderung"

/** " auf der A1", or nothing without a road. */
internal fun Incident.onRoad() = road?.let { " auf der $it" }.orEmpty()

/**
 * The line under a car route about closures: "Umfährt Vollsperrung auf der A4" when the route was planned around one, "Führt durch
 * Vollsperrung auf der A4" when it could not be; null when neither.
 */
internal fun routeClosuresLabel(incidents: Incidents?): String? {
    if (incidents == null) return null
    fun on(roads: List<String?>) = roads.filterNotNull().distinct().let { if (it.isEmpty()) "" else " auf der " + it.joinToString(" und ") }
    val closed = incidents.onRoute.filter { it.closed }
    return when {
        closed.isNotEmpty() -> "Führt durch Vollsperrung${on(closed.map { it.road })}"
        incidents.avoided.isNotEmpty() -> "Umfährt Vollsperrung${on(incidents.avoided.map { it.road })}"
        else -> null
    }
}

/** The line while driving: "Baustelle in 4,2 km auf der A1", inside it "Baustelle auf der A1". */
internal fun incidentLabel(ahead: IncidentAhead): String {
    val distance = if (ahead.meters > 0) " in ${distanceLabel(ahead.meters)}" else ""
    return "${ahead.incident.what()}$distance${ahead.incident.onRoad()}"
}
