package de.quervia.app.guidance

import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.LocationOutcome
import de.quervia.app.data.METERS_PER_DEGREE_LATITUDE
import de.quervia.app.data.METERS_PER_DEGREE_LONGITUDE_AT_EQUATOR
import de.quervia.app.data.MapPoint
import de.quervia.app.transit.LiveRides
import de.quervia.app.transit.NOT_KNOWN
import de.quervia.app.transit.PassedStop
import de.quervia.app.transit.Rental
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.TransitLeg
import de.quervia.app.transit.TransitStop
import de.quervia.app.transit.clock
import de.quervia.app.transit.delayLabel
import de.quervia.app.transit.lastKnownNote
import de.quervia.app.transit.modeLabel
import de.quervia.app.transit.running
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlin.math.cos
import kotlin.math.hypot

/** Where a guided connection stands; times include the latest live data. */
internal sealed interface TransitStage {
    /**
     * On foot, or with [cycling] by bicycle, along leg [leg]; [ride] is the ride the leg leads to, null when it leads to the
     * destination. The own bicycle is left at the stop of [ride]; a rental one ([rental]) where its system takes it back.
     * [pickUp]: this walk leads to a rental bicycle. [transfer]: a ride came before. [away]: the rider has left the planned way
     * for a while; the metres in a straight line to where the leg ends, as the planned turns no longer fit.
     */
    data class Walk(
        val leg: Int,
        val progress: NavigationProgress?,
        val ride: TransitLeg?,
        val departure: Instant?,
        val cycling: Boolean = false,
        val transfer: Boolean = leg > 0,
        val rental: Rental? = null,
        val pickUp: Rental? = null,
        val away: Double? = null
    ) : TransitStage {
        /** On foot straight to a departure, which then has its strip, not first to leave or fetch a bicycle. */
        val leadsToDeparture get() = !cycling && pickUp == null

        /** Metres to what the head shows: off the way straight to where the leg ends, else to the next turn; null once there. */
        val metersShown get() = away ?: progress?.takeIf { !it.arrived }?.metersToNext
    }

    /** At the stop, before [ride] leaves at [departure]. */
    data class Wait(val leg: Int, val ride: TransitLeg, val departure: Instant) : TransitStage

    /**
     * On board; [stopsLeft] counts the stops still to come including the one to get off at. [getOffNext]: that stop is next and
     * the arrival there is near, „Gleich aussteigen“. [exitSoon]: the stop to get off at is next and close, within 200 m on the
     * line or, without a usable position, 30 s before the arrival: time to get off. [again]: that was told too early once before.
     */
    data class Ride(
        val leg: Int,
        val ride: TransitLeg,
        val stopsLeft: Int,
        val arrival: Instant,
        val exitSoon: Boolean = false,
        val getOffNext: Boolean = stopsLeft <= 1,
        val again: Boolean = false
    ) : TransitStage {
        /** The stop to get off at is the next one, however far off; [getOffNext] says when to get ready. */
        val exitNext get() = stopsLeft <= 1

        /** Index in [TransitLeg.stops] of the next stop to pass; the size of the list when the stop to get off at is next. */
        val nextStop get() = ride.stops.size + 1 - stopsLeft
    }
    data object Arrived : TransitStage
}

/**
 * Why the guided connection may no longer work, about the ride of leg [leg]. [certain]: it is gone for sure, cancelled or
 * left without the rider, so the guidance switches to a new connection by itself. Else it is only foreseen, from live data or the
 * walking pace, and a new connection is offered while the old one stays until its departure is really over.
 */
internal data class TransitProblem(
    val text: String,
    val certain: Boolean,
    val leg: Int,
    /** The ride itself does not run, as opposed to being out of reach. */
    val cancelled: Boolean = false,
    /** Why the ride is out of reach, in one sentence: "Die 16 kommt später, RE5 wartet nicht." */
    val why: String? = null,
    /** Set where the cancellation is only the last known state: when it was told. */
    val lastKnown: Instant? = null
) {
    /** [text] as it stands on screen: "Stadtbahn 18 fällt aus (Stand 14:05)." */
    val shown get() = if (lastKnown == null) text else text.removeSuffix(".") + lastKnownNote(lastKnown, null) + "."

    /** The ride of [connection] it is about; a cancelled one as it was planned, not with a delay told before. */
    fun rideIn(connection: TransitConnection): TransitLeg? =
        (if (cancelled) connection.running { NOT_KNOWN } else connection).legs.getOrNull(leg)
}

/** A line as the subject of a sentence: "Die 16" for a bare number, else its name ("RE5"). */
internal fun lineSubject(leg: TransitLeg) = leg.lineLabel.let { if (it.all(Char::isDigit)) "Die $it" else it }

