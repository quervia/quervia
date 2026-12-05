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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What the guidance says: head, message, foot, notification and chip from one place and one clock, for the phone, its
 * notification and Android Auto alike.
 */
class GuidanceViewTest {
    private fun at(hour: Int, minute: Int, second: Int = 0): Instant =
        LocalDateTime.of(2026, 11, 24, hour, minute, second).atZone(PlanningZone).toInstant()
    private val a = MapPoint(50.9050, 6.9440)
    private val b = MapPoint(50.9510, 6.9594)
    private val stopA = TransitStop("Zollstockgürtel", "1", "nv:a")
    private val stopB = TransitStop("Ebertplatz", null, "nv:b")
    private val stopC = TransitStop("Ebertplatz", "2", "nv:c")
    private val stopD = TransitStop("Slabystr.", null, "nv:d")
    private val tram12 = TransitLeg(
        "TRAM", "12", null, null, "Merkenich", stopA, stopB, at(17, 3), at(17, 22), 6_000.0, listOf(a, b),
        stops = listOf(
            PassedStop("Gottesweg", a, at(17, 6)),
            PassedStop("Rudolfplatz", a, at(17, 10)),
            PassedStop("Friesenplatz", b, at(17, 15))
        )
    )
    private val tram18 = TransitLeg(
        "TRAM", "18", null, null, "Thielenbruch", stopC, stopD, at(17, 34), at(17, 41), 2_500.0, listOf(b, a),
        stops = listOf(PassedStop("Zoo/Flora", b, at(17, 37)))
    )
    private val connection = TransitConnection(
        at(16, 58),
        at(17, 49),
        listOf(
            TransitLeg("WALK", null, null, null, null, null, stopA, at(16, 58), at(17, 3), 111.0, listOf(b, a)),
            tram12,
            TransitLeg("WALK", null, null, null, null, stopB, stopC, at(17, 22), at(17, 23), 30.0, listOf(b, a)),
            tram18,
            TransitLeg("WALK", null, null, null, null, stopD, null, at(17, 41), at(17, 49), 450.0, listOf(a, b))
        )
    )
    private val route = BicycleRoute(listOf(a, b), 2_000.0, 600.0)

    private fun transit(
        stage: TransitStage,
        now: Instant,
        problem: TransitProblem? = null,
        replan: TransitReplan? = null,
        times: List<LegTimes> = emptyList()
    ) = Navigation(
        route,
        "Slabystr.",
        connection = connection,
        transit = TransitProgress(stage, null, at(17, 49), problem, times, now),
        replan = replan
    )

    private fun step(
        metersToNext: Double,
        remaining: Double,
        arrived: Boolean = false,
        then: RouteStep? = null,
        thenAfter: Double? = null
    ) = NavigationProgress(
        a, 0.0, 0.0,
        RouteStep(
            Turn.RIGHT,
            "Venloer Straße",
            b,
            0.0
        ),
        metersToNext, then, thenAfter, remaining, remaining / 4, arrived
    )

    private fun view(navigation: Navigation, now: Instant, muted: Boolean = false, notificationsOff: Boolean = false) =
        guidanceView(navigation, muted, notificationsOff, now)

