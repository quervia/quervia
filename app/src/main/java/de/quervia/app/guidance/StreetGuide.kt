package de.quervia.app.guidance

import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.LocationOutcome
import de.quervia.app.data.LocationSource
import de.quervia.app.data.MILLIS_PER_SECOND
import de.quervia.app.data.MapPoint
import de.quervia.app.data.planningResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/** Plans a street route from a position to the destination of the guidance. */
internal typealias RoutePlanner = suspend (MapPoint) -> BicycleRoute

/** Says announcements with [guidance], silently while [muted]. */
internal class Voice(private val guidance: Guidance, private val muted: () -> Boolean) {
    val problem get() = guidance.problem

    private var whole = false

    /** Whether words are being said that must not be cut off. */
    val busy get() = whole && guidance.speaking

    fun sayWhole(announcement: Announcement) {
        whole = true
        guidance.announce(announcement, speak = !muted())
    }

    /** The next announcement of a route; [whole]: it must not be cut off. */
    fun guide(announcer: TurnAnnouncer, progress: NavigationProgress, whole: Boolean = false) {
        val heard = !muted()
        val next = announcer.next(progress, heard, talking = busy) ?: return
        // What is only felt leaves the words before it going on.
        if (!next.quiet) this.whole = whole
        guidance.announce(next, speak = heard && !next.quiet)
    }

    /** Until whatever is being said is over. */
    suspend fun awaitSilence() {
        while (guidance.speaking) delay(LISTEN_MS)
    }

    private companion object {
        const val LISTEN_MS = 100L
    }
}

/**
 * Follows a street route turn by turn, writes where the rider is into [state] and plans anew with [replan] when they have left it.
 * What it says about that is heard in one piece: the new route waits for the words before it, and its turns wait for its first
 * words. Only a manoeuvre that would else be reached first does not wait.
 */
