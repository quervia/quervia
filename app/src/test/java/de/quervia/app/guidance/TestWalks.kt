package de.quervia.app.guidance

import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.LocationOutcome
import de.quervia.app.data.MapPoint
import de.quervia.app.data.parseRoute
import kotlin.math.cos
import kotlin.math.hypot
import org.json.JSONObject
import org.junit.Assert.assertTrue

/**
 * Walks between landmarks as the gateway answers them: what `motis_walk` in `backend/motis.py` makes of recorded answers of the
 * real route service, `backend/tests/fixtures/motis/walk_*.json`. Of the walk in Köln only the gateway's answer is kept.
 */
internal enum class RecordedWalk(private val file: String) {
    /** Gravel paths in the park, two flights of stairs straight ahead near its end. */
    BERLIN("berlin_tiergarten"),

    /** Up to the castle: stairs, a landing and stairs again within 45 metres. */
    HEIDELBERG("heidelberg_schloss"),

    /** From the cathedral through the inner city, many turns close together. */
    KOELN("koeln_dom_neumarkt"),

    /** Four manoeuvres within 15 metres, one of them stairs. */
    MUENCHEN("muenchen_hofgarten"),

    /** Three named flights of stairs and turns 5 to 40 metres apart. */
    WUPPERTAL("wuppertal_toelleturm");

    val route: BicycleRoute by lazy {
        val answer = checkNotNull(javaClass.classLoader?.getResource("walks/$file.json")) { "no recorded walk $file" }
        parseRoute(JSONObject(answer.readText()))
    }
}

/** One announcement of a walk: when it came, how far along the route the walker was, and where the guidance was. */
internal data class Told(val seconds: Double, val along: Double, val announcement: Announcement, val progress: NavigationProgress) {
    val text get() = announcement.text
    val spoken get() = !announcement.quiet
    val until get() = seconds + speechSeconds(text)

    /** How far ahead the next thing to do lay. */
    val ahead get() = progress.ahead.firstOrNull { (step, _) -> !step.goesOn }?.second ?: progress.metersToNext
}

private const val METERS_PER_DEGREE = 111_195.0

/** This place moved by metres to the [east] and [north]. */
internal fun MapPoint.moved(east: Double, north: Double) =
    MapPoint(latitude + north / METERS_PER_DEGREE, longitude + east / (METERS_PER_DEGREE * cos(Math.toRadians(latitude))))

/** A way through [places] in metres east and north of Cologne Cathedral, planned at [speed] metres per second. */
internal fun way(places: List<Pair<Double, Double>>, speed: Double): BicycleRoute {
    val meters = places.zipWithNext { a, b -> hypot(b.first - a.first, b.second - a.second) }.sum()
    return BicycleRoute(places.map { (east, north) -> MapPoint(50.9413, 6.9583).moved(east, north) }, meters, meters / speed)
}

/** A second under way: where someone is, how much of the way is left from there, and the position the device gives, if any. */
internal class Second(val at: MapPoint, val left: Double, val fix: MapPoint? = at)

/** Over in the second [end] with at most [near] metres left, and at most [soon] seconds with a position after getting there. */
internal fun List<Second>.assertOverInTime(where: String, end: Int?, near: Double, soon: Int) {
    val there = indexOfFirst { it.left == 0.0 && it.fix != null }
    val over = end ?: throw AssertionError("$where: never over")
    assertTrue("$where: over after $over s with ${this[over].left} m left, there after $there s", this[over].left <= near)
    val waited = (there..over).count { this[it].fix != null }
    assertTrue("$where: over after $over s, there after $there s, $waited of them with a position", waited <= soon)
}

/** Where a walker is after some metres along a route. */
internal class WalkLine(private val route: BicycleRoute) {
    private val perDegree = METERS_PER_DEGREE
    private val perLongitude = perDegree * cos(Math.toRadians(route.points.first().latitude))
    private val along = route.points.zipWithNext { a, b ->
        hypot((b.latitude - a.latitude) * perDegree, (b.longitude - a.longitude) * perLongitude)
    }.runningFold(0.0, Double::plus)
    val length get() = along.last()

    /** [aside] metres to the right of the route. */
    fun at(meters: Double, aside: Double = 0.0): MapPoint {
        val leg = along.indexOfLast { it <= meters }.coerceIn(0, along.size - 2)
        val a = route.points[leg]
        val b = route.points[leg + 1]
        val length = along[leg + 1] - along[leg]
        val share = if (length > 0) ((meters - along[leg]) / length).coerceIn(0.0, 1.0) else 0.0
        val east = (b.longitude - a.longitude) * perLongitude
        val north = (b.latitude - a.latitude) * perDegree
        val across = if (length > 0) aside / length else 0.0
        return MapPoint(
            a.latitude + (north * share - east * across) / perDegree,
            a.longitude + (east * share + north * across) / perLongitude
        )
    }
}

/** Where along the route each thing to do lies, in metres; a way that only goes on is none. */
internal fun manoeuvres(route: BicycleRoute): List<Pair<RouteStep, Double>> {
    val start = Navigator(route, Pace.WALK).update(LocationOutcome.Fix(route.points.first(), 5f, false))!!
    return start.ahead.filter { (step, _) -> !step.goesOn && step.turn != Turn.ARRIVE }
}

/**
 * Walks [route] with a fix a second and returns all that is announced. [speed] in metres per second by the second; a fix lies
 * [aside] metres beside the route, also by the second.
 */
internal fun walk(route: BicycleRoute, speed: (Int) -> Double, aside: (Int) -> Double = { 0.0 }): List<Told> {
    val line = WalkLine(route)
    val navigator = Navigator(route, Pace.WALK)
    var second = 0
    val announcer = turnAnnouncer(Pace.WALK) { second * 1000L }
    var along = 0.0
    val told = mutableListOf<Told>()
    while (along <= line.length && second < LONGEST_WALK_SECONDS) {
        val progress = navigator.update(LocationOutcome.Fix(line.at(along, aside(second)), 5f, false), second * 1_000L)!!
        announcer.next(progress)?.let { told += Told(second.toDouble(), along, it, progress) }
        if (progress.arrived) break
        along += speed(second)
        second++
    }
    return told
}

private const val LONGEST_WALK_SECONDS = 7_200