    @Test fun `a bicycle route says the next turn, what follows and when it arrives by the guidance's clock`() {
        val waiting = view(Navigation(route, "Venloer Straße"), at(12, 0))
        assertEquals(GuidanceTop.Waiting, waiting.head)
        // Before the first position the planned route's time counts.
        assertEquals("12:10", waiting.foot.arrivalText)
        assertEquals("noch 10 Min. · 2,0 km", waiting.foot.remaining)

        val riding =
            view(
                Navigation(route, "Venloer Straße", step(400.0, 1_200.0, then = RouteStep(Turn.LEFT, "Gürtel", b, 0.0), thenAfter = 80.0)),
                at(12, 0)
            )
        assertEquals(GuidanceTop.Step("400 m", Turn.RIGHT, "Rechts abbiegen auf Venloer Straße"), riding.head)
        assertEquals("nach 80 m", riding.then!!.after)
        // 1.2 km at 4 m/s: five minutes from the guidance's clock, not from the device's.
        assertEquals("12:05", riding.foot.arrivalText)
        assertEquals("Ankunft ca. 12:05", riding.foot.arrivalSpoken)
        assertEquals("400 m · Rechts abbiegen auf Venloer Straße" to "Ankunft ca. 12:05 · 1,2 km bis Venloer Straße", riding.notification)
        assertEquals("400 m", riding.chip)
        assertFalse(riding.foot.timeline)
        assertFalse(riding.foot.replan)
        assertEquals("Beenden", riding.foot.finish)
        assertNull(riding.message)

        val arrived =
            view(
                Navigation(
                    route,
                    "Venloer Straße",
                    step(0.0, 0.0, arrived = true, then = RouteStep(Turn.LEFT, "Gürtel", b, 0.0), thenAfter = 80.0)
                ),
                at(12, 7),
                notificationsOff = true
            )
        assertEquals(GuidanceTop.Arrived("Venloer Straße", Turn.RIGHT), arrived.head)
        assertNull(arrived.then)
        assertEquals("angekommen", arrived.foot.remaining)
        assertEquals("Fertig", arrived.foot.finish)
        assertEquals("Ziel erreicht" to "Venloer Straße", arrived.notification)
        assertEquals("Ziel", arrived.chip)
        // At the destination the note about notifications no longer matters.
        assertFalse(arrived.notificationsOff)
    }

    @Test fun `warnings name the replanning, the position and a missing voice unless muted`() {
        val replanning =
            Navigation(
                route,
                "Venloer Straße",
                step(400.0, 1_200.0),
                notice = "Standort ungenau",
                speechProblem = "Keine Sprachausgabe",
                routeNotice = "Neue Route wird berechnet …"
            )
        val loud = view(replanning, at(12, 0), notificationsOff = true)
        assertEquals(listOf("Neue Route wird berechnet …", "Standort ungenau", "Keine Sprachausgabe"), loud.warnings)
        assertTrue(loud.notificationsOff)
        assertEquals("Neue Route wird berechnet …" to "Ziel: Venloer Straße", loud.notification)
        assertNull(loud.chip)
        assertEquals(listOf("Neue Route wird berechnet …", "Standort ungenau"), view(replanning, at(12, 0), muted = true).warnings)
    }

    @Test fun `waiting for a tram the head, the notification and the chip count the same minutes from the stage's own time`() {
        val waiting = view(transit(TransitStage.Wait(1, tram12, at(17, 3)), now = at(16, 59)), at(16, 0))
        val head = waiting.head as GuidanceTop.Stage
        assertEquals("in${NBSP}4${NBSP}Min.", head.large)
        assertEquals(tram12, head.ride)
        assertNull(head.symbol)
        assertEquals("Stadtbahn 12 um 17:03 · Gleis 1 · in 4 Min." to "Ankunft ca. 17:49 · Slabystr.", waiting.notification)
        // The chip has a few characters: without "in".
        assertEquals("4 Min.", waiting.chip)
        assertEquals("17:49", waiting.foot.arrivalText)
        assertEquals("noch 50 Min.", waiting.foot.remaining)
        assertTrue(waiting.foot.timeline)
        assertTrue(waiting.foot.replan)
        assertTrue(waiting.foot.replanEnabled)
    }

    @Test fun `a ride gone for sure leaves the arrival open and offers a new search`() {
        val gone = view(
            transit(
                TransitStage.Wait(1, tram12, at(17, 3)),
                now = at(16, 59),
                problem = TransitProblem("Tram 12 fällt aus", certain = true, leg = 1)
            ),
            at(16, 59)
        )
        assertNull(gone.foot.arrival)
        assertEquals("Ankunft offen", gone.foot.arrivalSpoken)
        assertNull(gone.foot.remaining)
        val message = gone.message as GuidanceMessage.Replan
        assertEquals("Tram 12 fällt aus", message.headline)
        assertTrue(message.certain)
        assertTrue(message.alarm)
        assertTrue(message.offerReplan)
        assertNull(gone.chip)
        assertEquals("Tram 12 fällt aus" to "Ankunft ca. 17:49 · Slabystr.", gone.notification)

        // Only foreseen: the arrival stays, the message is a step lighter.
        val tight = view(
            transit(
                TransitStage.Ride(1, tram12, 3, at(17, 22)),
                now = at(17, 10),
                problem = TransitProblem("Anschluss knapp", certain = false, leg = 3)
            ),
            at(17, 10)
        )
        assertEquals("17:49", tight.foot.arrivalText)
        assertFalse((tight.message as GuidanceMessage.Replan).certain)
    }

