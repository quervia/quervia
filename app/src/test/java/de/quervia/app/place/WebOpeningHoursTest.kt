package de.quervia.app.place

import java.io.File
import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The website's place view reads a place's OSM `opening_hours` in the browser as [OpeningHours] does in the app. It cannot
 * use the app's parser, so web/src/hours.ts reads them itself; web/src/generated/opening-hours.json holds what the app makes of
 * real and tricky hours at several moments, and the website's tests check its own reading against every case. The test fails as
 * soon as the app's reading or wording changes without regenerating it:
 * `UPDATE_SHARED_OPENING_HOURS=1 ./gradlew testDebugUnitTest --tests '*WebOpeningHoursTest'`.
 */
class WebOpeningHoursTest {
    // Unit tests run in the module directory.
    private val file = File("../web/src/generated/opening-hours.json")

    @Test fun theWebsiteReadsOpeningHoursAsTheAppDoes() {
        val expected = sharedOpeningHours()
        if (System.getenv("UPDATE_SHARED_OPENING_HOURS") == "1") {
            file.parentFile.mkdirs()
            file.writeText(expected)
        }
        assertTrue("${file.path} fehlt", file.exists())
        assertEquals("${file.path} ist veraltet; siehe Kommentar in WebOpeningHoursTest", expected, file.readText())
    }
}