/**
 * Where a new search for the rest of the way starts: on foot or waiting from [point] at once; in a vehicle from the stop
 * [stop] where the ride of leg [ride] arrives, at [time]. That ride then stays ahead of the connection found.
 */
internal data class ReplanStart(val point: MapPoint, val stop: TransitStop?, val time: Instant, val ride: Int? = null)

/**
 * When a leg leaves and arrives with fresh live data and the delay seen on the line, else by the timetable, and when its ride is at
 * each passed stop. The delays are seconds behind the timetable, null where nothing live is known, and always null on foot or by
 * bicycle.
 */
internal data class LegTimes(
    val departure: Instant,
    val departureDelay: Long?,
    val arrival: Instant,
    val arrivalDelay: Long?,
    val stops: List<Instant> = emptyList(),
    val cancelled: Boolean = false,
    /** Set where [cancelled] is only the last known state: when it was told. */
    val lastKnown: Instant? = null,
    /** When it is expected to leave and arrive, which the guidance decides by; not shown, but no verdict beside it may contradict it. */
    val leaves: Instant = departure,
    val arrives: Instant = arrival
)

/** The connection as it runs by [times], which know each of its legs; itself where they do not. */
internal fun TransitConnection.at(times: List<LegTimes>): TransitConnection {
    if (times.size != legs.size) return this
    val now = legs.zip(times, TransitLeg::at)
    return copy(departure = now.first().departure, arrival = now.last().arrival, legs = now)
}

/** The leg as it runs by [times]. */
internal fun TransitLeg.at(times: LegTimes) = copy(
    departure = times.departure,
    arrival = times.arrival,
    departureDelay = times.departureDelay,
    arrivalDelay = times.arrivalDelay,
    cancelled = times.cancelled,
    lastKnown = times.lastKnown
)

internal data class TransitProgress(
    val stage: TransitStage,
    val position: MapPoint?,
    val arrival: Instant,
    /** A ride ahead that no longer runs or was missed, or a transfer that can no longer be made; each calls for a new search. */
    val problem: TransitProblem? = null,
    /** Every leg's times as now known, in the order of the legs, for the connection's timeline during guidance. */
    val times: List<LegTimes> = emptyList(),
    /** The moment this progress holds for, the guidance's own clock; minutes to a departure are counted from it. */
    val at: Instant? = null,
    /**
     * On a ride, the metres along its line that fixes on the line have reached; they never go back, so a line that doubles
     * back or runs in a loop is cut where the rider is, not where it passes the same place again.
     */
    val rideMeters: Double? = null,
    /** The times of the ride boarded next: on the way to its stop or waiting there. */
    val boarding: LegTimes? = null
) {
    val arrived get() = stage == TransitStage.Arrived
}

/**
 * Follows a rider through one connection: walking and cycling legs turn by turn. On a ride, precise fixes on its line decide
 * which stops lie behind and when the rider is at the stop to get off at; without them the clock counts on, with the
 * delay observed on the line or, before any, the one from the live data, so stops are counted even underground. What the service told
 * of the rides moves departures, arrivals and passed stops: what is shown goes back to the timetable with the age of that, what is
 * decided stays by the last delay told, so nothing jumps while the live data are gone. Two things outweigh a delay no longer confirmed: a
 * position seen since on the way, and the timetable for when to get off ([GettingOff]).
 */
