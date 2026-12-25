package de.quervia.app.guidance

import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.LocationOutcome
import de.quervia.app.data.LocationSource
import de.quervia.app.data.MapPoint
import de.quervia.app.data.NO_CONNECTION
import de.quervia.app.data.NO_REGIONAL_CONNECTION
import de.quervia.app.data.PlanningException
import de.quervia.app.data.planningResult
import de.quervia.app.planner.Endpoint
import de.quervia.app.transit.AskRides
import de.quervia.app.transit.LiveRides
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.TransitLeg
import de.quervia.app.transit.planned
import de.quervia.app.transit.plannedDeparture
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** A started navigation; [progress] is null until the first usable fix arrives. */
internal data class Navigation(
    val route: BicycleRoute,
    /** The name of the destination. */
    val destination: String? = null,
    val progress: NavigationProgress? = null,
    val notice: String? = null,
    val speechProblem: String? = null,
    /** Set while the rider is away from the route: being replanned, or why replanning failed. */
    val routeNotice: String? = null,
    /** The connection being accompanied; null on a street route. */
    val connection: TransitConnection? = null,
    val transit: TransitProgress? = null,
    /** How the route is travelled; only a car navigation is shown on the car display. */
    val pace: Pace = Pace.BICYCLE,
    /**
     * The newest fix when it was too coarse to guide by, e.g. in a train; null once a usable one follows. The map shows it with
     * its accuracy circle, so "Zur Position" goes to where the rider is now and not to the last precise fix minutes ago.
     */
    val roughFix: LocationOutcome.Fix? = null,
    /** A new search for the rest of the connection, its state and what it found; null while there is none to show. */
    val replan: TransitReplan? = null,
    /** The place the guidance leads to, as it was chosen when it began ([NavigationSession.leadsTo]); planning beside it leaves it. */
    val goal: Endpoint? = null
) {
    /**
     * At the destination. On a connection [progress] is only the current walk, and a walk that reaches its stop goes on to the
     * ride; counting it would end the foreground service midway and silence the later announcements in the background.
     */
    val arrived get() = transit?.arrived ?: (progress?.arrived == true)

    /** Where to draw the rider: on the route while cycling or walking, else the last good fix. */
    val rider get() = progress?.position ?: transit?.position

    /** Where the rider is as far as known: a newer coarse fix wins over the last precise one; null before any fix. */
    val shownPosition get() = roughFix?.point ?: rider

    /**
     * The direction of travel the rider is drawn as an arrow in: that of the stretch of the route they are on, which the
     * following map turns to as well. Null, and the rider a dot, before the first fix, away from the route, with a fix too
     * coarse to guide by, at the destination and in a bus or train, where there is no walk or ride to follow turn by turn.
     */
    val heading: Double? get() = progress?.takeIf { roughFix == null && !it.arrived && it.offRouteMeters <= Navigator.OFF_ROUTE }?.bearing

    /** The followed connection as its rides run now. */
    val running get() = connection?.at(transit?.times.orEmpty())

    /** When each ride of the followed connection arrives, by trip: as shown or, where later, as the guidance decides by. */
    val liveArrivals: Map<String, Instant>
        get() = connection?.legs.orEmpty().zip(transit?.times.orEmpty())
            .mapNotNull { (ride, times) -> ride.trip?.let { it to maxOf(times.arrival, times.arrives) } }.toMap()
}

/**
 * A new search for the rest of a connection. [searching] while it runs. [options]: what it found, the soonest arrival
 * first, to follow with [NavigationSession.adopt]. [reason]: the problem that asked for it, null when asked by hand ([manual]).
 * [switched]: the guidance already follows the best connection found, and [options] holds the others. [failure]: why there is
 * nothing to offer. [from]: where the search started.
 */
