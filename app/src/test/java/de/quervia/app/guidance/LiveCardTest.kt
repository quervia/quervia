package de.quervia.app.guidance

import de.quervia.app.data.BicycleRoute
import de.quervia.app.guidance.EbertplatzTransfer.a
import de.quervia.app.guidance.EbertplatzTransfer.at
import de.quervia.app.guidance.EbertplatzTransfer.b
import de.quervia.app.guidance.EbertplatzTransfer.connection
import de.quervia.app.guidance.EbertplatzTransfer.tram12
import de.quervia.app.guidance.EbertplatzTransfer.tram18
import de.quervia.app.transit.PlanningZone
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Test

/** The Live Update card of the navigation notification: chip text and the trip as a bar. */
class LiveCardTest {
    private fun zoned(instant: Instant) = instant.atZone(PlanningZone)

    // Walk 5 min, tram 19 min, walk across 1 min, (wait 11 min), tram 7 min, walk 8 min: 40 minutes on the bar.
    private val bar =
        listOf(LiveSegment(300, false), LiveSegment(1140, true), LiveSegment(60, false), LiveSegment(420, true), LiveSegment(480, false))

    private fun transit(stage: TransitStage, problem: String? = null) = Navigation(
        BicycleRoute(
            emptyList(),
            0.0,
            0.0
        ),
        "Slabystr.",
        connection = connection,
        transit = TransitProgress(
            stage,
            null,
            at(17, 49),
            problem?.let {
                TransitProblem(it, certain = false, leg = 3)
            }
        )
    )

    private fun walk(metersToNext: Double, remaining: Double, arrived: Boolean = false) = NavigationProgress(
        a, 0.0, 0.0,
        RouteStep(
            Turn.RIGHT,
            "Venloer Straße",
            b,
            0.0
        ),
        metersToNext, null, null, remaining, remaining / 4, arrived
    )

    @Test fun aConnectionIsOneStretchPerLegWithABoardingPointOnEachRideAndTheMarkFollowsTheStops() {
        val waiting = liveCard(transit(TransitStage.Wait(1, tram12, at(17, 3))), zoned(at(17, 0)))
        assertEquals(bar, waiting.segments)
        assertEquals(listOf(300, 1500), waiting.points)
        assertEquals(LiveCard("3 Min.", bar, listOf(300, 1500), 300), waiting)

        assertEquals(
            "4 Halte" to 300,
            liveCard(transit(TransitStage.Ride(1, tram12, 4, at(17, 22))), zoned(at(17, 4))).let {
                it.chip to it.progress
            }
        )
        assertEquals(
            "2 Halte" to 870,
            liveCard(transit(TransitStage.Ride(1, tram12, 2, at(17, 22))), zoned(at(17, 12))).let {
                it.chip to it.progress
            }
        )
        assertEquals(
            "Aussteigen" to 1155,
            liveCard(transit(TransitStage.Ride(1, tram12, 1, at(17, 22))), zoned(at(17, 16))).let {
                it.chip to it.progress
            }
        )

        assertEquals(
            "jetzt" to 1500,
            liveCard(transit(TransitStage.Wait(3, tram18, at(17, 34))), zoned(at(17, 33, 30))).let {
                it.chip to it.progress
            }
        )
        // The last walk, halfway, with the next turn in 120 m.
        assertEquals(
            "100 m" to 2160,
            liveCard(transit(TransitStage.Walk(4, walk(120.0, 225.0), null, null)), zoned(at(17, 45))).let {
                it.chip to it.progress
            }
        )
        // Without a fix yet the mark waits at the start of the walk and the chip stays empty.
        assertEquals(
            null to 1920,
            liveCard(transit(TransitStage.Walk(4, null, null, null)), zoned(at(17, 41))).let { it.chip to it.progress }
        )
        assertEquals(LiveCard("Ziel", bar, listOf(300, 1500), 2400), liveCard(transit(TransitStage.Arrived), zoned(at(17, 50))))
        assertEquals(2400, liveCard(transit(TransitStage.Arrived), zoned(at(17, 50))).max)
    }

    @Test fun aProblemOnTheConnectionLeavesTheChipEmptySoItIsReadInFull() {
        val card =
            liveCard(transit(TransitStage.Ride(1, tram12, 2, at(17, 22)), problem = "Anschluss nicht mehr erreichbar"), zoned(at(17, 12)))
        assertEquals(null, card.chip)
        assertEquals(870, card.progress)
    }

    @Test fun aStreetRouteIsOneStretchInMetersWithTheNextTurnAsChip() {
        val route = BicycleRoute(listOf(a, b), 800.0, 200.0)
        val noon = zoned(at(12, 0))
        assertEquals(LiveCard(null, listOf(LiveSegment(800, false)), emptyList(), 0), liveCard(Navigation(route, "Venloer Straße"), noon))
        assertEquals(
            LiveCard("400 m", listOf(LiveSegment(800, false)), emptyList(), 300),
            liveCard(Navigation(route, "Venloer Straße", walk(410.0, 500.0)), noon)
        )
        // A replanned route can be longer than the first one; the mark never runs before the start.
        assertEquals(0, liveCard(Navigation(route, "Venloer Straße", walk(410.0, 900.0)), noon).progress)
        assertEquals(
            LiveCard("Ziel", listOf(LiveSegment(800, false)), emptyList(), 800),
            liveCard(Navigation(route, "Venloer Straße", walk(0.0, 0.0, arrived = true)), noon)
        )
        // While the route is being replanned the chip does not show a turn that no longer applies.
        assertEquals(
            null,
            liveCard(Navigation(route, "Venloer Straße", walk(410.0, 500.0), routeNotice = "Neue Route wird berechnet …"), noon).chip
        )
    }
}
