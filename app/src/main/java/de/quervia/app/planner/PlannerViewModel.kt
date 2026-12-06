package de.quervia.app.planner

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import de.quervia.app.data.AREA_ACCURACY_METERS
import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.DataStatus
import de.quervia.app.data.DestinationStore
import de.quervia.app.data.LocationAccess
import de.quervia.app.data.LocationOutcome
import de.quervia.app.data.LocationSource
import de.quervia.app.data.MAINTENANCE
import de.quervia.app.data.MapPoint
import de.quervia.app.data.MemoryDestinationStore
import de.quervia.app.data.MemoryTransitPreferences
import de.quervia.app.data.NO_CONNECTION
import de.quervia.app.data.NO_REGIONAL_CONNECTION
import de.quervia.app.data.Place
import de.quervia.app.data.PlaceDetails
import de.quervia.app.data.PlanningException
import de.quervia.app.data.PlanningProblem
import de.quervia.app.data.PlanningService
import de.quervia.app.data.Recovery
import de.quervia.app.data.SavedDestinations
import de.quervia.app.data.SharedRoute
import de.quervia.app.data.TransitPreferences
import de.quervia.app.data.UnknownLocation
import de.quervia.app.data.isOwnPosition
import de.quervia.app.data.label
import de.quervia.app.guidance.Navigation
import de.quervia.app.guidance.NavigationSession
import de.quervia.app.guidance.Pace
import de.quervia.app.guidance.goneRide
import de.quervia.app.place.placeLike
import de.quervia.app.transit.LineColors
import de.quervia.app.transit.PageDirection
import de.quervia.app.transit.PlanningZone
import de.quervia.app.transit.TimeKind
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.TransitTime
import de.quervia.app.transit.TravelMode
import de.quervia.app.transit.atMostThreeRunning
import de.quervia.app.transit.departureNow
import de.quervia.app.transit.fasterBikeAndRide
import de.quervia.app.transit.label
import de.quervia.app.transit.lineColors
import de.quervia.app.transit.mapStops
import de.quervia.app.transit.pageTime
import de.quervia.app.transit.planned
import de.quervia.app.transit.planningTime
import de.quervia.app.transit.quickestBikeAndRide
import de.quervia.app.transit.quickestRental
import de.quervia.app.transit.withPage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal enum class PointSelection { START, DESTINATION }

/**
 * [station] comes from a search hit for a railway station; transit then starts or ends at its trains. [hours] is the place's
 * OSM opening_hours, kept so the planning can say when the destination is closed at arrival. [stop] names a transit stop
 * by its id in the timetable: a guided connection searched again from the stop the rider gets off at.
 */
internal data class Endpoint(
    val point: MapPoint,
    val label: String? = null,
    val station: Boolean = false,
    val hours: String? = null,
    val stop: String? = null,
    val detail: String? = null
)

/**
 * The place view: a search hit for the destination or a place tapped on the map, shown with what is known about it
 * before it becomes the start or destination of [target]. [loading] while the search is asked about a tapped place.
 */
/** [tapped]: opened from a place symbol on the map, which the user sees already; the map then stays where it is. */
/** [planned]: opened from the planning for its destination, so the main button returns to the planning. */
internal data class PlaceView(
    val place: Place,
    val target: PointSelection,
    val loading: Boolean = false,
    val tapped: Boolean = false,
    val planned: Boolean = false,
    val returnTo: SearchState? = null
)

/**
 * A request to move the map to [point]; [id] tells a repeated request for the same point apart.
 * The map reports it carried out with [PlannerViewModel.recentered], so a recreated map does not repeat it.
 * [zoom] null keeps a closer zoom, at least street level. A [start] view is dropped by a map the user already moved.
 */
/** A request to move the map to [point]; with [ring] the view shows the ring of five minutes on foot around it whole. */
internal data class Recenter(
    val point: MapPoint,
    val id: Int,
    val zoom: Double? = null,
    val start: Boolean = false,
    val ring: Boolean = false
)

internal data class SearchState(
    val target: PointSelection,
    val query: String,
    val loading: Boolean = false,
    val places: List<Place>? = null,
    val error: PlanningProblem? = null
)

/** Why "Früher" or "Später" added nothing; the shown connections stay. */
internal data class PageNotice(val direction: PageDirection, val text: String)

/** The bicycle or car route for the current start and destination: asked together with the other modes. */
internal data class RouteAnswer(val route: BicycleRoute? = null, val loading: Boolean = false, val error: PlanningProblem? = null)

/**
 * A stretch the map draws: dashed on the [street] (walking to a stop), else solid, in [line]'s colours or ink. A [cycled] street
 * stretch is drawn solid in ink like the bicycle route, as its piece of the line band is. A [gone] stretch, a ride gone for
 * sure in the guidance and all after it, is drawn as pale as on the band.
 */
internal data class MapLeg(
    val points: List<MapPoint>,
    val street: Boolean,
    val line: LineColors? = null,
    val cycled: Boolean = false,
    val gone: Boolean = false
)

/**
 * The stops of the drawn connection: where a ride is boarded or left, a white dot ringed in its line colour ([transfer] null),
 * or a transfer, a capsule from where one ride is left ([point]) to where the next is boarded ([transfer]).
 */
internal data class MapStop(val point: MapPoint, val line: LineColors? = null, val transfer: MapPoint? = null)

/**
 * The planning screen's main view. START: only the search and the map. SEARCH: the search as a list. PLACE: the place
 * view. CHOOSING: start and destination as fields, while one is missing. ROUTE: the bicycle or car route. CONNECTIONS: the list
 * of connections. TRIP: the chosen connection, in place of the list. While start or destination of a whole route are
 * changed, the route or the list stays below the fields: only the [PlannerState.bar] changes.
 */
internal enum class PlannerView { START, SEARCH, PLACE, CHOOSING, ROUTE, CONNECTIONS, TRIP }

/** The bar at the top edge: the start screen's search, the fields, the route's header, or the chosen trip's bar. */
internal enum class PlannerBar { SEARCH, FIELDS, HEADER, TRIP }

/** What the own position is asked for; [PlannerViewModel.request] carries it out or names the grants to ask for first. */
internal sealed interface LocationAction {
    /** "Mein Standort als Start", or the planning taking the own position by itself for a new destination. */
    data object Start : LocationAction

    /** The button that centers the map on the own position. */
    data object Center : LocationAction

    /** "Begleiten": the shown connection at [connection], or the bicycle or car route when null. */
    data class Guide(val connection: Int? = null) : LocationAction

    /** Kept while the permission dialog is open, which may outlive the process. */
    val key get() = when (this) {
        Start -> "start"
        Center -> "center"
        is Guide -> "guide:${connection ?: ""}"
    }

