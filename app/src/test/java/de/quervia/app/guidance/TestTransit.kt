package de.quervia.app.guidance

import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.MapPoint
import de.quervia.app.transit.PassedStop
import de.quervia.app.transit.PlanningZone
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.TransitLeg
import de.quervia.app.transit.TransitStop
import java.time.Instant
import java.time.LocalDateTime

/** A ride across Cologne on 24 November 2026, with a transfer at Ebertplatz from the tram 12 to the Stadtbahn 18. */
internal object EbertplatzTransfer {
    fun at(hour: Int, minute: Int, second: Int = 0): Instant =
        LocalDateTime.of(2026, 11, 24, hour, minute, second).atZone(PlanningZone).toInstant()

    val home = MapPoint(50.9060, 6.9440)
    val a = MapPoint(50.9050, 6.9440)
    val b = MapPoint(50.9510, 6.9594)
    val c = MapPoint(50.9517, 6.9604)
    val d = MapPoint(50.9661, 6.9878)
    val goal = MapPoint(50.9620, 6.9900)
    val stopA = TransitStop("Zollstockgürtel", "1", "nv:a")
    val stopB = TransitStop("Ebertplatz", null, "nv:b")
    val stopC = TransitStop("Ebertplatz", "2", "nv:c")
    val stopD = TransitStop("Slabystr.", null, "nv:d")
    val tram12 = TransitLeg(
        "TRAM", "12", null, null, "Merkenich", stopA, stopB, at(17, 3), at(17, 22), 6_000.0, listOf(a, b),
        stops = listOf(
            PassedStop("Gottesweg", a, at(17, 6)),
            PassedStop("Rudolfplatz", a, at(17, 10)),
            PassedStop("Friesenplatz", b, at(17, 15))
        ),
        trip = "nv:t1", serviceDate = "2026-11-24"
    )
    val tram18 = TransitLeg(
        "TRAM", "18", null, null, "Thielenbruch", stopC, stopD, at(17, 34), at(17, 41), 2_500.0, listOf(c, d),
        stops = listOf(PassedStop("Zoo/Flora", c, at(17, 37))), trip = "nv:t2", serviceDate = "2026-11-24"
    )

    // Walk 5 min, tram 19 min, walk across 1 min, (wait 11 min), tram 7 min, walk 8 min.
    val connection = TransitConnection(
        at(16, 58),
        at(17, 49),
        listOf(
            TransitLeg(
                "WALK", null, null, null, null, null, stopA, at(16, 58), at(17, 3), 111.0, listOf(home, a),
                steps = listOf(RouteStep(Turn.DEPART, "Alfterstraße", home, 111.0))
            ),
            tram12,
            TransitLeg("WALK", null, null, null, null, stopB, stopC, at(17, 22), at(17, 23), 30.0, listOf(b, c)),
            tram18,
            TransitLeg("WALK", null, null, null, null, stopD, null, at(17, 41), at(17, 49), 450.0, listOf(d, goal))
        )
    )
}

/** About 500 m north on the Gottesweg, then 300 m east, with a short jog 60 m after the corner. */
internal object CornerRide {
    val start = MapPoint(50.9300, 6.9300)
    val corner = MapPoint(50.9345, 6.9300)
    val jog = MapPoint(50.9345, 6.93085)
    val end = MapPoint(50.9345, 6.9343)
    val route = BicycleRoute(
        listOf(start, corner, jog, end),
        800.0,
        200.0,
        listOf(
            RouteStep(Turn.DEPART, "Gottesweg", start, 500.0),
            RouteStep(Turn.RIGHT, "Venloer Straße", corner, 60.0),
            RouteStep(Turn.SLIGHT_LEFT, null, jog, 240.0)
        )
    )
}
