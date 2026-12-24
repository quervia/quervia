package de.quervia.app.guidance

import de.quervia.app.data.Incident
import de.quervia.app.data.Incidents

internal data class IncidentAhead(val incident: Incident, val meters: Double)

private val ACCIDENTS = setOf(
    "accident", "collision", "multivehicleAccident", "seriousAccident", "rearCollision", "headOnCollision", "sideCollision",
    "collisionWithAnimal", "collisionWithObstruction", "collisionWithPerson", "overturnedVehicle", "vehicleSpunAround",
    "accidentInvolvingBuses", "accidentInvolvingHazardousMaterials", "accidentInvolvingHeavyLorries", "accidentInvolvingMopeds",
    "accidentInvolvingTrain", "chemicalSpillageAccident", "earlierAccident", "secondaryAccident", "unprotectedAccidentArea"
)
private val WORKS = setOf(
    "roadworks", "resurfacingWork", "maintenanceWork", "grassCutting", "installation", "repairWork", "constructionWork",
    "roadMarkingWork", "bridgeMaintenanceWork", "treeAndVegetationCuttingWork", "roadsideWork", "overrunningRoadworks",
    "rockFallPreventativeMaintenance", "longTermRoadworks", "majorRoadworks"
)
private val OTHERS = mapOf(
    "brokenDownVehicle" to "Pannenfahrzeug",
    "vehicleInDifficulty" to "Pannenfahrzeug",
    "objectOnTheRoad" to "Gegenstand auf der Fahrbahn",
    "clearanceWork" to "Bergungsarbeiten",
    "stationaryTraffic" to "Stau",
    "queuingTraffic" to "stockender Verkehr",
    "slowTraffic" to "stockender Verkehr"
)

/**
 * "Vollsperrung", "Baustelle", "Stau", "stockender Verkehr": what the report is, in a word or two, lower case where German
 * writes it so mid-sentence; "Behinderung" for kinds the app does not name.
 */
internal fun Incident.what() = when {
    closed -> "Vollsperrung"
    kind in ACCIDENTS -> "Unfall"
    kind in WORKS -> "Baustelle"
    else -> OTHERS[kind] ?: "Behinderung"
}

internal fun Incident.onRoad() = onRoad(road)

/**
 * The line under a car route about closures: "Führt durch eine Vollsperrung auf der A4" when the route still runs through one,
 * else "Umfährt Vollsperrung auf der A4" when it was planned around one; null when neither.
 */
internal fun routeClosuresLabel(incidents: Incidents?): String? {
    if (incidents == null) return null
    val closed = incidents.onRoute.filter { it.closed }
    return when {
        closed.size > 1 -> "Führt durch Vollsperrungen${onRoads(closed.map { it.road })}"
        closed.isNotEmpty() -> "Führt durch eine Vollsperrung${onRoads(closed.map { it.road })}"
        incidents.avoided.size > 1 -> "Umfährt Vollsperrungen${onRoads(incidents.avoided.map { it.road })}"
        incidents.avoided.isNotEmpty() -> "Umfährt Vollsperrung${onRoads(incidents.avoided.map { it.road })}"
        else -> null
    }
}

/** The line while driving: "Baustelle in 4,2 km auf der A1", inside it "Baustelle auf der A1". */
internal fun incidentLabel(ahead: IncidentAhead) =
    "${ahead.incident.what().replaceFirstChar { it.uppercase() }}${inDistance(ahead.meters)}${ahead.incident.onRoad()}"

/** The report shown while driving: a closure coming up within reach before the report the driver is in, else that one. */
internal fun shownIncident(progress: NavigationProgress): IncidentAhead? =
    progress.nextIncident?.takeIf { it.incident.closed && it.meters <= TRAFFIC_SHOWN_WITHIN }
        ?: progress.incident?.takeIf { it.meters <= TRAFFIC_SHOWN_WITHIN }

/** Seen from [traveled] metres along the route. */
internal fun Incident.aheadOf(traveled: Double) = IncidentAhead(this, maxOf(0.0, fromMeters - traveled))