    companion object {
        fun of(key: String): LocationAction? = when {
            key == "start" -> Start
            key == "center" -> Center
            key.startsWith("guide:") -> Guide(key.removePrefix("guide:").toIntOrNull())
            else -> null
        }
    }
}

/** A grant Android asks the user for: the location (precise or approximate), and for a guidance its notification. */
internal enum class Grant { LOCATION, NOTIFICATIONS }

/** What back does, see [PlannerState.back]. */
internal enum class PlannerBack { CLOSE_TRIP, CLOSE_PLACE, CLOSE_SEARCH, STOP_EDITING, CLOSE_ROUTE }

internal data class PlannerState(
    val start: Endpoint? = null,
    val destination: Endpoint? = null,
    /** What a map tap or search sets; the destination first, because the start screen asks only "Wohin?". */
    val selection: PointSelection = PointSelection.DESTINATION,
    val search: SearchState? = null,
    val placeView: PlaceView? = null,
    /** The shown mode; all three are asked at once for a start and destination, so switching shows an answer at hand. */
    val mode: TravelMode = TravelMode.BICYCLE,
    val bicycle: RouteAnswer = RouteAnswer(),
    val car: RouteAnswer = RouteAnswer(),
    val connections: List<TransitConnection>? = null,
    /** The quickest running connection of the first page at the chosen time: the duration on the transit field. */
    val transitSeconds: Long? = null,
    val transitLoading: Boolean = false,
    val transitError: PlanningProblem? = null,
    val bikeAndRide: TransitConnection? = null,
    /** The quickest connection with a rental bicycle to or from the stops, if the service plans with them. */
    val rental: TransitConnection? = null,
    /** The Bike & Ride and rental requests on their way: the list holds a quiet row for each where its suggestion may appear. */
    val bikeAndRideLoading: Boolean = false,
    val rentalLoading: Boolean = false,
    /** False after "search again from here" during a guidance: the bicycle may already be parked at a stop. */
    val bicycleAtHand: Boolean = true,
    /** Chosen transit time; kept across mode switches and new points. */
    val time: TransitTime = TransitTime.Now,
    /** "Nur Nahverkehr": transit and the Bike & Ride suggestion without long-distance trains; kept across app starts. */
    val regionalOnly: Boolean = false,
    /** The instant [connections] were requested for: the reference day for "(+1)" marks. */
    val requestedAt: java.time.ZonedDateTime? = null,
    /** Index into [connections], or [SUGGESTION] or [RENTAL_SUGGESTION], of the connection opened as the chosen trip, if any. */
    val expanded: Int? = null,
    /** The connection last tapped in the list; the map strip keeps showing it after it is closed again. */
    val picked: TransitConnection? = null,
    /** Earlier or later connections being added to [connections]. */
    val paging: PageDirection? = null,
    val pageNotice: PageNotice? = null,
    val locating: Boolean = false,
    val locationNotice: String? = null,
    val saved: SavedDestinations = SavedDestinations(),
    val dataStatus: DataStatus? = null,
    val navigation: Navigation? = null,
    /** The own position while the app is in front and location is granted; it never leaves the device. */
    val position: LocationOutcome.Fix? = null,
    val recenter: Recenter? = null,
    /** The map opened on the city found for the IP address; its source is named under the planning (CC BY 4.0). */
    val roughStart: Boolean = false,
    /** The search as a list over the screen: opened by a field, kept while hits are shown, closed by back or by a choice. */
    val searchOpen: Boolean = false,
    /** Start and destination as fields, opened from the header; a new start or destination closes them again. */
    val editing: Boolean = false,
    /** Location is granted, precise or approximate: the own position is followed while the app is in front. */
    val locationGranted: Boolean = false
) {
    fun endpoint(target: PointSelection) = if (target == PointSelection.START) start else destination

    /** The bicycle or car route of the shown mode; none for transit. */
    val route get() = routeAnswer(mode)?.route

    /** Whether the shown mode's answer is on its way. */
    val loading get() = loading(mode)

    /** Why the shown mode has no answer. */
    val error get() = error(mode)

    fun routeAnswer(mode: TravelMode) = when (mode) {
        TravelMode.BICYCLE -> bicycle
        TravelMode.CAR -> car
        TravelMode.TRANSIT -> null
    }

    fun loading(mode: TravelMode) = routeAnswer(mode)?.loading ?: transitLoading

    fun error(mode: TravelMode) = if (mode == TravelMode.TRANSIT) transitError else routeAnswer(mode)?.error

    /** What the field for [mode] in the switch shows: the duration once its answer is there. */
    fun seconds(mode: TravelMode): Double? =
        routeAnswer(mode)?.route?.seconds ?: transitSeconds?.takeIf { mode == TravelMode.TRANSIT }?.toDouble()

    /** Start and destination are both chosen: the planning shows its header and the answers. */
    val complete get() = start != null && destination != null

    /** Nothing chosen yet: the screen shows only the search and the map. */
    val idle get() = start == null && destination == null

    /** The header names the route; the fields replace it while a point is missing or while the user changes one. */
    private val headerShown get() = complete && !editing

    /** Start and destination as fields: while a point is missing, or opened from the header. */
    private val fieldsShown get() = !idle && !headerShown

    /** What the planning screen shows now; [bar] and the rules below follow from it and from where the planning stands. */
    val view: PlannerView get() = when {
        placeView != null -> PlannerView.PLACE
        (searchOpen || search != null) && !headerShown -> PlannerView.SEARCH
        idle -> PlannerView.START
        !complete -> PlannerView.CHOOSING
        mode != TravelMode.TRANSIT -> PlannerView.ROUTE
        openConnection != null -> PlannerView.TRIP
        else -> PlannerView.CONNECTIONS
    }

    /** What stands at the top edge. On the start screen and over a place it is the search, else the planning's own. */
    val bar: PlannerBar get() = when (view) {
        PlannerView.PLACE, PlannerView.START -> PlannerBar.SEARCH
        PlannerView.SEARCH -> if (idle) PlannerBar.SEARCH else PlannerBar.FIELDS
        PlannerView.CHOOSING -> PlannerBar.FIELDS
        PlannerView.ROUTE, PlannerView.CONNECTIONS -> if (headerShown) PlannerBar.HEADER else PlannerBar.FIELDS
        PlannerView.TRIP -> PlannerBar.TRIP
    }

    /** Bus and train: a map strip above the list, or above the chosen trip. Bicycle and car: the map takes the height. */
    val listShown get() = view == PlannerView.CONNECTIONS || view == PlannerView.TRIP

    /** The chosen trip, shown in place of the list. */
    val trip get() = openConnection.takeIf { view == PlannerView.TRIP }

    /** The quick choices belong to the fields, but not to the search, which offers its own. */
    private val quickChoices get() = fieldsShown && view != PlannerView.SEARCH

    /** "Mein Standort als Start" beside the fields, unless the start is the own position already. */
    val locationChipShown get() = quickChoices && start?.isOwnPosition != true

    /** Saved destinations beside the fields, while the destination is missing. */
    val savedChipsShown get() = quickChoices && destination == null && (saved.favorites.isNotEmpty() || saved.recents.isNotEmpty())

    /** The row of quick choices beside the fields; none where it would be empty. */
    val chipsShown get() = locationChipShown || savedChipsShown

    /** On the start screen the saved destinations lie at the thumb, while there are any. */
    val savedRowShown get() = view == PlannerView.START && (saved.favorites.isNotEmpty() || saved.recents.isNotEmpty())

    /** The destination's place stays at hand in the planning, not in the chosen trip. */
    val placeLineShown get() = bar == PlannerBar.HEADER && destination?.placeLike == true

    /** The switch between bicycle, car and transit, while start or destination is chosen and no search, place or trip covers it. */
    val modeSwitchShown get() = when (view) {
        PlannerView.CHOOSING, PlannerView.ROUTE, PlannerView.CONNECTIONS -> true
        PlannerView.START, PlannerView.SEARCH, PlannerView.PLACE, PlannerView.TRIP -> false
    }

    /**
     * What back does now, the first that applies: the trip returns to the list, the place to where it was opened
     * from, the search closes, the fields return to the header, the route closes. Null: back leaves the app.
     */
    val back: PlannerBack? get() = when {
        view == PlannerView.TRIP -> PlannerBack.CLOSE_TRIP
        view == PlannerView.PLACE -> PlannerBack.CLOSE_PLACE
        view == PlannerView.SEARCH -> PlannerBack.CLOSE_SEARCH
        editing && complete -> PlannerBack.STOP_EDITING
        !idle -> PlannerBack.CLOSE_ROUTE
        else -> null
    }

    val suggestion get() = connections?.let { fasterBikeAndRide(it, bikeAndRide) }

    /** Offered beside the Bike & Ride suggestion, also without the own bicycle, while it is faster than every shown connection. */
    val rentalSuggestion get() = connections?.let { fasterBikeAndRide(it, rental) }

    /** Offered where the service can plan it, and always while it is on, so it can be switched off again. */
    val offersRegionalOnly get() = regionalOnly || dataStatus?.regionalOnly == true

    private val noConnection get() = if (regionalOnly) NO_REGIONAL_CONNECTION else NO_CONNECTION

    fun connectionAt(index: Int) = when (index) {
        SUGGESTION -> suggestion
        RENTAL_SUGGESTION -> rentalSuggestion
        else -> connections?.getOrNull(index)
    }

    val openConnection get() = expanded?.let(::connectionAt)

    /** The connection the map strip above the list draws: the opened one, else the one last tapped, else the first that runs. */
    val shownConnection get() = openConnection
        ?: picked?.takeIf { it in connections.orEmpty() || it == suggestion || it == rentalSuggestion }
        ?: connections?.firstOrNull { !it.cancelled }

    /**
     * What the map draws: the bicycle or car route, or the legs of the shown connection, walking and cycling to a stop marked
     * and each ride in its line colours.
     */
    val mapLegs: List<MapLeg> get() = when (mode) {
        TravelMode.BICYCLE, TravelMode.CAR -> (navigation?.route ?: route)?.let { listOf(MapLeg(it.points, street = false)) }.orEmpty()
        TravelMode.TRANSIT -> {
            // In the guidance, from a ride gone for sure on, as on the line band; the way before it stays as it is.
            val gone = navigation?.connection?.let { navigation.transit?.goneRide() }
            (navigation?.connection ?: shownConnection)?.legs?.mapIndexed { i, it ->
                MapLeg(
                    it.points,
                    street = it.onStreet,
                    line = if (it.onStreet) null else it.lineColors(),
                    cycled = it.cycling,
                    gone = gone != null && i >= gone
                )
            }.orEmpty()
        }
    }

    /** Where the drawn connection's rides are boarded and left, and its transfers; none for bicycle and car. */
    val mapStops: List<MapStop> get() =
        if (mode != TravelMode.TRANSIT) emptyList() else (navigation?.connection ?: shownConnection)?.mapStops().orEmpty()

    fun noConnectionProblem() = PlanningProblem(noConnection, Recovery.CHANGE_TIME)

    fun isNoConnection(problem: PlanningProblem) = problem.message == noConnection

    fun clearedResults() = clearedTransit().copy(bicycle = RouteAnswer(), car = RouteAnswer())

    /** Only the transit answer goes, e.g. for a new time: the bicycle and car routes still fit. */
    fun clearedTransit() = copy(
        connections = null, transitSeconds = null, transitLoading = false, transitError = null, bikeAndRide = null, rental = null,
        bikeAndRideLoading = false, rentalLoading = false, requestedAt = null, expanded = null, picked = null, paging = null,
        pageNotice = null
    )

    fun withRoute(mode: TravelMode, answer: RouteAnswer) = if (mode == TravelMode.CAR) copy(car = answer) else copy(bicycle = answer)
}

