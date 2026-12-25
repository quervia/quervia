package de.quervia.app.planner

import android.annotation.SuppressLint
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.DestinationStore
import de.quervia.app.data.LocationAccess
import de.quervia.app.data.LocationOutcome
import de.quervia.app.data.LocationSource
import de.quervia.app.data.MAINTENANCE
import de.quervia.app.data.MapPoint
import de.quervia.app.data.MemoryDestinationStore
import de.quervia.app.data.MemoryTransitPreferences
import de.quervia.app.data.NO_WALK_SERVICE
import de.quervia.app.data.Place
import de.quervia.app.data.PlanningException
import de.quervia.app.data.PlanningProblem
import de.quervia.app.data.PlanningService
import de.quervia.app.data.Recovery
import de.quervia.app.data.SavedDestinations
import de.quervia.app.data.SharedRoute
import de.quervia.app.data.TransitPreferences
import de.quervia.app.data.UnknownLocation
import de.quervia.app.data.label
import de.quervia.app.guidance.LiveFeed
import de.quervia.app.guidance.NavigationSession
import de.quervia.app.guidance.Pace
import de.quervia.app.transit.LiveRides
import de.quervia.app.transit.NearStop
import de.quervia.app.transit.PageDirection
import de.quervia.app.transit.PlanningZone
import de.quervia.app.transit.TimeKind
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.TransitTime
import de.quervia.app.transit.TravelMode
import de.quervia.app.transit.atMostThreeRunning
import de.quervia.app.transit.departureNow
import de.quervia.app.transit.label
import de.quervia.app.transit.planned
import de.quervia.app.transit.planningTime
import java.time.LocalDateTime
import java.time.ZonedDateTime
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** What the planner keeps between runs, and what is known of the [rides] while the app runs, which the guidance goes by as well. */
internal class PlannerStores(
    val destinations: DestinationStore = MemoryDestinationStore(),
    val transit: TransitPreferences = MemoryTransitPreferences(),
    val rides: LiveRides = LiveRides()
)

/** What asking for the own position needs beside the location grant itself. */
// The handle's default serves the tests; MainActivity always passes the handle of the activity's ViewModel. Lint reports the
// default twice, for the parameter and for the property, and only a suppression on the class covers both.
@SuppressLint("VisibleForTests")
internal class Permissions(
    /** Whether the app may show notifications, which a guidance needs for its running notification (Android 13 on). */
    val notificationsAllowed: () -> Boolean = { true },
    /** Keeps the request waiting for the permission dialog across the process's death. */
    val saved: SavedStateHandle = SavedStateHandle()
)

