package de.quervia.app.data

import android.Manifest
import android.app.Application
import android.location.Location
import android.location.LocationManager
import android.location.LocationRequest
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The real location source against the platform's LocationManager: switching the location on later must not need a restart. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AndroidLocationSourceTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val manager = app.getSystemService(LocationManager::class.java)
    private val neumarkt = MapPoint(50.9356, 6.9472)

    @Before
    fun grant() {
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
    }

    private fun fix(point: MapPoint) = Location(LocationManager.GPS_PROVIDER).apply {
        latitude = point.latitude
        longitude = point.longitude
        accuracy = 5f
        time = System.currentTimeMillis()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    @Test
    fun followsTheLocationSwitchedOnAfterTheStart() = runTest {
        shadowOf(manager).setLocationEnabled(false)
        val seen = mutableListOf<LocationOutcome>()
        val collecting = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            AndroidLocationSource(app).fixes().collect { seen += it }
        }
        idle()
        assertEquals(listOf<LocationOutcome>(LocationOutcome.Disabled), seen)
        assertTrue("the flow must stay open while the location is off", collecting.isActive)

        shadowOf(manager).setLocationEnabled(true)
        idle()
        shadowOf(manager).simulateLocation(fix(neumarkt))
        idle()

        val last = seen.last()
        assertTrue("a fix after switching on, got $seen", last is LocationOutcome.Fix)
        assertEquals(neumarkt, (last as LocationOutcome.Fix).point)
        assertEquals(listOf<LocationOutcome>(LocationOutcome.Disabled), seen.filter { it !is LocationOutcome.Fix })
    }

    @Test
    fun saysOffAndFollowsAgainWhenSwitchedOffDuringTheTrip() = runTest {
        val seen = mutableListOf<LocationOutcome>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            AndroidLocationSource(app).fixes().collect { seen += it }
        }
        idle()
        shadowOf(manager).simulateLocation(fix(neumarkt))
        idle()
        assertEquals(1, seen.count { it is LocationOutcome.Fix })

        shadowOf(manager).setLocationEnabled(false)
        idle()
        assertEquals(LocationOutcome.Disabled, seen.last())

        shadowOf(manager).setLocationEnabled(true)
        idle()
        val later = MapPoint(50.9365, 6.9390)
        shadowOf(manager).simulateLocation(fix(later))
        idle()
        assertEquals(later, (seen.last() as LocationOutcome.Fix).point)
    }

    @Test
    fun acceptsIndoorFusedPositionsEvenWithGpsEnabled() = runTest {
        shadowOf(manager).setProviderEnabled(LocationManager.FUSED_PROVIDER, true)
        shadowOf(manager).setProviderEnabled(LocationManager.GPS_PROVIDER, true)
        val seen = mutableListOf<LocationOutcome>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            AndroidLocationSource(app).fixes().collect { seen += it }
        }
        idle()
        val request = shadowOf(manager).getLocationRequests(LocationManager.FUSED_PROVIDER).single()
        assertEquals(LocationRequest.QUALITY_HIGH_ACCURACY, request.quality)
        shadowOf(manager).simulateLocation(fix(neumarkt).apply { provider = LocationManager.FUSED_PROVIDER })
        idle()
        assertEquals(neumarkt, (seen.last() as LocationOutcome.Fix).point)
    }

    @Test
    @Config(sdk = [30, 34])
    fun stopsListeningWhenNoLongerCollected() = runTest {
        val collecting = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { AndroidLocationSource(app).fixes().collect { } }
        idle()
        assertTrue(shadowOf(manager).getLocationRequests(LocationManager.GPS_PROVIDER).isNotEmpty())
        collecting.cancel()
        idle()
        assertTrue(shadowOf(manager).getLocationRequests(LocationManager.GPS_PROVIDER).isEmpty())
    }
}
