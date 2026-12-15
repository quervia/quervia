package de.quervia.app.map

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import de.quervia.app.data.MapPoint
import de.quervia.app.planner.MapRoute
import de.quervia.app.planner.StopLabel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StopNamesTest {
    private val map = Rect(0f, 0f, 1080f, 1600f)
    private val name = Size(300f, 80f)
    private val offset = 30f

    @Test fun theRoutesEndsTakeSidesApartWhereTheyWouldMeet() {
        // A trip whose start lies just below its last stop, as the trip view frames Bonn to Köln at font 1.3: west of their
        // rings the two names would touch, and MapLibre would drop the later one.
        val start = PlacedName(Offset(590f, 784f), Size(349f, 119f), 38f)
        val transfer = PlacedName(Offset(538f, 666f), Size(191f, 70f), 38f)
        val last = PlacedName(Offset(538f, 666f), Size(302f, 119f), 38f)
        val gap = 2 * LABEL_PADDING * 2.625f
        val sides = endsApart(
            listOf(listOf(LabelSide.WEST, LabelSide.EAST), listOf(LabelSide.WEST), listOf(LabelSide.WEST)),
            listOf(start, transfer, last),
            gap
        )
        assertEquals(listOf(LabelSide.EAST, LabelSide.WEST), sides[0])
        assertEquals(listOf(LabelSide.WEST), sides[2])
        assertFalse(start.box(sides[0].first()).inflate(gap).overlaps(last.box(sides[2].first())))
    }

    @Test fun theFirstEndKeepsItsChoiceWhereTheEndsStandApart() {
        val start = PlacedName(Offset(300f, 1200f), name, offset)
        val last = PlacedName(Offset(700f, 300f), name, offset)
        val sides = listOf(listOf(LabelSide.WEST, LabelSide.EAST), listOf(LabelSide.EAST, LabelSide.WEST))
        assertEquals(sides, endsApart(sides, listOf(start, last), 30f))
    }

    @Test fun endsThatMeetOnEverySideKeepTheirOrder() {
        val at = Offset(500f, 800f)
        val sides = listOf(listOf(LabelSide.WEST), listOf(LabelSide.WEST))
        assertEquals(sides, endsApart(sides, listOf(PlacedName(at, name, offset), PlacedName(at, name, offset)), 30f))
    }

    @Test fun aNameLeansTowardsTheMiddleFirst() {
        assertEquals(LabelSide.WEST, sideOrder(leansWest = true).first())
        assertEquals(LabelSide.EAST, sideOrder(leansWest = false).first())
    }

    @Test fun theSideFacingTheCardIsTriedLast() {
        assertEquals(
            listOf(LabelSide.EAST, LabelSide.BELOW, LabelSide.ABOVE, LabelSide.WEST),
            sideOrder(leansWest = true, last = LabelSide.WEST)
        )
        assertEquals(sideOrder(leansWest = false), sideOrder(leansWest = false, last = LabelSide.ABOVE))
    }

    @Test fun aNameThatWouldRunOffTheRightEdgeStandsWestOfItsRing() {
        // A boarding stop near the right edge, as in the guidance map: east the name would be cut.
        val at = Offset(980f, 1150f)
        val sides = fittingSides(PlacedName(at, name, offset), sideOrder(leansWest = false), NameRoom(map))
        assertEquals(listOf(LabelSide.WEST), sides)
        assertTrue(map.contains(PlacedName(at, name, offset).box(LabelSide.WEST).topLeft))
    }

    @Test fun aNameThatWouldTouchTheCardStandsOnTheSideAwayFromIt() {
        // The inset's card on the left; a stop just right of it.
        val card = Rect(36f, 36f, 666f, 524f)
        val at = Offset(700f, 300f)
        val sides = fittingSides(PlacedName(at, name, offset), sideOrder(leansWest = true), NameRoom(map, card))
        assertEquals(listOf(LabelSide.EAST), sides)
        assertFalse(PlacedName(at, name, offset).box(LabelSide.EAST).overlaps(card))
    }

    @Test fun theRoomIsTheMapLessItsCover() {
        val room = NameCover(MapCover(top = 400f, bottom = 100f, right = 48f, left = 12f)).room(1080, 1600)!!
        assertEquals(Rect(12f, 400f, 1032f, 1500f), room.free)
        assertEquals(null, NameCover(null).room(0, 0))
    }

    @Test fun aNameThePointerLineWouldCrossTakesAnotherSide() {
        // The inset's hairline runs from the card's corner down to the right, past the stop's west side.
        val pointer = Segment(Offset(600f, 300f), Offset(900f, 900f))
        val at = Offset(900f, 700f)
        val name = PlacedName(at, Size(200f, 60f), offset)
        assertTrue(pointer.crosses(name.box(LabelSide.WEST)))
        val sides = fittingSides(name, sideOrder(leansWest = true), NameRoom(map, lines = listOf(pointer)))
        assertFalse(LabelSide.WEST in sides)
        assertEquals(listOf(LabelSide.ABOVE), sides)
    }

    @Test fun aLineCrossesABoxOnlyWhereItRunsThroughIt() {
        val box = Rect(100f, 100f, 200f, 200f)
        assertTrue(Segment(Offset(0f, 150f), Offset(300f, 150f)).crosses(box))
        assertTrue(Segment(Offset(150f, 150f), Offset(400f, 400f)).crosses(box))
        assertFalse(Segment(Offset(0f, 0f), Offset(90f, 300f)).crosses(box))
        assertFalse(Segment(Offset(0f, 250f), Offset(300f, 250f)).crosses(box))
        // Past the corner, diagonally beside it.
        assertFalse(Segment(Offset(210f, 0f), Offset(300f, 190f)).crosses(box))
    }

    @Test fun aNameThatFitsNowhereIsLeftOut() {
        // Under the card's edge, with the map's edge beside it: no side keeps the name whole and clear of the card.
        val card = Rect(36f, 36f, 666f, 524f)
        val narrow = Rect(0f, 0f, 800f, 1600f)
        assertEquals(
            emptyList<LabelSide>(),
            fittingSides(PlacedName(Offset(680f, 560f), name, offset), sideOrder(true), NameRoom(narrow, card))
        )
    }

    @Test fun theFreeMapEndsAboveTheFootAndBelowTheHead() {
        val free = Rect(0f, 400f, 1080f, 1500f)
        val sides = fittingSides(PlacedName(Offset(540f, 1450f), name, offset), sideOrder(leansWest = false), NameRoom(free))
        assertEquals(listOf(LabelSide.EAST, LabelSide.WEST, LabelSide.ABOVE), sides)
    }

    @Test fun eachNameOfTheRouteGetsItsOwnSides() {
        val route = MapRoute(
            emptyList(),
            labels = listOf(StopLabel(MapPoint(0.0, 0.0), "West"), StopLabel(MapPoint(0.0, 1.0), "Ost"))
        )
        val screen = mapOf("West" to Offset(100f, 800f), "Ost" to Offset(1000f, 800f))
        val sides = route.labelSides({ PlacedName(screen.getValue(it.text), name, offset) }, NameRoom(map))
        assertEquals(listOf(listOf(LabelSide.EAST), listOf(LabelSide.WEST)), sides)
    }

    @Test fun everyStopsNameKeepsOffTheWalkAndTheRide() {
        // The walk comes in from the west, the ride leaves to the east; the next stop's name and the others alike keep off both.
        val at = Offset(540f, 800f)
        val walk = Segment(Offset(100f, 800f), at)
        val ride = Segment(at, Offset(1000f, 800f))
        val route = MapRoute(
            emptyList(),
            labels = listOf(StopLabel(MapPoint(0.0, 0.0), "Neumarkt", next = true), StopLabel(MapPoint(0.0, 0.0), "Poststr."))
        )
        val sides = route.labelSides({ PlacedName(at, name, offset) }, NameRoom(map), RouteCourse(listOf(walk), listOf(ride)))
        assertEquals(listOf(LabelSide.BELOW, LabelSide.ABOVE), sides[0])
        assertEquals(listOf(LabelSide.BELOW, LabelSide.ABOVE), sides[1])
    }

    @Test fun theNextStopsNameTakesTheSideAcrossTheRideAwayFromTheVehicle() {
        // The ride runs west to east through the stop; the vehicle comes from the west, a little below the line.
        val at = Offset(540f, 800f)
        val ride = Segment(Offset(100f, 800f), Offset(1000f, 800f))
        val route = MapRoute(emptyList(), labels = listOf(StopLabel(MapPoint(0.0, 0.0), "Neumarkt", next = true)))
        val course = RouteCourse(rides = listOf(ride), vehicle = Offset(300f, 820f))
        val sides = route.labelSides({ PlacedName(at, name, offset) }, NameRoom(map), course)
        assertEquals(listOf(LabelSide.ABOVE, LabelSide.BELOW), sides[0])
    }

    @Test fun everyOrderOfSidesHasItsAnchors() {
        val orders = LabelSide.orders()
        assertEquals(4 + 12 + 24 + 24, orders.size)
        assertTrue(listOf(LabelSide.ABOVE, LabelSide.BELOW) in orders)
        assertTrue(listOf(LabelSide.ABOVE, LabelSide.EAST, LabelSide.WEST, LabelSide.BELOW) in orders)
    }

    // Each letter 10 px wide.
    private val measure = { text: String -> text.length * 10f }

    @Test fun aShortNameIsOneLine() {
        assertEquals(Size(130f, 24f), wrappedSize(listOf("Köln Neumarkt"), measure, maxWidth = 200f, lineHeight = 24f))
    }

    @Test fun aLongNameBreaksIntoEvenLinesWhereMapLibreMayBreak() {
        // 23 letters over 200 px: two lines, broken after the middle dot's space rather than in a word.
        val size = wrappedSize(listOf("Köln Neumarkt · Gleis 2"), measure, maxWidth = 200f, lineHeight = 24f)
        assertEquals(48f, size.height)
        assertEquals(150f, size.width)
    }

    @Test fun aHyphenatedNameBreaksAfterItsHyphen() {
        val size = wrappedSize(listOf("Köln Hans-Böckler-Platz/Bf West"), measure, maxWidth = 200f, lineHeight = 24f)
        assertEquals(48f, size.height)
        assertTrue("width ${size.width}", size.width <= 200f)
    }

    @Test fun theActionIsALineOfItsOwn() {
        val size = wrappedSize(listOf("Köln Neumarkt", "Einsteigen"), measure, maxWidth = 200f, lineHeight = 24f)
        assertEquals(Size(130f, 48f), size)
    }

    @Test fun aNameKeepsOffTheMarksOfTheRouteButNotItsOwnRing() {
        val at = Offset(540f, 800f)
        // Another stop's ring 60 px east of this one: the name east of the ring would cover it.
        val other = Rect(Offset(600f, 800f), 10f)
        val own = Rect(at, 10f)
        val route = MapRoute(emptyList(), labels = listOf(StopLabel(MapPoint(0.0, 0.0), "Neumarkt")))
        val sides = route.labelSides({ PlacedName(at, name, offset) }, NameRoom(map), RouteCourse(marks = listOf(own, other)))
        assertEquals(listOf(LabelSide.WEST, LabelSide.BELOW, LabelSide.ABOVE), sides[0])
    }

    @Test fun whereTheRouteLeavesNoSideTheNextStopKeepsItsNameOverItsRideButNeverOverAWalk() {
        val at = Offset(540f, 800f)
        // A walk comes in from the west, rides leave to the east, north and south: every side lies on the route.
        val walk = Segment(Offset(100f, 800f), at)
        val rides = listOf(Segment(at, Offset(1000f, 800f)), Segment(at, Offset(540f, 300f)), Segment(at, Offset(540f, 1300f)))
        val labels = listOf(StopLabel(MapPoint(0.0, 0.0), "Neumarkt", next = true), StopLabel(MapPoint(0.0, 0.0), "Poststr."))
        val sides = MapRoute(emptyList(), labels = labels)
            .labelSides({ PlacedName(at, name, offset) }, NameRoom(map), RouteCourse(listOf(walk), rides))
        assertTrue(sides[0].isNotEmpty() && LabelSide.WEST !in sides[0])
        assertTrue(sides[1].isEmpty())
    }

    @Test fun noRouteStopIsNamedWhereTheMapIsHidden() {
        val route = MapRoute(
            emptyList(),
            labels = listOf(StopLabel(MapPoint(0.0, 0.0), "Drinnen"), StopLabel(MapPoint(0.0, 0.0), "Daneben"))
        )
        val hidden = Rect(400f, 700f, 700f, 900f)
        val screen = mapOf("Drinnen" to Offset(540f, 800f), "Daneben" to Offset(540f, 1000f))
        val sides = route.labelSides({ PlacedName(screen.getValue(it.text), name, offset) }, NameRoom(map, hidden = hidden))
        assertTrue(sides[0].isEmpty())
        // Below it, only the sides whose box stays off the hidden area: not above.
        assertEquals(listOf(LabelSide.EAST, LabelSide.WEST, LabelSide.BELOW), sides[1])
    }

    @Test fun thePlatformIsALineOfItsOwn() {
        val measure = { text: String -> text.length * 10f }
        val label = StopLabel(MapPoint(0.0, 0.0), "Köln Neumarkt", platform = "Gleis 1")
        assertEquals(listOf("Köln Neumarkt", "Gleis 1"), label.lines)
        assertEquals(Size(130f, 48f), wrappedSize(label.lines, measure, maxWidth = 200f, lineHeight = 24f))
    }
}