internal data class TransitReplan(
    val searching: Boolean = false,
    val reason: String? = null,
    val options: List<TransitConnection> = emptyList(),
    val switched: Boolean = false,
    val failure: String? = null,
    val manual: Boolean = false,
    val from: ReplanStart? = null,
    /** What a break replaced while its replacement is only offered: until the rider takes it or boards its first new ride. */
    val replaced: Replaced? = null
) {
    /** The guidance leads along a replacement the rider has not taken yet. */
    val pending get() = switched && replaced != null

    /** The same by what is known of the [rides] now: a cancelled option is none, a replaced cancellation ages like any other. */
    fun renewed(rides: LiveRides): TransitReplan? = copy(
        options = options.map(rides::shown).filterNot { it.cancelled },
        replaced = replaced?.run { if (cancelled) copy(lastKnown = rides.shown(ride).lastKnown ?: lastKnown) else this }
    ).takeIf { it.switched || options.isEmpty() || it.options.isNotEmpty() }
}

/**
 * The trip a break replaced: the [ride] that broke, [cancelled] or out of reach and [why], when the trip would have arrived, and
 * the trips of its rides, which the replacement may still take as planned. [lastKnown]: when the cancellation was told, once that is only
 * the last known state.
 */
internal data class Replaced(
    val ride: TransitLeg,
    val cancelled: Boolean,
    val why: String?,
    val arrival: Instant,
    val trips: Set<String>,
    val lastKnown: Instant? = null
)

/** Where the guidance has the live state of its rides from: the record of the [rides], and [ask] to bring it up to date. */
internal class LiveFeed(val rides: LiveRides, val ask: AskRides)

private const val APPROXIMATE_NAVIGATION =
    "Nur ungefährer Standort freigegeben – die Hinweise können springen. " +
        "Für genaue Führung in den Android-Einstellungen „Genauer Standort“ erlauben."

/**
 * The one navigation of the process. It lives outside any screen, so it keeps running with the screen off, behind another
 * app or across a rotation; [onStart] lets the app keep the process alive meanwhile. Fixes flow only until arrival or [stop].
 */
