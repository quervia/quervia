package de.quervia.app.planner

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import de.quervia.app.data.MapPoint
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.TransitLeg
import de.quervia.app.transit.TransitStop
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

internal class TripInsetTest {
    private val t = Instant.parse("2026-12-08T09:00:00Z")

    private fun stop(name: String?) = name?.let { TransitStop(it, null) }

    private fun leg(mode: String, from: String?, to: String?, vararg points: MapPoint) =
        TransitLeg(mode, null, null, null, null, stop(from), stop(to), t, t, 0.0, points.toList())

    private val home = MapPoint(50.9330, 6.9450)
    private val neumarkt = MapPoint(50.9330, 6.9470)
    private val barbarossa = MapPoint(50.9300, 6.9420)
    private val sued = MapPoint(50.9280, 6.9380)
    private val bonn = MapPoint(50.7320, 7.0970)

    /** Walk, tram and walk within Köln, then 25 km of rail to Bonn. */
    private val outOfKoeln = TransitConnection(
        t,
        t,
        listOf(
            leg("WALK", null, "Köln Neumarkt", home, neumarkt),
            leg("TRAM", "Köln Neumarkt", "Köln Barbarossaplatz", neumarkt, barbarossa),
            leg("WALK", "Köln Barbarossaplatz", "Köln Süd Bf", barbarossa, sued),
            leg("RAIL", "Köln Süd Bf", "Bonn Hbf", sued, bonn)
        )
    )

    @Test fun `the short legs before a long ride get the inset, named by their town`() {
        val inset = outOfKoeln.inset()!!
        assertEquals("In Köln", inset.label)
        assertEquals(listOf(home, neumarkt, neumarkt, barbarossa, barbarossa, sued), inset.points)
    }

    @Test fun `a short last part gets it when the start has none, and without a common town it is named by its end`() {
        val reversed = TransitConnection(
            t,
            t,
            listOf(
                leg("RAIL", "Bonn Hbf", "Köln Süd Bf", bonn, sued),
                leg("WALK", null, null, sued, MapPoint(50.9285, 6.9390))
            )
        )
        assertEquals("Am Ziel", reversed.inset()!!.label)
    }

    @Test fun `legs of similar length get no inset`() {
        val even = TransitConnection(
            t,
            t,
            listOf(
                leg("WALK", null, "Köln Neumarkt", MapPoint(50.90, 6.90), MapPoint(50.95, 6.95)),
                leg("RAIL", "Köln Neumarkt", "Köln Hbf", MapPoint(50.95, 6.95), MapPoint(51.00, 7.00))
            )
        )
        assertNull(even.inset())
        val noLongRide = TransitConnection(t, t, listOf(leg("WALK", null, null, home, bonn)))
        assertNull(noLongRide.inset())
    }

    @Test fun `on a long thin trip the scale comes from its length, so the short walk at the start still gets the inset`() {
        val east = MapPoint(50.9330, 7.3700)
        val thin = TransitConnection(
            t,
            t,
            listOf(
                leg("WALK", null, "Köln Neumarkt", MapPoint(50.9375, 6.9450), neumarkt),
                leg("RAIL", "Köln Neumarkt", "Overath", neumarkt, east)
            )
        )
        assertEquals(listOf(MapPoint(50.9375, 6.9450), neumarkt), thin.inset()!!.points)
    }

    @Test fun `only a common first word that is a town names the inset`() {
        fun named(vararg names: String) = TransitConnection(
            t,
            t,
            listOf(
                leg("WALK", null, names[0], home, neumarkt),
                leg("BUS", names[0], names[1], neumarkt, barbarossa),
                leg("RAIL", names[1], "Bonn Hbf", barbarossa, bonn)
            )
        ).inset()!!.label
        assertEquals("In Köln", named("Köln Neumarkt", "Köln Barbarossaplatz"))
        assertEquals("Am Start", named("Am Hof", "Am Markt"))
        assertEquals("Am Start", named("Neumarkt", "Barbarossaplatz"))
        assertEquals("Am Start", named("Köln Neumarkt", "Bonn Hbf"))
    }

    private val spot = InsetSpot(Size(240f, 186f), 12f, 24f)
    private val free = Rect(0f, 100f, 1080f, 1500f)

    @Test fun `the card takes the first corner clear of the destination, the pills and the frame`() {
        assertEquals(Offset(12f, 112f), insetCorner(free, spot, emptyList(), emptyList()))
        // The destination in the top left corner: the card moves to the top right.
        assertEquals(Offset(828f, 112f), insetCorner(free, spot, listOf(Offset(100f, 200f)), emptyList()))
        // The frame there too: the bottom left.
        assertEquals(
            Offset(12f, 1302f),
            insetCorner(free, spot, listOf(Offset(100f, 200f)), listOf(Offset(900f, 200f), Offset(950f, 200f)))
        )
        // Marks in every corner: no card.
        val everywhere = listOf(Offset(100f, 200f), Offset(900f, 200f), Offset(100f, 1400f), Offset(900f, 1400f))
        assertNull(insetCorner(free, spot, everywhere, emptyList()))
        // A map too small for the card: none.
        assertNull(insetCorner(Rect(0f, 0f, 200f, 200f), spot, emptyList(), emptyList()))
    }
}
