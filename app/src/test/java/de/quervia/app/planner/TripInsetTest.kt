package de.quervia.app.planner

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import de.quervia.app.data.MapPoint
import de.quervia.app.map.FixedView
import de.quervia.app.map.MapCover
import de.quervia.app.map.POSITION_HALO_DP
import de.quervia.app.map.PlacedName
import de.quervia.app.map.Segment
import de.quervia.app.map.distanceTo
import de.quervia.app.map.metersBetween
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.TransitLeg
import de.quervia.app.transit.TransitStop
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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

    @Test fun `on the side the inset takes, the card stands in the corner farthest from the route`() {
        // The route runs along the bottom of the map: of the two corners on the left, the top one.
        val route = Rect(400f, 1200f, 1000f, 1450f)
        assertEquals(Offset(12f, 112f), insetCorner(free, spot, emptyList(), emptyList(), InsetBeside(InsetSide.LEFT, route)))
        // Along the top: the bottom left.
        assertEquals(
            Offset(12f, 1302f),
            insetCorner(free, spot, emptyList(), emptyList(), InsetBeside(InsetSide.LEFT, Rect(400f, 150f, 1000f, 300f)))
        )
        // On the top, the route on the left: the top right, never a corner at the bottom.
        assertEquals(
            Offset(828f, 112f),
            insetCorner(free, spot, emptyList(), emptyList(), InsetBeside(InsetSide.TOP, Rect(50f, 400f, 300f, 1450f)))
        )
    }

    @Test fun `the card leaves each end name a side of its own, clear of the card and its line`() {
        val route = Rect(400f, 1200f, 1000f, 1450f)
        // The start's ring under the top left corner, where every side of its name lies under the card: the bottom left.
        val start = PlacedName(Offset(130f, 200f), Size(200f, 40f), 10f)
        assertEquals(
            Offset(12f, 1302f),
            insetCorner(free, spot, emptyList(), emptyList(), InsetBeside(InsetSide.LEFT, route, listOf(start)))
        )
        // A name beside the card keeps the corner, as long as the line to the frame does not cross its last free side.
        val beside = PlacedName(Offset(400f, 200f), Size(200f, 40f), 10f)
        assertEquals(
            Offset(12f, 112f),
            insetCorner(free, spot, emptyList(), emptyList(), InsetBeside(InsetSide.LEFT, route, listOf(beside)))
        )
        // With the frame to the right the card's line passes above the name: the corner stays.
        val frame = listOf(Offset(700f, 150f), Offset(800f, 150f), Offset(800f, 250f), Offset(700f, 250f))
        assertEquals(
            Offset(12f, 112f),
            insetCorner(free, spot, emptyList(), frame, InsetBeside(InsetSide.LEFT, route, listOf(beside)))
        )
    }

    @Test fun `the overview is framed beside the inset, on the side that leaves the route the larger scale`() {
        val map = Size(1080f, 1500f)
        val wide = InsetSpot(spot.card, spot.margin, spot.room, gap = 16f, beside = 96f)
        val cover = MapCover(top = 100f, bottom = 50f)
        // A route running north to south: beside the card, whose width and margin and 16 dp more are kept free on the left.
        val upright = insetPlace(map, cover, Size(10_000f, 25_000f), wide)!!
        assertEquals(InsetSide.LEFT, upright.side)
        assertEquals(cover.copy(left = 12f + 240f + 16f), upright.cover)
        // A route running east to west: below the card, kept whole however far down the card reaches.
        val across = insetPlace(map, cover, Size(25_000f, 3_000f), wide)!!
        assertEquals(InsetSide.TOP, across.side)
        assertEquals(100f + 12f + 186f + 16f, across.cover.top)
        assertEquals(across.cover.top, across.cover.held)
        // Too little room either way: no inset.
        assertNull(insetPlace(Size(300f, 300f), cover, Size(1f, 1f), wide))
    }

    @Test fun `the route's end names keep their room beside the card, the card shrinks before they lose it`() {
        // A phone upright at 1 px per dp, a route running north to south.
        val map = Size(411f, 700f)
        val cover = MapCover(top = 0f, bottom = 0f)
        val spans = Size(10_000f, 25_000f)
        val density = androidx.compose.ui.unit.Density(1f)
        val route = listOf(de.quervia.app.data.MapPoint(50.94, 6.94), de.quervia.app.data.MapPoint(50.73, 6.96))
        // Narrow names: the card stands beside the route, upright at 40 % of the width.
        val scale = .4f * 411f / 240f
        assertEquals(
            InsetPlace(InsetSide.LEFT, cover.copy(left = 12f + 240f * scale + 16f), scale),
            with(density) { routeInsetPlace(map, cover, route, upright = true) }
        )
        // Names 160 wide do not fit the 143 beside the card: the card goes on the top, where the whole width is free.
        val wideNames = Size(160f, 60f)
        val beside = InsetSpot(Size(240f, 186f), 12f, 24f, gap = 16f, beside = 96f)
        assertEquals(InsetSide.TOP, insetPlace(map, cover, spans, beside, wideNames)!!.side)
        // With no room on the top either, a smaller card leaves them their room beside it.
        val low = Size(411f, 260f)
        assertNull(insetPlace(low, cover, spans, beside, wideNames))
        val shrunk = with(density) { routeInsetPlace(low, cover, route, wideNames, upright = true) }!!
        assertTrue(shrunk.scale < 1f)
        assertTrue(low.width - shrunk.cover.left >= wideNames.width)
    }

    @Test fun `upright the card takes at most 40 % of the width and leaves the route at least half of it`() {
        val density = androidx.compose.ui.unit.Density(2.625f)
        // 1080 x 1900 px upright, a route running north to south, names as wide as at font 2.0.
        val map = Size(1080f, 1900f)
        val cover = MapCover(top = 0f, bottom = 0f)
        val route = listOf(de.quervia.app.data.MapPoint(50.94, 6.94), de.quervia.app.data.MapPoint(50.73, 6.96))
        val place = with(density) { routeInsetPlace(map, cover, route, Size(300f, 150f), upright = true) }!!
        assertEquals(InsetSide.LEFT, place.side)
        assertTrue(240f * 2.625f * place.scale <= .4f * 1080f + .5f)
        assertTrue(map.width - place.cover.left >= map.width / 2)
        // Upright the map above the trip's sheet is a strip wider than high: the card keeps to 40 % all the same.
        val strip = with(density) { routeInsetPlace(Size(1080f, 800f), cover, route, Size(300f, 150f), upright = true) }!!
        assertTrue(240f * 2.625f * strip.scale <= .4f * 1080f + .5f)
        val across = with(density) { routeInsetPlace(Size(1080f, 800f), cover, route, Size(300f, 150f)) }
        assertTrue(across == null || across.scale > strip.scale)
    }

    @Test fun `a card that left out where its first ride is boarded takes the next larger size, and none past the largest`() {
        val density = androidx.compose.ui.unit.Density(2.625f)
        val map = Size(1080f, 1900f)
        val cover = MapCover(top = 0f, bottom = 0f)
        val route = listOf(MapPoint(50.94, 6.94), MapPoint(50.73, 6.96))
        val growth = InsetGrowth(upright = true)
        val sizes = generateSequence { growth.place(density, map, cover, route, Size.Zero)?.also(growth::unnamed)?.scale }.take(6).toList()
        // Upright the card starts at the share it keeps, then takes the sizes above it one by one; past the largest there is none.
        assertTrue(sizes.first() < .7f)
        assertEquals(listOf(.7f, .85f, 1f), sizes.drop(1))
        assertTrue(growth.ended)
    }

    @Test fun `the first walk is at least 28 dp long in the card, its stop clear of the position's halo`() {
        val inset = outOfKoeln.inset()!!
        assertEquals(listOf(home, neumarkt), inset.walk)
        // A card of 160 x 120 dp with a tall title: fitted to all its points the walk of 140 m would be about 14 dp.
        val view = Size(160f, 120f)
        val fixed = readable(FixedView(inset.points, top = 40f, bottom = 30f), view, inset.walk)!!
        val perDp = (fixed.points.maxOf { it.latitude } - fixed.points.minOf { it.latitude }) / (view.height - 40f - 30f)
        val walkDp = metersBetween(home, neumarkt) / 111_320.0 / perDp
        assertEquals(28.0, walkDp, .5)
        // The walk lies whole in the area.
        listOf(home, neumarkt).forEach { at ->
            assertTrue(at.latitude in fixed.points.minOf { it.latitude }..fixed.points.maxOf { it.latitude })
            assertTrue(at.longitude in fixed.points.minOf { it.longitude }..fixed.points.maxOf { it.longitude })
        }
    }

    @Test fun `a walk that turns back near its start is closed in on as a whole, its ends and its turn in the area`() {
        val inset = outOfKoeln.inset()!!
        val turn = MapPoint(home.latitude + .0012, home.longitude + .0004)
        val back = listOf(home, turn, MapPoint(home.latitude + .0001, home.longitude + .0001))
        val fixed = readable(FixedView(inset.points, top = 40f, bottom = 30f), Size(160f, 120f), back)!!
        back.forEach { at ->
            assertTrue(at.latitude in fixed.points.minOf { it.latitude }..fixed.points.maxOf { it.latitude })
            assertTrue(at.longitude in fixed.points.minOf { it.longitude }..fixed.points.maxOf { it.longitude })
        }
    }

    @Test fun `the area keeps room beside the boarding stop for its name, which reaches into the card's padding`() {
        val inset = outOfKoeln.inset()!!
        val view = Size(160f, 120f)
        val fixed = readable(FixedView(inset.points, top = 40f, bottom = 30f), view, inset.walk, BoardingName(neumarkt, 70f))!!
        val south = fixed.points.minOf { it.latitude }
        val north = fixed.points.maxOf { it.latitude }
        val perDp = (north - south) / (view.height - 40f - 30f)
        val across = kotlin.math.cos(Math.toRadians((south + north) / 2))
        // 70 dp each side, 24 of them in the padding: 46 dp of the area on either side of the stop.
        val reach = 46 * perDp / across
        assertTrue(neumarkt.longitude - fixed.points.minOf { it.longitude } >= reach * .99)
        assertTrue(fixed.points.maxOf { it.longitude } - neumarkt.longitude >= reach * .99)
        listOf(home, neumarkt).forEach { at ->
            assertTrue(
                at.longitude in fixed.points.minOf {
                    it.longitude
                }..fixed.points.maxOf { it.longitude }
            )
        }
    }

    @Test fun `a card whose map has no room between title and bottom is not drawn, one with a readable walk keeps its area`() {
        val inset = outOfKoeln.inset()!!
        assertNull(readable(FixedView(inset.points, top = 80f, bottom = 60f), Size(160f, 120f), inset.walk))
        val wide = FixedView(listOf(home, neumarkt), top = 30f, bottom = 24f)
        assertEquals(wide, readable(wide, Size(240f, 186f), inset.walk))
    }

    @Test fun `a frame not wholly on the map is not drawn, and the hairline then ends at the halo`() {
        val card = Rect(20f, 800f, 420f, 1100f)
        val map = Rect(0f, 300f, 1080f, 1600f)
        val halo = Offset(300f, 900f)
        val inside = listOf(Offset(250f, 850f), Offset(350f, 850f), Offset(350f, 950f), Offset(250f, 950f))
        assertTrue(insetMarks(card, inside, 2.625f, map, PointerAround(halo)).outlined)
        // At twice the font size the area reached up over the bar above the map.
        val beyond = listOf(Offset(60f, -400f), Offset(1500f, -400f), Offset(1500f, 1170f), Offset(60f, 1170f))
        val marks = insetMarks(card, beyond, 2.625f, map, PointerAround(halo))
        assertTrue(!marks.outlined)
        assertTrue(map.contains(marks.pointer.from) && map.contains(marks.pointer.to))
    }

    @Test fun `where the first ride is boarded at the inset's southern edge, its map keeps room below for the stop's name`() {
        val route = outOfKoeln.mapRoute(null, null)
        val name = Size(90f, 35f)
        val atSouth = TripInset("In Köln", listOf(neumarkt, MapPoint(50.9400, 6.9470)))
        assertEquals(10f + 35f + 4f, insetBottom(route, atSouth, 10f) { name })
        val atNorth = TripInset("In Köln", listOf(MapPoint(50.9200, 6.9470), neumarkt))
        assertEquals(de.quervia.app.map.FIXED_VIEW_PADDING_DP, insetBottom(route, atNorth, 10f) { name })
    }

    @Test fun `the first boarding the inset shows is where its first ride starts`() {
        val inset = outOfKoeln.inset()!!
        assertEquals(neumarkt, firstBoarding(outOfKoeln.mapRoute(null, null), inset))
    }

    @Test fun `without the frame the hairline ends at the edge of the position's halo`() {
        val frame = listOf(Offset(500f, 100f), Offset(510f, 100f), Offset(510f, 110f), Offset(500f, 110f))
        val card = Rect(0f, 400f, 300f, 600f)
        val halo = Offset(505f, 105f)
        val pointer = pointerTo(Offset(505f, 105f), 52f, card, PointerAround(halo))
        assertEquals(card.topRight, pointer.from)
        assertEquals(52f, (pointer.to - halo).getDistance(), .01f)
        // Without a position it runs to the area's middle.
        assertEquals(Offset(505f, 105f), pointerTo(Offset(505f, 105f), 52f, card, PointerAround()).to)
    }

    @Test fun `the hairline leaves from another corner of the card where the nearest would run along the route`() {
        // The card stands top right, the start below its left edge; the ride runs up from the start beside the way straight down.
        val map = Rect(0f, 0f, 1080f, 1900f)
        val card = Rect(513f, 270f, 1045f, 680f)
        val halo = Offset(477f, 1033f)
        val area = listOf(Offset(470f, 1026f), Offset(484f, 1026f), Offset(484f, 1040f), Offset(470f, 1040f))
        val ride = listOf(Segment(Offset(480f, 1000f), Offset(528f, 795f)), Segment(Offset(528f, 795f), Offset(560f, 500f)))
        val room = 24 * 2.625f
        val nearest = insetMarks(card, area, 2.625f, map, PointerAround(halo)).pointer
        assertFalse(PointerAround(halo, ride, room).clear(nearest))
        val pointer = insetMarks(card, area, 2.625f, map, PointerAround(halo, ride, room)).pointer
        assertTrue(PointerAround(halo, ride, room).clear(pointer))
        // A pill on the ride's middle stays clear of it.
        assertTrue("${pointer.distanceTo(Offset(505f, 908f))} px from the pill", pointer.distanceTo(Offset(505f, 908f)) >= room)
        assertFalse(pointer.crosses(card.deflate(1f)))
        assertEquals(POSITION_HALO_DP * 2.625f, (pointer.to - halo).getDistance(), .01f)
    }

    @Test fun `a hairline that cannot keep clear of the route leaves from the nearest corner`() {
        val card = Rect(0f, 400f, 300f, 600f)
        val halo = Offset(505f, 105f)
        // The route rings the card.
        val ring = listOf(Offset(-50f, 350f), Offset(350f, 350f), Offset(350f, 650f), Offset(-50f, 650f), Offset(-50f, 350f))
        assertEquals(card.topRight, pointerTo(halo, 52f, card, PointerAround(halo, ring.zipWithNext(::Segment), 20f)).from)
    }

    @Test fun `a hairline to an area off the map without the position in it ends on the area's part on the map`() {
        val map = Rect(0f, 0f, 1080f, 2000f)
        val card = Rect(0f, 1400f, 400f, 1800f)
        // The area reaches past the map's right edge, so its frame is not drawn; the position lies far from it.
        val frame = listOf(Offset(900f, 200f), Offset(1300f, 200f), Offset(1300f, 600f), Offset(900f, 600f))
        val marks = insetMarks(card, frame, 2.625f, map, PointerAround(Offset(200f, 1000f)))
        assertFalse(marks.outlined)
        assertEquals(Offset(990f, 400f), marks.pointer.to)
    }
}
