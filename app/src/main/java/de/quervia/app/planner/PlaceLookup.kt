package de.quervia.app.planner

import de.quervia.app.data.MapPoint
import de.quervia.app.data.Place
import de.quervia.app.data.PlaceDetails
import de.quervia.app.data.PlanningService
import de.quervia.app.place.placeLike
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * The place view: opened from a place tapped on the map or from "Ort ansehen", first with what is known and then completed by
 * the own search, the newest request's answer only.
 */
internal class PlaceLookup(
    private val state: MutableStateFlow<PlannerState>,
    private val service: () -> PlanningService,
    scope: CoroutineScope,
    private val search: PlaceSearch,
    /** Makes the place the start or destination, as a search hit would. */
    private val use: (PointSelection, Endpoint) -> Unit
) {
    private val request = LatestRequest(scope)

    /** The place last chosen as destination from a hit or the place view, with its details, for "Ort ansehen". */
    var chosen: Place? = null

    fun cancel() = request.cancel()

    /**
     * A named place tapped on the map opens the place view at once with what the map knows, its name; the own search is
     * then asked for its kind, address, opening hours and contact. Without an answer the view stays with the name.
     */
    fun showMapPlace(name: String, point: MapPoint) {
        search.cancel()
        val current = state.value
        // Back from the place returns to the search shown or last closed before the tap, with its hits.
        val view = PlaceView(
            Place(name, null, null, point),
            current.selection,
            loading = name.trim().length in LOOKUP_NAME_LENGTH,
            tapped = true,
            returnTo = current.search?.takeIf { it.places != null } ?: search.closed
        )
        state.value = current.copy(search = null, searchOpen = false, placeView = view)
        if (!view.loading) return
        request.launch({ service().place(name.trim(), point) }) { result ->
            val shown = state.value.placeView?.takeIf { it.place.point == point } ?: return@launch
            state.value = state.value.copy(placeView = shown.copy(place = result.getOrNull() ?: shown.place, loading = false))
        }
    }

    /** The place view's main button: the place becomes the start or destination it was opened for, or the planning returns. */
    fun usePlace() {
        val view = state.value.placeView ?: return
        if (view.planned) return close()
        if (view.target == PointSelection.DESTINATION) chosen = view.place
        use(view.target, view.place.endpoint())
    }

    /**
     * "Ort ansehen" in the planning: the destination's place view, with all it was chosen with. A saved destination brings
     * its name, opening hours and kind; the own search is then asked for the rest, as for a place tapped on the map.
     */
    fun showDestinationPlace() {
        val current = state.value
        val destination = current.destination?.takeIf { it.placeLike } ?: return
        val label = destination.label ?: return
        search.cancel()
        val known = chosen?.takeIf { it.point == destination.point && it.name == label }
        val place = known ?: Place(
            label,
            null,
            destination.detail,
            destination.point,
            destination.station,
            destination.hours?.let { PlaceDetails(openingHours = it) }
        )
        val loading = known == null && label.trim().length in LOOKUP_NAME_LENGTH
        state.value = current.copy(
            search = null,
            placeView = PlaceView(place, PointSelection.DESTINATION, loading = loading, tapped = true, planned = true)
        )
        if (loading) lookUp(label.trim(), destination.point)
    }

    private fun lookUp(name: String, point: MapPoint) {
        request.launch({ service().place(name, point) }) { result ->
            val shown = state.value.placeView?.takeIf { it.planned && it.place.point == point } ?: return@launch
            val found = result.getOrNull()
            if (found != null) chosen = found
            state.value = state.value.copy(placeView = shown.copy(place = found ?: shown.place, loading = false))
        }
    }

    /** Back to the map or the planning it was opened from. */
    fun close() {
        request.cancel()
        state.value = state.value.copy(placeView = null, search = state.value.placeView?.returnTo ?: state.value.search)
    }
}

/** Names the search can look a place up by. */
private val LOOKUP_NAME_LENGTH = 2..200
