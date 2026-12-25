package de.quervia.app.guidance

import de.quervia.app.data.BicycleRoute
import de.quervia.app.guidance.EbertplatzTransfer.a
import de.quervia.app.guidance.EbertplatzTransfer.at
import de.quervia.app.guidance.EbertplatzTransfer.b
import de.quervia.app.guidance.EbertplatzTransfer.connection
import de.quervia.app.guidance.EbertplatzTransfer.stopB
import de.quervia.app.guidance.EbertplatzTransfer.tram12
import de.quervia.app.guidance.EbertplatzTransfer.tram18
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.TransitStop
import de.quervia.app.ui.SEP
import java.time.Instant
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
        metersToNext, then, thenAfter, remaining, remaining / 4, arrived,
        upcoming = listOfNotNull(then?.let { it to thenAfter!! })
    )

    private fun view(navigation: Navigation, now: Instant, muted: Boolean = false, notificationsOff: Boolean = false) =
        guidanceView(navigation, muted, notificationsOff, now)

    @Test fun `a long bicycle ride says how long and how far it still is`() {
        val long = BicycleRoute(listOf(a, b), 29_200.0, 6_120.0)
        val left = NavigationProgress(
            a, 0.0, 0.0, RouteStep(Turn.RIGHT, "Venloer Straße", b, 0.0), 400.0, null, null,
            remainingMeters = 29_200.0, remainingSeconds = 6_120.0, arrived = false
        )
        val riding = view(Navigation(long, "Bonn", left), at(10, 8))
        assertEquals("noch 1 Stunde 42 Minuten${SEP}29,2 km", riding.foot.remainingSpoken)
        assertEquals("noch 1\u00A0Std. 42\u00A0Min.${SEP}29,2 km", riding.foot.remaining)
        assertEquals("11:50", riding.foot.arrivalText)
    }

    @Test fun `a bicycle route says the next turn, what follows and when it arrives by the guidance's clock`() {
        val waiting = view(Navigation(route, "Venloer Straße"), at(12, 0))
        assertEquals(GuidanceTop.Waiting, waiting.head)
        // Before the first position the planned route's time counts.
        assertEquals("12:10", waiting.foot.arrivalText)
        assertEquals("noch 10${NBSP}Min.${SEP}2,0 km", waiting.foot.remaining)

        val riding =
            view(
                Navigation(route, "Venloer Straße", step(400.0, 1_200.0, then = RouteStep(Turn.LEFT, "Gürtel", b, 0.0), thenAfter = 80.0)),
                at(12, 0)
            )
        assertEquals(GuidanceTop.Step("400 m", Turn.RIGHT, "Rechts abbiegen auf Venloer Straße"), riding.head)
        assertEquals("in 80 m", riding.then.single().after)
        assertEquals("links abbiegen auf Gürtel", riding.then.single().text)
        // 1.2 km at 4 m/s: five minutes from the guidance's clock, not from the device's.
        assertEquals("12:05", riding.foot.arrivalText)
        assertEquals("Ankunft ca. 12:05", riding.foot.arrivalSpoken)
        assertEquals("400 m · Rechts abbiegen auf Venloer Straße" to "Ankunft ca. 12:05 · 1,2 km bis Venloer Straße", riding.notification)
        assertEquals("400 m", riding.chip)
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
        assertTrue(arrived.then.isEmpty())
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

    @Test fun `the short chip switches to the departure clock at an hour`() {
        val stage = TransitStage.Wait(1, tram12, at(17, 3))
        fun chip(hour: Int, minute: Int) = statusChip(transit(stage, now = at(hour, minute)), at(16, 0))
        assertEquals("59 Min.", chip(16, 4))
        assertEquals("17:03", chip(16, 3))
        assertEquals("17:03", chip(15, 58))
    }

    @Test fun `waiting for a tram the head, the notification and the chip count the same minutes from the stage's own time`() {
        val waiting = view(transit(TransitStage.Wait(1, tram12, at(17, 3)), now = at(16, 59)), at(16, 0))
        val head = waiting.head as GuidanceTop.Stage
        assertEquals("in${NBSP}4${NBSP}Min.", head.large)
        assertEquals(tram12, head.ride)
        assertNull(head.symbol)
        assertEquals(
            "Stadtbahn 12 um 17:03 · Gleis 1 · in 4 Min." to "12: ohne Live-Daten · Ankunft ca. 17:49 · Slabystr.",
            waiting.notification
        )
        // The chip has a few characters: without "in".
        assertEquals("4 Min.", waiting.chip)
        assertEquals("17:49", waiting.foot.arrivalText)
        assertEquals("noch 50\u00A0Min.", waiting.foot.remaining)
        assertTrue(waiting.foot.replan)
        assertTrue(waiting.foot.replanEnabled)
    }

    /** The notification and the strip say of the ride ahead what is known of it, and nothing known is never "pünktlich". */
    @Test fun `the four states of a ride read apart in the notification and the strip`() {
        fun times(delay: Long?, lastKnown: Instant? = null) = connection.legs.map { leg ->
            val seconds = delay.takeIf { !leg.onStreet }
            LegTimes(leg.departure.plusSeconds(seconds ?: 0), seconds, leg.arrival, seconds, lastKnown = lastKnown)
        }
        fun waiting(delay: Long?): Navigation {
            val known = times(delay)
            val shown = transit(TransitStage.Wait(1, tram12, known[1].departure), now = at(16, 59), times = known)
            return shown.copy(transit = shown.transit!!.copy(boarding = known[1]))
        }
        fun second(delay: Long?) = view(waiting(delay), at(16, 59)).notification.second.substringBefore(" · Ankunft")
        assertEquals("12: 5 Min. später", second(300))
        assertEquals("12: 2 Min. früher", second(-120))
        assertEquals("12: pünktlich", second(0))
        assertEquals("12: ohne Live-Daten", second(null))
        fun strip(delay: Long?) = departureStrip(tram12, times(delay)[1], at(16, 59), at(16, 59), 60).detail
        assertTrue(strip(300), "17:08 statt 17:03" in strip(300))
        assertFalse(strip(0), "ohne Live-Daten" in strip(0))
        assertTrue(strip(null), "ohne Live-Daten" in strip(null))

        val gone = TransitProblem("Stadtbahn 12 fällt aus.", certain = true, leg = 1, cancelled = true, lastKnown = at(16, 50))
        val cancelled = view(waiting(null).let { it.copy(transit = it.transit!!.copy(problem = gone)) }, at(16, 59))
        assertEquals("Stadtbahn 12 fällt aus (Stand${NBSP}16:50)." to "Ankunft ca. 17:49 · Slabystr.", cancelled.notification)
        assertTrue((cancelled.head as GuidanceTop.Break).line.endsWith("(Stand${NBSP}16:50)"))
    }

    @Test fun `off the planned way the head, the notification and the chip lead straight to the stop, not by a stale turn`() {
        val stale = step(metersToNext = 750.0, remaining = 1_680.0)
        val away = view(transit(TransitStage.Walk(0, stale, tram12, at(17, 3), away = 420.0), now = at(16, 59)), at(16, 59))
        val head = away.head as GuidanceTop.Stage
        assertEquals("400 m", head.large)
        assertEquals("Zur Haltestelle Zollstockgürtel", head.line)
        assertEquals(StageSymbol.WALK, head.symbol)
        assertEquals("400 m · Zur Haltestelle Zollstockgürtel" to "12: ohne Live-Daten · Ankunft ca. 17:49 · Slabystr.", away.notification)
        assertEquals("400 m", away.chip)
    }

    @Test fun `a ride gone for sure leaves the arrival open and offers a new search`() {
        val gone = view(
            transit(
                TransitStage.Wait(1, tram12, at(17, 3)),
                now = at(16, 59),
                problem = TransitProblem("Tram 12 fällt aus", certain = true, leg = 1, cancelled = true)
            ),
            at(16, 59)
        )
        assertNull(gone.foot.arrival)
        assertEquals("Ankunft offen", gone.foot.arrivalSpoken)
        assertNull(gone.foot.remaining)
        // The break stands in the head, on the banner with the warning sign; the message below it only searches.
        val head = gone.head as GuidanceTop.Break
        assertEquals("fällt aus", head.words)
        assertEquals("Stadtbahn 12 ·\u00A017:03 ab Zollstockgürtel", head.line)
        val message = gone.message as GuidanceMessage.Replan
        assertNull(message.headline)
        assertTrue(message.certain)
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
        assertFalse(shown.offerReplan)
        assertFalse(searching.foot.replanEnabled)

        val later = TransitConnection(
            at(17, 30),
            at(17, 55),
            listOf(tram18.copy(departure = at(17, 30), arrival = at(17, 55), trip = "nv:t9"))
        )
        // Found by hand: an offer next to the trip that still runs, to take, or to put aside with "Alte behalten".
        val found = (
            view(
                ride.copy(replan = TransitReplan(manual = true, options = listOf(later))),
                at(17, 10)
            ).message as GuidanceMessage.Offer
            )
            .offer
        assertEquals("Stattdessen", found.label)
        assertEquals("in${NBSP}20${NBSP}Min.", found.countdown)
        assertEquals("an 17:55${SEP}6${NBSP}Min. später", found.cost)
        assertEquals("Linie 18 nehmen", found.take)
        assertTrue(found.keepOld)
        assertTrue(found.others.isEmpty())

        val failed = view(
            ride.copy(replan = TransitReplan(failure = "Keine Verbindung gefunden.")),
            at(17, 10)
        ).message as GuidanceMessage.Replan
        assertTrue(failed.closable)
        assertEquals("Keine Verbindung gefunden.", failed.failure)
    }

    @Test fun `walking to the stop the ride card and an offer from that stop count the same minutes on foot`() {
        // Seven minutes left on foot by the live walk, five by the timetable: both cards take the live walk.
        val walking = TransitStage.Walk(0, step(metersToNext = 100.0, remaining = 1_680.0), tram12, null)
        val earlier = TransitConnection(
            at(16, 59),
            at(17, 40),
            listOf(connection.legs[0], tram12.copy(departure = at(17, 9), arrival = at(17, 28), trip = "nv:t5"))
        )
        val navigation = transit(walking, now = at(16, 59)).copy(
            replan = TransitReplan(manual = true, options = listOf(earlier))
        )
        val walk = walking.walkSeconds(connection.legs, 1)
        val card = departureStrip(tram12, null, at(16, 59), at(16, 59), walk)
        val offer = (view(navigation, at(16, 59)).message as GuidanceMessage.Offer).offer
        assertEquals("17:03 ab Zollstockgürtel, Gleis${NBSP}1${SEP}ohne Live-Daten${SEP}noch 7${NBSP}Min. Fußweg", card.detail)
        assertEquals("17:09 ab Zollstockgürtel, Gleis${NBSP}1${SEP}ohne Live-Daten${SEP}7${NBSP}Min. Fußweg", offer.where)
    }

    @Test fun `an offer found by a search from here counts the same minutes on foot as the ride card`() {
        // The search from here starts with a walk of its own from the rider's position (two minutes by the planner's pace) and
        // names the stop with another feed's id; the stop is the same, so the offer keeps the ride card's live walk.
        val walking = TransitStage.Walk(0, step(metersToNext = 100.0, remaining = 1_680.0), tram12, null)
        val fromHere = connection.legs[0].copy(departure = at(16, 59), arrival = at(17, 1), points = listOf(a, a))
        val elsewhereNamed = TransitStop("Zollstockgürtel", "1", "de:05315:11201:1:1")
        val earlier = TransitConnection(
            at(16, 59),
            at(17, 40),
            listOf(fromHere, tram12.copy(from = elsewhereNamed, departure = at(17, 9), arrival = at(17, 28), trip = "nv:t5"))
        )
        val navigation = transit(walking, now = at(16, 59)).copy(
            replan = TransitReplan(manual = true, options = listOf(earlier))
        )
        val card = departureStrip(tram12, null, at(16, 59), at(16, 59), walking.walkSeconds(connection.legs, 1))
        val offer = (view(navigation, at(16, 59)).message as GuidanceMessage.Offer).offer
        assertEquals("17:03 ab Zollstockgürtel, Gleis${NBSP}1${SEP}ohne Live-Daten${SEP}noch 7${NBSP}Min. Fußweg", card.detail)
        assertEquals("17:09 ab Zollstockgürtel, Gleis${NBSP}1${SEP}ohne Live-Daten${SEP}7${NBSP}Min. Fußweg", offer.where)
    }

    @Test fun `walking to the stop of a replacement already led along the ride card and the offer count the same minutes`() {
        val instead = tram12.copy(departure = at(17, 9), arrival = at(17, 28), trip = "nv:t5")
        val later = TransitConnection(at(16, 59), at(17, 40), listOf(connection.legs[0], instead))
        val walking = TransitStage.Walk(0, step(metersToNext = 100.0, remaining = 1_680.0), instead, null)
        val replaced = Replaced(tram12, cancelled = true, why = null, arrival = at(17, 22), trips = setOf("nv:t1"))
        val navigation = transit(walking, now = at(16, 59)).copy(
            connection = later,
            replan = TransitReplan(reason = "Tram 12 fällt aus.", switched = true, options = listOf(later), replaced = replaced)
        )
        val card = departureStrip(instead, null, at(16, 59), at(16, 59), walking.walkSeconds(later.legs, 1))
        val offer = (view(navigation, at(16, 59)).message as GuidanceMessage.Offer).offer
        assertEquals("17:09 ab Zollstockgürtel, Gleis${NBSP}1${SEP}ohne Live-Daten${SEP}noch 7${NBSP}Min. Fußweg", card.detail)
        assertEquals("17:09 ab Zollstockgürtel, Gleis${NBSP}1${SEP}ohne Live-Daten${SEP}7${NBSP}Min. Fußweg", offer.where)
    }

    @Test fun `a break offers the replacement the guidance already leads along until it is taken`() {
        val later = TransitConnection(
            at(17, 30),
            at(17, 55),
            listOf(tram18.copy(departure = at(17, 30), arrival = at(17, 55), trip = "nv:t9"))
        )
        // The arrival is muted and the old one named until the replacement is taken.
        val replaced = Replaced(tram12, cancelled = true, why = null, arrival = at(17, 49), trips = setOf("nv:t1", "nv:t2"))
        val pending = view(
            transit(TransitStage.Walk(0, null, null, null), now = at(17, 10)).copy(
                connection = later,
                replan = TransitReplan(reason = "Tram 12 fällt aus.", switched = true, options = listOf(later), replaced = replaced)
            ),
            at(17, 10)
        )
        assertEquals(GuidanceTop.Break(tram12, cancelled = true, why = null), pending.head)
        val offer = (pending.message as GuidanceMessage.Offer).offer
        assertEquals("Stattdessen", offer.label)
        assertFalse(offer.keepOld)
        val other = offer.others.single()
        assertEquals("in${NBSP}20${NBSP}Min.", other.offer.countdown)
        assertEquals("17:30 ab Ebertplatz, Gleis${NBSP}2${SEP}ohne Live-Daten", other.offer.where)
        assertEquals("an 17:55${SEP}6${NBSP}Min. später", other.cost)
        assertEquals("Linie 18 nehmen", other.offer.take)
        assertEquals("Linie 18 nehmen, ab Ebertplatz 17:30, Ankunft 17:55", other.spoken)
        assertTrue(pending.foot.offered)
        assertEquals("mit Linie 18${SEP}statt 17:49", pending.foot.remaining)
        assertEquals("statt 17:49", pending.foot.remainingShort)
        assertEquals("17:55", pending.foot.arrivalText)
    }

    @Test fun `a replacement arriving at the planned minute says so instead of statt the same time`() {
        val same = TransitConnection(
            at(17, 30),
            at(17, 49, 20),
            listOf(tram18.copy(line = "9", departure = at(17, 30), arrival = at(17, 49, 20), trip = "nv:t9"))
        )
        val replaced = Replaced(tram12, cancelled = true, why = null, arrival = at(17, 49), trips = setOf("nv:t1", "nv:t2"))
        val pending = view(
            transit(TransitStage.Walk(0, null, null, null), now = at(17, 10)).copy(
                connection = same,
                replan = TransitReplan(reason = "Tram 12 fällt aus.", switched = true, options = listOf(same), replaced = replaced)
            ),
            at(17, 10)
        )
        assertEquals("mit Linie 9${SEP}gleiche Ankunft", pending.foot.remaining)
        assertEquals("gleiche Ankunft", pending.foot.remainingShort)
    }

    @Test fun `a further replacement with a transfer counts it in its cost and names an RE by its name`() {
        val re = tram18.copy(mode = "REGIONAL_RAIL", line = "RE5", departure = at(17, 30), arrival = at(17, 45), trip = "nv:t9")
        val bus = tram18.copy(mode = "BUS", line = "130", departure = at(17, 48), arrival = at(18, 0), trip = "nv:t11")
        val first = TransitConnection(at(17, 30), at(17, 55), listOf(tram18.copy(departure = at(17, 30), arrival = at(17, 55))))
        val further = TransitConnection(at(17, 30), at(18, 0), listOf(re, bus))
        val replaced = Replaced(tram12, cancelled = true, why = null, arrival = at(17, 49), trips = setOf("nv:t1", "nv:t2"))
        val pending = view(
            transit(TransitStage.Walk(0, null, null, null), now = at(17, 10)).copy(
                connection = first,
                replan = TransitReplan(
                    reason = "Tram 12 fällt aus.",
                    switched = true,
                    options = listOf(first, further),
                    replaced = replaced
                )
            ),
            at(17, 10)
        )
        val other = (pending.message as GuidanceMessage.Offer).offer.others.last()
        assertEquals("an 18:00${SEP}11${NBSP}Min. später${SEP}1× umsteigen", other.cost)
        assertEquals("RE5 nehmen", other.offer.take)
    }

    @Test fun `a delay at the destination is said in the footer from three minutes on, its own row from ten, and none after arrival`() {
        val times = connection.legs.map { LegTimes(it.departure, null, it.arrival, null) }.toMutableList()
        fun late(seconds: Long): GuidanceView {
            times[3] = times[3].copy(arrivalDelay = seconds)
            return view(transit(TransitStage.Ride(1, tram12, 3, at(17, 22)), now = at(17, 10), times = times), at(17, 10))
        }
        assertEquals(GuidanceMessage.Delay(720), late(720).message)
        assertEquals(GuidanceMessage.Delay(600), late(600).message)
        // Five minutes: the footer says it, "Andere Verbindungen" waits in "Schritte".
        val five = late(300)
        assertNull(five.message)
        assertEquals("5${NBSP}Min. später", five.foot.remainingShort)
        assertTrue(five.foot.replan)
        late(120).let {
            assertNull(it.message)
            assertFalse("2 min: ${it.foot.remaining}", it.foot.remaining.orEmpty().contains("später"))
        }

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

    @Test fun `where the whole phrase below the arrival does not fit its short form keeps what matters most`() {
        val late = GuidanceFoot(null, "5${NBSP}Min. später${SEP}noch 29${NBSP}Min.", "5${NBSP}Min. später", true, true, FINISH)
        assertEquals(listOf("5${NBSP}Min. später${SEP}noch 29${NBSP}Min.", "5${NBSP}Min. später"), late.remainingChoices(false))
        assertEquals(listOf("5${NBSP}Min. später"), late.remainingChoices(true))
        // An offer keeps what the change costs, not the line it names.
        val offer = late.copy(remaining = "mit Linie 16${SEP}statt 08:24", remainingShort = "statt 08:24")
        assertEquals("statt 08:24", offer.remainingChoices(false).last())
        val onTime = late.copy(remaining = "noch 29${NBSP}Min.", remainingShort = "noch 29${NBSP}Min.")
        assertEquals(listOf("noch 29${NBSP}Min."), onTime.remainingChoices(false))
        // By car the distance gives way first.
        val car = late.copy(remaining = "noch 23${NBSP}Min.${SEP}27,3${NBSP}km", remainingShort = "noch 23${NBSP}Min.${SEP}27,3${NBSP}km")
        assertEquals(listOf("noch 23${NBSP}Min.${SEP}27,3${NBSP}km", "noch 23${NBSP}Min."), car.remainingChoices(false))
    }
}
