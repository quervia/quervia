package de.quervia.app.data

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.location.LocationRequest
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Looper
import de.quervia.app.planner.Endpoint
import de.quervia.app.planner.label
import de.quervia.app.transit.label
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.math.roundToInt
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/** What the user granted. Android 12+ lets them pick approximate instead of precise location. */
internal enum class LocationAccess { NONE, APPROXIMATE, PRECISE }

/** A fix vaguer than this shows its part of town rather than its streets. */
internal const val AREA_ACCURACY_METERS = 500f

internal sealed interface LocationOutcome {
    /** [accuracyMeters] is the reported radius, null when the device gives none. */
    data class Fix(val point: MapPoint, val accuracyMeters: Float?, val approximate: Boolean) : LocationOutcome
    data object Denied : LocationOutcome
    data object Disabled : LocationOutcome
    data object NoFix : LocationOutcome
}

/**
 * Device location, only once the user granted it through an explicit action. Continuous fixes flow while the app is in
 * front for the own position on the map, and during a started navigation; both stop collecting [fixes] when they end.
 */
internal interface LocationSource {
    fun access(): LocationAccess
    suspend fun currentFix(): LocationOutcome
    fun fixes(): Flow<LocationOutcome> = flow { emit(currentFix()) }

    /**
     * The device's last position from the last [LAST_KNOWN_MS], without asking for a new one; only a hint, e.g. for nearby search
     * results.
     */
    fun lastKnown(): MapPoint? = lastPosition(LAST_KNOWN_MS)

    /** Like [lastKnown], from the last [maxAgeMs]; e.g. where the map starts until the first fix comes. */
    fun lastPosition(maxAgeMs: Long): MapPoint? = null
}

internal const val LAST_KNOWN_MS = 30 * 60_000L

/** No own position: nothing granted, nothing read. Where a planner is made without a source, e.g. in tests about planning only. */
internal object UnknownLocation : LocationSource {
    override fun access() = LocationAccess.NONE
    override suspend fun currentFix() = LocationOutcome.Denied
}

internal fun locationAccess(fine: Boolean, coarse: Boolean) = when {
    fine -> LocationAccess.PRECISE
    coarse -> LocationAccess.APPROXIMATE
    else -> LocationAccess.NONE
}

/** Whether the point is the own position, as [LocationOutcome.Fix.label] names it. */
internal val Endpoint.isOwnPosition get() = label?.let { it.startsWith(OWN_POSITION) || it.startsWith(ROUGH_POSITION) } == true

private const val OWN_POSITION = "Mein Standort"
private const val ROUGH_POSITION = "Ungefährer Standort"
private const val ACCURACY_STEP_METERS = 10

/** Starts the accuracy part of an own position's label, which the route header drops. */
internal const val ACCURACY_PREFIX = "Genauigkeit ca."

/** Field label for a location start; the shown radius is the reported one, never a made-up precision. */
internal fun LocationOutcome.Fix.label(): String {
    val name = if (approximate) ROUGH_POSITION else OWN_POSITION
    val radius = accuracyMeters?.takeIf { it.isFinite() && it > 0f } ?: return name
    val distance = if (radius < METERS_PER_KILOMETER) {
        "$ACCURACY_PREFIX ${maxOf(ACCURACY_STEP_METERS, (radius / ACCURACY_STEP_METERS).roundToInt() * ACCURACY_STEP_METERS)}\u00A0m"
    } else {
        String.format(Locale.GERMANY, "$ACCURACY_PREFIX %.1f\u00A0km", radius / METERS_PER_KILOMETER)
    }
    return "$name · $distance"
}

/** Platform LocationManager only: no Play Services, no background access, no passive listeners left behind. */
internal class AndroidLocationSource(context: Context) : LocationSource {
    private val context = context.applicationContext
    private val manager = context.getSystemService(LocationManager::class.java)

    override fun access() = locationAccess(
        context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED,
        context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
    )