internal class NavigationSession(
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
    private val onStart: () -> Unit = {},
    private val guidance: () -> Guidance = { SilentGuidance },
    muted: Boolean = false,
    private val saveMuted: (Boolean) -> Unit = {},
    private val clock: () -> Long = System::currentTimeMillis,
    /** Each route the navigation follows, the first and every replanned one; [onEnd] when it is over. */
    private val onRoute: (BicycleRoute) -> Unit = {},
    private val onEnd: () -> Unit = {}
) {
    private val mutable = MutableStateFlow<Navigation?>(null)
    val state: StateFlow<Navigation?> = mutable.asStateFlow()
    private val mutableMuted = MutableStateFlow(muted)

    /** Silences speech only; vibration stays. Kept for the next ride. */
    val muted: StateFlow<Boolean> = mutableMuted.asStateFlow()

    /** The car screen in view now; a session that connects anew may show its own before the old one's is gone. */
    private var carScreen: Any? = null
    private val mutableInCar = MutableStateFlow(false)

    /** Whether the car's display shows the guidance's screen; what stands on it is only a hint unless the guidance is by car. */
    val inCar: StateFlow<Boolean> = mutableInCar.asStateFlow()

    fun shownInCar(screen: Any) {
        carScreen = screen
        mutableInCar.value = true
    }

    fun goneFromCar(screen: Any) {
        if (carScreen !== screen) return
        carScreen = null
        mutableInCar.value = false
    }

    private var job: Job? = null
    private var output: Guidance? = null

    // The accompanied connection: its guide and announcer change when the guidance switches to a new connection.
    private var guide: TransitGuide? = null
    private var transitAnnouncer: TransitAnnouncer? = null
    private var replanner: (suspend (ReplanStart) -> List<TransitConnection>)? = null
    private var feed: LiveFeed? = null
    private var search: Job? = null
    private var lastAutomatic: Long? = null
    private var declined: String? = null
    private var failedFor: String? = null

    /** The last precise fix and when it came, for a connection taken between two fixes. */
    private var lastFix: Pair<LocationOutcome.Fix, Long>? = null

    /** Asks for the live state of the rides at once, not only at the next minute: a new connection was taken. */
    private val liveNow = Channel<Unit>(Channel.CONFLATED)

    fun toggleMute() {
        mutableMuted.value = !mutableMuted.value
        saveMuted(mutableMuted.value)
    }

    /**
     * [replan] plans from a position to the same destination; without it a rider who leaves the route is only told so.
     * It is asked only after the rider has been away from the route for a while, and at most every [REPLAN_EVERY_MS].
     */
    fun start(
        route: BicycleRoute,
        destination: String?,
        source: LocationSource,
        pace: Pace = Pace.BICYCLE,
        replan: (suspend (MapPoint) -> BicycleRoute)? = null
    ) {
        job?.cancel()
        search?.cancel()
        guide = null
        replanner = null
        feed = null
        output?.stop()
        var navigator = Navigator(route, pace)
        var announcer = turnAnnouncer(pace, clock = clock)
        val speaker = guidance().also { it.start() }
        output = speaker
        mutable.value = Navigation(route, destination, pace = pace)
        onStart()
        onRoute(route)
        var awaySince: Long? = null
        var lastAttempt: Long? = null
        var replanning: Job? = null
        job = scope.launch(start = CoroutineStart.LAZY) {
            val session = this
            source.fixes().collect { outcome ->
                session.ensureActive()
                val current = mutable.value ?: return@collect
                val precise = outcome is LocationOutcome.Fix && (outcome.accuracyMeters ?: 0f) <= PRECISE_ENOUGH
                val progress = (outcome as? LocationOutcome.Fix)?.let { navigator.update(it, clock()) } ?: current.progress
                val away = precise && progress != null && !progress.arrived && progress.offRouteMeters > AWAY_METERS
                val now = clock()
                awaySince = if (away) {
                    awaySince ?: now
                } else if (precise) {
                    null
                } else {
                    awaySince
                }
                val since = awaySince
                var replanFrom: LocationOutcome.Fix? = null
                val routeNotice = when {
                    // The arrival is said and shown also where a poor position leaves open whether the rider is back on the way.
                    since == null || progress?.arrived == true -> null
                    !away -> current.routeNotice
                    replanning?.isActive == true -> current.routeNotice
                    replan == null -> "Abseits der Route."
                    now - since >= AWAY_FOR_MS && lastAttempt.let { it == null || now - it >= REPLAN_EVERY_MS } -> {
                        lastAttempt = now
                        replanFrom = outcome
                        "Abseits der Route – neue Route wird berechnet …"
                    }
                    else -> current.routeNotice ?: "Abseits der Route."
                }
                val next = when (outcome) {
                    is LocationOutcome.Fix -> current.copy(
                        progress = progress,
                        routeNotice = routeNotice,
                        notice = if (outcome.approximate) APPROXIMATE_NAVIGATION else null,
                        roughFix = outcome.takeIf { (it.accuracyMeters ?: 0f) > navigator.maxAccuracy }
                    )
                    LocationOutcome.Disabled -> current.copy(
                        notice = "Standort ist auf dem Gerät ausgeschaltet. Zum Navigieren einschalten."
                    )
                    LocationOutcome.Denied -> current.copy(
                        notice = "Standort nicht freigegeben – ohne Standort kann die App nicht führen. " +
                            "Freigabe in den Android-Einstellungen der App."
                    )
                    LocationOutcome.NoFix -> current.copy(notice = "Gerade kein Standort. Die Route bleibt sichtbar.")
                }
                if (outcome is LocationOutcome.Fix && routeNotice == null) next.progress?.let { speaker.guide(announcer, it) }
                mutable.value = next.copy(speechProblem = speaker.problem)
                // Launched only after this fix is stored: the main dispatcher may run a quick answer at once.
                replanFrom?.let { fix ->
                    replanning = session.launch {
                        // Often the route is there before these words would be over; then its own say enough.
                        val told = launch {
                            delay(TELL_AFTER_MS)
                            val words = Announcement("Abseits der Route. Neue Route wird berechnet.", null)
                            if (awaySince != null) speaker.announce(words, speak = !mutableMuted.value)
                        }
                        val fresh = planningResult { replan!!(fix.point) }.getOrNull()
                        ensureActive()
                        if (job !== session.coroutineContext[Job]) return@launch
                        val latest = mutable.value ?: return@launch
                        if (fresh == null) {
                            mutable.value = latest.copy(
                                routeNotice = "Abseits der Route – neue Route gerade nicht möglich. Neuer Versuch in Kürze."
                            )
                            return@launch
                        }
                        told.cancel()
                        navigator = Navigator(fresh, pace)
                        announcer = turnAnnouncer(pace, "Neue Route.", announcer.speed, clock)
                        awaySince = null
                        val restarted = navigator.update(fix, clock())
                        mutable.value = latest.copy(route = fresh, progress = restarted, routeNotice = null)
                        ensureActive()
                        onRoute(fresh)
                        ensureActive()
                        restarted?.let { speaker.guide(announcer, it) }
                    }
                }
                if (next.arrived) job?.cancel()
            }
        }
        job?.start()
    }

    /** Names the chosen place the guidance just started leads to; the route may end a little beside it, at the street. */
    fun leadsTo(goal: Endpoint) {
        mutable.value = mutable.value?.copy(goal = goal)
    }

    private fun Guidance.guide(announcer: TurnAnnouncer, progress: NavigationProgress) {
        val heard = !mutableMuted.value
        announcer.next(progress, heard)?.let { announce(it, speak = heard && !it.quiet) }
    }

    /**
     * Accompanies [connection]: walking legs turn by turn, rides by the position on their line and by the clock without it.
     * [live] asks the own service for the state of its rides about once a minute; only the rides' identifiers are sent, never a
     * position. [replan] searches the rest of the way again from a [ReplanStart]: by itself when the connection no longer
     * works, at most every [AUTO_EVERY_MS], or by hand with [replanTransit]. A connection that is gone for sure is replaced by
     * the best one found; one that is only foreseen to fail gets an offer, and the old one stays until the rider takes the offer
     * or its departure is over.
     */
    fun startTransit(
        connection: TransitConnection,
        destination: String?,
        source: LocationSource,
        live: LiveFeed,
        replan: (suspend (ReplanStart) -> List<TransitConnection>)? = null
    ) {
        job?.cancel()
        search?.cancel()
        output?.stop()
        guide = TransitGuide(connection, live.rides)
        transitAnnouncer = TransitAnnouncer(clock = clock)
        feed = live
        replanner = replan
        lastAutomatic = null
        declined = null
        failedFor = null
        lastFix = null
        output = guidance().also { it.start() }
        val route = BicycleRoute(connection.points, connection.legs.sumOf { it.meters }, connection.seconds.toDouble())
        mutable.value = Navigation(route, destination, connection = connection)
        onStart()
        onRoute(route)
        job = scope.launch {
            step(null)
            launch { followLive(live) }
            launch {
                while (true) {
                    delay(TICK_MS)
                    step(null)
                }
            }
            source.fixes().collect { step(it) }
        }
    }

    /** Asks for the rides of the connection followed at the moment, once a minute and at once for one taken anew. */
    private suspend fun followLive(live: LiveFeed) {
        while (true) {
            val rides = guide?.urgentFirst.orEmpty()
            val dueIn = live.rides.dueIn(rides) ?: LiveRides.ASK_EVERY_MS
            if (dueIn > 0) {
                withTimeoutOrNull(dueIn) { liveNow.receive() }
            } else {
                live.rides.refresh(rides, live.ask) { step(null) }
            }
        }
    }

    /** Moves the guided connection on by [outcome], or without one by the clock and what is known of its rides now. */
    private fun step(outcome: LocationOutcome?) {
        val current = mutable.value
        val progress = current?.let { progressed(outcome) } ?: return
        val fix = outcome as? LocationOutcome.Fix
        // Ticks and live states come without a fix and keep the last one shown.
        val roughFix = if (fix == null) current.roughFix else fix.takeIf { (it.accuracyMeters ?: 0f) > TransitGuide.PRECISE_ENOUGH }
        mutable.value = current.copy(
            transit = progress,
            progress = (progress.stage as? TransitStage.Walk)?.progress,
            notice = transitNotice(outcome, current.notice),
            speechProblem = output?.problem,
            roughFix = roughFix,
            replan = feed?.let { current.replan?.renewed(it.rides) }
        )
        if (progress.arrived) {
            search?.cancel()
            mutable.value = mutable.value?.copy(replan = null)
            job?.cancel()
        } else {
            takenByBoarding(progress)
            if (replanner != null) consider(progress.problem, clock())
        }
    }

    /** Where the rider is on the connection now, after saying what is new about it; null without one. */
    private fun progressed(outcome: LocationOutcome?): TransitProgress? {
        val now = clock()
        val fix = outcome as? LocationOutcome.Fix
        if (fix != null && (fix.accuracyMeters ?: 0f) <= TransitGuide.PRECISE_ENOUGH) lastFix = fix to now
        val progress = guide?.update(fix, Instant.ofEpochMilli(now))
        // With a way to search again, a problem is said together with what the search found.
        progress?.let { transitAnnouncer?.next(if (replanner != null) it.copy(problem = null) else it) }
            ?.let { output?.announce(it, speak = !mutableMuted.value) }
        return progress
    }

    private fun transitNotice(outcome: LocationOutcome?, before: String?) = when (outcome) {
        is LocationOutcome.Fix -> if (outcome.approximate) APPROXIMATE_NAVIGATION else null
        LocationOutcome.Disabled -> "Standort ist ausgeschaltet. Halte werden weiter nach Fahrplan gezählt."
        LocationOutcome.Denied -> "Standort nicht freigegeben. Halte werden weiter nach Fahrplan gezählt."
        LocationOutcome.NoFix, null -> before
    }

    /** Searches the rest of the way again, as asked by hand; the guidance stays on its connection until an option is taken. */
    fun replanTransit() {
        if (guide == null || replanner == null || search?.isActive == true || mutable.value?.arrived != false) return
        find(null, manual = true)
    }

    /**
     * Takes the offer: the replacement the guidance already leads along, or with only an offer made, its first connection.
     */
    fun takeOffer() {
        val current = mutable.value ?: return
        val replan = current.replan ?: return
        if (replan.pending) {
            mutable.value = current.copy(replan = null)
        } else {
            replan.options.firstOrNull()?.let(::adopt)
        }
    }

    /** Searches again for the problem shown, after a search that found nothing. */
    fun searchAgain() {
        if (search?.isActive == true) return
        find(mutable.value?.transit?.problem, manual = false)
    }

    /** Follows [option], one of the connections the last search found, from now on. */
    fun adopt(option: TransitConnection) {
        val replan = mutable.value?.replan ?: return
        val from = replan.from
        // Its live state may have changed since it was shown.
        val chosen = replan.options.firstOrNull { it.planned == option.planned }
        if (from == null || chosen == null) return
        search?.cancel()
        switchTo(chosen, from, "Neue Verbindung, Ankunft ${clockText(chosen.arrival)}.")
        mutable.value = mutable.value?.copy(replan = null)
    }

    /** Closes what the last search shows; an offer declined this way is not made again for the same problem. */
    fun dismissReplan() {
        val current = mutable.value ?: return
        val replan = current.replan ?: return
        if (replan.searching) return
        if (!replan.manual && !replan.switched) declined = replan.reason
        mutable.value = current.copy(replan = null)
    }

    /** Boarding the first new ride of a replacement takes it, as tapping "nehmen" does. */
    private fun takenByBoarding(progress: TransitProgress) {
        val current = mutable.value ?: return
        val leg = (progress.stage as? TransitStage.Ride)?.leg
        val first = current.offeredRide()
        if (leg != null && first != null && leg >= first) mutable.value = current.copy(replan = null)
    }

    private fun consider(problem: TransitProblem?, now: Long) {
        val current = mutable.value ?: return
        val soonAfter = lastAutomatic.let { it != null && now - it in 0 until AUTO_EVERY_MS }
        when {
            problem == null -> withdrawOffer(current)
            search?.isActive == true || soonAfter -> Unit
            problem.certain || !answered(problem, current.replan, now) -> find(problem, manual = false)
        }
    }

    /** A foreseen problem that went away takes its offer along; what was asked by hand or already done stays. */
    private fun withdrawOffer(current: Navigation) {
        val offer = current.replan?.takeIf { !it.manual && !it.switched && !it.searching }
        if (offer != null) mutable.value = current.copy(replan = null)
    }

    /** A foreseen problem is offered once; again only when that search failed or the offer's first ride has left. */
    private fun answered(problem: TransitProblem, replan: TransitReplan?, now: Long): Boolean {
        val first = replan?.takeIf { it.reason == problem.text && it.failure == null }?.options?.firstOrNull()?.rides?.firstOrNull()
        val leaves = first?.let { it.plannedDeparture.plusSeconds(feed?.rides?.expected(it)?.laterDeparture ?: 0) }
        return declined == problem.text || leaves?.isAfter(Instant.ofEpochMilli(now)) == true
    }

    private fun find(problem: TransitProblem?, manual: Boolean) {
        val guide = guide ?: return
        val replan = replanner ?: return
        val current = mutable.value ?: return
        val now = clock()
        if (!manual) lastAutomatic = now
        val start = guide.replanFrom(Instant.ofEpochMilli(now), current.shownPosition)
        // A replacement only offered stays offered while another search runs: nothing is taken without the rider.
        val offered = current.replan?.takeIf { it.pending }?.replaced
        mutable.value = current.copy(
            replan = TransitReplan(
                searching = true,
                reason = problem?.text,
                manual = manual,
                from = start,
                switched = offered != null,
                replaced = offered
            )
        )
        search = scope.launch {
            val found = planningResult { replan(start) }
            ensureActive()
            // Another connection was taken meanwhile, or the guidance ended: this answer is for nothing shown any more.
            if (this@NavigationSession.guide !== guide) return@launch
            val latest = mutable.value ?: return@launch
            val options = found.getOrNull()?.let { usable(it, guide.connection) }.orEmpty()
            if (options.isEmpty()) {
                val error = found.exceptionOrNull()
                val failure = when {
                    error == null ||
                        (error as? PlanningException)?.userMessage.let {
                            it == NO_CONNECTION || it == NO_REGIONAL_CONNECTION
                        } -> "Keine andere Verbindung gefunden."
                    error is PlanningException -> error.userMessage
                    else -> "Neue Suche gerade nicht möglich. Bitte gleich erneut versuchen."
                }
                mutable.value = latest.copy(
                    replan = TransitReplan(
                        reason = problem?.text,
                        failure = failure,
                        manual = manual,
                        from = start,
                        switched = offered != null,
                        replaced = offered
                    )
                )
                if (problem != null && failedFor != problem.text) {
                    failedFor = problem.text
                    say("${problem.text} Gerade keine neue Verbindung gefunden.")
                }
                return@launch
            }
            if (problem != null && problem.certain) {
                // The replacement is offered; the guidance already leads along it, so a rider not looking is not left on a dead trip.
                val previous = guide.connection
                val replaced = Replaced(
                    problem.rideIn(previous)!!,
                    problem.cancelled,
                    problem.why,
                    latest.transit?.arrival ?: previous.arrival,
                    previous.rides.mapNotNull { it.trip }.toSet(),
                    problem.lastKnown
                )
                val riding = start.ride?.let { previous.legs[it].trip }
                val spoken =
                    listOfNotNull(problem.text, offerSpoken(options.first(), replaced.trips, Instant.ofEpochMilli(clock()), riding))
                val kept = switchTo(options.first(), start, spoken.joinToString(" "))
                // The other options start where this search did; the ride kept ahead is now the first leg of the guidance.
                mutable.value = mutable.value?.copy(
                    replan = TransitReplan(
                        reason = problem.text,
                        options = options.drop(1),
                        switched = true,
                        from = start.copy(ride = if (kept) 0 else null),
                        replaced = replaced
                    )
                )
            } else {
                mutable.value = latest.copy(
                    replan = TransitReplan(
                        reason = problem?.text,
                        options = options,
                        manual = manual,
                        from = start,
                        switched = offered != null,
                        replaced = offered
                    )
                )
                if (problem != null) {
                    // Going on in the vehicle the rider sits in, the ride to catch is the news, not the one already taken.
                    val first = options.first()
                    val what = stayThen(first, start.ride?.let { guide.connection.legs[it].trip }) ?: first.firstRideText() ?: "zu Fuß"
                    say("${problem.text} Andere Verbindung möglich: $what, Ankunft ${clockText(first.arrival)}.")
                }
            }
        }
    }

    /**
     * Running connections that differ from the one followed, the soonest arrival first; at most three. A walk of the way the followed
     * connection walks keeps its time.
     */
    private fun usable(found: List<TransitConnection>, followed: TransitConnection): List<TransitConnection> {
        val trips = followed.rides.mapNotNull { it.trip }.toSet()
        val rides = feed?.rides?.also { it.hear(found) }
        return found.map { it.walkedAs(followed) }.map { rides?.shown(it) ?: it }.filter { option ->
            !option.cancelled &&
                !(
                    option.rides.isNotEmpty() &&
                        option.rides.all {
                            it.trip != null && it.trip in trips
                        }
                    )
        }
            .sortedWith(compareBy({ it.arrival }, { it.departure })).take(SHOWN_OPTIONS)
    }

    /** Follows [option] from now on; true when the ride the rider sits in stays ahead of it. */
    private fun switchTo(option: TransitConnection, from: ReplanStart, opening: String): Boolean {
        val previous = guide ?: return false
        val continued = from.ride?.let { previous.continueWith(it, option) }
        val next = continued ?: TransitGuide(option, previous.rides, previous.walkPace())
        guide = next
        transitAnnouncer = TransitAnnouncer(opening, clock)
        declined = null
        failedFor = null
        val connection = next.connection
        val route = BicycleRoute(connection.points, connection.legs.sumOf { it.meters }, connection.seconds.toDouble())
        mutable.value = mutable.value?.copy(route = route, connection = connection, transit = null, progress = null)
        onRoute(route)
        // The new connection starts from where the rider was last seen, so a walk is guided at once and not only at the next fix.
        step(lastFix?.takeIf { clock() - it.second <= FRESH_FIX_MS }?.first)
        liveNow.trySend(Unit)
        return continued != null
    }

    private fun clockText(at: Instant) = de.quervia.app.transit.clock(at)

    private fun say(text: String) {
        output?.announce(Announcement(text, Haptic.ARRIVE), speak = !mutableMuted.value)
    }

    private companion object {
        const val TICK_MS = 15_000L
        const val PRECISE_ENOUGH = 30f
        const val AWAY_METERS = 40.0
        const val AWAY_FOR_MS = 6_000L
        const val SHOWN_OPTIONS = 3
        const val REPLAN_EVERY_MS = 15_000L

        /** How long a new route may take before the voice says that it is being planned. */
        const val TELL_AFTER_MS = 2_000L

        /** Searches the guidance makes by itself during a connection, at most one in this time. */
        const val AUTO_EVERY_MS = 60_000L
        const val FRESH_FIX_MS = 45_000L
    }

    fun stop() {
        if (mutable.value != null) onEnd()
        job?.cancel()
        job = null
        search?.cancel()
        search = null
        guide = null
        transitAnnouncer = null
        replanner = null
        feed = null
        output?.stop()
        output = null
        mutable.value = null
    }
}