/** Hours as OSM has them in Germany, and the syntax the app reads or leaves as text (sunrise, school holidays, intervals). */
private val SHARED_HOURS = listOf(
    "Mo-Fr 08:00-18:00; Sa 09:00-14:00",
    "Mo-Fr 06:00-18:00; Sa 06:00-16:00; Su 08:00-16:00",
    "Mo-Fr 09:00-12:00,14:00-18:00",
    "Mo-Fr 07:30-12:00, 13:00-16:30",
    "Mo-Fr 08:00-12:00,14:00-18:00; We 08:00-12:00; Sa,Su off",
    "Mo-Fr 08:00-12:00, We 14:00-16:00",
    "Mo-Fr 07:00-19:00, Sa 08:00-14:00",
    "Mo-Sa 08:00-20:00; Sa 09:00-14:00",
    "Mo-Fr 10:00-20:00; Fr 10:00-22:00",
    "Mo-Fr 10:00-18:00; We off",
    "Mo-Sa 10:00-20:00; Su,PH off",
    "Mo-Sa 08:00-18:30; PH off",
    "Mo-Fr 09:00-17:00; PH 10:00-14:00",
    "Mo-Fr 09:00-18:00; Sa 10:00-14:00; Su off; PH off",
    "PH off; Mo-Fr 09:00-17:00",
    "Mo-Fr 09:00-17:00; PH +1 day off",
    "24/7",
    "Mo-Su 00:00-24:00",
    "Mo-Sa 00:00-24:00; Su off",
    "Mo-Su 06:00-22:00",
    "Mo-Su 18:00-02:00",
    "Tu-Sa 18:00-02:00",
    "Fr-Sa 18:00-03:00",
    "Mo-Fr 06:00-22:00; Sa 06:00-24:00",
    "Tu-Sa 11:30-14:30,17:30-22:00; Su 11:30-21:00",
    "Mo,We,Fr 09:00-12:00",
    "Su-Tu 10:00-12:00",
    "Mo-Th 09:00-17:00; Fr 09:00-15:00",
    "Mo 10:00-12:00; Tu-Fr 10:00-18:00+",
    "Mo-Fr 17:00+",
    "Mo-Fr 08:00-18:00 open; Sa unknown",
    "Mo-Fr 09:00-17:00 || \"nach Vereinbarung\"",
    "Mo-Fr 08:00-12:00 \"Termine nach Absprache\"",
    "\"nach Vereinbarung\"",
    "Mo-Fr 09:00-17:00; Sa \"nach Vereinbarung\"",
    "Su[1] 10:00-16:00",
    "Su[-1] 10:00-16:00; Mo-Fr 09:00-17:00",
    "Mo-Fr 08:00-18:00; Dec 24 off",
    "Dec 24-26 off; Mo-Fr 09:00-17:00",
    "Mo-Fr 09:00-17:00; Dec 24-26 off",
    "Mo-Fr 09:00-17:00; Dec 24,31 09:00-12:00",
    "Apr-Oct: Mo-Su 10:00-18:00; Nov-Mar: Sa,Su 11:00-16:00",
    "Nov-Feb Mo-Fr 10:00-16:00",
    "Dec 20-Jan 06 off; Mo-Fr 09:00-17:00",
    "2026 Dec 24 08:00-12:00; Mo-Fr 09:00-17:00",
    "Mo-Fr 09:00-17:00; 2026 Dec 24 08:00-12:00",
    "2027 Mo-Fr 09:00-17:00",
    "2026-2027 Mo-Fr 09:00-17:00",
    "week 01-26 Mo-Fr 09:00-17:00; week 27-53 Mo-Fr 10:00-16:00",
    "week 48 Mo-Fr 07:00-09:00",
    "Mo-Fr 8:00-18:00",
    "Mo - Fr 08:00 - 18:00",
    "Mo-Fr 09:00-17:00;",
    "mo-fr 09:00-17:00",
    "Mo-Fr 09:00-17:00 off",
    "off",
    "closed",
    "Mo-Fr sunrise-sunset",
    "Mo-Fr 09:00-18:00; SH off",
    "Mo-Fr 08:00-18:00/30",
    "Mo-Fr 09:00",
    "easter off; Mo-Fr 09:00-17:00",
    "Mo +1 day 09:00-12:00",
    "geöffnet wenn jemand da ist",
    "Mo-Fr 09:00-17:00; Sa 10:00-14:00 || closed",
    "Sa 22:00-26:00",
    "Mo-Fr 22:00-06:00",
    "Mo-Fr 09:00-12:00,12:00-17:00",
    "Mo-Fr 09:00-17:00; Mo-Fr 12:00-13:00 off",
    // Spellings the app reads or refuses, and what it makes of unusual ones.
    "Mo-Fr: 09:00-17:00",
    "Mo-Fr 09.00-17.00",
    "Mo.-Fr. 09:00-17:00",
    "Di-Do 09:00-17:00",
    "Mo-Fr 9-17",
    "Mo-Fr 09:00h-17:00h",
    "Mo-Fr 09:00-17:00 Uhr",
    "Mo-Fr 09:00–17:00",
    "Mo-Fr 09:00 - 12:00 & 14:00 - 18:00",
    "Mo-Fr 09:00-17:00, Sa-So off",
    "Mo-Fr 09:00-17:00; Sa, Su 10:00-12:00",
    "Mo-Fr 09:00-17:00 ; Sa 10:00-14:00",
    "Sep 01-Jun 30 Mo-Fr 08:00-13:00",
    "Mo-Su,PH 10:00-22:00",
    "PH,Su off",
    "Mo[1] 10:00-12:00",
    "Sa[1,3] 10:00-12:00",
    "Sa[1-2] 10:00-12:00",
    "Mo-Fr 09:00-17:00 unknown",
    "unknown",
    "open",
    "Mo-Fr open",
    "Mo-Fr",
    "Mo-Fr off",
    "Mo-Fr 09:00-17:00 || Sa-Su closed",
    "Mo-Fr 9:00-12:00 + 14:00-18:00",
    "Mo-Fr 09:00-17:00, PH off",
    "MO-FR 09:00-17:00",
    "Mo-Fr 09:00-17:00; Sa 10:00-14:00;",
    "Mo-Fr 09:00-17:00; ; Sa 10:00-14:00",
    "Mo-Fr 09:00-17:00 \"x\"; Sa off \"y\"",
    "Mo-Fr 09:00-17:00 open \"x\"",
    "Mo-Fr 24:00-02:00",
    "Mo-Fr 00:00-00:00",
    "Mo-Fr 12:00-12:00",
    "Mo-Fr 09:00-17:00; Mo-Fr 18:00-20:00",
    "Mo-Fr 09:00-17:00, Mo-Fr 18:00-20:00",
    "Mo-Fr 09:00-17:00, 18:00-20:00 off",
    "Mo-Fr 09:00-17:00,Sa 10:00-12:00",
    "Mo-Fr 09:00-17:00 , Sa 10:00-12:00",
    "Dec 25 off",
    "Dec off",
    "Dec 24-26,31 off; Mo-Fr 09:00-17:00",
    "Dec-Jan off; Mo-Fr 09:00-17:00",
    "2026 Nov-2027 Jan Mo-Fr 09:00-17:00",
    "2026 Nov 01-2027 Jan 31 Mo-Fr 09:00-17:00",
    "2026+ Mo-Fr 09:00-17:00",
    "2020-2030/2 Mo-Fr 09:00-17:00",
    "week 01-53/2 Mo-Fr 09:00-17:00",
    "week 1-53 Mo-Fr 09:00-17:00",
    "Mo-Fr 09:00-17:00; Tu[2] off",
    "Fr[-1] 10:00-12:00",
    "Mo,Tu,Th,Fr 09:00-12:00,14:00-17:00; We 09:00-12:00",
    "Mo-Fr 06:00-22:00 open; PH off",
    "Mo-Sa 08:00-20:00, Su 10:00-12:00 open",
    "Mo-Fr 09:00-17:00 Sa 10:00-12:00",
    "Mo-Fr 07:00-+",
    "Mo-Fr 07:00+ ; Sa 08:00-12:00",
    "Mo-Fr 09:00-12:00,13:00+",
    "24/7 closed",
    "24/7; Su off",
    "Mo-Fr 09:00-17:00; Su,PH 10:00-12:00",
    "SH off; Mo-Fr 09:00-17:00",
    "Mo-Fr 9:00-17:30",
    "Mo-Fr 09:00-9:30",
    "lun-ven 09:00-17:00",
    "Montag-Freitag 09:00-17:00",
    "Mo-Fr 09:00-17:00 [Termin]",
    "Mo-Fr 09:00-17:00 // Kommentar",
    "Mo-Fr 09:00-17:00 Sa 10:00-12:00 Su off",
    "PH",
    "Su",
    "10:00-18:00",
    "Mo-Fr 10:00-18:00 || 08:00-09:00",
    "Jan 01-Dec 31 Mo-Fr 09:00-17:00",
    "Dec 31-Jan 01 off; Mo-Fr 09:00-17:00",
    "Feb 29 off",
    "Mo-Fr 09:00-17:00; Dec 24-Jan 01: off",
    "Dec 24 12:00-14:00; Mo-Fr 09:00-17:00",
    "Mo-Fr 09:00-17:00; Sa 09:00-12:00 off",
    "Mo-Fr 09:00-17:00; We 12:00-13:00 off",
    "Mo-Fr 09:00-17:00, We 12:00-13:00 off",
    "Mo-Mi 09:00-17:00",
    "Do-So 09:00-17:00",
    "So 10:00-12:00",
    "Mo,Mi 09:00-17:00",
    "Dez 24 off",
    "Mai-Sep Mo-Fr 09:00-17:00",
    "May-Sep Mo-Fr 09:00-17:00",
    "dec 24 off",
    "Mo-Fr 09:00-12:00 , 14:00-18:00",
    "Mo -Fr 09:00-17:00",
    "Mo-Fr 09:00 -17:00",
    "Mo-Fr 09:00-17:00 ,Sa 10:00-12:00",
    "Mo-Fr 09:00-17:00;Sa 10:00-12:00",
    "Mo-Fr09:00-17:00",
    "Mo-Fr 0900-1700",
    "Mo,Tu 09:00",
    "Su,PH,Mo 10:00-12:00",
    "PH,Mo-Fr 10:00-12:00",
    "Mo-Fr,PH 10:00-12:00",
    "PH Mo-Fr 10:00-12:00",
    "Mo-Fr 09:00-17:00; PH closed",
    "Mo-Fr 09:00-17:00; PH unknown",
    "Mo-Fr 09:00-17:00 || PH off",
    "Mo-Fr 09:00-17:00 \"\"",
    "Mo-Fr \"x\"",
    "\"x\" Mo-Fr",
    "Mo-Fr 25:00-26:00",
    "Mo-Fr 09:60-10:00",
    "Mo-Fr 09:00-48:00",
    "Mo-Fr 09:00-49:00",
    "Mo-Fr 09:00-17:00,",
    "Mo-Fr 09:00-17:00, ",
    "Mo-Fr 09:00-17:00 ||",
    "Mo-Fr 08:00-18:00 || \"x\"; Sa 10:00-12:00",
    "Mo-Fr 08:00-18:00; Sa 10:00-12:00 || Su 11:00-12:00",
    "Mo-Fr 08:00-18:00 || Sa 10:00-12:00 || Su 11:00-12:00",
    " Mo-Fr 09:00-17:00 ",
    "Mo-Fr  09:00-17:00",
    "Mo-Fr 09:00-17:00 open; Mo-Fr 12:00-13:00 closed",
    "Mo-Fr 09:00-17:00; PH +2 days off",
    "Mo-Fr 09:00-17:00; PH -1 day off",
    "Mo-Fr 09:00-17:00; PH +1 day 10:00-12:00",
    "Su[1-2] 10:00-12:00",
    "Su[1,-1] 10:00-12:00",
    "Mo[2-3] 10:00-12:00",
    "Su[1] -1 day 10:00-12:00",
    "2026 Mo-Fr 09:00-17:00; 2027 Sa 10:00-12:00",
    "2026 Nov 25 off",
    "2026 Nov 25-27 off",
    "Nov 25-27 off",
    "Nov 25-Dec 02 off",
    "Nov 25 10:00-12:00",
    "Nov 25,27 10:00-12:00",
    "Nov 25,Dec 01 off",
    "Nov,Dec off",
    "Nov-Dec off",
    "Nov 25-Dec off",
    "Jan 01-31 off",
    "Jan 1 off",
    "Nov 25-26,28 off",
    "Nov-Dec Mo-Fr 09:00-17:00, Sa 10:00-12:00",
    "Nov-Dec: Mo-Fr 09:00-17:00, Sa 10:00-12:00; Jan-Oct: Mo-Fr 10:00-12:00",
    "2026 week 48 off",
    "week 48,50 off",
    "week 47-49 off",
    "week 48-49 Mo 10:00-12:00",
    "Mo-Fr 09:00-17:00 week 48",
    "Mo-Fr 12:00-08:00",
    "Mo-Fr 09:00-12:00,11:00-13:00",
    "Mo-Fr 23:00-01:00; Sa off",
    "Mo-Fr 09:00-17:00; Sa 22:00-04:00; Su 10:00-12:00",
    "24/7 \"x\"",
    "24/7 unknown",
    "24/7 off; Mo-Fr 09:00-17:00",
    "Mo-Fr 08:00-20:00; Tu,Th 08:00-21:00"
)