internal class StreetGuide(
    route: BicycleRoute,
    private val state: MutableStateFlow<Navigation?>,
    private val voice: Voice,
    private val clock: () -> Long,
    private val replan: RoutePlanner?,
    private val onRoute: (BicycleRoute) -> Unit
) {
    private val pace = state.value?.pace ?: Pace.BICYCLE
    private var navigator = Navigator(route, pace)
    private var announcer = turnAnnouncer(pace, clock = clock)
    private var awaySince: Long? = null

    /** When and where the rider was last found to have left the route. */
    private var left: Pair<Long, MapPoint>? = null
    private var lastAttempt: Long? = null
    private var replanning: Job? = null
    private var newest: LocationOutcome.Fix? = null

    /** The first words of a new route or the last ones of the guidance, while they wait for the words before them. */
    private var waiting: Job? = null
    private var ended = false

    /** Whether turns wait for the first words of a new route. On foot the announcer itself knows which words may cut off which. */
    private val holds = pace != Pace.WALK

    /** Until the arrival; [scope] is that of the guidance and ends with it. */
    suspend fun follow(source: LocationSource, scope: CoroutineScope) = source.fixes().collect { outcome ->
        scope.ensureActive()
        val current = state.value
        when {
            ended || current == null -> Unit
            outcome is LocationOutcome.Fix -> scope.follow(outcome, current)
            else -> state.value = current.after(outcome).copy(speechProblem = voice.problem)
        }
    }

    private fun CoroutineScope.follow(fix: LocationOutcome.Fix, current: Navigation) {
        val progress = navigator.update(fix, clock()) ?: current.progress
        newest = fix
        val asks = asksForRoute(fix, progress)
        val routeNotice = when {
            awaySince == null -> null
            asks -> "Abseits der Route – neue Route wird berechnet …"
            else -> current.routeNotice ?: "Abseits der Route."
        }
        val next = current.after(fix).copy(progress = progress, routeNotice = routeNotice)
        if (next.arrived) {
            arrive(next)
            return
        }
        if (routeNotice == null && progress != null) guide(progress)
        state.value = next.copy(speechProblem = voice.problem)
        // Launched only after this fix is stored: the main dispatcher may run a quick answer at once.
        if (asks) replanFrom(fix)
    }

    /** Says the next turn. While words about a new route are being said or due, only one that cannot wait for them. */
    private fun guide(progress: NavigationProgress) {
        val waits = waiting?.isActive == true
        if ((waits || voice.busy) && !isUrgent(progress)) return
        waiting?.cancel()
        voice.guide(announcer, progress, whole = waits && holds)
    }

    /** Whether the next manoeuvre is reached before other words could end and its own be said. */
    private fun isUrgent(progress: NavigationProgress) = !progress.next.goesOn &&
        progress.next.turn != Turn.ARRIVE &&
        progress.metersToNext <= pace.reached.manoeuvre + announcer.speed * URGENT_SECONDS

    /** Whether the rider has been away from the route long enough to ask for a new one now. Only a precise [fix] tells. */
    private fun asksForRoute(fix: LocationOutcome.Fix, progress: NavigationProgress?): Boolean {
        if ((fix.accuracyMeters ?: 0f) > PRECISE_ENOUGH) return false
        val now = clock()
        val away = progress != null && !progress.arrived && progress.offRouteMeters > Navigator.OFF_ROUTE
        val since = if (away) awaySince ?: now.also { left = it to fix.point } else null
        awaySince = since
        val long = since != null && now - since >= AWAY_FOR_MS
        val due = long && lastAttempt?.let { now - it < REPLAN_EVERY_MS } != true
        val asks = due && replan != null && replanning?.isActive != true
        if (asks) lastAttempt = now
        return asks
    }

    /** What [outcome] says about the position itself. */
    private fun Navigation.after(outcome: LocationOutcome) = when (outcome) {
        is LocationOutcome.Fix -> copy(
            notice = if (outcome.approximate) APPROXIMATE_NAVIGATION else null,
            roughFix = outcome.takeIf { (it.accuracyMeters ?: 0f) > navigator.maxAccuracy }
        )
        LocationOutcome.Disabled -> copy(notice = "Standort ist auf dem Gerät ausgeschaltet. Zum Navigieren einschalten.")
        LocationOutcome.Denied -> copy(
            notice = "Standort nicht freigegeben – ohne Standort kann die App nicht führen. " +
                "Freigabe in den Android-Einstellungen der App."
        )
        LocationOutcome.NoFix -> copy(notice = "Gerade kein Standort. Die Route bleibt sichtbar.")
    }

    private fun CoroutineScope.arrive(there: Navigation) {
        ended = true
        replanning?.cancel()
        waiting?.cancel()
        state.value = there.copy(speechProblem = voice.problem)
        launch(start = CoroutineStart.UNDISPATCHED) {
            if (voice.busy) voice.awaitSilence()
            if (there.routeNotice == null) there.progress?.let { voice.guide(announcer, it) }
            this@arrive.cancel()
        }
    }

    private fun CoroutineScope.replanFrom(fix: LocationOutcome.Fix) {
        replanning = launch {
            // Often the route is there before these words would be over; then its own say enough.
            val told = launch {
                delay(TELL_AFTER_MS)
                voice.awaitSilence()
                if (awaySince != null) voice.sayWhole(Announcement("Abseits der Route. Neue Route wird berechnet.", null))
            }
            val fresh = planningResult { checkNotNull(replan)(fix.point) }.getOrNull()
            ensureActive()
            if (fresh != null) {
                told.cancel()
                this@replanFrom.goOn(fresh, fix)
            } else if (awaySince != null) {
                state.value = state.value?.copy(
                    routeNotice = "Abseits der Route – neue Route gerade nicht möglich. Neuer Versuch in Kürze."
                )
            }
        }
    }

    /** Leads along [fresh] from now on, which begins at [fix]. */
    private fun CoroutineScope.goOn(fresh: BicycleRoute, fix: LocationOutcome.Fix) {
        navigator = Navigator(fresh, pace)
        announcer = turnAnnouncer(pace, "Neue Route.", speedNow(), clock)
        awaySince = null
        val begun = navigator.update(fix, clock())
        // The rider went on while the route was planned.
        val progress = newest?.takeIf { it !== fix }?.let { navigator.update(it, clock()) } ?: begun
        state.value = state.value?.copy(route = fresh, progress = progress, routeNotice = null)
        ensureActive()
        onRoute(fresh)
        ensureActive()
        waiting?.cancel()
        waiting = launch(start = CoroutineStart.UNDISPATCHED) {
            if (progress == null || !isUrgent(progress)) voice.awaitSilence()
            val now = state.value?.takeIf { it.routeNotice == null } ?: return@launch
            now.progress?.let { voice.guide(announcer, it, whole = holds) }
        }
    }

    /**
     * Who turns off the route gets no farther along it, so the announcer takes them for slow and would say the first turn of a new
     * route too late. Riding, the straight way since then tells better. On foot the slowest and the fastest are close together.
     */
    private fun speedNow(): Double {
        val (since, from) = left?.takeIf { pace != Pace.WALK } ?: return announcer.speed
        val seconds = maxOf(1.0, (clock() - since) / MILLIS_PER_SECOND.toDouble())
        val straight = meters(from, newest?.point ?: from) / seconds
        return maxOf(announcer.speed, straight.coerceAtMost(pace.speeds.max))
    }

    private companion object {
        const val PRECISE_ENOUGH = 30f
        const val AWAY_FOR_MS = 6_000L
        const val REPLAN_EVERY_MS = 15_000L
        const val TELL_AFTER_MS = 2_000L

        /** Until the next position, and "Jetzt rechts abbiegen auf …". */
        const val URGENT_SECONDS = 4.0
    }
}