private class LatestRequest(private val scope: CoroutineScope) {
    private var job: Job? = null
    private var generation = 0

    fun cancel() {
        generation++
        job?.cancel()
    }

    fun <T> launch(work: suspend () -> T, deliver: (Result<T>) -> Unit) {
        cancel()
        val id = generation
        job = scope.launch {
            val result = try {
                Result.success(work())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Result.failure(error)
            }
            if (id == generation) deliver(result)
        }
    }
}

private fun Throwable.problem(fallback: String) = (this as? PlanningException)?.problem ?: PlanningProblem(fallback, Recovery.RETRY)

internal class PlannerViewModel(
    private var service: PlanningService,
    private val destinations: DestinationStore = MemoryDestinationStore(),
    private val navigation: NavigationSession = NavigationSession(),
    private val transitPreferences: TransitPreferences = MemoryTransitPreferences(),
    /** The one source of the own position; it never leaves the device. */
    private val location: LocationSource = UnknownLocation,
    /** Whether the app may show notifications, which a guidance needs for its running notification (Android 13 on). */
    private val notificationsAllowed: () -> Boolean = { true },
    /** Keeps the request waiting for the permission dialog across the process's death. */
    private val saved: SavedStateHandle = SavedStateHandle(),
    val now: () -> java.time.ZonedDateTime = ::departureNow
) : ViewModel() {
    private val mutableState = MutableStateFlow(
        PlannerState(
            saved = destinations.load(),
            regionalOnly = transitPreferences.regionalOnly(),
            locationGranted = location.access() != LocationAccess.NONE
        )
    )
    val state = mutableState.asStateFlow()
    private val bicycleRequest = LatestRequest(viewModelScope)
    private val carRequest = LatestRequest(viewModelScope)
    private val transitRequest = LatestRequest(viewModelScope)
    private val suggestionRequest = LatestRequest(viewModelScope)
    private val rentalRequest = LatestRequest(viewModelScope)
    private val searchRequest = LatestRequest(viewModelScope)
    private val locationRequest = LatestRequest(viewModelScope)
    private val statusRequest = LatestRequest(viewModelScope)
    private val positionRequest = LatestRequest(viewModelScope)
    private val placeRequest = LatestRequest(viewModelScope)
    private val roughRequest = LatestRequest(viewModelScope)

    init {
        refreshStatus()
        // A navigation may have started before this screen existed, e.g. when the app returns from the background.
        viewModelScope.launch { navigation.state.collect { mutableState.value = state.value.copy(navigation = it) } }
    }

    private fun refreshStatus() {
        statusRequest.launch({ service.dataStatus() }) { result -> mutableState.value = state.value.copy(dataStatus = result.getOrNull()) }
    }

    fun select(selection: PointSelection) {
        mutableState.value = mutableState.value.copy(selection = selection)
    }

    fun place(point: MapPoint) {
        searchRequest.cancel()
        placeRequest.cancel()
        val current = mutableState.value
        setEndpoint(current.selection, Endpoint(point), current.copy(search = null, placeView = null))
    }

    /**
     * A named place tapped on the map opens the place view at once with what the map knows, its name; the own search is
     * then asked for its kind, address, opening hours and contact. Without an answer the view stays with the name.
     */
    fun showMapPlace(name: String, point: MapPoint) {
        searchRequest.cancel()
        val current = state.value
        // Back from the place returns to the search shown or last closed before the tap, with its hits.
        val view = PlaceView(
            Place(name, null, null, point),
            current.selection,
            loading = name.trim().length in LOOKUP_NAME_LENGTH,
            tapped = true,
            returnTo = current.search?.takeIf { it.places != null } ?: closedSearch
        )
        mutableState.value = current.copy(search = null, searchOpen = false, placeView = view)
        if (!view.loading) return
        placeRequest.launch({ service.place(name.trim(), point) }) { result ->
            val shown = state.value.placeView?.takeIf { it.place.point == point } ?: return@launch
            mutableState.value = state.value.copy(placeView = shown.copy(place = result.getOrNull() ?: shown.place, loading = false))
        }
    }

    /** The place view's main button: the place becomes the start or destination it was opened for, or the planning returns. */
    fun usePlace() {
        val view = state.value.placeView ?: return
        if (view.planned) return closePlace()
        closedSearch = null
        searchRequest.cancel()
        placeRequest.cancel()
        if (view.target == PointSelection.DESTINATION) chosenPlace = view.place
        setEndpoint(view.target, view.place.endpoint(), state.value.copy(search = null, placeView = null))
    }

    /**
     * "Ort ansehen" in the planning: the destination's place view, with all it was chosen with. A saved destination brings
     * its name, opening hours and kind; the own search is then asked for the rest, as for a place tapped on the map.
     */
    fun showDestinationPlace() {
        val current = state.value
        val destination = current.destination?.takeIf { it.placeLike } ?: return
        val label = destination.label ?: return
        searchRequest.cancel()
        val known = chosenPlace?.takeIf { it.point == destination.point && it.name == label }
        val place = known ?: Place(
            label,
            null,
            destination.detail,
            destination.point,
            destination.station,
            destination.hours?.let { PlaceDetails(openingHours = it) }
        )
        val loading = known == null && label.trim().length in LOOKUP_NAME_LENGTH
        mutableState.value = current.copy(
            search = null,
            placeView = PlaceView(place, PointSelection.DESTINATION, loading = loading, tapped = true, planned = true)
        )
        if (!loading) return
        placeRequest.launch({ service.place(label.trim(), destination.point) }) { result ->
            val shown = state.value.placeView?.takeIf { it.planned && it.place.point == destination.point } ?: return@launch
            val found = result.getOrNull()
            if (found != null) chosenPlace = found
            mutableState.value = state.value.copy(placeView = shown.copy(place = found ?: shown.place, loading = false))
        }
    }

    /** The place last chosen as destination from a hit or the place view, with its details, for "Ort ansehen". */
    private var chosenPlace: Place? = null

    /** Back to the map or the planning it was opened from. */
    fun closePlace() {
        placeRequest.cancel()
        mutableState.value = state.value.copy(placeView = null, search = state.value.placeView?.returnTo ?: state.value.search)
    }

    /** The hits closed last by back, while the field still names their search; a place tapped on the map returns to them. */
    private var closedSearch: SearchState? = null

    fun search(target: PointSelection, query: String) = find(target, query, pauseMillis = 0)

    /** While typing; the pause lets a fast typist send one request per break instead of one per letter. */
    fun suggest(target: PointSelection, query: String) {
        if (query.trim().length >= SUGGEST_FROM) {
            find(target, query, SUGGEST_PAUSE_MILLIS)
        } else if (state.value.search?.target == target) {
            dismissSearch(keep = false)
        }
    }

    /** Where the map was last left; ranks nearby places first when there is neither a start nor a known position. */
    fun mapMoved(center: MapPoint) {
        mapCenter = center
    }

    private var mapCenter: MapPoint? = null

    private fun find(target: PointSelection, query: String, pauseMillis: Long) {
        val text = query.trim()
        if (text.length < 2) return
        closedSearch = null
        val current = state.value
        // Hits already shown stay; a pending suggestion is replaced, so pressing search never waits for the typing pause.
        if (current.search?.let { it.target == target && it.query == text && !it.loading && it.error == null } == true) {
            if (current.placeView != null) mutableState.value = current.copy(placeView = null)
            return
        }
        // Searching a start manually replaces a pending location request instead of racing it.
        val locating = if (target == PointSelection.START) {
            locationRequest.cancel()
            false
        } else {
            current.locating
        }
        val shown = current.search?.takeIf { it.target == target }?.places
        mutableState.value = current.copy(
            selection = target,
            search = SearchState(target, text, loading = true, places = shown),
            locating = locating,
            placeView = null
        )
        val near = current.start?.point ?: current.position?.point ?: mapCenter
        searchRequest.launch({
            delay(pauseMillis)
            service.search(text, near)
        }) { result ->
            val search = result.fold(
                { SearchState(target, text, places = it) },
                { SearchState(target, text, error = it.problem("Die Suche konnte nicht geladen werden. Bitte erneut versuchen.")) }
            )
            mutableState.value = state.value.copy(search = search)
        }
    }

    fun retrySearch() {
        state.value.search?.let { search(it.target, it.query) }
    }

    /** A field opens the search for [target] as a list over the screen. */
    fun openSearch(target: PointSelection) {
        mutableState.value = state.value.copy(searchOpen = true, selection = target)
    }

    /** Back or the arrow closes the search with its hits; [keep] as for [dismissSearch]. */
    fun closeSearch(keep: Boolean = true) {
        mutableState.value = state.value.copy(searchOpen = false)
        dismissSearch(keep)
    }

    /** The header opens start and destination as fields. */
    fun edit() {
        if (state.value.complete) mutableState.value = state.value.copy(editing = true)
    }

    /** Back from the fields to the header, start and destination as they are. */
    fun stopEditing() {
        mutableState.value = state.value.copy(editing = false)
    }

    /** Back, see [PlannerState.back]; false when there is nothing left to close and back leaves the app. */
    fun back(): Boolean {
        when (state.value.back ?: return false) {
            PlannerBack.CLOSE_TRIP -> closeConnection()
            PlannerBack.CLOSE_PLACE -> closePlace()
            PlannerBack.CLOSE_SEARCH -> closeSearch()
            PlannerBack.STOP_EDITING -> stopEditing()
            PlannerBack.CLOSE_ROUTE -> reset()
        }
        return true
    }

    /** [keep]: the field still names this search (back closed the list), so a place tapped on the map can return to it. */
    fun dismissSearch(keep: Boolean = true) {
        searchRequest.cancel()
        placeRequest.cancel()
        // Closed again while no hits show (back closed them, the field kept its focus and showed the saved destinations): the field
        // still names the earlier search, so its hits stay remembered.
        closedSearch = if (keep) state.value.search?.takeIf { it.places != null } ?: closedSearch else null
        mutableState.value = state.value.copy(search = null, placeView = null)
    }

    /**
     * A hit is taken at once, for the destination too: the planning answers right away. The place view opens from a place
     * tapped on the map, or from "Ort ansehen" in the planning.
     */
    fun choose(place: Place) {
        val target = state.value.search?.target ?: return
        closedSearch = null
        searchRequest.cancel()
        placeRequest.cancel()
        if (target == PointSelection.DESTINATION) chosenPlace = place
        setEndpoint(target, place.endpoint(), state.value.copy(search = null, placeView = null))
    }

    /** A saved destination is planned through the same path as a search hit; from the search for the start it becomes the start. */
    fun chooseSaved(endpoint: Endpoint, target: PointSelection = PointSelection.DESTINATION) {
        closedSearch = null
        searchRequest.cancel()
        placeRequest.cancel()
        setEndpoint(target, endpoint, state.value.copy(search = null, placeView = null))
    }

    /**
     * A route from a link, planned as if start and destination were chosen here: what was on screen goes, a running
     * navigation stays. Without a start the screen asks for one, or takes the own position once that is allowed.
     */
    fun openShared(route: SharedRoute) {
        reset()
        mutableState.value = state.value.copy(mode = route.mode, start = route.start)
        setEndpoint(PointSelection.DESTINATION, route.destination, state.value)
    }

    fun toggleFavorite() {
        val destination = state.value.destination ?: return
        updateSaved { if (it.isFavorite(destination)) it.withoutFavorite(destination) else it.withFavorite(destination) }
    }

    /** The star in the place view: the shown place becomes a favourite, or stops being one. */
    fun togglePlaceFavorite() {
        val place = state.value.placeView?.place?.endpoint() ?: return
        updateSaved { if (it.isFavorite(place)) it.withoutFavorite(place) else it.withFavorite(place) }
    }

    fun removeFavorite(endpoint: Endpoint) = updateSaved { it.withoutFavorite(endpoint) }

    fun clearRecents() = updateSaved { it.withoutRecents() }

    private fun updateSaved(change: (SavedDestinations) -> SavedDestinations) {
        val saved = change(state.value.saved)
        destinations.save(saved)
        mutableState.value = state.value.copy(saved = saved)
    }

    /**
     * Asks for the own position for [action]: with the grants it needs it is carried out at once and the answer is empty;
     * else it waits for [answered], and the answer names the grants the permission dialog is to ask for. Never asks by itself.
     */
    fun request(action: LocationAction): Set<Grant> {
        saved.remove<String>(PENDING_LOCATION)
        val missing = buildSet {
            if (location.access() == LocationAccess.NONE) add(Grant.LOCATION)
            if (action is LocationAction.Guide && !notificationsAllowed()) add(Grant.NOTIFICATIONS)
        }
        if (missing.isEmpty()) carryOut(action) else saved[PENDING_LOCATION] = action.key
        return missing
    }

    /**
     * The permission dialog was answered: the waiting request is carried out with the grant as it is now, since the dialog may have
     * asked for notifications only. Without one (the process came back without it) the own position is taken as start, as asked
     * most often.
     */
    fun answered() {
        val action = saved.get<String>(PENDING_LOCATION)?.let(LocationAction::of) ?: LocationAction.Start
        saved.remove<String>(PENDING_LOCATION)
        carryOut(action)
    }

    /** The grant can change in the system settings while the app is in the background; read again when it returns. */
    fun refreshAccess() {
        val granted = location.access() != LocationAccess.NONE
        if (granted != state.value.locationGranted) mutableState.value = state.value.copy(locationGranted = granted)
    }

    /** Follows the own position while the caller runs it, e.g. while the app is in front; never during a guidance, which has its own. */
    suspend fun followPosition() = location.fixes().collect(::positionChanged)

    private fun carryOut(action: LocationAction) {
        refreshAccess()
        val denied = location.access() == LocationAccess.NONE
        when {
            denied && action == LocationAction.Center -> positionUnavailable(LocationOutcome.Denied)
            denied -> locationUnavailable(LocationOutcome.Denied)
            action == LocationAction.Center -> centerOnPosition()
            action is LocationAction.Guide -> action.connection?.let(::startTransitGuidance) ?: startNavigation()
            else -> useLocation()
        }
    }

    /** [parked]: the start is where the guidance stopped, so the bicycle may stay parked and is not suggested. */
    private fun useLocation(parked: Boolean = false) {
        val current = state.value
        val search = if (current.search?.target == PointSelection.START) {
            searchRequest.cancel()
            null
        } else {
            current.search
        }
        mutableState.value = current.copy(locating = true, locationNotice = null, search = search)
        locationRequest.launch({ location.currentFix() }) { result ->
            when (val outcome = result.getOrElse { LocationOutcome.NoFix }) {
                is LocationOutcome.Fix -> setEndpoint(
                    PointSelection.START,
                    Endpoint(outcome.point, outcome.label()),
                    state.value.copy(position = outcome),
                    bicycleAtHand = !parked
                )
                else -> locationUnavailable(outcome)
            }
        }
    }

    private fun locationUnavailable(outcome: LocationOutcome) {
        locationRequest.cancel()
        val notice = when (outcome) {
            LocationOutcome.Disabled ->
                "Standort ist auf dem Gerät ausgeschaltet. Einschalten und erneut versuchen – " +
                    "oder Start suchen bzw. auf der Karte antippen."
            LocationOutcome.NoFix ->
                "Aktueller Standort gerade nicht ermittelbar. Erneut versuchen – oder Start suchen bzw. auf der Karte antippen."
            else ->
                "Standort nicht freigegeben. Start suchen oder auf der Karte antippen – die Planung funktioniert auch ohne Standort. " +
                    "Freigabe ist jederzeit in den Android-Einstellungen der App änderbar."
        }
        val current = state.value
        // Point the next map tap at the start only when there is no start yet; never redirect a pending destination choice.
        mutableState.value = current.copy(
            locating = false,
            locationNotice = notice,
            selection = if (current.start == null) PointSelection.START else current.selection
        )
    }

    /** Follows the shown bicycle or car route with continuous fixes until arrival or [stopNavigation]. */
    private fun startNavigation() {
        val current = state.value
        val route = current.route ?: return
        val destination = current.destination ?: return
        val car = current.mode == TravelMode.CAR
        navigation.start(route, destination.label, location, if (car) Pace.CAR else Pace.BICYCLE) { from ->
            if (car) service.carRoute(from, destination.point) else service.bicycleRoute(from, destination.point)
        }
        mutableState.value = current.copy(navigation = navigation.state.value)
    }

    /**
     * Accompanies one of the shown connections from here to its destination. When it no longer works, or when asked by hand, the
     * rest of the way is searched again to the same destination, on foot to the stops and with "Nur Nahverkehr" as chosen.
     */
    private fun startTransitGuidance(index: Int) {
        val current = state.value
        val connection = current.connectionAt(index)?.takeIf { !it.cancelled } ?: return
        val destination = current.destination ?: Endpoint(connection.legs.last().points.last())
        val regionalOnly = current.regionalOnly
        navigation.startTransit(connection, current.destination?.label, location, replan = { from ->
            service.transitConnections(
                Endpoint(from.point, from.stop?.name, stop = from.stop?.id),
                destination,
                from.time.atZone(PlanningZone),
                false,
                regionalOnly
            )
        }) { service.tripStatus(it) }
        mutableState.value = current.copy(navigation = navigation.state.value)
    }

    /** Searches the rest of the guided connection again from where the rider can change now. */
    fun replanTransit() = navigation.replanTransit()

    /** Follows a connection the last search during the guidance found. */
    fun adoptConnection(option: TransitConnection) = navigation.adopt(option)

    fun dismissReplan() = navigation.dismissReplan()

    /** Ends the guidance and opens the planning from the current position, departing now, e.g. when no new connection was found. */
    fun searchAgainFromHere() {
        stopNavigation()
        mutableState.value = state.value.copy(time = TransitTime.Now, mode = TravelMode.TRANSIT, bicycleAtHand = false)
        useLocation(parked = true)
    }

    fun stopNavigation() {
        navigation.stop()
        mutableState.value = state.value.copy(navigation = null)
    }

    /** Back to the search-only start screen; saved and recent destinations stay. */
    fun reset() {
        closedSearch = null
        cancelPlanning()
        searchRequest.cancel()
        locationRequest.cancel()
        placeRequest.cancel()
        mutableState.value = state.value.clearedResults().copy(
            start = null, destination = null, search = null, placeView = null, selection = PointSelection.DESTINATION, locating = false,
            locationNotice = null, bicycleAtHand = true, searchOpen = false, editing = false
        )
    }

    fun dismissLocationNotice() {
        mutableState.value = state.value.copy(locationNotice = null)
    }

    fun positionChanged(outcome: LocationOutcome) {
        val fix = outcome as? LocationOutcome.Fix
        mutableState.value = state.value.copy(position = fix)
        // The first fix is where the user is now; the last known position or the city before it were only stand-ins.
        if (fix != null && startView == StartView.OPEN) {
            roughRequest.cancel()
            val accuracy = fix.accuracyMeters?.takeIf { it.isFinite() } ?: 0f
            startAt(fix.point, if (fix.approximate || accuracy > AREA_ACCURACY_METERS) AREA_ZOOM else POSITION_ZOOM)
            startView = StartView.DONE
        }
    }

    /** Moves the map to the own position, asking for a single fix when none is known yet. */
    private fun centerOnPosition() {
        state.value.position?.let {
            center(it.point, ring = !it.approximate)
            return
        }
        positionRequest.launch({ location.currentFix() }) { result ->
            when (val outcome = result.getOrElse { LocationOutcome.NoFix }) {
                is LocationOutcome.Fix -> {
                    mutableState.value = state.value.copy(position = outcome)
                    center(outcome.point, ring = !outcome.approximate)
                }
                else -> positionUnavailable(outcome)
            }
        }
    }

    private fun positionUnavailable(outcome: LocationOutcome) {
        val notice = when (outcome) {
            LocationOutcome.Disabled -> "Standort ist auf dem Gerät ausgeschaltet. Nach dem Einschalten zeigt die Karte ihn als Punkt."
            LocationOutcome.NoFix -> "Aktueller Standort gerade nicht ermittelbar. Bitte gleich erneut versuchen."
            else ->
                "Standort nicht freigegeben. Die Karte zeigt ihn erst nach einer Freigabe, " +
                    "die in den Android-Einstellungen der App jederzeit änderbar ist."
        }
        mutableState.value = state.value.copy(position = null, locationNotice = notice)
    }

    /** Whether the map's first view may still follow where the user is; asked for once per screen. */
    private enum class StartView { NOT_ASKED, OPEN, DONE }
    private var startView = StartView.NOT_ASKED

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
        roughRequest.launch({ service.roughLocation() }) { result ->
            result.getOrNull()?.let { if (startView == StartView.OPEN) startAt(it, ROUGH_ZOOM, rough = true) }
        }
    }

    /** The user moved the map: from now on it stays where they put it. */
    fun mapTouched() {
        startView = StartView.DONE
        roughRequest.cancel()
    }

    private fun startAt(point: MapPoint, zoom: Double, rough: Boolean = false) {
        val current = state.value
        if (!current.idle || current.placeView != null || current.navigation != null) {
            mapTouched()
            return
        }
        mutableState.value = current.copy(
            recenter = Recenter(point, ++centerings, zoom, start = true, ring = zoom == POSITION_ZOOM),
            roughStart = current.roughStart || rough
        )
    }

    private var centerings = 0

    private fun center(point: MapPoint, ring: Boolean) {
        mutableState.value = state.value.copy(recenter = Recenter(point, ++centerings, ring = ring))
    }

    /** The map moved to the requested position; after a rotation or design change it must stay where the user left it. */
    fun recentered(id: Int) {
        if (state.value.recenter?.id == id) mutableState.value = state.value.copy(recenter = null)
    }

    fun configure(service: PlanningService) {
        this.service = service
        cancelPlanning()
        searchRequest.cancel()
        mutableState.value = state.value.clearedResults().copy(search = null, dataStatus = null)
        refreshStatus()
        plan()
    }

    /**
     * Switching only shows another answer: all three modes were asked for together, so nothing is asked again. The Bike & Ride
     * and rental suggestions belong to the transit list and are asked for once it is shown.
     */
    fun selectMode(mode: TravelMode) {
        if (mode == state.value.mode) return
        mutableState.value = state.value.copy(mode = mode)
        suggestAlternatives()
    }

    /** Start and destination swap places; the routes are asked for again, and neither becomes a recent destination. */
    fun swapEndpoints() {
        val current = state.value
        val start = current.start ?: return
        val destination = current.destination ?: return
        searchRequest.cancel()
        placeRequest.cancel()
        locationRequest.cancel()
        mutableState.value = current.clearedResults().copy(
            start = destination.copy(stop = null),
            destination = start.copy(stop = null),
            search = null,
            placeView = null,
            locating = false,
            searchOpen = false,
            editing = false
        )
        plan()
    }

    /**
     * Applies a choice from the time dialog. Returns an explanation instead when the local time does not exist or
     * exists twice in [PlanningZone]; then nothing changes and nothing is requested.
     */
    fun chooseTime(kind: TimeKind, local: java.time.LocalDateTime): String? {
        val time = when (kind) {
            TimeKind.NOW -> TransitTime.Now
            TimeKind.DEPART, TimeKind.ARRIVE -> {
                val at = try {
                    planningTime(local)
                } catch (error: PlanningException) {
                    return error.userMessage
                }
                if (kind == TimeKind.DEPART) TransitTime.DepartAt(at) else TransitTime.ArriveBy(at)
            }
        }
        setTime(time)
        return null
    }

    /** A new time keeps start and destination and asks only transit again; old connections disappear at once and a late answer is dropped. */
    fun setTime(time: TransitTime) {
        mutableState.value = state.value.copy(time = time)
        if (state.value.complete) ask(TravelMode.TRANSIT)
    }

    /** Like a new time: the shown connections were found with the other setting, so they go and the search runs again. */
    fun setRegionalOnly(regionalOnly: Boolean) {
        val current = state.value
        if (current.regionalOnly == regionalOnly) return
        transitPreferences.saveRegionalOnly(regionalOnly)
        mutableState.value = current.copy(regionalOnly = regionalOnly)
        if (current.complete) ask(TravelMode.TRANSIT)
    }

    /** Opens exactly one connection as the view of the chosen trip; tapping the open one closes it. */
    fun toggleConnection(index: Int) {
        val current = state.value
        if (current.connectionAt(index) == null) return
        // From the list below the fields the trip opens with its own bar; back from it finds the header.
        mutableState.value = current.copy(
            expanded = if (current.expanded == index) null else index,
            picked = current.connectionAt(index),
            editing = false
        )
    }

    /** Back from the chosen trip to the list; the map strip keeps drawing that connection. */
    fun closeConnection() {
        val current = state.value
        if (current.expanded != null) mutableState.value = current.copy(expanded = null)
    }

    /** Asks all three modes at once for the chosen start and destination; each answer arrives on its own. */
    fun plan() {
        if (!state.value.complete) return
        // The shown mode first, so its answer is not queued behind the others.
        val mode = state.value.mode
        (listOf(mode) + TravelMode.entries.filter { it != mode }).forEach(::ask)
    }

    /** "Erneut versuchen" and "Route neu berechnen" / "Verbindungen aktualisieren": only the shown mode is asked again. */
    fun retry() {
        if (state.value.complete) ask(state.value.mode)
    }

    private fun cancelPlanning() {
        bicycleRequest.cancel()
        carRequest.cancel()
        transitRequest.cancel()
        suggestionRequest.cancel()
        rentalRequest.cancel()
        suggestionsAsked = false
    }

    /** Whether the Bike & Ride and rental suggestions were asked for the shown connections. */
    private var suggestionsAsked = false

    private fun ask(mode: TravelMode) {
        val current = state.value
        val from = current.start ?: return
        val to = current.destination ?: return
        val start = from.point
        val destination = to.point
        when (mode) {
            TravelMode.BICYCLE, TravelMode.CAR -> {
                val car = mode == TravelMode.CAR
                mutableState.value = current.withRoute(mode, RouteAnswer(loading = true))
                (if (car) carRequest else bicycleRequest).launch({
                    if (car) service.carRoute(start, destination) else service.bicycleRoute(start, destination)
                }) { result ->
                    result.fold(
                        { mutableState.value = state.value.withRoute(mode, RouteAnswer(route = it)) },
                        { failed(mode, it.problem("Die Route konnte nicht geladen werden. Bitte erneut versuchen.")) }
                    )
                }
            }
            TravelMode.TRANSIT -> {
                suggestionRequest.cancel()
                rentalRequest.cancel()
                suggestionsAsked = false
                // "Abfahrt jetzt": the departure time is taken when the request is made.
                val at = current.time.planned ?: now().withZoneSameInstant(PlanningZone)
                val arriveBy = current.time is TransitTime.ArriveBy
                val regionalOnly = current.regionalOnly
                mutableState.value = current.clearedTransit().copy(transitLoading = true)
                transitRequest.launch({ service.transitConnections(from, to, at, arriveBy, regionalOnly) }) { result ->
                    result.fold(
                        { connections ->
                            if (connections.isEmpty()) {
                                failed(TravelMode.TRANSIT, current.noConnectionProblem())
                            } else {
                                val shown = connections.atMostThreeRunning()
                                mutableState.value = state.value.copy(
                                    connections = shown,
                                    transitSeconds = shown.filterNot { it.cancelled }.minOfOrNull { it.seconds },
                                    requestedAt = at,
                                    transitLoading = false
                                )
                                suggestAlternatives()
                            }
                        },
                        {
                            failed(
                                TravelMode.TRANSIT,
                                it.problem("Die Verbindungen konnten nicht geladen werden. Bitte erneut versuchen.")
                            )
                        }
                    )
                }
            }
        }
    }

    /**
     * Bike & Ride and the rental bicycle are asked once for the shown connections, and only while the transit list is shown: the
     * answers for the other modes never trigger them.
     */
    private fun suggestAlternatives() {
        val current = state.value
        if (suggestionsAsked || current.mode != TravelMode.TRANSIT || current.connections == null) return
        val from = current.start ?: return
        val to = current.destination ?: return
        val at = current.requestedAt ?: return
        suggestionsAsked = true
        val arriveBy = current.time is TransitTime.ArriveBy
        if (current.bicycleAtHand) suggestBikeAndRide(from, to, at, arriveBy, current.regionalOnly)
        if (current.dataStatus?.rental == true) suggestRental(from, to, at, arriveBy, current.regionalOnly)
    }

    /**
     * "Früher" / "Später": adds up to three earlier or later connections to the shown ones; the open one stays open and the
     * day marks still refer to the chosen time. Anything that clears the results also drops a pending page.
     */
    fun loadMore(direction: PageDirection) {
        val current = state.value
        val shown = current.connections ?: return
        if (current.mode != TravelMode.TRANSIT || current.loading || current.paging != null) return
        val from = current.start ?: return
        val to = current.destination ?: return
        val (at, arriveBy) = shown.pageTime(direction) ?: return
        mutableState.value = current.copy(paging = direction, pageNotice = null)
        transitRequest.launch({ service.transitConnections(from, to, at, arriveBy, current.regionalOnly) }) { result ->
            val now = state.value
            val listed = now.connections
            if (listed == null) {
                mutableState.value = now.copy(paging = null)
                return@launch
            }
            val none =
                if (direction == PageDirection.EARLIER) "Keine früheren Verbindungen gefunden." else "Keine späteren Verbindungen gefunden."
            result.fold(
                { page ->
                    val merged = listed.withPage(page.atMostThreeRunning())
                    val opened = now.openConnection
                    val expanded = if (now.expanded == SUGGESTION || now.expanded == RENTAL_SUGGESTION) {
                        now.expanded
                    } else {
                        opened?.let { merged.indexOf(it).takeIf { index -> index >= 0 } }
                    }
                    val paged = now.copy(
                        connections = merged,
                        expanded = expanded,
                        paging = null,
                        pageNotice = if (merged.size == listed.size) PageNotice(direction, none) else null
                    )
                    // A faster connection on the new page can retire the suggestion; then nothing stays open.
                    mutableState.value = if (paged.openConnection == null) paged.copy(expanded = null) else paged
                },
                { error ->
                    val problem = error.problem("Weitere Verbindungen konnten nicht geladen werden. Bitte erneut versuchen.")
                    mutableState.value = now.copy(
                        paging = null,
                        pageNotice = PageNotice(direction, if (now.isNoConnection(problem)) none else problem.message)
                    )
                    if (problem.message == MAINTENANCE) refreshStatus()
                }
            )
        }
    }

    /**
     * Asked only after the connections arrived, so the suggestion never takes the gateway's last transit token from them.
     * Any refusal, also "cycling is faster" or a rate limit, just leaves it out.
     */
    private fun suggestBikeAndRide(from: Endpoint, to: Endpoint, at: java.time.ZonedDateTime, arriveBy: Boolean, regionalOnly: Boolean) {
        mutableState.value = state.value.copy(bikeAndRideLoading = true)
        suggestionRequest.launch({ service.bikeAndRideConnections(from, to, at, arriveBy, regionalOnly) }) { result ->
            mutableState.value = state.value.copy(bikeAndRide = result.getOrNull()?.quickestBikeAndRide(), bikeAndRideLoading = false)
        }
    }

    /** Like the Bike & Ride suggestion: asked after the connections, and any refusal just leaves it out. */
    private fun suggestRental(from: Endpoint, to: Endpoint, at: java.time.ZonedDateTime, arriveBy: Boolean, regionalOnly: Boolean) {
        mutableState.value = state.value.copy(rentalLoading = true)
        rentalRequest.launch({ service.rentalConnections(from, to, at, arriveBy, regionalOnly) }) { result ->
            mutableState.value = state.value.copy(rental = result.getOrNull()?.quickestRental(), rentalLoading = false)
        }
    }

    /** A point outside the data of the shown mode is pre-selected, so the next search or map tap replaces exactly that point. */
    private fun failed(mode: TravelMode, problem: PlanningProblem) {
        val current = state.value
        val selection = when (problem.recovery) {
            Recovery.CHANGE_START -> PointSelection.START
            Recovery.CHANGE_DESTINATION -> PointSelection.DESTINATION
            else -> null
        }?.takeIf { mode == current.mode } ?: current.selection
        val answered = if (mode == TravelMode.TRANSIT) {
            current.copy(transitLoading = false, transitError = problem)
        } else {
            current.withRoute(mode, RouteAnswer(error = problem))
        }
        mutableState.value = answered.copy(selection = selection)
        // Maintenance ends with a data switch; the shown data stand must follow it.
        if (problem.message == MAINTENANCE) refreshStatus()
    }

    private fun setEndpoint(target: PointSelection, endpoint: Endpoint, current: PlannerState, bicycleAtHand: Boolean = true) {
        cancelPlanning()
        // A new start or destination closes the search and the fields: the planning answers at once.
        val cleared = current.clearedResults().copy(searchOpen = false, editing = false)
        mutableState.value = if (target == PointSelection.START) {
            // A manual start always wins over a location fix that is still pending.
            locationRequest.cancel()
            cleared.copy(
                start = endpoint,
                selection = PointSelection.DESTINATION,
                locating = false,
                locationNotice = null,
                bicycleAtHand = bicycleAtHand
            )
        } else {
            val saved = cleared.saved.withRecent(endpoint)
            destinations.save(saved)
            cleared.copy(
                destination = endpoint,
                saved = saved,
                bicycleAtHand = bicycleAtHand,
                selection = if (current.start == null) PointSelection.START else PointSelection.DESTINATION
            )
        }
        plan()
        // As in the mock-up the route starts at "Mein Standort", but only once the user has granted location before: a destination
        // never opens the permission dialog by itself. After plan(): a fix known at once sets the start and plans right away, and
        // the planning must not be asked a second time behind it.
        val chosen = state.value
        val destinationWithoutStart = target == PointSelection.DESTINATION && chosen.start == null && !chosen.locating
        if (destinationWithoutStart && location.access() != LocationAccess.NONE) useLocation()
    }
}

/** [PlannerState.expanded] and the guided connection when it is the Bike & Ride suggestion. */
internal const val SUGGESTION = -1

/** The same for the suggestion with a rental bicycle. */
internal const val RENTAL_SUGGESTION = -2

/** The [LocationAction] waiting for the permission dialog, by its key. */
private const val PENDING_LOCATION = "pendingLocation"

internal const val SUGGEST_FROM = 3

/** Names the search can look a place up by. */
private val LOOKUP_NAME_LENGTH = 2..200
private const val SUGGEST_PAUSE_MILLIS = 300L

/** How old the device's last position may be to open the map there until the first fix comes. */
private const val START_VIEW_LAST_KNOWN_MS = 24 * 60 * 60_000L

/** Streets around a precise position, like the button that centers on it. */
private const val POSITION_ZOOM = 15.0

/** The part of town an approximate position covers. */
private const val AREA_ZOOM = 13.0

/** The city and its surroundings: an IP address seldom says more, and is sometimes a city off. */
private const val ROUGH_ZOOM = 11.0