/** Moments in Köln time: a Wednesday morning, close to closing, late at night, a weekend night, Christmas and a first Sunday. */
private val SHARED_MOMENTS = listOf(
    LocalDateTime.of(2026, 11, 25, 10, 0),
    LocalDateTime.of(2026, 11, 25, 17, 30),
    LocalDateTime.of(2026, 11, 25, 23, 30),
    LocalDateTime.of(2026, 11, 28, 2, 0),
    LocalDateTime.of(2026, 11, 29, 12, 0),
    LocalDateTime.of(2026, 12, 6, 12, 0),
    LocalDateTime.of(2026, 12, 24, 10, 0),
    LocalDateTime.of(2026, 12, 25, 11, 0),
    LocalDateTime.of(2027, 6, 30, 10, 0)
)

internal fun sharedOpeningHours(): String {
    fun text(value: String?) = value?.let { "\"" + it.replace("\\", "\\\\").replace("\"", "\\\"") + "\"" } ?: "null"
    val cases = SHARED_HOURS.joinToString(",\n", "[\n", "\n]") { source ->
        val hours = OpeningHours.parse(source)
        val moments = if (hours == null) {
            "[]"
        } else {
            SHARED_MOMENTS.joinToString(",", "[", "]") { moment ->
                val state = hours.stateAt(moment)
                val short = state?.let { openStateShort(it, moment) }
                "\n    {\"at\":${text(moment.toString())},\"state\":${text(state?.let { openStateText(it, moment) })}," +
                    "\"short\":${short?.let { "[${text(it.first)},${text(it.second)}]" } ?: "null"}," +
                    "\"warn\":${state?.let { !it.openWithoutWarning(moment) } ?: "null"}}"
            }
        }
        // The week once for each day the moments fall on.
        val weeks = if (hours == null) {
            "[]"
        } else {
            SHARED_MOMENTS.map { it.toLocalDate() }.distinct().joinToString(",", "[", "]") { day ->
                "\n    {\"day\":${text(day.toString())},\"week\":" + hours.week(day).joinToString(",", "[", "]") {
                    "[${text(it.days)},${text(it.text)},${it.today}]"
                } + "}"
            }
        }
        "  {\"text\":${text(
            source
        )},\"read\":${hours != null},\"holidays\":${hours?.mentionsHolidays ?: false},\"moments\":$moments,\"weeks\":$weeks}"
    }
    return "{\n\"cases\":$cases\n}\n"
}