    @Test fun `the new search says what it does, what it found compared with the connection followed, and how to close it`() {
        val ride = transit(TransitStage.Ride(1, tram12, 3, at(17, 22)), now = at(17, 10))
        val searching = view(
            ride.copy(
                replan = TransitReplan(
                    searching = true,
                    manual = true,
                    from = ReplanStart(b, stopB, at(17, 22), ride = 1)
                )
            ),
            at(17, 10)
        )
        val shown = searching.message as GuidanceMessage.Replan
        assertEquals("Neue Verbindungen ab Ebertplatz", shown.headline)
        assertTrue(shown.searching)
        assertFalse(shown.alarm)
        assertFalse(shown.offerReplan)
        assertNull(shown.dismiss)
        assertFalse(searching.foot.replanEnabled)

        val later = TransitConnection(at(17, 30), at(17, 55), listOf(tram18.copy(departure = at(17, 30), arrival = at(17, 55))))
        val found = view(
            ride.copy(replan = TransitReplan(manual = true, options = listOf(later))),
            at(17, 10)
        ).message as GuidanceMessage.Replan
        assertEquals(listOf("an 17:55 (+6 Min.)"), found.options.map { it.detail })
        assertEquals("Übernehmen: ${found.options.single().ride}, Ankunft 17:55", found.options.single().spoken)
        assertEquals("Schließen", found.dismiss)
        assertFalse(found.othersLabel)

        val kept = view(
            ride.copy(replan = TransitReplan(reason = "Anschluss nicht erreichbar.", options = listOf(later))),
            at(17, 10)
        ).message as GuidanceMessage.Replan
        assertEquals("Anschluss nicht erreichbar.", kept.headline)
        assertEquals("Alte behalten", kept.dismiss)

        val switched = view(
            ride.copy(replan = TransitReplan(reason = "Tram 18 fällt aus.", switched = true, options = listOf(later))),
            at(17, 10)
        )
            .message as GuidanceMessage.Replan
        assertEquals("Tram 18 fällt aus. Neue Verbindung, an 17:49.", switched.headline)
        assertTrue(switched.othersLabel)

        val failed = view(
            ride.copy(replan = TransitReplan(failure = "Keine Verbindung gefunden.")),
            at(17, 10)
        ).message as GuidanceMessage.Replan
        assertTrue(failed.closable)
        assertNull(failed.dismiss)
        assertEquals("Keine Verbindung gefunden.", failed.failure)
    }

    @Test fun `a delay at the destination is its own message from three minutes on, and none after arrival`() {
        val times = connection.legs.map { LegTimes(it.departure, null, it.arrival, null) }.toMutableList()
        times[3] = times[3].copy(arrivalDelay = 240)
        val late = view(transit(TransitStage.Ride(1, tram12, 3, at(17, 22)), now = at(17, 10), times = times), at(17, 10))
        assertEquals(GuidanceMessage.Delay(240), late.message)
        times[3] = times[3].copy(arrivalDelay = 120)
        assertNull(view(transit(TransitStage.Ride(1, tram12, 3, at(17, 22)), now = at(17, 10), times = times), at(17, 10)).message)

        val arrived =
            view(
                transit(TransitStage.Arrived, now = at(17, 50), problem = TransitProblem("Tram 18 fällt aus", certain = true, leg = 3)),
                at(17, 50)
            )
        assertNull(arrived.message)
        assertEquals("angekommen", arrived.foot.remaining)
        assertEquals("Fertig", arrived.foot.finish)
        assertFalse(arrived.foot.replan)
        assertEquals(StageSymbol.ARRIVE, (arrived.head as GuidanceTop.Stage).symbol)
    }
}
