package de.quervia.app.car

import android.text.SpannableString
import android.text.Spanned
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.constraints.ConstraintManager
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.DistanceSpan
import androidx.car.app.model.DurationSpan
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.SearchTemplate
import androidx.car.app.model.SectionedItemList
import androidx.car.app.model.Template
import androidx.car.app.navigation.model.RoutePreviewNavigationTemplate
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import de.quervia.app.data.Place
import de.quervia.app.data.PlanningException
import de.quervia.app.data.label
import de.quervia.app.guidance.distanceLabel
import de.quervia.app.guidance.durationLabel
import de.quervia.app.guidance.routeArrival
import de.quervia.app.guidance.routeClosuresLabel
import de.quervia.app.guidance.routeJamsLabel
import de.quervia.app.planner.Endpoint
import de.quervia.app.planner.NavigationRequest
import de.quervia.app.planner.SUGGEST_FROM
import de.quervia.app.planner.label
import de.quervia.app.transit.label
import java.time.ZonedDateTime
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Work of one screen; it ends with the screen, so an answer that comes after the driver went back is dropped. */
private fun Screen.work(parent: CoroutineScope): CoroutineScope {
    val scope = CoroutineScope(parent.coroutineContext + SupervisorJob(parent.coroutineContext[Job]))
    lifecycle.addObserver(object : DefaultLifecycleObserver {
        override fun onDestroy(owner: LifecycleOwner) = scope.cancel()
    })
    return scope
}

/** Android Auto asks for at least six rows; this many when the car does not say. */
private const val FALLBACK_LIST_ROWS = 6

/** How many rows the car allows in a list while driving. */
private fun CarContext.listLimit(): Int = runCatching {
    getCarService(ConstraintManager::class.java).getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_LIST)
}.getOrDefault(FALLBACK_LIST_ROWS).coerceAtLeast(1)

internal fun Endpoint.title(): String = label ?: "Punkt auf der Karte"

private fun problemTemplate(problem: CarProblem, retry: (() -> Unit)?): Template = MessageTemplate.Builder(problem.text)
    .setTitle(problem.title)
    .setHeaderAction(Action.BACK)
    .apply {
        if (problem.retry && retry != null) addAction(Action.Builder().setTitle("Erneut versuchen").setOnClickListener { retry() }.build())
    }
    .build()

/** Choosing a destination in the car: the phone's favourites and recent destinations, and the search. */
internal class DestinationsCarScreen(
    carContext: CarContext,
    private val planner: CarPlanner,
    private val map: CarMap?,
    scope: CoroutineScope,
    private val clock: () -> ZonedDateTime
) : Screen(carContext) {
    private val work = work(scope)
    private var checked = false
    private var problem: CarProblem? = null

    init {
        work.launch {
            problem = planner.unavailable()
            checked = true
            invalidate()
            if (problem == null) planner.locate()
        }
    }

    override fun onGetTemplate(): Template {
        problem?.let { return problemTemplate(it, null) }
        val builder = ListTemplate.Builder().setTitle("Ziel wählen").setHeaderAction(Action.BACK)
            .setActionStrip(
                ActionStrip.Builder().addAction(
                    Action.Builder().setTitle("Suchen").setOnClickListener {
                        screenManager.push(SearchCarScreen(carContext, planner, map, work, clock))
                    }.build()
                ).build()
            )
        if (!checked) return builder.setLoading(true).build()
        val saved = planner.destinations()
        val limit = carContext.listLimit()
        val favorites = saved.favorites.take(limit)
        val recents = saved.recents.filterNot { recent -> favorites.any { it.point == recent.point } }.take(limit - favorites.size)
        if (favorites.isEmpty() && recents.isEmpty()) {
            return builder.setSingleList(ItemList.Builder().setNoItemsMessage(EMPTY).build()).build()
        }
        fun list(endpoints: List<Endpoint>) = ItemList.Builder().apply {
            endpoints.forEach { endpoint ->
                addItem(
                    Row.Builder().setTitle(endpoint.title()).setBrowsable(true).setOnClickListener {
                        screenManager.push(RoutePreviewCarScreen(carContext, planner, map, work, clock, endpoint))
                    }.build()
                )
            }
        }.build()
        if (favorites.isNotEmpty()) builder.addSectionedList(SectionedItemList.create(list(favorites), "Favoriten"))
        if (recents.isNotEmpty()) builder.addSectionedList(SectionedItemList.create(list(recents), "Zuletzt"))
        return builder.build()
    }

    companion object {
        const val EMPTY = "Noch keine Favoriten oder letzten Ziele. Mit „Suchen“ ein Ziel finden."
    }
}

/**
 * The search in the car. Like on the phone: from three characters after a short pause, a submitted search at once from two;
 * a newer search drops the answer of the one before. The car itself hides the keyboard while driving.
 */
