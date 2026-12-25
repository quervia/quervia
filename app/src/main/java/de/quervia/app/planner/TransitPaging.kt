package de.quervia.app.planner

import de.quervia.app.data.MAINTENANCE
import de.quervia.app.data.PlanningService
import de.quervia.app.transit.LiveRides
import de.quervia.app.transit.PageDirection
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.TravelMode
import de.quervia.app.transit.atMostThreeRunning
import de.quervia.app.transit.pageTime
import de.quervia.app.transit.withPage
import java.time.ZonedDateTime
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * "Früher" / "Später": adds up to three earlier or later connections to the shown ones; the open one stays open and the
 * day marks still refer to the chosen time. It shares the transit search's request, so a new search drops a pending page
 * and a page drops nothing but its own predecessor.
 */
internal class TransitPaging(
    private val state: MutableStateFlow<PlannerState>,
    private val service: () -> PlanningService,
    private val request: LatestRequest,
    private val rides: LiveRides,
    /** Maintenance ends with a data switch; the shown data stand must follow it. */
    private val refreshStatus: () -> Unit
) {
    fun loadMore(direction: PageDirection) {
        val current = state.value
        val page = current.pageSearch(direction) ?: return
        state.value = current.copy(paging = direction, pageNotice = null)
        request.launch({ page.ask(service()) }) { result ->
            val now = state.value
            // Anything that cleared the connections meanwhile also dropped the page.
            if (now.connections == null) {
                state.value = now.copy(paging = null)
                return@launch
            }
            result.fold(
                { page ->
                    // The page may tell something new of the rides already shown.
                    val heard = rides.hear(page)
                    state.value = now.withLive(rides).withPage(direction, heard)
                },
                { error ->
                    val problem = error.problem("Weitere Verbindungen konnten nicht geladen werden. Bitte erneut versuchen.")
                    state.value = now.withPageFailed(direction, if (now.isNoConnection(problem)) null else problem.message)
                    if (problem.message == MAINTENANCE) refreshStatus()
                }
            )
        }
    }
}

private class PageSearch(val from: Endpoint, val to: Endpoint, val at: ZonedDateTime, val arriveBy: Boolean, val regionalOnly: Boolean) {
    suspend fun ask(service: PlanningService) = service.transitConnections(from, to, at, arriveBy, regionalOnly)
}

/** A page is asked only while the connections are shown and nothing else is being searched. */
private fun PlannerState.pageSearch(direction: PageDirection): PageSearch? {
    val shown = connections.takeIf { mode == TravelMode.TRANSIT && !loading && paging == null }
    val (at, arriveBy) = shown?.pageTime(direction) ?: return null
    return if (start == null || destination == null) null else PageSearch(start, destination, at, arriveBy, regionalOnly)
}

/** The answered page merged into the shown connections. */
internal fun PlannerState.withPage(direction: PageDirection, page: List<TransitConnection>): PlannerState {
    val listed = connections ?: return copy(paging = null)
    val merged = listed.withPage(page.atMostThreeRunning())
    val stillOpen = if (expanded == SUGGESTION || expanded == RENTAL_SUGGESTION) {
        expanded
    } else {
        openConnection?.let { merged.indexOf(it).takeIf { index -> index >= 0 } }
    }
    val paged = copy(
        connections = merged,
        expanded = stillOpen,
        paging = null,
        pageNotice = if (merged.size == listed.size) PageNotice(direction, noMore(direction)) else null
    )
    // A faster connection on the new page can retire the suggestion; then nothing stays open.
    return if (paged.expanded?.let(paged::connectionAt) == null) paged.copy(expanded = null) else paged
}

/** A failed page says why, or that there is nothing more when the service found no connection. */
internal fun PlannerState.withPageFailed(direction: PageDirection, message: String?) =
    copy(paging = null, pageNotice = PageNotice(direction, message ?: noMore(direction)))

private fun noMore(direction: PageDirection) =
    if (direction == PageDirection.EARLIER) "Keine früheren Verbindungen gefunden." else "Keine späteren Verbindungen gefunden."
