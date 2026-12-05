package de.quervia.app.place

import java.time.LocalDate
import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OpeningHoursTest {
    // Monday, 30 November 2026.
    private fun at(day: Int, hour: Int, minute: Int = 0) =
        LocalDateTime.of(2026, 11, 30, 0, 0).plusDays(day.toLong()).withHour(hour).withMinute(minute)

    private fun hours(text: String) = OpeningHours.parse(text) ?: throw AssertionError("not readable: $text")

    private fun text(hours: String, time: LocalDateTime) = hours(hours).stateAt(time)?.let { openStateText(it, time) }

    @Test fun `weekdays and a shorter saturday say until when it is open and when it opens again`() {
        val bakery = "Mo-Fr 06:00-18:00; Sa 06:00-16:00; Su 08:00-16:00"
        assertEquals("Geöffnet · bis 18:00", text(bakery, at(0, 10)))
        assertEquals("Geschlossen · öffnet morgen um 06:00", text(bakery, at(0, 19)))
        assertEquals("Geschlossen · öffnet um 06:00", text(bakery, at(1, 5)))
        assertEquals("Schließt bald · um 16:00", text(bakery, at(5, 15, 40)))
        assertEquals("Geöffnet · bis 16:00", text(bakery, at(6, 9)))
    }

    @Test fun `the planning's line says it short and colours only open without a warning`() {
        val bakery = "Mo-Fr 06:00-18:00; Sa 06:00-16:00; Su 08:00-16:00"
        fun short(time: LocalDateTime) = hours(bakery).stateAt(time)!!.let { openStateShort(it, time) to it.openWithoutWarning(time) }
        assertEquals(("Geöffnet" to "bis 18:00") to true, short(at(0, 10)))
        assertEquals(("Geschlossen" to "· öffnet morgen um 06:00") to false, short(at(0, 19)))
        assertEquals(("Geschlossen" to "· öffnet um 06:00") to false, short(at(1, 5)))
        assertEquals(("Schließt bald" to "um 16:00") to false, short(at(5, 15, 40)))
        assertEquals(
            ("Geöffnet" to null) to true,
            hours("24/7").stateAt(at(0, 10))!!.let {
                openStateShort(it, at(0, 10)) to it.openWithoutWarning(at(0, 10))
            }
        )
        assertEquals("Geöffnet" to "bis 02:00", openStateShort(hours("Mo-Su 18:00-02:00").stateAt(at(0, 22))!!, at(0, 22)))
    }

    @Test fun `a later rule for a day replaces the earlier one`() {
        val shop = hours("Mo-Sa 08:00-20:00; Sa 09:00-14:00")
        assertEquals(OpenState.Closed(at(5, 9)), shop.stateAt(at(5, 8, 30)))
        assertEquals(OpenState.Closed(at(7, 8)), shop.stateAt(at(5, 15)))
        assertEquals(OpenState.Open(at(0, 20)), shop.stateAt(at(0, 8, 30)))
    }

    @Test fun `a lunch break, additional hours and off`() {
        val doctor = hours("Mo-Fr 08:00-12:00,14:00-18:00; We 08:00-12:00; Sa,Su off")
        assertEquals(OpenState.Closed(at(0, 14)), doctor.stateAt(at(0, 12, 30)))
        assertEquals(OpenState.Closed(at(3, 8)), doctor.stateAt(at(2, 15)))
        assertEquals(OpenState.Closed(at(7, 8)), doctor.stateAt(at(5, 10)))
        val additional = hours("Mo-Fr 08:00-12:00, We 14:00-16:00")
        assertEquals(OpenState.Open(at(2, 16)), additional.stateAt(at(2, 15)))
        assertEquals(OpenState.Closed(at(1, 8)), additional.stateAt(at(0, 15)))
    }

    @Test fun `hours past midnight belong to the evening before`() {
        val bar = hours("Tu-Sa 18:00-02:00")
        assertEquals(OpenState.Open(at(2, 2)), bar.stateAt(at(1, 23)))
        assertEquals(OpenState.Open(at(2, 2)), bar.stateAt(at(2, 1)))
        assertEquals("Geöffnet · bis 02:00", text("Tu-Sa 18:00-02:00", at(1, 23)))
        // Saturday night runs into Sunday, Sunday itself stays closed.
        assertEquals(OpenState.Open(at(6, 2)), bar.stateAt(at(6, 1)))
        assertEquals(OpenState.Closed(at(8, 18)), bar.stateAt(at(6, 3)))
    }

    @Test fun `around the clock and whole days`() {
        assertEquals("Geöffnet", text("24/7", at(0, 3)))
        assertEquals(OpenState.Open(null), hours("24/7").stateAt(at(3, 12)))
        val sunday = hours("Mo-Sa 00:00-24:00; Su off")
        assertEquals(OpenState.Open(at(6, 0)), sunday.stateAt(at(4, 12)))
        assertEquals(OpenState.Closed(at(7, 0)), sunday.stateAt(at(6, 12)))
    }

    @Test fun `public holidays are the nationwide ones`() {
        val pharmacy = hours("Mo-Sa 08:00-18:30; PH off")
        // 25 December 2026 is a Friday.
        assertEquals(OpenState.Closed(LocalDateTime.of(2026, 12, 28, 8, 0)), pharmacy.stateAt(LocalDateTime.of(2026, 12, 25, 10, 0)))
        assertTrue(pharmacy.mentionsHolidays)
        // Easter 2027 is on 28 March: Good Friday, Easter Monday, Ascension Day and Whit Monday.
        listOf(
            LocalDate.of(2027, 3, 26),
            LocalDate.of(2027, 3, 29),
            LocalDate.of(2027, 5, 6),
            LocalDate.of(2027, 5, 17),
            LocalDate.of(2027, 10, 3)
        )
            .forEach { assertTrue(it.toString(), OpeningHours.isPublicHoliday(it)) }
        listOf(LocalDate.of(2027, 3, 28).plusDays(60), LocalDate.of(2027, 11, 1)).forEach {
            assertTrue(it.toString(), !OpeningHours.isPublicHoliday(it))
        }
    }

    @Test fun `public holidays and single dates without a year, as the Domschatzkammer Köln has them`() {
        val treasury = hours("Mo-Su,PH 10:00-18:00; Jan 01 off; Nov 11 off; Dec 24-25 off; Dec 31 off")
        assertTrue(treasury.mentionsHolidays)
        // 24 and 25 December 2026 are Thursday and Friday; the 26th is a holiday, which "PH" keeps open.
        assertEquals(OpenState.Open(LocalDateTime.of(2026, 12, 23, 18, 0)), treasury.stateAt(LocalDateTime.of(2026, 12, 23, 12, 0)))
        assertEquals(OpenState.Closed(LocalDateTime.of(2026, 12, 26, 10, 0)), treasury.stateAt(LocalDateTime.of(2026, 12, 24, 12, 0)))
        assertEquals("Geschlossen · öffnet Sa um 10:00", text(treasury.text, LocalDateTime.of(2026, 12, 24, 12, 0)))
        assertEquals(OpenState.Closed(LocalDateTime.of(2027, 1, 2, 10, 0)), treasury.stateAt(LocalDateTime.of(2026, 12, 31, 9, 0)))
        assertEquals(OpenState.Closed(LocalDateTime.of(2027, 11, 12, 10, 0)), treasury.stateAt(LocalDateTime.of(2027, 11, 11, 12, 0)))
        assertEquals(OpenState.Open(at(0, 18)), treasury.stateAt(at(0, 12)))
        assertEquals(
            listOf(
                OpeningDay("Mo–Mi", "10:00–18:00", false),
                OpeningDay("Do, Fr", "geschlossen", true),
                OpeningDay("Sa, So", "10:00–18:00", false)
            ),
            treasury.week(LocalDate.of(2026, 12, 24))
        )
    }

    @Test fun `a day range inside one month, a list of days and a range over the turn of the year`() {
        val christmas = hours("Mo-Su 09:00-17:00; Dec 24-26,31 off")
        listOf(
            24,
            25,
            26,
            31
        ).forEach { day ->
            assertEquals(
                "$day",
                OpenState.Closed::class,
                christmas.stateAt(LocalDateTime.of(2026, 12, day, 12, 0))!!::class
            )
        }
        assertEquals(OpenState.Open(LocalDateTime.of(2026, 12, 27, 17, 0)), christmas.stateAt(LocalDateTime.of(2026, 12, 27, 12, 0)))
        val firstWeek = hours("Mo-Fr 08:00-16:00; Jan 01-06 off")
        assertEquals(OpenState.Closed(LocalDateTime.of(2027, 1, 7, 8, 0)), firstWeek.stateAt(LocalDateTime.of(2027, 1, 5, 12, 0)))
        val thisYear = hours("Mo-Su 09:00-17:00; 2026 Dec 24-26 off")
        assertEquals(OpenState.Closed(LocalDateTime.of(2026, 12, 27, 9, 0)), thisYear.stateAt(LocalDateTime.of(2026, 12, 25, 12, 0)))
        assertEquals(OpenState.Open(LocalDateTime.of(2027, 12, 25, 17, 0)), thisYear.stateAt(LocalDateTime.of(2027, 12, 25, 12, 0)))
        val holidays = hours("Mo-Fr 08:00-16:00; Dec 24-Jan 01 off")
        assertEquals(OpenState.Closed(LocalDateTime.of(2027, 1, 4, 8, 0)), holidays.stateAt(LocalDateTime.of(2026, 12, 30, 12, 0)))
    }

    @Test fun `months, seasons and the nth weekday`() {
        val beerGarden = hours("Apr-Sep Mo-Su 11:00-22:00; Oct-Mar off")
        assertEquals(OpenState.Closed(null), beerGarden.stateAt(at(0, 12)))
        assertEquals(OpenState.Open(LocalDateTime.of(2027, 5, 3, 22, 0)), beerGarden.stateAt(LocalDateTime.of(2027, 5, 3, 12, 0)))
        val winter = hours("Nov-Feb Sa 10:00-14:00")
        assertEquals(OpenState.Open(at(5, 14)), winter.stateAt(at(5, 11)))
        val market = hours("Sa[1] 08:00-13:00")
        // 5 December 2026 is the first Saturday of the month, 12 December the second.
        assertEquals(OpenState.Open(at(5, 13)), market.stateAt(at(5, 9)))
        assertEquals(OpenState.Closed(null), market.stateAt(at(12, 9)))
    }

    @Test fun `unknown hours or what needs more than the text are not guessed`() {
        assertNull(hours("Mo-Fr 08:00-12:00; We 13:00-15:00 unknown").stateAt(at(2, 14)))
        assertEquals(OpenState.Closed(at(1, 8)), hours("Mo-Fr 08:00-12:00; We 13:00-15:00 unknown").stateAt(at(0, 14)))
        assertNull(hours("Mo-Fr 17:00+").stateAt(at(0, 20)))
        assertNull(hours("\"nach Vereinbarung\"").stateAt(at(0, 10)))
        for (text in listOf("sunrise-sunset", "Mo-Fr 08:00-18:00; SH off", "Mo-Fr 10:00-16:00/30", "kaputt::", "")) {
            assertNull(text, OpeningHours.parse(text))
        }
    }

    @Test fun `the week joins days with the same hours and marks today`() {
        val week = hours("Mo-Fr 06:00-18:00; Sa 06:00-16:00; Su 08:00-16:00").week(at(2, 10).toLocalDate())
        assertEquals(
            listOf(
                OpeningDay("Mo–Fr", "06:00–18:00", true),
                OpeningDay("Sa", "06:00–16:00", false),
                OpeningDay("So", "08:00–16:00", false)
            ),
            week
        )
        assertEquals(listOf(OpeningDay("Mo–So", "24 Stunden", true)), hours("24/7").week(at(0, 0).toLocalDate()))
        assertEquals(
            listOf(
                OpeningDay("Mo", "geschlossen", true),
                OpeningDay("Di–Sa", "18:00–02:00", false),
                OpeningDay("So", "geschlossen", false)
            ),
            hours("Tu-Sa 18:00-02:00").week(at(0, 0).toLocalDate())
        )
        assertEquals(
            listOf(OpeningDay("Mo–Fr", "08:00–12:00, 14:00–18:00", false), OpeningDay("Sa, So", "geschlossen", true)),
            hours("Mo-Fr 08:00-12:00,14:00-18:00").week(at(6, 0).toLocalDate())
        )
    }

    @Test fun `the arrival note warns only when closed at arrival or closing right after it`() {
        val bakery = hours("Mo-Fr 06:00-18:00; Sa 06:00-16:00; Su off")
        assertEquals("Bei Ankunft um 18:40 laut OpenStreetMap geschlossen.", arrivalNote(bakery, at(0, 18, 40)))
        assertEquals("Bei Ankunft um 05:30 laut OpenStreetMap geschlossen, öffnet um 06:00.", arrivalNote(bakery, at(1, 5, 30)))
        assertEquals("Schließt laut OpenStreetMap um 18:00, kurz nach der Ankunft.", arrivalNote(bakery, at(0, 17, 45)))
        assertNull(arrivalNote(bakery, at(0, 12)))
        assertNull(arrivalNote(null, at(0, 12)))
        // Short for the planning's line: the same cases, the source is named in the place view and to TalkBack.
        assertEquals("Bei Ankunft 18:40 geschlossen · öffnet morgen um 06:00", arrivalLine(bakery, at(0, 18, 40)))
        assertEquals("Bei Ankunft 05:30 geschlossen · öffnet um 06:00", arrivalLine(bakery, at(1, 5, 30)))
        assertEquals("Schließt um 18:00, kurz nach der Ankunft", arrivalLine(bakery, at(0, 17, 45)))
        assertNull(arrivalLine(bakery, at(0, 12)))
        assertNull(arrivalLine(null, at(0, 12)))
    }
}
