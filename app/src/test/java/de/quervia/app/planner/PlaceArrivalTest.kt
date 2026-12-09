package de.quervia.app.planner

import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.MapPoint
import de.quervia.app.place.OpeningHours
import de.quervia.app.place.arrivalStatus
import de.quervia.app.transit.TravelMode
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

/** The planning head speaks about opening hours only for the arrival of the shown mode: closed then, or closing soon after. */
@OptIn(ExperimentalCoroutinesApi::class)
internal class PlaceArrivalTest : PlannerTestBase() {
    private inner class AllModes : FakeService() {
        override suspend fun transitConnections(start: MapPoint, destination: MapPoint, time: java.time.ZonedDateTime, arriveBy: Boolean) =
            listOf(direct)

        override suspend fun carRoute(start: MapPoint, destination: MapPoint) = BicycleRoute(listOf(start, destination), 9000.0, 1500.0)
    }

    /** What the head says about a place with [hours] when [mode]'s answer is shown, planned at 08:00. */
    private fun TestScope.headLine(mode: TravelMode, hours: String): Pair<String, Boolean>? {
        val model = PlannerViewModel(AllModes()) { morning }
        model.selectMode(mode)
        model.select(PointSelection.START)
        model.place(start)
        model.chooseSaved(Endpoint(end, "Bäckerei", hours = hours))
        advanceUntilIdle()
        val arrival = model.state.value.arrival(morning) ?: return null
        return arrivalStatus(OpeningHours.parse(hours), arrival)?.let { it.short to it.closed }
    }

    @Test fun `by transit the shown connection's arrival counts`() = runTest(dispatcher) {
        // The connection gets there at 09:01.
        assertNull("open well past the arrival: nothing to say", headLine(TravelMode.TRANSIT, "Mo-Su 06:00-12:00"))
        assertEquals("Schließt um 09:20, du bist um 09:01 da" to false, headLine(TravelMode.TRANSIT, "Mo-Su 06:00-09:20"))
        assertEquals("Bei Ankunft geschlossen" to true, headLine(TravelMode.TRANSIT, "Mo-Su 06:00-09:00"))
    }

    @Test fun `where a line cannot hold it, only the closing time stays`() {
        val arrival = morning.withHour(9).withMinute(1).toInstant()
        assertEquals("Schließt um 09:20", arrivalStatus(OpeningHours.parse("Mo-Su 06:00-09:20"), arrival)?.shortest)
        assertEquals("Bei Ankunft geschlossen", arrivalStatus(OpeningHours.parse("Mo-Su 06:00-09:00"), arrival)?.shortest)
    }

    @Test fun `by bike the ride from now counts`() = runTest(dispatcher) {
        // 300 seconds: there at 08:05; open at 08:00 does not help when it closes before.
        assertNull(headLine(TravelMode.BICYCLE, "Mo-Su 06:00-12:00"))
        assertEquals("Schließt um 08:30, du bist um 08:05 da" to false, headLine(TravelMode.BICYCLE, "Mo-Su 06:00-08:30"))
        assertEquals("Bei Ankunft geschlossen" to true, headLine(TravelMode.BICYCLE, "Mo-Su 06:00-08:04"))
    }

    @Test fun `by car the drive from now counts`() = runTest(dispatcher) {
        // 1500 seconds: there at 08:25.
        assertNull(headLine(TravelMode.CAR, "Mo-Su 06:00-12:00"))
        assertEquals("Schließt um 08:40, du bist um 08:25 da" to false, headLine(TravelMode.CAR, "Mo-Su 06:00-08:40"))
        assertEquals("Bei Ankunft geschlossen" to true, headLine(TravelMode.CAR, "Mo-Su 06:00-08:20"))
    }
}