    override suspend fun currentFix(): LocationOutcome {
        val access = access()
        if (access == LocationAccess.NONE) return LocationOutcome.Denied
        val manager = manager ?: return LocationOutcome.NoFix
        if (!enabled(manager)) return LocationOutcome.Disabled
        val providers = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) add(LocationManager.FUSED_PROVIDER)
            if (access == LocationAccess.PRECISE) add(LocationManager.GPS_PROVIDER)
            add(LocationManager.NETWORK_PROVIDER)
        }.filter { runCatching { manager.isProviderEnabled(it) }.getOrDefault(false) }
        if (providers.isEmpty()) return LocationOutcome.Disabled
        // GPS can stay silent indoors; fall back to the next enabled provider instead of failing.
        val perProvider = FIX_TIMEOUT_MS / providers.size
        var location: Location? = null
        for (provider in providers) {
            location = try {
                withTimeoutOrNull(perProvider) { singleFix(manager, provider) }
            } catch (
                // A revoked permission is an answer of its own: Denied.
                @Suppress("SwallowedException")
                revoked: SecurityException
            ) {
                return LocationOutcome.Denied
            }
            if (location != null) break
        }
        if (location == null) return LocationOutcome.NoFix
        val point = runCatching { MapPoint(location.latitude, location.longitude) }.getOrNull() ?: return LocationOutcome.NoFix
        return LocationOutcome.Fix(point, if (location.hasAccuracy()) location.accuracy else null, access == LocationAccess.APPROXIMATE)
    }

    @SuppressLint("MissingPermission") // Checked by access() right before; a revoked permission gives no hint.
    override fun lastPosition(maxAgeMs: Long): MapPoint? {
        if (access() == LocationAccess.NONE) return null
        val manager = manager ?: return null
        val newest = runCatching {
            manager.getProviders(true).mapNotNull { manager.getLastKnownLocation(it) }.maxByOrNull { it.time }
        }.getOrNull() ?: return null
        if (System.currentTimeMillis() - newest.time > maxAgeMs) return null
        return runCatching { MapPoint(newest.latitude, newest.longitude) }.getOrNull()
    }

    /**
     * Stays open while the location is off: it says [LocationOutcome.Disabled] and follows again as soon as the
     * location or a better provider is switched on, so a navigation started without location picks it up by itself.
     */
    @SuppressLint("MissingPermission") // Checked by access() right before; a revoked permission ends the flow with Denied.
    override fun fixes(): Flow<LocationOutcome> = callbackFlow {
        val access = access()
        val manager = manager
        if (access == LocationAccess.NONE || manager == null) {
            trySend(if (access == LocationAccess.NONE) LocationOutcome.Denied else LocationOutcome.Disabled)
            close()
            return@callbackFlow
        }
        val lock = Any()
        // The provider followed now; [NOT_YET] until the first look, so the first answer is always sent.
        var following: String? = NOT_YET
        var ended = false
        lateinit var listener: LocationListener
        fun follow() = synchronized(lock) {
            if (ended) return@synchronized
            val provider = provider(manager, access)
            if (provider == following) return@synchronized
            if (following != NOT_YET && following != null) manager.removeUpdates(listener)
            following = provider
            if (provider == null) {
                trySend(LocationOutcome.Disabled)
                return@synchronized
            }
            try {
                // The legacy overload requests balanced accuracy from fused, which can leave GPS off during navigation.
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && access == LocationAccess.PRECISE) {
                    val request = LocationRequest.Builder(UPDATE_MS).setQuality(LocationRequest.QUALITY_HIGH_ACCURACY).build()
                    manager.requestLocationUpdates(provider, request, context.mainExecutor, listener)
                } else {
                    manager.requestLocationUpdates(provider, UPDATE_MS, 0f, listener, Looper.getMainLooper())
                }
            } catch (
                // A revoked permission is an answer of its own: Denied.
                @Suppress("SwallowedException")
                revoked: SecurityException
            ) {
                following = null
                ended = true
                trySend(LocationOutcome.Denied)
                close()
            }
        }
        listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                runCatching { MapPoint(location.latitude, location.longitude) }.getOrNull()?.let { point ->
                    trySend(
                        LocationOutcome.Fix(
                            point,
                            if (location.hasAccuracy()) location.accuracy else null,
                            access == LocationAccess.APPROXIMATE
                        )
                    )
                }
            }

            @Deprecated("Deprecated in Java")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
            override fun onProviderEnabled(provider: String) = follow()
            override fun onProviderDisabled(provider: String) = follow()
        }
        // Switching the location (or one provider) on or off; no listener is registered while none is on.
        val switched = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = follow()
        }
        val filter = IntentFilter().apply {
            addAction(LocationManager.PROVIDERS_CHANGED_ACTION)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) addAction(LocationManager.MODE_CHANGED_ACTION)
        }
        // Only the system sends these; it reaches a receiver that is not exported.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(switched, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            context.registerReceiver(switched, filter)
        }
        follow()
        awaitClose {
            context.unregisterReceiver(switched)
            synchronized(lock) {
                ended = true
                if (following != NOT_YET && following != null) manager.removeUpdates(listener)
            }
        }
    }

    /** The provider continuous fixes come from: fused where available, then GPS when precise or network; null while the location is off. */
    private fun provider(manager: LocationManager, access: LocationAccess): String? {
        if (!enabled(manager)) return null
        fun on(provider: String) = runCatching { manager.isProviderEnabled(provider) }.getOrDefault(false)
        return when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && on(LocationManager.FUSED_PROVIDER) -> LocationManager.FUSED_PROVIDER
            access == LocationAccess.PRECISE && on(LocationManager.GPS_PROVIDER) -> LocationManager.GPS_PROVIDER
            on(LocationManager.NETWORK_PROVIDER) -> LocationManager.NETWORK_PROVIDER
            else -> null
        }
    }

    private fun enabled(manager: LocationManager) = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        manager.isLocationEnabled
    } else {
        listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER).any {
            runCatching { manager.isProviderEnabled(it) }.getOrDefault(false)
        }
    }

    @SuppressLint("MissingPermission") // Checked by access() immediately before; SecurityException is mapped to Denied.
    private suspend fun singleFix(manager: LocationManager, provider: String): Location? = suspendCancellableCoroutine { continuation ->
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val cancel = CancellationSignal()
            continuation.invokeOnCancellation { cancel.cancel() }
            manager.getCurrentLocation(
                provider,
                cancel,
                context.mainExecutor
            ) { location -> if (continuation.isActive) continuation.resume(location) }
        } else {
            val listener = object : LocationListener {
                override fun onLocationChanged(location: Location) {
                    manager.removeUpdates(this)
                    if (continuation.isActive) continuation.resume(location)
                }

                // Abstract on API < 30 devices, so all callbacks are implemented explicitly.
                @Deprecated("Deprecated in Java")
                override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
                override fun onProviderEnabled(provider: String) = Unit
                override fun onProviderDisabled(provider: String) {
                    manager.removeUpdates(this)
                    if (continuation.isActive) continuation.resume(null)
                }
            }
            continuation.invokeOnCancellation { manager.removeUpdates(listener) }
            @Suppress("DEPRECATION")
            manager.requestSingleUpdate(provider, listener, Looper.getMainLooper())
        }
    }

    private companion object {
        const val FIX_TIMEOUT_MS = 20_000L
        const val UPDATE_MS = 1_000L
        const val NOT_YET = "not-yet"
    }
}
