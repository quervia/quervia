package de.quervia.app.guidance

import de.quervia.app.data.LocationOutcome
import de.quervia.app.data.MapPoint
import de.quervia.app.data.preciseSource
import de.quervia.app.guidance.EbertplatzTransfer.at
import de.quervia.app.guidance.EbertplatzTransfer.connection
import de.quervia.app.transit.LiveRides
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.TripRef
import de.quervia.app.transit.TripStatus
import java.time.Instant
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

/** When every guidance on the test's own clock starts. */
internal val begin: Instant = at(16, 58)

internal fun late(departure: Long, arrival: Long = departure) = TripStatus(false, departure, arrival)

/** A minute of the guidance as the rider sees and hears it. */
internal data class Minute(val at: Instant, val stage: String, val problem: String?)

@Suppress("LongParameterList") // Everything a test may ask about one guided ride, by name.
internal class GuidedRide(
    val minutes: List<Minute>,
    /** What was said and when. */
    val heard: List<Pair<Instant, String>>,
    val searches: Int,
    val asked: List<List<String>>,
    /** When the service was asked. */
    val askedAt: List<Instant>,
    /** The screen after everything that happened, and [times] each minute. */
    val screens: List<Navigation>,
    val times: List<TransitProgress>
) {
    val said get() = heard.map { it.second }

    /** When something with [words] was said. */
    fun whenSaid(words: String) = heard.filter { words in it.second }.map { it.first }

    fun at(moment: Instant) = times.single { it.at == moment }
}

/**
 * Guides along [followed] until [until], a fix of [seen] in every minute it names; [status] is what the service says of a trip,
 * [live] whether it has fresh live data at that moment, [found] what a new search finds then, [wall] what the device's clock says.
 */
@Suppress("LongParameterList") // A test names the one or two circumstances it is about.
@OptIn(ExperimentalCoroutinesApi::class)
internal fun guide(
    until: Instant,
    seen: Map<Instant, MapPoint> = emptyMap(),
    followed: TransitConnection = connection,
    live: (Instant) -> Boolean = { true },
    found: (Instant) -> List<TransitConnection> = { emptyList() },
    wall: (Instant) -> Instant = { it },
    status: (TripRef) -> TripStatus
): GuidedRide {
    val dispatcher = StandardTestDispatcher()
    val minutes = mutableListOf<Minute>()
    val times = mutableListOf<TransitProgress>()
    val heard = mutableListOf<Pair<Instant, String>>()
    val asked = mutableListOf<List<String>>()
    val askedAt = mutableListOf<Instant>()
    val screens = mutableListOf<Navigation>()
    var searches = 0
    runTest(dispatcher) {
        val now = { begin.plusMillis(testScheduler.currentTime) }
        val fixes = MutableSharedFlow<LocationOutcome>()
        val recorder = object : Guidance {
            override fun announce(announcement: Announcement, speak: Boolean) {
                heard += now() to announcement.text
            }
        }
        val session = NavigationSession(TestScope(dispatcher), guidance = { recorder }, clock = { wall(now()).toEpochMilli() })
        val rides = LiveRides({ wall(now()).toEpochMilli() }) { testScheduler.currentTime }
        val feed = LiveFeed(rides) { trips ->
            asked += trips.map { it.trip }
            askedAt += now()
            if (live(now())) trips.map(status) else null
        }
        session.startTransit(followed, "Slabystr.", preciseSource(fixes), feed) {
            searches++
            found(now())
        }
        backgroundScope.launch { session.state.collect { screen -> screen?.let { screens += it } } }
        runCurrent()
        while (now().isBefore(until)) {
            seen[now()]?.let { fixes.emit(LocationOutcome.Fix(it, 8f, false)) }
            runCurrent()
            val transit = session.state.value!!.transit!!
            times += transit
            minutes += Minute(now(), transit.stage.name(), transit.problem?.text)
            advanceTimeBy(60_000)
            runCurrent()
        }
        session.stop()
    }
    return GuidedRide(minutes, heard, searches, asked, askedAt, screens, times)
}

internal fun TransitStage.name() = when (this) {
    is TransitStage.Walk -> "walk $leg"
    is TransitStage.Wait -> "wait $leg"
    is TransitStage.Ride -> "ride $leg, $stopsLeft${if (getOffNext) ", off" else ""}${if (exitSoon) " now" else ""}"
    TransitStage.Arrived -> "arrived"
}
