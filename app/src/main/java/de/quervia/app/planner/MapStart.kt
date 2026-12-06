package de.quervia.app.planner

import de.quervia.app.data.AREA_ACCURACY_METERS
import de.quervia.app.data.LocationAccess
import de.quervia.app.data.LocationOutcome
import de.quervia.app.data.LocationSource
import de.quervia.app.data.MapPoint
import de.quervia.app.data.PlanningService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Where the map goes by itself: once at start to where the user is, and to the own position on request. Every move is a
 * [Recenter] in the state, which the map confirms with [recentered].
 */
internal class MapStart(
    private val state: MutableStateFlow<PlannerState>,
    private val location: LocationSource,
    private val service: () -> PlanningService,
    scope: CoroutineScope
) {
    private val positionRequest = LatestRequest(scope)
    private val roughRequest = LatestRequest(scope)

    /** Whether the map's first view may still follow where the user is; asked for once per screen. */
    private enum class StartView { NOT_ASKED, OPEN, DONE }

    private var startView = StartView.NOT_ASKED
    private var centerings = 0

    /**
     * Moves the map once at start to where the user is, without asking for anything: with location granted to the
     * device's last position at once and then to the first fix; without a grant, or while no position is known, to the
     * city the own service finds for the connection's IP address. Only while nothing is planned or opened and the user
     * has not moved the map.
     */
    fun showWhereTheUserIs() {
        if (startView != StartView.NOT_ASKED) return
        startView = StartView.OPEN
        val access = location.access()
        val last = if (access == LocationAccess.NONE) null else location.lastPosition(START_VIEW_LAST_KNOWN_MS)
        if (last != null) {
            startAt(last, if (access == LocationAccess.PRECISE) POSITION_ZOOM else AREA_ZOOM)
            return
        }
        roughRequest.launch({ service().roughLocation() }) { result ->
            result.getOrNull()?.let { if (startView == StartView.OPEN) startAt(it, ROUGH_ZOOM, rough = true) }
        }
    }

    /** The first fix is where the user is now; the last known position or the city before it were only stand-ins. */
    fun fixed(fix: LocationOutcome.Fix) {
        if (startView != StartView.OPEN) return
        roughRequest.cancel()
        val accuracy = fix.accuracyMeters?.takeIf { it.isFinite() } ?: 0f
        startAt(fix.point, if (fix.approximate || accuracy > AREA_ACCURACY_METERS) AREA_ZOOM else POSITION_ZOOM)
        startView = StartView.DONE
    }

    /** The user moved the map: from now on it stays where they put it. */
    fun touched() {
        startView = StartView.DONE
        roughRequest.cancel()
    }

    /** Moves the map to the own position, asking for a single fix when none is known yet. */
    fun centerOnPosition() {
        state.value.position?.let {
            center(it.point, ring = !it.approximate)
            return
        }
        positionRequest.launch({ location.currentFix() }) { result ->
            when (val outcome = result.getOrElse { LocationOutcome.NoFix }) {
                is LocationOutcome.Fix -> {
                    state.value = state.value.copy(position = outcome)
                    center(outcome.point, ring = !outcome.approximate)
                }
                else -> positionUnavailable(outcome)
            }
        }
    }

    fun positionUnavailable(outcome: LocationOutcome) {
        val notice = when (outcome) {
            LocationOutcome.Disabled -> "Standort ist auf dem Gerät ausgeschaltet. Nach dem Einschalten zeigt die Karte ihn als Punkt."
            LocationOutcome.NoFix -> "Aktueller Standort gerade nicht ermittelbar. Bitte gleich erneut versuchen."
            else ->
                "Standort nicht freigegeben. Die Karte zeigt ihn erst nach einer Freigabe, " +
                    "die in den Android-Einstellungen der App jederzeit änderbar ist."
        }
        state.value = state.value.copy(position = null, locationNotice = notice)
    }

    /** The map moved to the requested position; after a rotation or design change it must stay where the user left it. */
    fun recentered(id: Int) {
        if (state.value.recenter?.id == id) state.value = state.value.copy(recenter = null)
    }

    private fun startAt(point: MapPoint, zoom: Double, rough: Boolean = false) {
        val current = state.value
        if (!current.idle || current.placeView != null || current.navigation != null) {
            touched()
            return
        }
        state.value = current.copy(
            recenter = Recenter(point, ++centerings, zoom, start = true, ring = zoom == POSITION_ZOOM),
            roughStart = current.roughStart || rough
        )
    }

    private fun center(point: MapPoint, ring: Boolean) {
        state.value = state.value.copy(recenter = Recenter(point, ++centerings, ring = ring))
    }
}

/** How old the device's last position may be to open the map there until the first fix comes. */
private const val START_VIEW_LAST_KNOWN_MS = 24 * 60 * 60_000L

/** Streets around a precise position, like the button that centers on it. */
private const val POSITION_ZOOM = 15.0

/** The part of town an approximate position covers. */
private const val AREA_ZOOM = 13.0

/** The city and its surroundings: an IP address seldom says more, and is sometimes a city off. */
private const val ROUGH_ZOOM = 11.0
