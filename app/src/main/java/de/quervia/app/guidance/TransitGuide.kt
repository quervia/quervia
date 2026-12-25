package de.quervia.app.guidance

import de.quervia.app.data.BicycleRoute
import de.quervia.app.data.LocationOutcome
import de.quervia.app.data.METERS_PER_DEGREE_LATITUDE
import de.quervia.app.data.METERS_PER_DEGREE_LONGITUDE_AT_EQUATOR
import de.quervia.app.data.MapPoint
import de.quervia.app.transit.PassedStop
import de.quervia.app.transit.PlanningZone
import de.quervia.app.transit.Rental
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.TransitLeg
import de.quervia.app.transit.TransitStop
import de.quervia.app.transit.TripRef
import de.quervia.app.transit.TripStatus
import de.quervia.app.transit.modeLabel
import java.time.Duration
import java.time.Instant
import java.time.format.DateTimeFormatter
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
        /** Metres to what the head shows: off the way straight to where the leg ends, else to the next turn; null once there. */
        val metersShown get() = away ?: progress?.takeIf { !it.arrived }?.metersToNext
    }

    /** At the stop, before [ride] leaves at [departure]. */
    data class Wait(val leg: Int, val ride: TransitLeg, val departure: Instant) : TransitStage

    /**
     * On board; [stopsLeft] counts the stops still to come including the one to get off at. [getOffNext]: that stop is next and
     * the arrival there is near, „Gleich aussteigen“. [exitSoon]: the stop to get off at is next and close, within 200 m on the
     * line or, without a usable position, 30 s before the arrival: time to get off.
     */
    data class Ride(
        val leg: Int,
        val ride: TransitLeg,
        val stopsLeft: Int,
        val arrival: Instant,
        val exitSoon: Boolean = false,
        val getOffNext: Boolean = stopsLeft <= 1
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
    val why: String? = null
)

/** A line as the subject of a sentence: "Die 16" for a bare number, else its name ("RE5"). */
internal fun lineSubject(leg: TransitLeg) = leg.lineLabel.let { if (it.all(Char::isDigit)) "Die $it" else it }

/**
 * Where a new search for the rest of the way starts: on foot or waiting from [point] at once; in a vehicle from the stop
 * [stop] where the ride of leg [ride] arrives, at [time]. That ride then stays ahead of the connection found.
 */
internal data class ReplanStart(val point: MapPoint, val stop: TransitStop?, val time: Instant, val ride: Int? = null)

/**
 * When a leg leaves and arrives with the latest live data and the delay seen on the line, and when its ride is at each passed
 * stop. The delays are seconds behind the timetable, null where nothing live is known, and always null on foot or by bicycle.
 */
internal data class LegTimes(
    val departure: Instant,
    val departureDelay: Long?,
    val arrival: Instant,
    val arrivalDelay: Long?,
    val stops: List<Instant> = emptyList()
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
    val rideMeters: Double? = null
) {
    val arrived get() = stage == TransitStage.Arrived
}

/**
 * Follows a rider through one connection: walking and cycling legs turn by turn. On a ride, precise fixes on its line decide
 * which stops lie behind and when the rider is at the stop to get off at; without them the clock counts on, with the
 * delay observed on the line or, before any, the one from the live data, so stops are counted even underground. Live states
 * from the own service move departures, arrivals and passed stops.
 */
