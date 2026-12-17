package de.quervia.app.map

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import de.quervia.app.data.MapPoint
import de.quervia.app.planner.MapRoute
import de.quervia.app.planner.NameRank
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

    @Test fun aNameTakesTheFirstSideClearOfTheObstaclesOrNone() {
        val at = Offset(500f, 800f)
        val placed = PlacedName(at, name, offset)
        // The position's halo, grown by its clearance, lies east of the ring: the name turns west.
        val halo = Rect(Offset(at.x + 100f, at.y), 40f)
        val west = fittingSides(placed, sideOrder(leansWest = false), NameRoom(map, around = NamesAround(halo = halo)))
        assertEquals(LabelSide.WEST, west.first())
        assertTrue(west.none { placed.box(it).overlaps(halo) })
        // A control over the map on every side: no side is left, and the name is not set.
        val around = listOf(Rect(at, 400f))
        assertTrue(fittingSides(placed, sideOrder(leansWest = false), NameRoom(map, around = NamesAround(around))).isEmpty())
        // The stop acted at next gives way to the controls too.
        val next = MapRoute(emptyList(), labels = listOf(StopLabel(MapPoint(0.0, 0.0), "Köln Neumarkt", next = true)))
        assertTrue(next.labelSides({ placed }, NameRoom(map, around = NamesAround(around))).single().isEmpty())
        // Waiting at it, the halo lies on its ring: the stop acted at next keeps its name, any other gives way.
        val waiting = NamesAround(halo = Rect(at, 40f))
        assertTrue(next.labelSides({ placed }, NameRoom(map, around = waiting)).single().isNotEmpty())
        val quiet = MapRoute(emptyList(), labels = listOf(StopLabel(MapPoint(0.0, 0.0), "Köln Heumarkt")))
        assertTrue(quiet.labelSides({ placed }, NameRoom(map, around = waiting)).single().isEmpty())
    }

    @Test fun theListsMapNamesStopsApartFromTheStartThePositionAndEachOther() {
        val labels = listOf(
            StopLabel(MapPoint(0.0, 0.0), "Start", rank = NameRank.TRANSFER),
            StopLabel(MapPoint(0.0, 0.0), "Neumarkt", rank = NameRank.TRANSFER),
            StopLabel(MapPoint(0.0, 0.0), "Heumarkt", rank = NameRank.TRANSFER),
            StopLabel(MapPoint(0.0, 0.0), "Ziel", rank = NameRank.DESTINATION)
        )
        // The first stop 10 px from the start, the second 30 px, the third 40 px from the second, the destination at the start.
        val start = Offset(100f, 100f)
        val at = listOf(Offset(110f, 100f), Offset(130f, 100f), Offset(130f, 140f), Offset(105f, 100f))
        val kept = spreadNames(labels, at, Spread(listOf(start), 24f))
        assertEquals(setOf(1, 2, 3), kept)
        // The destination is named whatever lies near it; every other kept name keeps its distance.
        val named = kept - 3
        for (i in named) {
            assertTrue((at[i] - start).getDistance() >= 24f)
            assertTrue(named.filter { it != i }.all { (at[it] - at[i]).getDistance() >= 24f })
        }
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

    @Test fun theNextStopGivesUpTheRidesBeforeTheMarksForItsName() {
        val at = Offset(540f, 800f)
        // Rides leave east and west; the destination's dot lies just below the ring and another ring just above it.
        val rides = listOf(Segment(at, Offset(1000f, 800f)), Segment(at, Offset(100f, 800f)))
        val marks = listOf(Rect(at, 10f), Rect(Offset(540f, 860f), 10f), Rect(Offset(540f, 740f), 10f))
        val labels = listOf(StopLabel(MapPoint(0.0, 0.0), "Bonn Hbf", next = true, action = "Aussteigen"))
        val sides = MapRoute(emptyList(), labels = labels)
            .labelSides({ PlacedName(at, name, offset) }, NameRoom(map), RouteCourse(rides = rides, marks = marks))
        // East and west lie on the rides, which it gives up first; above and below on the marks, which it keeps clear of then.
        assertEquals(setOf(LabelSide.EAST, LabelSide.WEST), sides.single().toSet())
    }

    @Test fun theNextStopGivesUpTheMarksOnlyWhereNoSideIsLeft() {
        val at = Offset(540f, 800f)
        // Other stops' rings close on every side: the name of the stop acted at next still stands, the other's does not.
        val marks = listOf(Offset(540f, 760f), Offset(540f, 840f), Offset(470f, 800f), Offset(610f, 800f)).map { Rect(it, 30f) }
        val labels = listOf(StopLabel(MapPoint(0.0, 0.0), "Zoo/Flora", next = true), StopLabel(MapPoint(0.0, 0.0), "Ebertplatz"))
        val sides = MapRoute(emptyList(), labels = labels)
            .labelSides({ PlacedName(at, name, offset) }, NameRoom(map), RouteCourse(marks = marks))
        assertTrue(sides[0].isNotEmpty())
        assertTrue(sides[1].isEmpty())
    }

    @Test fun theStopWhereTheNextRideIsBoardedKeepsClearOfTheNameOfTheStopToGetOffAt() {
        val exit = PlacedName(Offset(540f, 800f), name, offset)
        // The next ride is boarded 40 px north of the exit; the exit's name stands above its ring.
        val board = PlacedName(Offset(540f, 760f), name, offset)
        val labels = listOf(
            StopLabel(MapPoint(0.0, 0.0), "Dom/Hbf", next = true, action = "Aussteigen"),
            StopLabel(MapPoint(1.0, 0.0), "Köln Hbf", rank = NameRank.BOARD_NEXT)
        )
        val all = LabelSide.entries.toList()
        val sides = besideNext(MapRoute(emptyList(), labels = labels), listOf(exit, board), listOf(listOf(LabelSide.ABOVE), all), 12f)
        assertEquals(listOf(LabelSide.ABOVE), sides[0])
        // Only below, between the two rings, does its name keep clear of the exit's.
        assertEquals(listOf(LabelSide.BELOW), sides[1])
    }

    @Test fun onlyABoardingStopOnTheFreeMapWithoutASideAsksTheExitToGiveUpItsAction() {
        val labels = listOf(
            StopLabel(MapPoint(0.0, 0.0), "Dom/Hbf", next = true, action = "Aussteigen"),
            StopLabel(MapPoint(1.0, 0.0), "Köln Hbf", rank = NameRank.BOARD_NEXT)
        )
        val route = MapRoute(emptyList(), labels = labels)
        val free = Rect(0f, 900f, 1080f, 1900f)
        val exit = PlacedName(Offset(420f, 1200f), name, offset)
        val inView = listOf(exit, PlacedName(Offset(410f, 1100f), name, offset))
        assertFalse(boardingNamed(route, inView, listOf(listOf(LabelSide.EAST), emptyList()), free))
        assertTrue(boardingNamed(route, inView, listOf(listOf(LabelSide.EAST), listOf(LabelSide.WEST)), free))
        // Above the free map no room would name it: the exit keeps its action.
        val above = listOf(exit, PlacedName(Offset(410f, 800f), name, offset))
        assertTrue(boardingNamed(route, above, listOf(listOf(LabelSide.EAST), emptyList()), free))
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
