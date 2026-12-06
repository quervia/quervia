package de.quervia.app.planner

import de.quervia.app.data.MapPoint
import de.quervia.app.data.PlanningService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * The search for a start or destination: hits while typing and on request, the newest request's answer only, and the hits
 * closed last, so a place tapped on the map can return to them.
 */
internal class PlaceSearch(
    private val state: MutableStateFlow<PlannerState>,
    private val service: () -> PlanningService,
    scope: CoroutineScope,
    /** Searching a start by hand replaces a pending location request instead of racing it. */
    private val cancelLocating: () -> Unit,
    private val cancelLookup: () -> Unit
) {
    private val request = LatestRequest(scope)

    /** The hits closed last by back, while the field still names their search; a place tapped on the map returns to them. */
    var closed: SearchState? = null
        private set

    fun forget() {
        closed = null
    }

    /** Where the map was last left; ranks nearby places first when there is neither a start nor a known position. */
    var mapCenter: MapPoint? = null

    fun cancel() = request.cancel()

    fun search(target: PointSelection, query: String) = find(target, query, pauseMillis = 0)

    /** While typing; the pause lets a fast typist send one request per break instead of one per letter. */
    fun suggest(target: PointSelection, query: String) {
        if (query.trim().length >= SUGGEST_FROM) {
            find(target, query, SUGGEST_PAUSE_MILLIS)
        } else if (state.value.search?.target == target) {
            dismiss(keep = false)
        }
    }

    fun retry() {
        state.value.search?.let { search(it.target, it.query) }
    }

    /** [keep]: the field still names this search (back closed the list), so a place tapped on the map can return to it. */
    fun dismiss(keep: Boolean = true) {
        request.cancel()
        cancelLookup()
        // Closed again while no hits show (back closed them, the field kept its focus and showed the saved destinations): the field
        // still names the earlier search, so its hits stay remembered.
        closed = if (keep) state.value.search?.takeIf { it.places != null } ?: closed else null
        state.value = state.value.copy(search = null, placeView = null)
    }

    private fun find(target: PointSelection, query: String, pauseMillis: Long) {
        val text = query.trim()
        if (text.length < 2) return
        closed = null
        val current = state.value
        // Hits already shown stay; a pending suggestion is replaced, so pressing search never waits for the typing pause.
        if (current.search?.shows(target, text) == true) {
            if (current.placeView != null) state.value = current.copy(placeView = null)
            return
        }
        val locating = if (target == PointSelection.START) {
            cancelLocating()
            false
        } else {
            current.locating
        }
        val shown = current.search?.takeIf { it.target == target }?.places
        state.value = current.copy(
            selection = target,
            search = SearchState(target, text, loading = true, places = shown),
            locating = locating,
            placeView = null
        )
        val near = current.start?.point ?: current.position?.point ?: mapCenter
        request.launch({
            delay(pauseMillis)
            service().search(text, near)
        }) { result ->
            val search = result.fold(
                { SearchState(target, text, places = it) },
                { SearchState(target, text, error = it.problem("Die Suche konnte nicht geladen werden. Bitte erneut versuchen.")) }
            )
            state.value = state.value.copy(search = search)
        }
    }

    private fun SearchState.shows(target: PointSelection, text: String) =
        this.target == target && query == text && !loading && error == null
}

/** Typed letters from which hits are suggested, on the phone and in the car. */
internal const val SUGGEST_FROM = 3
private const val SUGGEST_PAUSE_MILLIS = 300L