internal class TransitGuide private constructor(
    val connection: TransitConnection,
    firstTrack: RideTrack?,
    firstLive: TripStatus?,
    private val unjoined: TransitLeg? = null,
    private val pace: WalkPace? = null
) {
    /** [pace]: the walk the rider is on in the connection followed so far, kept where this one walks to the same stop. */
    constructor(connection: TransitConnection, pace: WalkPace? = null) : this(connection, null, null, pace = pace)

    private val legs = connection.legs.also { legs -> require(legs.isNotEmpty() && legs.all { it.points.isNotEmpty() }) }
    private val walkers = legs.withIndex().associate { (i, leg) -> leg to walkRoute(i)?.let { Navigator(it, reached = Reached()) } }

    // A ride whose line is a single point says nothing about the way along it; such a ride is counted by the clock alone.
    private val tracks = legs.mapIndexed { i, leg ->
        if (i == 0 && firstTrack != null) {
            firstTrack
        } else if (!leg.onStreet && leg.points.distinct().size >= 2) {
            RideTrack(leg)
        } else {
            null
        }
    }
    private val live = mutableMapOf<Int, TripStatus>().apply { firstLive?.let { put(0, it) } }
    private var index = 0
    private var position: MapPoint? = null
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

    /** The ride that has said „Gleich aussteigen“: it stays so, though a later delay moves the arrival back. */
    private var gettingOff: Int? = null

    /** Rides whose stop or line a precise fix has reached since the walk to them ended. */
    private val seenAt = mutableSetOf<Int>()

    /** The rides that can be asked about, with the index of their leg. */
    val trips: List<Pair<Int, TripRef>> get() = legs.mapIndexedNotNull { i, leg -> leg.tripRef?.let { i to it } }

    fun live(statuses: Map<Int, TripStatus>) {
        live.putAll(statuses)
    }

    fun update(fix: LocationOutcome.Fix?, now: Instant): TransitProgress {
        if (fix != null && (fix.accuracyMeters ?: 0f) <= PRECISE_ENOUGH) position = fix.point
        while (index < legs.size) {
            tracks[index]?.update(fix, now)
            if (legs[index].onStreet) follow(legs[index], fix, now)
            if (!done(index, fix, now)) break
            index++
            walkProgress = null
            walkSeen = null
            lastLateWalk = null
            offSince = null
            offWay = false
        }
        val leg = legs.getOrNull(index)
        if (leg != null &&
            !leg.onStreet &&
            fix != null &&
            (fix.accuracyMeters ?: 0f) <= PRECISE_ENOUGH &&
            (distance(fix.point, leg.points.first()) <= AT_STOP_METERS || tracks[index]?.awaySince == null)
        ) {
            seenAt += index
        }
        val stage = when {
            leg == null -> TransitStage.Arrived
            leg.onStreet -> nextRide(index).let { ride ->
                TransitStage.Walk(
                    index,
                    walkProgress,
                    ride?.second,
                    ride?.let { departure(it.first) },
                    leg.cycling,
                    transfer = (0 until index).any { !legs[it].onStreet },
                    rental = leg.rental?.takeIf { leg.cycling },
                    pickUp = legs.getOrNull(index + 1)?.takeIf { leg.walking && it.rented }?.rental,
                    away = if (offWay) position?.let { distance(it, leg.points.last()) } else null
                )
            }
            now.isBefore(departure(index)) -> TransitStage.Wait(index, leg, departure(index))
            else -> stopsLeft(index, now).let { left ->
                val soon = left <= 1 && exitSoon(index, now)
                if (left <= 1 && (soon || exitNear(index, now))) gettingOff = index
                TransitStage.Ride(index, leg, left, arrival(index), exitSoon = soon, getOffNext = gettingOff == index)
            }
        }
        problem = if (leg == null) null else problem(now)
        return TransitProgress(
            stage,
            if (leg?.onStreet == true) walkProgress?.position ?: position else position,
            arrival(legs.lastIndex),
            problem,
            times(),
            now,
            tracks.getOrNull(index)?.traveled?.takeIf { it > 0.0 && stage is TransitStage.Ride }
        )
    }

    private fun times() = legs.indices.map { i ->
        val leg = legs[i]
        val shift = arrivalShift(i)
        // arrival(i) is the timetable plus the planned delay plus the shift since; known once any of them is.
        val delayKnown = leg.arrivalDelay != null || live[i]?.arrivalDelay != null || tracks[i]?.delay != null
        val arrivalDelay = if (delayKnown) (leg.arrivalDelay ?: 0L) + shift else null
        if (leg.onStreet) {
            LegTimes(departure(i), null, arrival(i), null)
        } else {
            LegTimes(
                departure(i),
                live[i]?.departureDelay ?: leg.departureDelay,
                arrival(i),
                arrivalDelay,
                leg.stops.map { it.arrival.plusSeconds(shift) }
            )
        }
    }

    /**
     * Where to search again from. In a vehicle the rider can only change at the stop it arrives at, so the search starts
     * there when the ride arrives, unless this very ride is the problem. Otherwise from [here], the newest known position, at [now].
     */
    fun replanFrom(now: Instant, here: MapPoint?): ReplanStart {
        val i = index.coerceAtMost(legs.lastIndex)
        val leg = legs[i]
        if (!leg.onStreet && !now.isBefore(departure(i)) && problem?.leg != i) {
            return ReplanStart(leg.points.last(), leg.to, maxOf(now, arrival(i)), ride = i)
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
        val track = tracks[ride]?.let { if (leg === current) it else RideTrack(leg, it) }
        // A new connection that stays in this very vehicle goes on with it as one ride, not as the same trip boarded twice.
        val merged = fresh.legs.firstOrNull()?.takeIf { !it.onStreet && it.trip != null && it.trip == leg.trip }?.let(leg::through)
        val rest = if (merged != null) listOf(merged) + fresh.legs.drop(1) else listOf(leg) + fresh.legs
        val kept = track?.let { if (merged != null) RideTrack(merged, it) else it }
        return TransitGuide(TransitConnection(leg.departure, fresh.arrival, rest, fresh.live), kept, live[ride], merged?.let { leg })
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
            // A walk towards a ride ends at the stop or when the ride is about to leave.
            return near || atPlatform || !now.isBefore(departure(ride.first).minusSeconds(BOARDING_SECONDS))
        }
        // On the line the position alone says whether the rider is there yet: a vehicle later than known must not end the ride
        // a stop early (Köln Süd before Köln West).
        tracks[i]?.takeIf { it.onLine(now) }?.let { return it.atExit }
        val atStop = fix != null &&
            (fix.accuracyMeters ?: 0f) <= PRECISE_ENOUGH &&
            leg.points.lastOrNull()?.let {
                distance(fix.point, it) <= NEAR_STOP * 2
            } == true
        return !now.isBefore(arrival(i)) || (atStop && !now.isBefore(arrival(i).minusSeconds(AT_EXIT_SECONDS)))
    }

    private fun nextRide(from: Int) = (from until legs.size).firstOrNull { !legs[it].onStreet }?.let { it to legs[it] }

    private fun shift(planned: Long?, now: Long?) = if (now == null) 0L else now - (planned ?: 0L)

    fun departure(i: Int): Instant = legs[i].departure.plusSeconds(shift(legs[i].departureDelay, live[i]?.departureDelay))

    fun arrival(i: Int): Instant = legs[i].arrival.plusSeconds(arrivalShift(i))

    private fun arrivalShift(i: Int): Long {
        // A delay carries over into the walk and the arrival after it, until the next ride.
        val ride = (i downTo 0).firstOrNull { !legs[it].onStreet } ?: return 0
        val fed = shift(legs[ride].arrivalDelay, live[ride]?.arrivalDelay)
        // The delay seen on the line counts where the feed knows a smaller one or none, as when the timetable has slack before the stop.
        return maxOf(fed, tracks[ride]?.delay ?: fed)
    }

    private fun stopsLeft(i: Int, now: Instant): Int {
        val track = tracks[i]
        if (track != null && track.onLine(now)) return legs[i].stops.indices.count { !track.passed(it) } + 1
        // By the clock, with the larger of the delays known: the one at the departure, at the arrival, or seen on the line. A stop
        // counts as passed a little after its arrival, when the vehicle leaves it, and never before the position says so.
        val shiftSeconds = listOfNotNull(
            shift(legs[i].departureDelay, live[i]?.departureDelay),
            shift(legs[i].arrivalDelay, live[i]?.arrivalDelay),
            track?.delay
        ).max() + LEAVE_SECONDS
        return legs[i].stops.indices.count { k ->
            track?.passed(k) != true && now.isBefore(legs[i].stops[k].arrival.plusSeconds(shiftSeconds))
        } + 1
    }

    /** Time to get ready: the live arrival is near, or the position on the line shows the vehicle close, early as it may be. */
    private fun exitNear(i: Int, now: Instant): Boolean {
        val track = tracks[i]
        if (track != null && track.onLine(now) && track.metersToExit <= GET_OFF_METERS) return true
        return !now.isBefore(arrival(i).minusSeconds(GET_OFF_SECONDS))
    }

    private fun exitSoon(i: Int, now: Instant): Boolean {
        val track = tracks[i]
        if (track != null && track.onLine(now)) return track.metersToExit <= SOON_METERS
        return !now.isBefore(arrival(i).minusSeconds(SOON_SECONDS))
    }

    private fun problem(now: Instant): TransitProblem? {
        val ahead = (index until legs.size).filter { !legs[it].onStreet }
        ahead.firstOrNull { live[it]?.cancelled == true || (legs[it].cancelled && it > index) }?.let {
            return TransitProblem("${lineOf(legs[it])} fällt aus.", certain = true, leg = it, cancelled = true)
        }
        if (!legs[index].onStreet &&
            missed(
                index,
                now
            )
        ) {
            return TransitProblem(
                "${lineOf(legs[index])} verpasst.",
                certain = true,
                leg = index,
                why = "${lineSubject(legs[index])} ist ohne dich abgefahren."
            )
        }
        // Each transfer still ahead, also the one from a ride already left: its connecting ride may be the current one.
        for ((a, b) in legs.indices.filter { !legs[it].onStreet }.zipWithNext()) {
            if (b < index) continue
            val walk = (a + 1 until b).sumOf { ChronoUnit.SECONDS.between(legs[it].departure, legs[it].arrival) }
            if (!arrival(a).plusSeconds(walk).isAfter(departure(b)) || boarded(b)) continue
            // Only once the departure is really over is the transfer gone; until then the connecting ride may still wait.
            val why = "${lineSubject(legs[a])} kommt später, ${legs[b].lineLabel} wartet nicht."
            return if (!now.isBefore(departure(b).plusSeconds(GONE_SECONDS))) {
                TransitProblem("Anschluss an ${lineOf(legs[b])} verpasst.", certain = true, leg = b, why = why)
            } else {
                TransitProblem(
                    "Anschluss an ${lineOf(legs[b])} ist laut Live-Daten nicht zu schaffen.",
                    certain = false,
                    leg = b,
                    why = why
                )
            }
        }
        // In a station the fixes fade and the last good one lies well behind the rider: without a fresh fix the last verdict stands.
        val departure = nextRide(index)?.let { departure(it.first) }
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
        return if (now.plusSeconds(seconds.toLong()).isAfter(departure(ride).plusSeconds(LATE_WALK_SECONDS))) {
            TransitProblem(
                "${lineOf(leg)} um ${Clock.format(departure(ride).atZone(PlanningZone))} ist zu Fuß kaum noch zu schaffen.",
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
        if (fromStop <= AT_STOP_METERS) return !now.isBefore(departure(i).plusSeconds(MISSED_AT_STOP_SECONDS))
        return i !in seenAt &&
            track.awaySince != null &&
            fromStop > FAR_METERS &&
            !now.isBefore(
                departure(i).plusSeconds(MISSED_AWAY_SECONDS)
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

        /** „Jetzt aussteigen“ this close to the stop on the line, or by the clock this long before the arrival without a position. */
        const val SOON_METERS = 200.0
        const val SOON_SECONDS = 30L

        /**
         * „Gleich aussteigen“ this long before the live arrival at the stop to get off at, once it is the next stop; a ride with
         * no stop between can take far longer, and until then it is „Nächster Halt“.
         */
        const val GET_OFF_SECONDS = 3 * 60L

        /** Or this close on the line, which a tram covers in about three minutes, should it run ahead of the clock. */
        const val GET_OFF_METERS = 1_000.0

        /** Seen this far along a ride's line, the rider is on board. */
        const val BOARDED_METERS = 300.0
        const val AT_STOP_METERS = 300.0
        const val FAR_METERS = 500.0
        const val FRESH_SECONDS = 45L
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

private val Clock = DateTimeFormatter.ofPattern("HH:mm")

private fun TransitLeg.departingText(at: Instant): String {
    val platform = from?.platform?.let { ", Gleis $it" }.orEmpty()
    val towards = headsign?.let { " Richtung $it" }.orEmpty()
    return "${lineOf(this)}$towards$platform um ${Clock.format(at.atZone(PlanningZone))}"
}

/** The first ride of the connection as said and shown, e.g. "Stadtbahn 16 Richtung Thielenbruch, Gleis 2 um 17:40". */
internal fun TransitConnection.firstRideText(): String? = rides.firstOrNull()?.let { it.departingText(it.departure) }

/**
 * Says each change of stage once: walking to a stop, waiting, the stops to ride, getting off, problems ahead. [opening] goes
 * before the first of them, so a new connection is said in one go with what to do now.
 */
internal class TransitAnnouncer(private var opening: String? = null, private val clock: () -> Long = System::currentTimeMillis) {
    private var said: String? = null
    private var problem: String? = null
    private val walks = mutableMapOf<Int, Announcer>()

    fun next(progress: TransitProgress): Announcement? {
        progress.problem?.text?.takeIf { it != problem }?.let {
            problem = it
            return Announcement(it, Haptic.ARRIVE)
        }
        val stage = progress.stage
        val key = when (stage) {
            is TransitStage.Walk -> if (stage.away != null) "away${stage.leg}" else "walk${stage.leg}"
            is TransitStage.Wait -> "wait${stage.leg}"
            is TransitStage.Ride -> if (stage.exitSoon) {
                "soon${stage.leg}"
            } else if (stage.getOffNext) {
                "off${stage.leg}"
            } else {
                "ride${stage.leg}"
            }
            TransitStage.Arrived -> "arrived"
        }
        if (key != said) {
            val back = stage is TransitStage.Walk && stage.away == null && said == "away${stage.leg}"
            said = key
            // Back on the way of the same walk, its opening is not said again.
            if (back) return Announcement("Wieder auf dem geplanten Weg.", null)
            return stageAnnouncement(stage).let { announcement ->
                opening?.let {
                    opening = null
                    announcement.copy(text = "$it ${announcement.text}")
                } ?: announcement
            }
        }
        // Off the way its turns no longer fit; they are said again once the rider is back on it.
        if (stage is TransitStage.Walk && stage.progress != null && stage.away == null) {
            val turn = walks.getOrPut(stage.leg) { Announcer("", clock = clock) }.next(stage.progress) ?: return null
            // The walk ends at a stop or the destination; that is announced by the stage, not as "Ziel erreicht".
            return turn.takeIf { it.haptic != Haptic.ARRIVE }?.copy(text = turn.text.trim())
        }
        return null
    }

    private fun stageAnnouncement(stage: TransitStage): Announcement = when (stage) {
        is TransitStage.Walk -> stage.away?.let {
            Announcement("Abseits des geplanten Wegs. ${stage.goal()}, ${spokenDistance(it)} Luftlinie.", null)
        } ?: Announcement(
            when {
                stage.pickUp != null -> "Zu Fuß ${stage.pickUp.pickUp?.let { "zur Leihradstation $it" } ?: "zum Leihrad"}. " +
                    "Dort ${stage.pickUp.system?.let { "ein Rad von $it" } ?: "ein Leihrad"} ausleihen."
                stage.rental != null -> (
                    stage.rental.dropOff?.let { "Mit dem Leihrad zur Station $it. Rad dort zurückgeben" }
                        ?: "Mit dem Leihrad weiter. Rad ${stage.rental.giveBack}"
                    ) + (
                    stage.ride?.let { ride ->
                        ", dann ${ride.departingText(stage.departure ?: ride.departure)}."
                    } ?: ", dann zu Fuß zum Ziel."
                    )
                stage.cycling -> stage.ride?.let { ride ->
                    "Mit dem Rad zur Haltestelle ${ride.from?.name ?: "der nächsten Fahrt"}. Rad dort abstellen, dann " +
                        "${ride.departingText(stage.departure ?: ride.departure)}."
                } ?: "Mit dem Rad zum Ziel."
                else -> stage.ride?.let { ride ->
                    (if (stage.transfer) "Umsteigen. " else "") + "Zu Fuß zur Haltestelle ${ride.from?.name ?: "der nächsten Fahrt"}. " +
                        "${ride.departingText(stage.departure ?: ride.departure)}."
                } ?: "Zu Fuß zum Ziel."
            },
            null
        )
        is TransitStage.Wait -> Announcement("${stage.ride.departingText(stage.departure)}.", null)
        is TransitStage.Ride -> if (stage.exitSoon) {
            Announcement("Jetzt aussteigen: ${stage.ride.to?.name ?: "Ausstieg"}.", Haptic.ARRIVE)
        } else if (stage.getOffNext) {
            Announcement("Nächste Haltestelle aussteigen: ${stage.ride.to?.name ?: "Ausstieg"}.", Haptic.ARRIVE)
        } else {
            Announcement(
                if (stage.exitNext) {
                    "Nächster Halt: ${stage.ride.to?.name ?: "Ausstieg"}."
                } else {
                    "${stage.stopsLeft} Halte bis ${stage.ride.to?.name ?: "zum Ausstieg"}."
                },
                null
            )
        }
        TransitStage.Arrived -> Announcement("Ziel erreicht.", Haptic.ARRIVE)
    }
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
