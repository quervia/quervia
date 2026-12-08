package de.quervia.app.transit

import android.app.Application
import java.time.Instant
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class StopBoardTest {

    /** Three departures of the gateway's answer for Köln Breslauer Platz/Hbf on 8.12.2026, from MOTIS' recorded answer. */
    private val breslauerPlatz = JSONObject(
        """{"live": true, "stop": {"name": "Köln Breslauer Platz/Hbf", "id": "delfi_de:05315:11212:2:33"}, "departures": [
            {"line": "18", "mode": "TRAM", "color": null, "textColor": null, "lineName": null, "tripName": "110037",
             "headsign": "Köln Buchheim Herler Str.", "scheduled": 1796719320000, "expected": 1796719380000, "live": true,
             "platform": "2", "stop": "delfi_de:05315:11212:1:11", "cancelled": false, "trip": "20261208_09:02_delfi_3495459745"},
            {"line": "16", "mode": "TRAM", "color": null, "textColor": null, "lineName": null, "tripName": "91072",
             "headsign": "Köln Sürth Bf", "scheduled": 1796719680000, "expected": null, "live": false, "platform": "3",
             "stop": "delfi_de:05315:11212:1:12", "cancelled": true, "trip": "20261208_09:37_delfi_3488693803"},
            {"line": "16", "mode": "TRAM", "color": null, "textColor": null, "lineName": null, "tripName": "90061",
             "headsign": "Köln Niehl Sebastianstr.", "scheduled": 1796719740000, "expected": null, "live": false, "platform": "2",
             "stop": "delfi_de:05315:11212:1:11", "cancelled": false, "trip": "20261208_08:35_delfi_3503216879"}],
          "lines": [{"line": "16", "mode": "TRAM", "color": null, "textColor": null},
                    {"line": "18", "mode": "TRAM", "color": null, "textColor": null},
                    {"line": "RE1", "mode": "RAIL", "service": "REGIONAL", "color": "#c00000", "textColor": "#ffffff"}]}"""
    )

    @Test fun realtimeAndTimetableStayApart() {
        val board = parseStopDepartures(breslauerPlatz)
        assertEquals("Köln Breslauer Platz/Hbf", board.name)
        assertTrue(board.live)
        val (late, cancelled, timetable) = board.departures
        assertTrue(late.live)
        assertEquals(Instant.ofEpochMilli(1796719320000), late.scheduled)
        assertEquals(Instant.ofEpochMilli(1796719380000), late.expected)
        assertEquals(late.expected, late.time)
        assertFalse(timetable.live)
        assertNull("without realtime there is no expected time", timetable.expected)
        assertEquals(timetable.scheduled, timetable.time)
        assertTrue(cancelled.cancelled)
        assertNull(cancelled.expected)
        assertEquals(listOf("2", "3", "2"), board.departures.map { it.platform })
        assertEquals("delfi_de:05315:11212:1:12", cancelled.stopId)
    }

    @Test fun anExpectedTimeWithoutLiveDataIsNotTakenForOne() {
        val forged = JSONObject(breslauerPlatz.toString())
        forged.getJSONArray("departures").getJSONObject(2).put("expected", 1796719800000)
        forged.getJSONArray("departures").getJSONObject(0).put("cancelled", true)
        val board = parseStopDepartures(forged)
        assertNull(board.departures[2].expected)
        assertNull("a cancelled departure has no expected time either", board.departures[0].expected)
    }

    @Test fun linesKeepTheServicesOrderAndColours() {
        val lines = parseStopDepartures(breslauerPlatz).lines
        assertEquals(listOf("16", "18", "RE1"), lines.map { it.label })
        assertEquals(StopLine("RE1", "RAIL", "REGIONAL", 0xC00000, 0xFFFFFF), lines[2])
        assertNull(lines[0].service)
        assertNull(lines[0].color)
    }

    @Test fun aBoardWithoutDeparturesAndOptionalFieldsLeftOut() {
        val board = parseStopDepartures(
            JSONObject(
                """{"stop": {"id": "fv_5rgf"}, "departures": [{"mode": "BUS", "scheduled": 1796719320000}], "lines": []}"""
            )
        )
        assertFalse(board.live)
        assertNull(board.name)
        val only = board.departures.single()
        assertEquals("Bus", only.line.label)
        assertFalse(only.live || only.cancelled)
        assertNull(only.platform)
    }

    @Test fun aPlacesNearestStopComesWithItsLinesAndAStopWithoutAnswerHasNone() {
        val near = parseNearStop(
            JSONObject(
                """{"name": " Köln Dom/Hbf ", "lat": 50.9419, "lon": 6.9573, "meters": 240,
                   "lines": [{"line": "5", "mode": "SUBWAY", "color": null, "textColor": null},
                             {"line": "RE1", "mode": "RAIL", "service": "REGIONAL", "color": "#c00000", "textColor": "#ffffff"}]}"""
            )
        )!!
        assertEquals("Köln Dom/Hbf", near.name)
        assertEquals(240, near.meters)
        assertEquals(listOf("5", "RE1"), near.lines.map { it.line })
        assertNull(parseNearStop(null))
        assertTrue(parseStopLines(null).isEmpty())
    }
}