internal class SearchCarScreen(
    carContext: CarContext,
    private val planner: CarPlanner,
    private val map: CarMap?,
    scope: CoroutineScope,
    private val clock: () -> ZonedDateTime,
    /** A search asked for by another app or the Assistant, ranked near the position it names instead of near the car. */
    private val asked: NavigationRequest.Search? = null
) : Screen(carContext),
    SearchTemplate.SearchCallback {
    private val work = work(scope)
    private var text = asked?.query.orEmpty()
    private var request: Job? = null
    private var loading = false
    private var places: List<Place> = emptyList()
    private var message: String? = null

    init {
        asked?.let { query(it.query, pauseMillis = 0, minimum = 2, spinner = true) }
    }

    override fun onSearchTextChanged(searchText: String) {
        text = searchText
        query(searchText, PAUSE_MS, SUGGEST_FROM)
    }

    override fun onSearchSubmitted(searchText: String) {
        text = searchText
        query(searchText, 0, 2)
    }

    private fun query(searchText: String, pauseMillis: Long, minimum: Int, spinner: Boolean = false) {
        request?.cancel()
        val query = searchText.trim()
        if (query.length < minimum) {
            if (pauseMillis > 0 && query.length < SUGGEST_FROM) {
                places = emptyList()
                message = null
                loading = false
                invalidate()
            }
            return
        }
        request = work.launch {
            delay(pauseMillis)
            // While typing the list just stays until the answer: Android Auto rebuilds a loading search screen without keyboard and text.
            if (spinner) {
                loading = true
                invalidate()
            }
            val answer = try {
                Result.success(planner.search(query, asked?.near))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (
                // Every failure goes to the message below the search; a PlanningException brings its own words.
                @Suppress("TooGenericExceptionCaught")
                other: Exception
            ) {
                Result.failure(other)
            }
            loading = false
            places = answer.getOrDefault(emptyList())
            message = answer.exceptionOrNull()
                ?.let { (it as? PlanningException)?.userMessage ?: "Suche gerade nicht möglich. Erneut versuchen." }
                ?: if (places.isEmpty()) "Nichts gefunden für „$query“." else null
            invalidate()
        }
    }

    override fun onGetTemplate(): Template {
        val builder = SearchTemplate.Builder(this).setHeaderAction(Action.BACK).setInitialSearchText(text).setSearchHint("Ziel suchen")
            .setShowKeyboardByDefault(text.isEmpty())
        if (loading) return builder.setLoading(true).build()
        val list = ItemList.Builder()
        places.take(carContext.listLimit()).forEach { place ->
            list.addItem(
                Row.Builder().setTitle(place.name).apply { place.locality?.let { addText(it) } }.setBrowsable(true).setOnClickListener {
                    screenManager.push(RoutePreviewCarScreen(carContext, planner, map, work, clock, place.endpoint()))
                }.build()
            )
        }
        message?.let { list.setNoItemsMessage(it) }
        return builder.setItemList(list.build()).build()
    }

    private companion object {
        const val PAUSE_MS = 300L
    }
}

/** The planned car route to one destination, with "Los"; the route shows on the map until the driver goes back or starts. */
internal class RoutePreviewCarScreen(
    carContext: CarContext,
    private val planner: CarPlanner,
    private val map: CarMap?,
    scope: CoroutineScope,
    private val clock: () -> ZonedDateTime,
    private val destination: Endpoint
) : Screen(carContext) {
    private val work = work(scope)
    private var plan: CarPlan? = null

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                map?.preview(null)
            }
        })
        plan()
    }

    private fun plan() {
        plan = null
        invalidate()
        work.launch {
            val result = planner.plan(destination)
            plan = result
            map?.preview((result as? CarPlan.Ready)?.route)
            invalidate()
        }
    }

    override fun onGetTemplate(): Template {
        val builder = RoutePreviewNavigationTemplate.Builder().setTitle(destination.title()).setHeaderAction(Action.BACK)
        return when (val current = plan) {
            null -> builder.setLoading(true).build()
            is CarPlan.Failed -> problemTemplate(current.problem) { plan() }
            is CarPlan.Ready ->
                builder
                    .setItemList(
                        ItemList.Builder().addItem(routeRow(current, clock())).setOnSelectedListener { }.setSelectedIndex(0).build()
                    )
                    .setNavigateAction(
                        Action.Builder().setTitle("Los").setOnClickListener {
                            planner.start(current)
                            map?.preview(null)
                            screenManager.popToRoot()
                        }.build()
                    )
                    .build()
        }
    }

    companion object {
        /** Duration and distance as the car shows them, with the arrival time as on the phone. */
        fun routeRow(plan: CarPlan.Ready, now: ZonedDateTime): Row {
            val seconds = plan.route.travelSeconds
            val arrival = routeArrival(now, seconds)
            val title =
                SpannableString(
                    "${durationLabel(seconds)} · Ankunft ca. ${String.format(Locale.GERMANY, "%02d:%02d", arrival.hour, arrival.minute)}"
                )
            title.setSpan(DurationSpan.create(carSeconds(seconds)), 0, durationLabel(seconds).length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
            val distance = distanceLabel(plan.route.meters)
            val text = SpannableString(distance)
            text.setSpan(DistanceSpan.create(carDistance(plan.route.meters)), 0, distance.length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
            return Row.Builder().setTitle(title).addText(text)
                .apply {
                    // The closure first: the car's screen may cut the line short.
                    listOfNotNull(routeClosuresLabel(plan.route.incidents), routeJamsLabel(plan.route.jams))
                        .joinToString(" · ").takeIf { it.isNotEmpty() }?.let(::addText)
                }
                .build()
        }
    }
}
