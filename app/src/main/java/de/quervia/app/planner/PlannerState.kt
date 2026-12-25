package de.quervia.app.planner

import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.DataStatus
import de.quervia.app.data.LocationOutcome
import de.quervia.app.data.MapPoint
import de.quervia.app.data.NO_CONNECTION
import de.quervia.app.data.NO_REGIONAL_CONNECTION
import de.quervia.app.data.Place
import de.quervia.app.data.PlanningException
import de.quervia.app.data.PlanningProblem
import de.quervia.app.data.Recovery
import de.quervia.app.data.SavedDestinations
import de.quervia.app.data.isOwnPosition
import de.quervia.app.guidance.Navigation
import de.quervia.app.guidance.routeArrival
import de.quervia.app.place.placeLike
import de.quervia.app.transit.LineColors
import de.quervia.app.transit.PageDirection
import de.quervia.app.transit.StopDepartures
import de.quervia.app.transit.StopLine
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.TransitTime
import de.quervia.app.transit.TravelMode
import de.quervia.app.transit.fasterBikeAndRide
import de.quervia.app.transit.mapStops
import de.quervia.app.transit.planned
import java.time.Instant
import java.time.ZonedDateTime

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
    val returnTo: SearchState? = null,
    /** A stop tapped on the map: its lines and next departures as last asked; null for any other place. */
    val board: StopBoard? = null,
    /** The place this stop was opened from as its nearest; back returns to it. */
    val from: PlaceView? = null
)

/** What the stop view knows of a stop's departures: still asked, [Shown], or [Failed] with the lines known before. */
internal sealed interface StopBoard {
    data object Loading : StopBoard

    data class Shown(val departures: StopDepartures) : StopBoard

    data class Failed(val lines: List<StopLine>) : StopBoard
}

/**
 * A request to move the map to [point]; [id] tells a repeated request for the same point apart.
 * The map reports it carried out with [PlannerViewModel.recentered], so a recreated map does not repeat it.
 * [zoom] null keeps a closer zoom, at least street level. A [start] view is dropped by a map the user already moved.
 */
