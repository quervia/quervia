package de.quervia.app.map

import androidx.compose.ui.unit.IntSize
import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.MapPoint
import de.quervia.app.guidance.Navigation
import de.quervia.app.planner.Endpoint
import de.quervia.app.planner.PlannerState
import de.quervia.app.planner.RouteAnswer
import de.quervia.app.transit.TravelMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MapCameraFramingTest {
    private val cologne = MapPoint(50.9413, 6.9583)
    private val bonn = MapPoint(50.7374, 7.0982)

    @Test fun startRecenterRunsOnlyWhileUntouchedUnframedAndUnmoved() {
        val initial = CameraSnapshot(cologne, 12.4)
        assertTrue(shouldApplyStartRecenter(touched = false, framed = 0, now = initial, before = initial))
        assertFalse(shouldApplyStartRecenter(touched = true, framed = 0, now = initial, before = initial))
        assertFalse(shouldApplyStartRecenter(touched = false, framed = 42, now = initial, before = initial))
        assertFalse(shouldApplyStartRecenter(touched = false, framed = 0, now = CameraSnapshot(bonn, 12.4), before = initial))
        assertFalse(shouldApplyStartRecenter(touched = false, framed = 0, now = CameraSnapshot(cologne, 13.0), before = initial))
        assertFalse(shouldApplyStartRecenter(touched = false, framed = 0, now = CameraSnapshot(null, 12.4), before = initial))
        assertFalse(shouldApplyStartRecenter(touched = false, framed = 0, now = initial, before = null))
    }

    @Test fun walkStartStaysActiveOnlyOnIdleUntouchedStartMap() {
        assertTrue(shouldKeepWalkStart(touched = false, framed = 0, idle = true, hasPlaceView = false))
        assertFalse(shouldKeepWalkStart(touched = true, framed = 0, idle = true, hasPlaceView = false))
        assertFalse(shouldKeepWalkStart(touched = false, framed = 1, idle = true, hasPlaceView = false))
        assertFalse(shouldKeepWalkStart(touched = false, framed = 0, idle = false, hasPlaceView = false))
        assertFalse(shouldKeepWalkStart(touched = false, framed = 0, idle = true, hasPlaceView = true))
    }

    @Test fun routeFramingSkipsWhileNavigatingOrEmptyOrAlreadyFramed() {
        val route = BicycleRoute(listOf(cologne, bonn), meters = 25_000.0, seconds = 5_000.0)
        val state = PlannerState(
            start = Endpoint(cologne, "Köln"),
            destination = Endpoint(bonn, "Bonn"),
            mode = TravelMode.BICYCLE,
            bicycle = RouteAnswer(route = route)
        )
        assertNull(planRouteFrame(state, IntSize.Zero, RouteFrameContext(framed = 0, stripSize = 0, strip = false, frameKey = 0)))
        assertNull(
            planRouteFrame(
                state.copy(navigation = Navigation(route)),
                IntSize(1080, 1200),
                RouteFrameContext(framed = 0, stripSize = 0, strip = false, frameKey = 0)
            )
        )

        val first = planRouteFrame(state, IntSize(1080, 1200), RouteFrameContext(framed = 0, stripSize = 0, strip = false, frameKey = 0))
        assertNotNull(first)
        assertFalse(first!!.showAsPlace)
        assertFalse(first.fromStrip)
        assertNull(
            planRouteFrame(state, IntSize(1080, 1200), RouteFrameContext(framed = first.key, stripSize = 0, strip = false, frameKey = 0))
        )
    }

    @Test fun routeFramingDetectsTransitionOutOfStripAndSingleDestinationAsPlace() {
        val route = BicycleRoute(listOf(cologne, bonn), meters = 25_000.0, seconds = 5_000.0)
        val bikeState = PlannerState(
            start = Endpoint(cologne, "Köln"),
            destination = Endpoint(bonn, "Bonn"),
            mode = TravelMode.BICYCLE,
            bicycle = RouteAnswer(route = route)
        )
        val stripSize = IntSize(1080, 320).hashCode()
        val expanded = planRouteFrame(
            bikeState,
            IntSize(1080, 1200),
            RouteFrameContext(framed = 0, stripSize = stripSize, strip = false, frameKey = 0)
        )!!
        assertTrue(expanded.fromStrip)
        assertEquals(0, expanded.nextStripSize)

        val destinationOnly = PlannerState(destination = Endpoint(bonn, "Bonn"))
        val placePlan = planRouteFrame(
            destinationOnly,
            IntSize(1080, 1200),
            RouteFrameContext(framed = 0, stripSize = 0, strip = false, frameKey = 0)
        )!!
        assertTrue(placePlan.showAsPlace)
        assertEquals(listOf(bonn), placePlan.points)
    }
}
