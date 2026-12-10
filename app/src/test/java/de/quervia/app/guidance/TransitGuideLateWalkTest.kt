package de.quervia.app.guidance

import de.quervia.app.data.LocationOutcome
import de.quervia.app.data.MapPoint
import de.quervia.app.guidance.EbertplatzTransfer.a
import de.quervia.app.guidance.EbertplatzTransfer.at
import de.quervia.app.guidance.EbertplatzTransfer.connection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** When a walk or bicycle ride to a ride ends too late for it: only from fresh, precise fixes, off the planned way straight. */
class TransitGuideLateWalkTest {

    private fun fix(point: MapPoint) = LocationOutcome.Fix(point, 8f, false)

    @Test fun aWalkIsOnlyTooSlowByAFreshFix() {
        val start = MapPoint(a.latitude - 0.0063, a.longitude)
        val long = connection.copy(
            legs = listOf(
                connection.legs[0].copy(
                    departure = at(16, 53),
                    meters = 700.0,
                    points = listOf(start, a),
                    steps = listOf(RouteStep(Turn.DEPART, "Alfterstraße", start, 700.0))
                )
            ) + connection.legs.drop(1)
        )
        val guide = TransitGuide(long)
        // 400 m to go at 16:58, then into the station, where the fixes fade or are too coarse to place the rider.
        assertNull(guide.update(fix(MapPoint(a.latitude - 0.0036, a.longitude)), at(16, 58)).problem)
        assertNull(guide.update(null, at(17, 1)).problem)
        assertNull(guide.update(LocationOutcome.Fix(a, 120f, false), at(17, 1, 30)).problem)
        // A fresh fix still 300 m away says it, and while the fixes fade again the warning stands.
        val late = TransitProblem("Stadtbahn 12 um 17:03 ist zu Fuß kaum noch zu schaffen.", certain = false, leg = 1)
        assertEquals(late, guide.update(fix(MapPoint(a.latitude - 0.0027, a.longitude)), at(17, 1, 40)).problem)
        assertEquals(late, guide.update(null, at(17, 2, 28)).problem)
    }

    @Test fun offThePlannedWayToTheStopTheWayStraightThereCounts() {
        // The planned walk goes round a block: 280 m east, 500 m north, 280 m back west to the stop.
        val start = MapPoint(a.latitude - 0.0045, a.longitude)
        val east = a.longitude + 0.004
        val around = connection.copy(
            legs = listOf(
                connection.legs[0].copy(
                    departure = at(16, 53),
                    meters = 1_060.0,
                    points = listOf(start, MapPoint(start.latitude, east), MapPoint(a.latitude, east), a),
                    steps = listOf(RouteStep(Turn.DEPART, "Alfterstraße", start, 1_060.0))
                )
            ) + connection.legs.drop(1)
        )
        val lateWarning = TransitProblem("Stadtbahn 12 um 17:03 ist zu Fuß kaum noch zu schaffen.", certain = false, leg = 1)
        val shortcutNorth = MapPoint(a.latitude - 0.0020, a.longitude)
        val byTheStop = MapPoint(a.latitude - 0.0005, a.longitude)
        // Straight north instead, 55 m short of the stop at 17:01: on the planned way that would still be over a kilometre.
        val shortcut = TransitGuide(around)
        shortcut.update(fix(start), at(16, 54))
        // A first fix off the way may have strayed: the planned way still counts.
        assertEquals(lateWarning, shortcut.update(fix(shortcutNorth), at(17, 0, 50)).problem)
        assertNull(shortcut.update(fix(byTheStop), at(17, 1, 5)).problem)
        // The same by bicycle: still at the first turn of the planned way, the rider is already by the stop.
        val byBicycle = TransitGuide(around.copy(legs = listOf(around.legs[0].copy(mode = "BICYCLE")) + around.legs.drop(1)))
        byBicycle.update(fix(start), at(16, 54))
        byBicycle.update(fix(shortcutNorth), at(17, 0, 50))
        assertNull(byBicycle.update(fix(byTheStop), at(17, 1, 5)).problem)
        // One fix beside the way by the stop, then the fixes fade: that one fix proves no detour, the warning stays.
        val stray = TransitGuide(around)
        stray.update(fix(start), at(16, 54))
        assertEquals(lateWarning, stray.update(fix(start), at(17, 0, 50)).problem)
        assertEquals(lateWarning, stray.update(fix(byTheStop), at(17, 1)).problem)
        assertEquals(lateWarning, stray.update(null, at(17, 1, 30)).problem)
        // 400 m away on the same shortcut at 17:01 is too far even straight.
        val late = TransitGuide(around)
        late.update(fix(start), at(16, 54))
        late.update(fix(MapPoint(a.latitude - 0.0040, a.longitude)), at(17, 0, 45))
        assertEquals(lateWarning, late.update(fix(MapPoint(a.latitude - 0.0036, a.longitude)), at(17, 1)).problem)
    }
}