/** A request to move the map to [point]; with [walk] the view shows five minutes on foot around it whole. */
internal data class Recenter(
    val point: MapPoint,
    val id: Int,
    val zoom: Double? = null,
    val start: Boolean = false,
    val walk: Boolean = false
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

/** The route on the street for the current start and destination: asked together with the other modes. */
internal data class RouteAnswer(val route: BicycleRoute? = null, val loading: Boolean = false, val error: PlanningProblem? = null)

/**
 * A stretch the map draws in its [look]: on the [street] (walking or cycling to a stop) or a ride in [line]'s colours. A [cycled]
 * street stretch is drawn in ink like the bicycle route, as its piece of the line band is.
 */
internal data class MapLeg(
    val points: List<MapPoint>,
    val street: Boolean,
    val line: LineColors? = null,
    val cycled: Boolean = false,
    val look: RouteLook = when {
        cycled -> RouteLook.BIKE
        street -> RouteLook.WALK
        line == null -> RouteLook.BIKE
        else -> RouteLook.RIDE
    }
)

/**
 * The stops of the drawn connection: where a ride is boarded or left, a white dot ringed in its line colour ([transfer] null),
 * or a transfer from where one ride is left ([point], in [line]) to where the next is boarded ([transfer]). The map draws a
 * transfer as a capsule while both stops read as one place, else as the two stops' own dots.
 */
internal data class MapStop(
    val point: MapPoint,
    val line: LineColors? = null,
    val transfer: MapStop? = null,
    /** A stop of a cancelled ride or one out of reach: its ring is grey like the ride. */
    val ridden: Boolean = false,
    /** A stop the ride only passes, smaller than where it is boarded or left. */
    val passed: Boolean = false
)

/**
 * The planning screen's main view. START: only the search and the map. SEARCH: the search as a list. PLACE: the place
 * view. CHOOSING: start and destination as fields, while one is missing. ROUTE: the bicycle, walking or car route. CONNECTIONS: the list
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

    /** "Begleiten": the shown connection at [connection], or the route on the street when null. */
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
internal enum class PlannerBack { CLOSE_ABOUT, CLOSE_TRIP, CLOSE_PLACE, CLOSE_SEARCH, STOP_EDITING, CLOSE_ROUTE }

internal data class PlannerState(
    val start: Endpoint? = null,
    val destination: Endpoint? = null,
    /** What a map tap or search sets; the destination first, because the start screen asks only "Wohin?". */
    val selection: PointSelection = PointSelection.DESTINATION,
    val search: SearchState? = null,
    val placeView: PlaceView? = null,
    /** The shown mode; all the switch offers are asked at once for a start and destination, so switching shows an answer at hand. */
    val mode: TravelMode = TravelMode.BICYCLE,
    val bicycle: RouteAnswer = RouteAnswer(),
    val car: RouteAnswer = RouteAnswer(),
    val walk: RouteAnswer = RouteAnswer(),
    val connections: List<TransitConnection>? = null,
    /**
     * The quickest running connection of the first page at the chosen time: its duration stands on the transit field, its row is
     * marked in the list and the map above the list draws it. Earlier and later pages leave it.
     */
    val fieldConnection: TransitConnection? = null,
    val transitLoading: Boolean = false,
    val transitError: PlanningProblem? = null,
    val bikeAndRide: TransitConnection? = null,
    /** The quickest connection with a rental bicycle to or from the stops, if the service plans with them. */
    val rental: TransitConnection? = null,
    /** Requests still in flight, independent of paging and opening an ordinary connection. */
    val bikeAndRideLoading: Boolean = false,
    val rentalLoading: Boolean = false,
    /** False after "search again from here" during a guidance: the bicycle may already be parked at a stop. */
    val bicycleAtHand: Boolean = true,
    /** Chosen transit time; kept across mode switches and new points. */
    val time: TransitTime = TransitTime.Now,
    /** "Nur Nahverkehr": transit and the Bike & Ride suggestion without long-distance trains; kept across app starts. */
    val regionalOnly: Boolean = false,
    /** The instant [connections] were requested for: the reference day for "(+1)" marks. */
    val requestedAt: ZonedDateTime? = null,
    /** Index into [connections], or [SUGGESTION] or [RENTAL_SUGGESTION], of the connection opened as the chosen trip, if any. */
    val expanded: Int? = null,
    /** Earlier or later connections being added to [connections]. */
    val paging: PageDirection? = null,
    val pageNotice: PageNotice? = null,
    val locating: Boolean = false,
    val locationNotice: String? = null,
    val saved: SavedDestinations = SavedDestinations(),
    /** The favourite just removed from the open search, with its place in the list, until undone or the search closes. */
    val removedFavorite: RemovedFavorite? = null,
    val dataStatus: DataStatus? = null,
    /** Whether the service plans ways on foot, as it last said; a failed question about its status leaves it. */
    val offersWalk: Boolean = false,
    /**
     * The planning shown was asked for on foot, the service plans no such ways, and the bicycle took their place: [walkNotice] says so.
     * It goes with that planning's answers ([clearedResults]), with another mode and once the service offers walks.
     */
    val walkRefused: Boolean = false,
    val navigation: Navigation? = null,
    /** The own position while the app is in front and location is granted; it never leaves the device. */
    val position: LocationOutcome.Fix? = null,
    val recenter: Recenter? = null,
    /** The map opened on the city found for the IP address; its source is named under the planning (CC BY 4.0). */
    val roughStart: Boolean = false,
    /** The search as a list over the screen: opened by a field, kept while hits are shown, closed by back or by a choice. */
    val searchOpen: Boolean = false,
    /** The page about Quervia lies over the planning, which stays as it was below it. */
    val aboutOpen: Boolean = false,
    /** Start and destination as fields, opened from the header; a new start or destination closes them again. */
    val editing: Boolean = false,
    /** Location is granted, precise or approximate: the own position is followed while the app is in front. */
    val locationGranted: Boolean = false
) {
    fun endpoint(target: PointSelection) = if (target == PointSelection.START) start else destination

    /**
     * The modes the switch has a field for, in its order, all asked for each start and destination. A service that does not plan ways on
     * foot leaves theirs out: a field that can never answer would stand there for nothing. The shown mode always has its field, also
     * a walk from a link before the service has said whether it plans them.
     */
    val modes: List<TravelMode> get() =
        listOf(TravelMode.TRANSIT, TravelMode.BICYCLE, TravelMode.WALK, TravelMode.CAR).filter {
            it != TravelMode.WALK || offersWalk || mode == it
        }

    /** The route on the street of the shown mode; none for transit. */
    val route get() = routeAnswer(mode)?.route

    /** When the shown connection, or the route leaving [now], gets to the destination. */
    fun arrival(now: ZonedDateTime): Instant? = if (mode == TravelMode.TRANSIT) {
        shownConnection?.arrival
    } else {
        route?.let { routeArrival(now, it.travelSeconds).toInstant() }
    }

    /** Whether the shown mode's answer is on its way. */
    val loading get() = loading(mode)

    /** Why the shown mode has no answer. */
    val error get() = error(mode)

    fun routeAnswer(mode: TravelMode) = when (mode) {
        TravelMode.BICYCLE -> bicycle
        TravelMode.CAR -> car
        TravelMode.WALK -> walk
        TravelMode.TRANSIT -> null
    }

    fun loading(mode: TravelMode) = routeAnswer(mode)?.loading ?: transitLoading

    fun error(mode: TravelMode) = if (mode == TravelMode.TRANSIT) transitError else routeAnswer(mode)?.error

    /** What the field for [mode] in the switch shows: the duration once its answer is there. */
    fun seconds(mode: TravelMode): Double? =
        routeAnswer(mode)?.route?.travelSeconds ?: fieldConnection?.seconds?.takeIf { mode == TravelMode.TRANSIT }?.toDouble()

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

    /** Bus and train: a map strip above the list, or above the chosen trip. Bicycle, car and on foot: the map takes the height. */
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
    val placeInHeader get() = bar == PlannerBar.HEADER && destination?.placeLike == true

    /** The switch between the [modes], while start or destination is chosen and no search, place or trip covers it. */
    val modeSwitchShown get() = when (view) {
        PlannerView.CHOOSING, PlannerView.ROUTE, PlannerView.CONNECTIONS -> true
        PlannerView.START, PlannerView.SEARCH, PlannerView.PLACE, PlannerView.TRIP -> false
    }

    /** Why the bicycle is shown where a way on foot was asked for, beside the switch that shows it. */
    val walkNotice get() = WALK_REFUSED.takeIf { walkRefused && modeSwitchShown }

    /**
     * What back does now, the first that applies: the trip returns to the list, the place to where it was opened
     * from, the search closes, the fields return to the header, the route closes. Null: back leaves the app.
     */
    val back: PlannerBack? get() = when {
        aboutOpen -> PlannerBack.CLOSE_ABOUT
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

    /** A suggestion stays open though the live times no longer make it the faster one. */
    val openConnection get() = when (expanded) {
        null -> null
        SUGGESTION -> bikeAndRide
        RENTAL_SUGGESTION -> rental
        else -> connectionAt(expanded)
    }

    /** The connection the map draws: the opened one, else the one the transit field stands for. */
    val shownConnection get() = openConnection ?: fieldConnection?.takeIf { it in connections.orEmpty() }

    /** The connections stand as a list: answered, not loading again and without an error. */
    val listed get() = connections != null && !loading && error == null

    /** Whether the connections carry live data; before there are any, whether the service reports it. */
    val live get() = connections?.takeIf { it.isNotEmpty() }
        ?.let { it + listOfNotNull(suggestion, rentalSuggestion) }?.any { it.live }
        ?: (dataStatus?.realtime == true)

    /**
     * What the map draws: a running guidance, whatever mode is chosen, with what lies behind the rider in grey; else the planned
     * bicycle route as a solid ink band, the car route hollow, the walk dotted, or the shown connection.
     */
    val mapRoute: MapRoute get() = (if (navigation == null) plannedRoute else navigation.mapRoute()) ?: MapRoute(emptyList())

    private val plannedRoute: MapRoute? get() = when (val pace = mode.pace) {
        null -> shownConnection?.mapRoute(null, null)
        else -> route?.mapRoute(pace, null)
    }

    val mapLegs: List<MapLeg> get() = mapRoute.legs

    /** Where the drawn connection's rides are boarded and left, and its transfers; none for a route on the street. */
    val mapStops: List<MapStop> get() = when {
        navigation != null -> navigation.mapStops()
        mode == TravelMode.TRANSIT -> shownConnection?.mapStops().orEmpty()
        else -> emptyList()
    }

    fun noConnectionProblem() = PlanningProblem(noConnection, Recovery.CHANGE_TIME)

    fun isNoConnection(problem: PlanningProblem) = problem.message == noConnection
}

internal fun PlannerState.clearedResults() =
    clearedTransit().copy(bicycle = RouteAnswer(), car = RouteAnswer(), walk = RouteAnswer(), walkRefused = false)

internal const val WALK_REFUSED = "Dieser Server bietet keine Fußwege an. Gezeigt wird der Weg mit dem Rad."

/**
 * The service plans no ways on foot: their answer goes, and who was looking at it sees the bicycle, as at the start. On the start
 * screen nothing is asked for on foot any more, so nothing was refused.
 */
internal fun PlannerState.withoutWalk() = copy(
    offersWalk = false,
    walkRefused = walkRefused || (mode == TravelMode.WALK && view != PlannerView.START),
    walk = RouteAnswer(),
    mode = if (mode == TravelMode.WALK) TravelMode.BICYCLE else mode
)

/** Only the transit answer goes, e.g. for a new time: the routes on the street still fit. */
internal fun PlannerState.clearedTransit() = copy(
    connections = null, fieldConnection = null, transitLoading = false, transitError = null, bikeAndRide = null, rental = null,
    bikeAndRideLoading = false, rentalLoading = false, requestedAt = null, expanded = null, paging = null,
    pageNotice = null
)

internal fun PlannerState.withRoute(mode: TravelMode, answer: RouteAnswer) = when (mode) {
    TravelMode.BICYCLE -> copy(bicycle = answer)
    TravelMode.CAR -> copy(car = answer)
    // A route on foot shows that the service plans them, also where its status is late or failed.
    TravelMode.WALK -> copy(walk = answer, offersWalk = offersWalk || answer.route != null)
    TravelMode.TRANSIT -> this
}

internal fun Throwable.problem(fallback: String) = (this as? PlanningException)?.problem ?: PlanningProblem(fallback, Recovery.RETRY)

/** A favourite removed by its ×, and where it stood, so "Rückgängig" puts it back in the same place. */
internal data class RemovedFavorite(val endpoint: Endpoint, val index: Int)