internal class TransitGuide private constructor(
    val connection: TransitConnection,
    val rides: LiveRides,
    seen: RideTrack?,
    private val unjoined: TransitLeg? = null,
    private val pace: WalkPace? = null,
    told: GettingOff? = null
) {
    /** [pace]: the walk the rider is on in the connection followed so far, kept where this one walks to the same stop. */
    constructor(connection: TransitConnection, rides: LiveRides, pace: WalkPace? = null) : this(connection, rides, null, pace = pace)

    private val legs = connection.legs.also { legs -> require(legs.isNotEmpty() && legs.all { it.points.isNotEmpty() }) }

    /** The same legs by the timetable alone, which every delay counts from. */
    private val plan = connection.running { NOT_KNOWN }.legs
    private val walkers = legs.withIndex().associate { (i, leg) -> leg to walkRoute(i)?.let { Navigator(it, reached = Reached()) } }

    // A ride whose line is a single point says nothing about the way along it; such a ride is counted by the clock alone.
    private val tracks = plan.mapIndexed { i, leg ->
        when {
            leg.onStreet || leg.points.distinct().size < 2 -> null
            i == 0 && seen != null -> RideTrack(leg, seen)
            else -> RideTrack(leg)
        }
    }
    private var index = 0
    private var position: MapPoint? = null

    /** When a precise fix gave [position]. */
    private var positionAt: Instant? = null
    private var walkProgress: NavigationProgress? = null

    /** When a precise fix last placed the rider on the current walk; its progress is only as current as that. */
    private var walkSeen: Instant? = null

    /** The last verdict on whether the current walk ends too late, kept while no fresh fix says more, with the departure it was for. */
    private var lastLateWalk: Pair<TransitProblem?, Instant>? = null
    private var problem: TransitProblem? = null

    /** Since when precise fixes lie off the way of the current walk or bicycle ride; null while on it. */
    private var offSince: Instant? = null

    /** A precise fix still off the way came [OFF_WAY_SECONDS] after the first one: the rider has left it, not a stray fix. */
    private var offWay = false

    /** What the rider of each ride was told about getting off. */
    private val exits = legs.indices.map { i -> told?.takeIf { i == 0 } ?: GettingOff() }

    /** Rides whose stop or line a precise fix has reached since the walk to them ended. */
    private val seenAt = mutableSetOf<Int>()

    /** When the rider had each leg behind them, at the latest when it was expected to end. */
    private val endedAt = mutableMapOf<Int, Instant>()

    /** The rides to ask about: the current one and those ahead first; none once the last one is over. */
    val urgentFirst: List<TransitLeg>
        get() = legs.indices.sortedBy { it < index }.map { legs[it] }.filterNot { it.onStreet || nextRide(index) == null }

    fun update(fix: LocationOutcome.Fix?, now: Instant): TransitProgress {
        val precise = fix?.takeIf { (it.accuracyMeters ?: 0f) <= PRECISE_ENOUGH }
        if (precise != null) {
            position = precise.point
            positionAt = now
        }
        advance(fix, now)
        if (precise != null && atRide(index, precise.point)) seenAt += index
        val shown = times()
        val stage = stage(shown, now)
        val boarding = nextRide(index)?.first?.takeIf { stage !is TransitStage.Ride }
        if (boarding != null) exits[boarding].notOnBoard(late = !now.isBefore(plan[boarding].arrival))
        problem = if (stage == TransitStage.Arrived) null else problem(now)
        return TransitProgress(
            stage,
            walkProgress?.position?.takeIf { stage is TransitStage.Walk } ?: position,
            shown.last().arrival,
            problem,
            shown,
            now,
            tracks.getOrNull(index)?.traveled?.takeIf { it > 0.0 && stage is TransitStage.Ride },
            boarding = boarding?.let { shown[it] }
        )
    }

    /** Goes on to the leg the rider is on by [fix] and the clock. */
    private fun advance(fix: LocationOutcome.Fix?, now: Instant) {
        while (index < legs.size) {
            tracks[index]?.update(fix, now, rides.expected(legs[index]))
            if (legs[index].onStreet) follow(legs[index], fix, now)
            if (!done(index, fix, now)) break
            endedAt[index] = minOf(now, expectedArrival(index))
            if (!legs[index].onStreet) changeAfter(index)
            index++
            walkProgress = null
            walkSeen = null
            lastLateWalk = null
            offSince = null
            offWay = false
        }
    }

    /** The ride of leg [i] is over. Reached only after its planned departure, the next one cannot run by its timetable for this rider. */
    private fun changeAfter(i: Int) {
        val (next, _) = nextRide(i + 1) ?: return
        if (endedAt.getValue(i).isAfter(plan[next].departure)) exits[next].notOnBoard(late = true)
    }

    /** Whether [here] is at the stop or on the line of the ride of leg [i]; never on foot. */
    private fun atRide(i: Int, here: MapPoint): Boolean {
        val leg = legs.getOrNull(i)?.takeIf { !it.onStreet } ?: return false
        return distance(here, leg.points.first()) <= AT_STOP_METERS || tracks[i]?.awaySince == null
    }

    private fun stage(shown: List<LegTimes>, now: Instant): TransitStage {
        val leg = legs.getOrNull(index)
        return when {
            leg == null -> TransitStage.Arrived
            leg.onStreet -> walk(leg, shown)
            !onBoard(index, now) -> TransitStage.Wait(index, leg, shown[index].departure)
            else -> ride(leg, shown, now)
        }
    }

    private fun walk(leg: TransitLeg, shown: List<LegTimes>): TransitStage.Walk {
        val ride = nextRide(index)
        return TransitStage.Walk(
            index,
            walkProgress,
            ride?.second,
            ride?.let { shown[it.first].departure },
            leg.cycling,
            transfer = (0 until index).any { !legs[it].onStreet },
            rental = leg.rental?.takeIf { leg.cycling },
            pickUp = legs.getOrNull(index + 1)?.takeIf { leg.walking && it.rented }?.rental,
            away = if (offWay) position?.let { distance(it, leg.points.last()) } else null
        )
    }

    private fun ride(leg: TransitLeg, shown: List<LegTimes>, now: Instant): TransitStage.Ride {
        val exit = exits[index]
        val meters = tracks[index]?.takeIf { it.onLine(now) }?.metersToExit
        exit.update(now, meters, arrivalOf(index)) { lastStopPassed(index, it, now) }
        // By the clock alone a stop told to be the next one stays it.
        val left = if (exit.ready && meters == null) 1 else stopsLeft(index, now)
        return TransitStage.Ride(index, leg, left, shown[index].arrival, exit.now, exit.ready, exit.again)
    }

    /** Every leg's times as they are shown: by what is known of its ride now, never by a delay told too long ago. */
    private fun times(): List<LegTimes> {
        var carried = 0L
        return legs.indices.map { i ->
            val leg = plan[i]
            if (leg.onStreet) {
                LegTimes(leg.departure.plusSeconds(carried), null, leg.arrival.plusSeconds(carried), null)
            } else {
                val told = rides.shown(legs[i])
                // The rider's own way along the line shows a delay the service does not know, but not that a ride is on time.
                val own = tracks[i]?.delay?.takeIf { delayLabel(it) != null }
                val arrival = listOfNotNull(told.arrivalDelay, own).maxOrNull()
                carried = arrival ?: 0L
                LegTimes(
                    leg.departure.plusSeconds(told.departureDelay ?: 0),
                    told.departureDelay,
                    leg.arrival.plusSeconds(carried),
                    arrival,
                    leg.stops.map { it.arrival.plusSeconds(carried) },
                    told.cancelled,
                    told.lastKnown,
                    expectedDeparture(i),
                    expectedArrival(i)
                )
            }
        }
    }

    /**
     * Where to search again from. In a vehicle the rider can only change at the stop it arrives at, so the search starts
     * there when the ride arrives, unless this very ride is the problem. Otherwise from [here], the newest known position, at [now].
     */
    fun replanFrom(now: Instant, here: MapPoint?): ReplanStart {
        val i = index.coerceAtMost(legs.lastIndex)
        val leg = legs[i]
        if (!leg.onStreet && onBoard(i, now) && problem?.leg != i) {
            return ReplanStart(leg.points.last(), leg.to, maxOf(now, expectedArrival(i)), ride = i)
        }
        // Without any position the rider is taken to be where the current leg starts: at the stop of a ride, or where the walk began.
        return (here ?: position ?: walkProgress?.position)?.let {
            ReplanStart(
                it,
                null,
                now
            )
        } ?: ReplanStart(leg.points.first(), leg.from, now)
    }

    /**
     * Guidance on [fresh], found from the stop the ride of leg [ride] arrives at, with that ride still ahead of it and all that is
     * known about it: its live state and the rider's way along its line. Null once the rider is past that ride.
     */
    fun continueWith(ride: Int, fresh: TransitConnection): TransitGuide? {
        val current = legs[ride].takeIf { index == ride && !it.onStreet } ?: return null
        // A first ride joined with the next one's goes on from where it was joined: the other connections start there.
        val leg = unjoined?.takeIf { ride == 0 } ?: current
        // A new connection that stays in this very vehicle goes on with it as one ride, not as the same trip boarded twice.
        val merged = fresh.legs.firstOrNull()?.takeIf { !it.onStreet && it.trip != null && it.trip == leg.trip }?.let(leg::through)
        val rest = if (merged != null) listOf(merged) + fresh.legs.drop(1) else listOf(leg) + fresh.legs
        rides.carry(current, rest.first())
        val way = TransitConnection(leg.departure, fresh.arrival, rest, fresh.live)
        return TransitGuide(way, rides, tracks[ride], merged?.let { leg }, told = exits[ride].takeIf { rest.first().to == current.to })
    }

    /** Moves the rider along the way of the street leg [leg] and notes when precise fixes leave it or come back to it. */
    private fun follow(leg: TransitLeg, fix: LocationOutcome.Fix?, now: Instant) {
        val walker = walkers[leg]
        if (fix == null || walker == null) return
        walkProgress = walker.update(fix) ?: walkProgress
        val off = walkProgress?.offRouteMeters?.takeIf { (fix.accuracyMeters ?: 0f) <= PRECISE_ENOUGH } ?: return
        walkSeen = now
        // Back only well within the way, so a rider beside it at about the limit does not flip between the two.
        if (off <= BACK_ON_WAY) {
            offSince = null
            offWay = false
        } else if (off > Navigator.OFF_ROUTE) {
            val since = offSince ?: now.also { offSince = it }
            offWay = offWay || !now.isBefore(since.plusSeconds(OFF_WAY_SECONDS))
        }
    }

    private fun done(i: Int, fix: LocationOutcome.Fix?, now: Instant): Boolean {
        val leg = legs[i]
        if (leg.onStreet) {
            val here = fix?.takeIf { (it.accuracyMeters ?: 0f) <= PRECISE_ENOUGH }?.point
            val near = here != null && leg.points.lastOrNull()?.let { distance(here, it) <= NEAR_STOP } == true
            val ride = nextRide(i) ?: return near
            // Off the planned way the rider may reach the station from another side and stand anywhere along its platform; only
            // a leg that ends at that stop, not one to a rental station on the way.
            val atPlatform = here != null &&
                offWay &&
                ride.first == i + 1 &&
                distance(here, ride.second.points.first()) <= PLATFORM_METERS
            // A walk towards a ride ends at the stop, when the ride is about to leave or when the rider is taken to be on it.
            val leaving = !now.isBefore(expectedDeparture(ride.first).minusSeconds(BOARDING_SECONDS))
            return near || atPlatform || leaving || onBoard(ride.first, now)
        }
        // On the line the position alone says whether the rider is there yet: a vehicle later than known must not end the ride
        // a stop early (Köln Süd before Köln West).
        tracks[i]?.takeIf { it.onLine(now) }?.let { return it.atExit }
        val atStop = fix != null &&
            (fix.accuracyMeters ?: 0f) <= PRECISE_ENOUGH &&
            leg.points.lastOrNull()?.let {
                distance(fix.point, it) <= NEAR_STOP * 2
            } == true
        return !now.isBefore(expectedArrival(i)) || (atStop && !now.isBefore(expectedArrival(i).minusSeconds(AT_EXIT_SECONDS)))
    }

    private fun nextRide(from: Int) = (from until legs.size).firstOrNull { !legs[it].onStreet }?.let { it to legs[it] }

    /**
     * The rider is taken to be on the ride of leg [i], the next one: seen on its way, though a later answer has it leave after now, or
     * by its expected departure, or by the timetable where that has to do.
     */
    private fun onBoard(i: Int, now: Instant): Boolean = boarded(i) || !now.isBefore(expectedDeparture(i)) || onBoardByTimetable(i, now)

    /**
     * A delay no longer confirmed keeps the rider waiting for the ride of leg [i] only until the call to get off is due without it, unless
     * a position shows that they have not left.
     */
    private fun onBoardByTimetable(i: Int, now: Instant): Boolean = !now.isBefore(plan[i].departure) &&
        !seenBefore(i, now) &&
        exits[i].due(now, arrivalOf(i)) { lastStopPassed(i, it, now) }

    /** A precise fix came in lately at the stop where the ride of leg [i] starts, or on the way there. */
    private fun seenBefore(i: Int, now: Instant): Boolean {
        val here = position?.takeIf { positionAt?.isBefore(now.minusSeconds(NOT_LEFT_SECONDS)) == false } ?: return false
        return distance(here, legs[i].points.first()) <= AT_STOP_METERS || index < i && offSince == null
    }

    /** When the ride of leg [i] is expected to leave, which the guidance goes by. */
    private fun expectedDeparture(i: Int): Instant = plan[i].departure.plusSeconds(rides.expected(legs[i]).laterDeparture)

    /** When leg [i] is expected to end, which the guidance goes by. */
    private fun expectedArrival(i: Int): Instant = plan[i].arrival.plusSeconds(arrivalShift(i))

    private fun arrivalShift(i: Int): Long {
        // A delay carries over into the walk and the arrival after it, until the next ride.
        val ride = (i downTo 0).firstOrNull { !legs[it].onStreet } ?: return 0
        val fed = rides.expected(legs[ride]).laterArrival
        val seen = tracks[ride]?.delay ?: fed
        // The delay seen on the line counts where the feed knows a smaller one or none, as when the timetable has slack before the stop;
        // seen on the way since, also where the feed told a larger one too long ago. Waiting at the stop shows nothing of the kind.
        return if (outweighed(ride)) seen else maxOf(fed, seen)
    }

    /** The service tells right now how late the ride of leg [i] is. */
    private fun confirmed(i: Int) = rides.shown(legs[i]).delayKnown

    /** Seen on the way since, and no longer confirmed, the delay told of the ride of leg [i] says nothing any more. */
    private fun outweighed(i: Int) = !confirmed(i) && seenSince(i) && boarded(i)

    /** The position on the line of the ride of leg [i] is newer than the last delay told of it. */
    private fun seenSince(i: Int) = tracks[i]?.seenAfter === rides.expected(legs[i])

    /**
     * When the ride of leg [i] arrives as far as getting off goes: as expected while the delay is confirmed. After that it is sure only by
     * the timetable, later where a position newer than that delay showed so, and earlier where an early arrival was told.
     */
    private fun arrivalOf(i: Int): GettingOff.Arrival {
        val expected = expectedArrival(i)
        val planned = plan[i].arrival
        val seen = tracks[i]?.delay?.takeIf { it > 0 && seenSince(i) }
        val sure = planned.plusSeconds(seen ?: minOf(0, rides.expected(legs[i]).laterArrival))
        val confirmed = confirmed(i)
        return GettingOff.Arrival(expected, if (confirmed) expected else sure, confirmed)
    }

    private fun stopsLeft(i: Int, now: Instant): Int {
        val track = tracks[i]
        if (track != null && track.onLine(now)) return legs[i].stops.indices.count { !track.passed(it) } + 1
        // By the clock. A stop counts as passed a little after its arrival, when the vehicle leaves it, and never before the position
        // says so.
        return plan[i].stops.indices.count { k -> track?.passed(k) != true && now.isBefore(passes(i, k).plusSeconds(LEAVE_SECONDS)) } + 1
    }

    /** With the ride of leg [i] arriving at [arrival], its last stop before the exit lies behind; where a position shows it, by that. */
    private fun lastStopPassed(i: Int, arrival: Instant, now: Instant): Boolean {
        val track = tracks[i]
        val stop = plan[i].stops.lastOrNull()
        if (stop == null || track?.passed(plan[i].stops.lastIndex) == true) return true
        val behind = stop.arrival.plus(Duration.between(plan[i].arrival, arrival)).plusSeconds(LEAVE_SECONDS)
        return track?.onLine(now) != true && !now.isBefore(behind)
    }

    /**
     * When the ride of leg [i] is at its stop [k]: as late as it is expected to arrive. One taken to have left later than that makes up for
     * it by the last stop before the exit, so that stop lies behind in time to get ready.
     */
    private fun passes(i: Int, k: Int): Instant {
        val leg = plan[i]
        val later = arrivalShift(i)
        val left = if (outweighed(i)) later else rides.expected(legs[i]).laterDeparture
        val rest = Duration.between(leg.stops[k].arrival, leg.stops.last().arrival).seconds
        val way = Duration.between(leg.departure, leg.stops.last().arrival).seconds
        // Not more than the whole way there, or the first stops would come after the last.
        val lost = if (left > later && way > 0) minOf(left - later, way) * rest / way else 0
        return leg.stops[k].arrival.plusSeconds(later + lost)
    }

    private fun problem(now: Instant): TransitProblem? = cancelledAhead() ?: left(now) ?: lostTransfer(now) ?: walkVerdict(now)

    private fun cancelledAhead(): TransitProblem? = (index until legs.size).firstNotNullOfOrNull { i ->
        rides.shown(legs[i]).takeIf { it.cancelled && !legs[i].onStreet }?.let { state ->
            TransitProblem("${lineOf(legs[i])} fällt aus.", certain = true, leg = i, cancelled = true, lastKnown = state.lastKnown)
        }
    }

    /** The current ride left without the rider. */
    private fun left(now: Instant): TransitProblem? = legs[index].takeIf { !it.onStreet && missed(index, now) }?.let { ride ->
        TransitProblem(
            "${lineOf(ride)} verpasst.",
            certain = true,
            leg = index,
            why = "${lineSubject(ride)} ist ohne dich abgefahren."
        )
    }

    /** The first transfer still ahead that is lost, also the one from a ride already left: its connecting ride may be the current one. */
    private fun lostTransfer(now: Instant): TransitProblem? =
        legs.indices.filter { !legs[it].onStreet }.zipWithNext().firstOrNull { (a, b) ->
            val walk = (a + 1 until b).sumOf { ChronoUnit.SECONDS.between(legs[it].departure, legs[it].arrival) }
            b >= index && (endedAt[a] ?: expectedArrival(a)).plusSeconds(walk).isAfter(expectedDeparture(b)) && !boarded(b)
        }?.let { (a, b) ->
            // Only once the departure is really over is the transfer gone; until then the connecting ride may still wait.
            val over = !now.isBefore(expectedDeparture(b).plusSeconds(GONE_SECONDS))
            val transfer = "Anschluss an ${lineOf(legs[b])}"
            TransitProblem(
                if (over) "$transfer verpasst." else "$transfer ist laut Live-Daten nicht zu schaffen.",
                certain = over,
                leg = b,
                why = "${lineSubject(legs[a])} kommt später, ${legs[b].lineLabel} wartet nicht."
            )
        }

    /** Whether the current walk ends too late for its ride. */
    private fun walkVerdict(now: Instant): TransitProblem? {
        // In a station the fixes fade and the last good one lies well behind the rider: without a fresh fix the last verdict stands.
        val departure = nextRide(index)?.let { expectedDeparture(it.first) }
        if (walkSeen?.let { Duration.between(it, now).seconds <= FRESH_SECONDS } != true) {
            // A departure moved since says nothing about the rider's way; the old verdict named the old time.
            return lastLateWalk?.takeIf { it.second == departure }?.first
        }
        return lateWalk(now).also { problem -> lastLateWalk = departure?.let { problem to it } }
    }

    /** Even at a brisk pace on foot, or at the planned one by bicycle, the rest of the way ends after the ride has left. */
    private fun lateWalk(now: Instant): TransitProblem? {
        val walking = walkProgress?.takeIf { legs[index].onStreet && !it.arrived }
        val next = nextRide(index)
        if (walking == null || next == null) return null
        val (ride, leg) = next
        // Off the planned way for a while, as through another entrance of a station, progress along it stands still and says
        // nothing; the way straight to the end of the walk is then the better guess. A single stray fix beside the way is not enough.
        val meters = if (offWay) distance(walking.position, legs[index].points.last()) else walking.remainingMeters
        // The rest at the planned pace.
        val planned = if (walking.remainingMeters > 0) walking.remainingSeconds * meters / walking.remainingMeters else 0.0
        val seconds = if (legs[index].cycling) planned else minOf(planned, meters / BRISK_WALK)
        return if (now.plusSeconds(seconds.toLong()).isAfter(expectedDeparture(ride).plusSeconds(LATE_WALK_SECONDS))) {
            TransitProblem(
                "${lineOf(leg)} um ${clock(expectedDeparture(ride))} ist zu Fuß kaum noch zu schaffen.",
                certain = false,
                leg = ride
            )
        } else {
            null
        }
    }

    /** The rider has been seen on the line of the ride of leg [i], well away from where it starts. */
    private fun boarded(i: Int) = (tracks[i]?.traveled ?: 0.0) >= BOARDED_METERS

    /**
     * The ride of leg [i] left without the rider: fresh precise fixes say so, never the clock alone. Either the rider still stands
     * at its stop long after the departure (long, as a vehicle may run later than any live data knows), or they never reached its
     * stop or line since the walk to it ended and are well away from both. A fix merely beside the line after boarding says
     * nothing: a line drawn straight from stop to stop may run far from the track.
     */
    private fun missed(i: Int, now: Instant): Boolean {
        val track = tracks[i] ?: return false
        val seen = track.lastFix ?: return false
        val point = track.lastPoint ?: return false
        if (boarded(i) || Duration.between(seen, now).seconds > FRESH_SECONDS) return false
        val fromStop = distance(point, legs[i].points.first())
        if (fromStop <= AT_STOP_METERS) return !now.isBefore(expectedDeparture(i).plusSeconds(MISSED_AT_STOP_SECONDS))
        return i !in seenAt &&
            track.awaySince != null &&
            fromStop > FAR_METERS &&
            !now.isBefore(
                expectedDeparture(i).plusSeconds(MISSED_AWAY_SECONDS)
            )
    }

    private fun walkRoute(i: Int): BicycleRoute? {
        val leg = legs[i]
        if (!leg.onStreet || leg.points.size < 2) return null
        // Plans of the same walk differ by a minute; the rider on it keeps the pace the time on screen was counted with.
        val kept = pace?.takeIf { leg.walking && legs.rideAfter(i)?.leavesWhere(it.to) == true }
        val seconds = kept?.let { leg.meters * it.secondsPerMeter } ?: Duration.between(leg.departure, leg.arrival).seconds.toDouble()
        return BicycleRoute(leg.points, leg.meters, seconds, leg.steps)
    }

    /** The pace of the walk the rider is on now (the one kept from before, if any) and the ride it leads to; null off foot. */
    fun walkPace(): WalkPace? {
        val leg = legs.getOrNull(index)?.takeIf { it.walking && it.meters > 0 }
        val to = legs.rideAfter(index)
        if (leg == null || to == null) return null
        val kept = pace?.takeIf { to.leavesWhere(it.to) }?.secondsPerMeter
        return WalkPace(to, kept ?: (Duration.between(leg.departure, leg.arrival).seconds / leg.meters))
    }

    private fun distance(a: MapPoint, b: MapPoint) = hypot(
        (a.latitude - b.latitude) * METERS_PER_DEGREE_LATITUDE,
        (a.longitude - b.longitude) * METERS_PER_DEGREE_LONGITUDE_AT_EQUATOR * cos(Math.toRadians(a.latitude))
    )

    companion object {
        /** Coarser fixes neither move the rider nor end a leg; in a train they are common. */
        const val PRECISE_ENOUGH = 40f
        const val NEAR_STOP = 30.0

        /** Off the way of a walk this long, the rider is guided straight to where it ends instead of by its turns. */
        const val OFF_WAY_SECONDS = 10L

        /** Off the way, the rider is back on it within this distance of it. */
        const val BACK_ON_WAY = 25.0

        /** Off the way this close to the stop of the next ride, the rider is at its platform: half of a long one. */
        const val PLATFORM_METERS = 150.0
        const val LEAVE_SECONDS = 30L

        /** A walk to a stop ends this long before the ride leaves, even short of the stop. */
        const val BOARDING_SECONDS = 30L

        /** At the exit stop this long before the arrival, the ride counts as done. */
        const val AT_EXIT_SECONDS = 60L

        /** Seen this far along a ride's line, the rider is on board. */
        const val BOARDED_METERS = 300.0
        const val AT_STOP_METERS = 300.0
        const val FAR_METERS = 500.0
        const val FRESH_SECONDS = 45L

        /** Seen this lately at the stop or on the way there, the rider has not left with the ride. */
        const val NOT_LEFT_SECONDS = 60L
        const val GONE_SECONDS = 60L
        const val MISSED_AWAY_SECONDS = 120L
        const val MISSED_AT_STOP_SECONDS = 300L
        const val LATE_WALK_SECONDS = 60L

        /** Metres a second on foot in a hurry, about 5 km/h; planned walks may be slower. */
        const val BRISK_WALK = 1.4
    }
}

