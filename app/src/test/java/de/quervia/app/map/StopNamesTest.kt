package de.quervia.app.map

import de.quervia.app.data.MapPoint
import de.quervia.app.planner.MapLeg
import de.quervia.app.planner.MapRoute
import de.quervia.app.planner.StopLabel
import org.junit.Assert.assertEquals
import org.junit.Test

class StopNamesTest {
    @Test fun aRouteWithNothingDrawnYetHasNoNamesToLean() {
        assertEquals(emptyList<Boolean>(), MapRoute(emptyList()).leaningWest())
    }

    @Test fun namesEastOfTheRoutesMiddleLeanWest() {
        val west = MapPoint(50.93, 6.90)
        val east = MapPoint(50.93, 7.00)
        val route = MapRoute(
            listOf(MapLeg(listOf(west, east), street = false)),
            labels = listOf(StopLabel(west, "Start"), StopLabel(MapPoint(50.93, 6.96), "Mitte"), StopLabel(east, "Ziel"))
        )
        assertEquals(listOf(false, true, true), route.leaningWest())
    }

    @Test fun withoutStretchesTheNamesThemselvesSpanTheRoute() {
        val route = MapRoute(
            emptyList(),
            labels = listOf(StopLabel(MapPoint(50.93, 6.90), "A"), StopLabel(MapPoint(50.93, 7.00), "B"))
        )
        assertEquals(listOf(false, true), route.leaningWest())
    }
}
