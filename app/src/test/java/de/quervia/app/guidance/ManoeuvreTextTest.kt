package de.quervia.app.guidance

import de.quervia.app.data.MapPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The words of a manoeuvre by car and bicycle: short lines on the motorway, and no distance said twice in the rows. */
class ManoeuvreTextTest {
    private val at = MapPoint(50.94, 7.03)

    private val kreuz = RouteStep(
        Turn.KEEP_LEFT,
        null,
        at,
        3_000.0,
        towards = "Olpe, Gummersbach, Merheim",
        towardsRef = "A 4",
        junction = "Kreuz Köln-Ost"
    )
    private val ausfahrt = RouteStep(
        Turn.KEEP_RIGHT,
        null,
        at,
        1_000.0,
        towards = "Bergisch Gladbach - Refrath",
        towardsRef = "B 55",
        junction = "Bergisch Gladbach-Refrath"
    )

    @Test fun `a motorway step heads with the manoeuvre, its number and the first place, the junction whole below`() {
        assertEquals("Links halten auf die A 4 Richtung Olpe", kreuz.instruction())
        assertEquals("Kreuz Köln-Ost", kreuz.junctionLabel())
    }

    @Test fun `the row after it says the manoeuvre, the number and the first place, without the junction`() {
        val then = thenSteps(listOf(ausfahrt to 4_500.0), destination = null).single()
        assertEquals("rechts halten auf die B 55 Richtung Bergisch Gladbach", then.text)
        assertEquals("in 4,5 km", then.after)
    }

    @Test fun `no text ends inside a place name`() {
        val places = listOf("Olpe", "Gummersbach", "Merheim", "Bergisch Gladbach")
        listOf(kreuz, ausfahrt).forEach { step ->
            val text = step.instruction()
            val last = text.substringAfter("Richtung ")
            assertTrue("„$text“ endet nicht mit einem ganzen Ort", last in places)
        }
    }

    @Test fun `a step without signs reads as before`() {
        val plain = RouteStep(Turn.KEEP_RIGHT, null, at, 0.0, ref = "A 59")
        assertEquals("Rechts halten auf die A 59", plain.instruction())
        assertNull(plain.junctionLabel())
        assertEquals("Links abbiegen auf Oberländer Werft", RouteStep(Turn.LEFT, "Oberländer Werft", at, 0.0).instruction())
        // A junction on another turn is not shown, as the voice does not say it either.
        val past = RouteStep(Turn.CONTINUE, null, at, 0.0, ref = "A 3", junction = "Kreuz Köln-Ost")
        assertNull(past.shownJunction())
        assertEquals("Weiter auf die A 3", past.withJunction())
    }

    @Test fun `a manoeuvre within 100 m of the one above says direkt danach, farther apart its distance`() {
        val left = RouteStep(Turn.LEFT, "Oberländer Werft", at, 0.0)
        val right = RouteStep(Turn.SLIGHT_RIGHT, "Oberländer Werft", at, 0.0)
        val close = thenSteps(listOf(left to 1_300.0, right to 1_350.0), destination = null)
        assertEquals(listOf("in 1,3 km", "direkt danach"), close.map { it.after })
        val apart = thenSteps(listOf(left to 1_300.0, right to 1_450.0), destination = null)
        assertEquals(listOf("in 1,3 km", "in 1,5 km"), apart.map { it.after })
    }
}