internal class PlannerViewModel(
    private var service: PlanningService,
    private val stores: PlannerStores = PlannerStores(),
    private val navigation: NavigationSession = NavigationSession(),
    /** The one source of the own position; it never leaves the device. */
    private val location: LocationSource = UnknownLocation,
    private val permissions: Permissions = Permissions(),
    val now: () -> ZonedDateTime = ::departureNow
) : ViewModel() {
    private val mutableState = MutableStateFlow(
        PlannerState(
            saved = stores.destinations.load(),
            regionalOnly = stores.transit.regionalOnly(),
            locationGranted = location.access() != LocationAccess.NONE
        )
    )
    val state = mutableState.asStateFlow()
    private val bicycleRequest = LatestRequest(viewModelScope)
    private val carRequest = LatestRequest(viewModelScope)
    private val walkRequest = LatestRequest(viewModelScope)
    private val transitRequest = LatestRequest(viewModelScope)
    private val locationRequest = LatestRequest(viewModelScope)
    private val statusRequest = LatestRequest(viewModelScope)
    private val mapStart = MapStart(mutableState, location, { service }, viewModelScope)
    private val placeSearch: PlaceSearch =
        PlaceSearch(mutableState, { service }, viewModelScope, locationRequest::cancel) { placeLookup.cancel() }
    private val placeLookup: PlaceLookup = PlaceLookup(mutableState, { service }, viewModelScope, placeSearch, ::take)
    private val paging = TransitPaging(mutableState, { service }, transitRequest, stores.rides, ::refreshStatus)
    private val suggestions = Suggestions(mutableState, { service }, stores.rides, viewModelScope)
    private val liveTrips = LiveTrips(mutableState, stores.rides, { service }) { now().toInstant() }

    init {
        refreshStatus()
        // A navigation may have started before this screen existed, e.g. when the app returns from the background.
        viewModelScope.launch { navigation.state.collect { mutableState.value = state.value.copy(navigation = it) } }
    }

    private fun refreshStatus() {
        statusRequest.launch({ service.dataStatus() }) { result ->
            val status = result.getOrNull()
            mutableState.value = state.value.copy(dataStatus = status)
            if (status != null) offerWalk(status.walk)
        }
    }

    /**
     * The field for walking comes with a service that plans them, also after the other modes were asked, and goes with it. A link may
     * have asked for the way on foot before the service said so.
     */
    private fun offerWalk(offered: Boolean) {
        val current = state.value
        if (offered) {
            if (current.offersWalk) return
            mutableState.value = current.copy(offersWalk = true, walkRefused = false)
            if (current.walk == RouteAnswer()) ask(TravelMode.WALK)
        } else {
            walkRequest.cancel()
            mutableState.value = current.withoutWalk()
        }
    }

    /**
     * A link or another app may ask for a way on foot. It is asked for whatever the last status said: that may be missing, late or
     * from before the service learned to walk, and the service's answer settles it. Without a start only a new status does, asked for
     * once the request stands: its answer may come at once.
     */
    private fun settleWalk() {
        val current = state.value
        if (current.mode == TravelMode.WALK && !current.offersWalk && !statusRequest.running) refreshStatus()
    }

    fun select(selection: PointSelection) {
        mutableState.value = mutableState.value.copy(selection = selection)
    }

    fun place(point: MapPoint) {
        placeSearch.cancel()
        placeLookup.cancel()
        val current = mutableState.value
        setEndpoint(current.selection, Endpoint(point), current.copy(search = null, placeView = null))
    }

    fun showMapPlace(name: String, point: MapPoint, stop: Boolean = false) = placeLookup.showMapPlace(name, point, stop)

    fun loadDepartures() = placeLookup.loadDepartures()

    fun showNearStop(stop: NearStop) = placeLookup.showNearStop(stop)

    fun usePlace() = placeLookup.usePlace()

    fun showDestinationPlace() = placeLookup.showDestinationPlace()

    fun closePlace() {
        placeLookup.close()
        forgetGivenUp()
    }

    /** Back on the start screen, a request whose place was never picked is given up, and with it what was refused to it. */
    private fun forgetGivenUp() {
        if (state.value.view == PlannerView.START) dismissWalkNotice()
    }

    fun search(target: PointSelection, query: String) = placeSearch.search(target, query)

    fun suggest(target: PointSelection, query: String) = placeSearch.suggest(target, query)

    fun mapMoved(center: MapPoint) {
        placeSearch.mapCenter = center
    }

    fun retrySearch() = placeSearch.retry()

    /** A field opens the search for [target] as a list over the screen. */
    fun openSearch(target: PointSelection) {
        mutableState.value = state.value.copy(searchOpen = true, selection = target, removedFavorite = null)
    }

    /** Back or the arrow closes the search with its hits; [keep] as for [dismissSearch]. */
    fun closeSearch(keep: Boolean = true) {
        mutableState.value = state.value.copy(searchOpen = false, removedFavorite = null)
        dismissSearch(keep)
        forgetGivenUp()
    }

    fun openAbout() {
        mutableState.value = state.value.copy(aboutOpen = true)
    }

    fun closeAbout() {
        mutableState.value = state.value.copy(aboutOpen = false)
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
            PlannerBack.CLOSE_ABOUT -> closeAbout()
            PlannerBack.CLOSE_TRIP -> closeConnection()
            PlannerBack.CLOSE_PLACE -> closePlace()
            PlannerBack.CLOSE_SEARCH -> closeSearch()
            PlannerBack.STOP_EDITING -> stopEditing()
            PlannerBack.CLOSE_ROUTE -> reset()
        }
        return true
    }

    fun dismissSearch(keep: Boolean = true) = placeSearch.dismiss(keep)

    /**
     * A hit is taken at once, for the destination too: the planning answers right away. The place view opens from a place
     * tapped on the map, or from "Ort ansehen" in the planning.
     */
    fun choose(place: Place) {
        val target = state.value.search?.target ?: return
        if (target == PointSelection.DESTINATION) placeLookup.chosen = place
        take(target, place.endpoint())
    }

    /** A saved destination is planned through the same path as a search hit; from the search for the start it becomes the start. */
    fun chooseSaved(endpoint: Endpoint, target: PointSelection = PointSelection.DESTINATION) = take(target, endpoint)

    private fun take(target: PointSelection, endpoint: Endpoint) {
        placeSearch.forget()
        placeSearch.cancel()
        placeLookup.cancel()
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
        settleWalk()
    }

    /**
     * A navigation request from another app or the Assistant, taken as if typed here: a point becomes the destination, a
     * place to look for opens the search with its hits. Without a mode the chosen one stays. What was on screen goes, a running
     * navigation stays.
     */
    fun openRequest(request: NavigationRequest) {
        reset()
        mutableState.value = state.value.copy(mode = request.mode ?: state.value.mode)
        when (request) {
            is NavigationRequest.Point -> setEndpoint(PointSelection.DESTINATION, request.endpoint, state.value)
            is NavigationRequest.Search -> {
                openSearch(PointSelection.DESTINATION)
                search(PointSelection.DESTINATION, request.query)
            }
        }
        settleWalk()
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

    fun removeFavorite(endpoint: Endpoint) {
        val index = state.value.saved.favorites.indexOfFirst { it.point == endpoint.point }
        if (index < 0) return
        updateSaved { it.withoutFavorite(endpoint) }
        mutableState.value = state.value.copy(removedFavorite = RemovedFavorite(endpoint, index))
    }

    fun undoRemoveFavorite() {
        val removed = state.value.removedFavorite ?: return
        updateSaved { it.withFavoriteAt(removed.endpoint, removed.index) }
    }

    fun clearRecents() = updateSaved { it.withoutRecents() }

    private fun updateSaved(change: (SavedDestinations) -> SavedDestinations) {
        val current = state.value
        val saved = change(current.saved)
        stores.destinations.save(saved)
        // A pending undo keeps its place only while the favourites stay as they were; clearing recents leaves it.
        val removed = current.removedFavorite.takeIf { saved.favorites == current.saved.favorites }
        mutableState.value = current.copy(saved = saved, removedFavorite = removed)
    }

    /**
     * Asks for the own position for [action]: with the grants it needs it is carried out at once and the answer is empty;
     * else it waits for [answered], and the answer names the grants the permission dialog is to ask for. Never asks by itself.
     */
    fun request(action: LocationAction): Set<Grant> {
        permissions.saved.remove<String>(PENDING_LOCATION)
        val missing = buildSet {
            if (location.access() == LocationAccess.NONE) add(Grant.LOCATION)
            if (action is LocationAction.Guide && !permissions.notificationsAllowed()) add(Grant.NOTIFICATIONS)
        }
        if (missing.isEmpty()) carryOut(action) else permissions.saved[PENDING_LOCATION] = action.key
        return missing
    }

    /**
     * The permission dialog was answered: the waiting request is carried out with the grant as it is now, since the dialog may have
     * asked for notifications only. Without one (the process came back without it) the own position is taken as start, as asked
     * most often.
     */
    fun answered() {
        val action = permissions.saved.get<String>(PENDING_LOCATION)?.let(LocationAction::of) ?: LocationAction.Start
        permissions.saved.remove<String>(PENDING_LOCATION)
        carryOut(action)
    }

    /** The grant can change in the system settings while the app is in the background; read again when it returns. */
    fun refreshAccess() {
        val granted = location.access() != LocationAccess.NONE
        if (granted != state.value.locationGranted) mutableState.value = state.value.copy(locationGranted = granted)
    }

    /** Follows the own position while the caller runs it, e.g. while the app is in front; never during a guidance, which has its own. */
    suspend fun followPosition() = location.fixes().collect(::positionChanged)

    /** Keeps the live state of the shown connections up to date while the caller runs it, e.g. while the planning is in front. */
    suspend fun followLive() = liveTrips.follow()

    private fun carryOut(action: LocationAction) {
        refreshAccess()
        val denied = location.access() == LocationAccess.NONE
        when {
            denied && action == LocationAction.Center -> mapStart.positionUnavailable(LocationOutcome.Denied)
            denied -> locationUnavailable(LocationOutcome.Denied)
            action == LocationAction.Center -> mapStart.centerOnPosition()
            action is LocationAction.Guide -> action.connection?.let(::startTransitGuidance) ?: startNavigation()
            else -> useLocation()
        }
    }

    /** [parked]: the start is where the guidance stopped, so the bicycle may stay parked and is not suggested. */
    private fun useLocation(parked: Boolean = false) {
        val current = state.value
        val search = if (current.search?.target == PointSelection.START) {
            placeSearch.cancel()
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

    private fun startNavigation() {
        state.value.mode.pace?.let(::followRoute)
    }

    /** Follows the shown route with continuous fixes until arrival or [stopNavigation]. */
    private fun followRoute(pace: Pace) {
        val current = state.value
        val route = current.route ?: return
        val destination = current.destination ?: return
        navigation.start(route, destination.label, location, pace) { from -> serviceRoute(pace, from, destination.point) }
        navigation.leadsTo(destination)
        mutableState.value = current.copy(navigation = navigation.state.value)
    }

    /**
     * Accompanies one of the shown connections from here to its destination. When it no longer works, or when asked by hand, the
     * rest of the way is searched again to the same destination, on foot to the stops and with "Nur Nahverkehr" as chosen.
     */
    private fun startTransitGuidance(index: Int) {
        val current = state.value
        val chosen = if (index == current.expanded) current.openConnection else current.connectionAt(index)
        val connection = chosen?.takeIf { !it.cancelled } ?: return
        val destination = current.destination ?: Endpoint(connection.legs.last().points.last())
        val regionalOnly = current.regionalOnly
        navigation.startTransit(connection, destination.label, location, LiveFeed(stores.rides) { service.tripStatus(it) }) { from ->
            service.transitConnections(
                Endpoint(from.point, from.stop?.name, stop = from.stop?.id),
                destination,
                from.time.atZone(PlanningZone),
                false,
                regionalOnly
            )
        }
        navigation.leadsTo(destination)
        mutableState.value = current.copy(navigation = navigation.state.value)
    }

    /** Searches the rest of the guided connection again from where the rider can change now. */
    fun replanTransit() = navigation.replanTransit()

    /** Follows a connection the last search during the guidance found. */
    fun adoptConnection(option: TransitConnection) = navigation.adopt(option)

    fun dismissReplan() = navigation.dismissReplan()

    /**
     * Ends the guidance and opens the planning from the current position to where it led, departing now, e.g. when no new connection
     * was found.
     */
    fun searchAgainFromHere() {
        val goal = state.value.navigation?.goal
        stopNavigation()
        // Another destination may have come from a link meanwhile; its answers are not those to this one.
        if (goal != null && goal != state.value.destination) {
            cancelPlanning()
            placeSearch.cancel()
            mutableState.value = state.value.clearedResults()
                .copy(destination = goal, search = null, searchOpen = false, editing = false, placeView = null)
        }
        mutableState.value = state.value.copy(time = TransitTime.Now, mode = TravelMode.TRANSIT, bicycleAtHand = false, walkRefused = false)
        useLocation(parked = true)
    }

    fun stopNavigation() {
        navigation.stop()
        mutableState.value = state.value.copy(navigation = null)
    }

    /** Back to the search-only start screen; saved and recent destinations stay. */
    fun reset() {
        placeSearch.forget()
        cancelPlanning()
        placeSearch.cancel()
        locationRequest.cancel()
        placeLookup.cancel()
        mutableState.value = state.value.clearedResults().copy(
            start = null, destination = null, search = null, placeView = null, selection = PointSelection.DESTINATION, locating = false,
            locationNotice = null, bicycleAtHand = true, searchOpen = false, editing = false, aboutOpen = false
        )
    }

    fun dismissLocationNotice() {
        mutableState.value = state.value.copy(locationNotice = null)
    }

    fun dismissWalkNotice() {
        mutableState.value = state.value.copy(walkRefused = false)
    }

    fun positionChanged(outcome: LocationOutcome) {
        val fix = outcome as? LocationOutcome.Fix
        mutableState.value = state.value.copy(position = fix)
        if (fix != null) mapStart.fixed(fix)
    }

    fun showWhereTheUserIs() = mapStart.showWhereTheUserIs()

    fun mapTouched() = mapStart.touched()

    fun recentered(id: Int) = mapStart.recentered(id)

    fun configure(service: PlanningService) {
        this.service = service
        cancelPlanning()
        placeSearch.cancel()
        mutableState.value = state.value.withoutWalk().clearedResults().copy(search = null, dataStatus = null)
        refreshStatus()
        plan()
    }

    /**
     * Switching only shows another answer: all modes were asked for together, so nothing is asked again. The Bike & Ride
     * and rental suggestions belong to the transit list and are asked for once it is shown.
     */
    fun selectMode(mode: TravelMode) {
        if (mode == state.value.mode) return
        mutableState.value = state.value.copy(mode = mode, walkRefused = false)
        suggestions.ask()
    }

    /** Start and destination swap places; the routes are asked for again, and neither becomes a recent destination. */
    fun swapEndpoints() {
        val current = state.value
        val start = current.start ?: return
        val destination = current.destination ?: return
        placeSearch.cancel()
        placeLookup.cancel()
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
    fun chooseTime(kind: TimeKind, local: LocalDateTime): String? {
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

    /**
     * A new time keeps start and destination and asks only transit again; old connections disappear at once and a late answer is
     * dropped.
     */
    fun setTime(time: TransitTime) {
        mutableState.value = state.value.copy(time = time)
        if (state.value.complete) ask(TravelMode.TRANSIT)
    }

    /** Like a new time: the shown connections were found with the other setting, so they go and the search runs again. */
    fun setRegionalOnly(regionalOnly: Boolean) {
        val current = state.value
        if (current.regionalOnly == regionalOnly) return
        stores.transit.saveRegionalOnly(regionalOnly)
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
            editing = false
        )
    }

    /** Back from the chosen trip to the list; the map draws the marked connection again. */
    fun closeConnection() {
        val current = state.value
        if (current.expanded != null) mutableState.value = current.copy(expanded = null)
    }

    /** Asks all modes of the switch at once for the chosen start and destination; each answer arrives on its own. */
    fun plan() {
        if (!state.value.complete) return
        // Not known when the app started without a network: only the status says whether there are ways on foot.
        if (state.value.dataStatus == null && !statusRequest.running) refreshStatus()
        // The shown mode first, so its answer is not queued behind the others.
        val mode = state.value.mode
        (listOf(mode) + state.value.modes.filter { it != mode }).forEach(::ask)
    }

    /** "Erneut versuchen" and "Route neu berechnen" / "Verbindungen aktualisieren": only the shown mode is asked again. */
    fun retry() {
        if (state.value.complete) ask(state.value.mode)
    }

    private fun cancelPlanning() {
        bicycleRequest.cancel()
        carRequest.cancel()
        walkRequest.cancel()
        transitRequest.cancel()
        suggestions.cancel()
    }

    private fun ask(mode: TravelMode) {
        val current = state.value
        val from = current.start ?: return
        val to = current.destination ?: return
        val start = from.point
        val destination = to.point
        when (mode) {
            TravelMode.BICYCLE -> askRoute(mode, bicycleRequest) { serviceRoute(Pace.BICYCLE, start, destination) }
            TravelMode.CAR -> askRoute(mode, carRequest) { serviceRoute(Pace.CAR, start, destination) }
            TravelMode.WALK -> askRoute(mode, walkRequest) { serviceRoute(Pace.WALK, start, destination) }
            TravelMode.TRANSIT -> {
                suggestions.cancel()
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
                                val shown = stores.rides.hear(connections).atMostThreeRunning()
                                mutableState.value = state.value.copy(
                                    connections = shown,
                                    fieldConnection = shown.quickestRunning(),
                                    requestedAt = at,
                                    transitLoading = false
                                )
                                suggestions.ask()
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

    private suspend fun serviceRoute(pace: Pace, start: MapPoint, destination: MapPoint) = when (pace) {
        Pace.BICYCLE -> service.bicycleRoute(start, destination)
        Pace.CAR -> service.carRoute(start, destination)
        Pace.WALK -> service.walkRoute(start, destination)
    }

    private fun askRoute(mode: TravelMode, request: LatestRequest, route: suspend () -> BicycleRoute) {
        mutableState.value = state.value.withRoute(mode, RouteAnswer(loading = true))
        request.launch(route) { result ->
            result.fold(
                { mutableState.value = state.value.withRoute(mode, RouteAnswer(route = it)) },
                { failed(mode, it.problem("Die Route konnte nicht geladen werden. Bitte erneut versuchen.")) }
            )
        }
    }

    fun loadMore(direction: PageDirection) = paging.loadMore(direction)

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
        // The refusal itself says it; asked again, a status that still promises walks would only bring the same refusal.
        if (problem.message == NO_WALK_SERVICE) {
            mutableState.value = state.value.copy(dataStatus = state.value.dataStatus?.copy(walk = false))
            offerWalk(false)
        }
    }

    private fun setEndpoint(target: PointSelection, endpoint: Endpoint, current: PlannerState, bicycleAtHand: Boolean = true) {
        cancelPlanning()
        // A new start or destination closes the search and the fields: the planning answers at once.
        // A point still missing completes the planning that was refused a walk; another one in its place begins a new planning.
        val refused = current.walkRefused && current.endpoint(target) == null
        val cleared = current.clearedResults().copy(searchOpen = false, editing = false, walkRefused = refused)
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
            stores.destinations.save(saved)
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
