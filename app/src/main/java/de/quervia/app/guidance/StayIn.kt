package de.quervia.app.guidance

import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.TransitLeg

/** A full stop at the end, but not a second one after "Slabystr.". */
internal fun sentence(text: String) = if (text.endsWith(".")) text else "$text."

/** "Bleib in der 16 bis Ebertplatz" for the ride the rider sits in; "Bleib im RE5 bis …" for a named line. */
internal fun stayIn(ride: TransitLeg?): String? = ride?.let { "Bleib ${inRide(it)} bis ${it.to?.name ?: "zum Ausstieg"}" }

/** "in der 16", "in der S6", "in der U18" (die Linie, die S-Bahn, die U-Bahn), "im RE5", "im ICE 55" (der Zug). */
private fun inRide(ride: TransitLeg) = ride.lineLabel.let {
    if (it.all(Char::isDigit) || ride.mode in FEMININE_MODES) "in der $it" else "im $it"
}

private val FEMININE_MODES = setOf("SUBURBAN", "SUBWAY", "TRAM")

/** "Bleib in der 16 bis Ebertplatz, dann ICE 55" where [connection] goes on first with the ride of trip [riding]; else null. */
internal fun stayThen(connection: TransitConnection, riding: String?): String? {
    val rides = connection.rides
    val stay = rides.firstOrNull()?.takeIf { it.trip != null && it.trip == riding } ?: return null
    return listOfNotNull(stayIn(stay), rides.getOrNull(1)?.let { "dann ${takeName(it)}" }).joinToString(", ")
}