/**
 * Where the current walk or bicycle ride leads: a rental bicycle, the station to leave it at, the stop of the next ride, or the
 * destination.
 */
internal fun TransitStage.Walk.goal(): String = when {
    pickUp != null -> pickUp.pickUp?.let { "Zur Leihradstation $it" } ?: "Zum Leihrad"
    rental?.dropOff != null -> "Zur Leihradstation ${rental.dropOff}"
    else -> ride?.let { "Zur Haltestelle ${it.from?.name ?: ""}".trim() } ?: "Zum Ziel"
}

/** What comes after the current walk or bicycle ride, for the line below the turn. */
internal fun TransitStage.Walk.then(departure: (TransitLeg) -> String): String = when {
    pickUp != null -> "Dann Leihrad ausleihen${pickUp.system?.let { " ($it)" }.orEmpty()}"
    rental != null -> ride?.let { "Leihrad zurückgeben, dann ${departure(it)}" } ?: "Leihrad zurückgeben, dann Ziel"
    cycling -> ride?.let { "Rad abstellen, dann ${departure(it)}" } ?: "Dann Ziel"
    else -> ride?.let { "Dann ${departure(it)}" } ?: "Dann Ziel"
}

internal fun lineOf(leg: TransitLeg): String {
    val vehicle = modeLabel(leg.mode)
    return if (leg.lineLabel == vehicle) vehicle else "$vehicle ${leg.lineLabel}"
}

/**
 * This ride and its own trip on beyond where it was to end, [on], as one ride: the old stop to get off at becomes a stop passed.
 * The times on from there are set back by the delay [on] already includes beyond this ride's, so live delays and the delay seen
 * on the line count once over the whole ride.
 */
internal fun TransitLeg.through(on: TransitLeg): TransitLeg {
    val end = points.lastOrNull()
    val back = (on.arrivalDelay ?: on.departureDelay ?: 0L) - (arrivalDelay ?: 0L)
    return copy(
        to = on.to,
        arrival = on.arrival.minusSeconds(back),
        meters = meters + on.meters,
        points = points + on.points.dropWhile { it == end },
        stops = stops + listOfNotNull(end?.let { PassedStop(to?.name, it, arrival) }) +
            on.stops.map { it.copy(arrival = it.arrival.minusSeconds(back)) }
    )
}

/** How fast a walk was planned, in seconds per metre, and the ride at its end. */
internal class WalkPace(val to: TransitLeg, val secondsPerMeter: Double)

private fun List<TransitLeg>.rideAfter(i: Int) = drop(i + 1).firstOrNull { !it.onStreet }
