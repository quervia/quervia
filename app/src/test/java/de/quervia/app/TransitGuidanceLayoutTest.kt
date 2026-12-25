package de.quervia.app

import androidx.compose.foundation.layout.size
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import de.quervia.app.data.LocationOutcome
import de.quervia.app.guidance.TransitStage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The guidance's layout across and at larger fonts, in the app itself with an empty box in the map's place: what stands whole,
 * what gives way first and what never does.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [34], application = JvmApplication::class, qualifiers = PHONE_UPRIGHT)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
internal class TransitGuidanceLayoutTest(private val heldAcross: Boolean) : TransitGuidanceTestBase() {
    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "held across: {0}")
        fun held() = HELD_BOTH_WAYS
    }

    @Before fun hold() = holdPhone(heldAcross)

    /**
     * Across, the message about a cancelled ride stands whole below the rows: its text and both buttons are in view together at the
     * usual font and at 1.3 times its size, with the band, arrival and "Beenden"; no row lies cut off under it.
     */
    @Test fun acrossTheMessageStandsFixedBelowTheHeadWithItsButtons() = atFontScales("1.0", "1.3") { scale ->
        for (offered in listOf(false, true)) {
            cancelled = setOf("nv:t1")
            replacement = if (offered) later() else null
            searches.clear()
            guided { scenario -> assertBreakMessageWholeAcross(scenario, scale, offered) }
        }
    }

    /**
     * Across at twice the font size the offered ride's time stands whole; the offer itself is taller than its room there and
     * scrolls within itself.
     */
    @Test fun acrossAtTwiceTheFontSizeTheOfferedTimeStandsWhole() = atFontScales("2.0") {
        cancelled = setOf("nv:t1")
        replacement = later()
        guided { scenario ->
            compose.turnTo(scenario, across = true)
            fixes.trySend(LocationOutcome.Fix(home, 8f, false))
            compose.waitUntil(5_000) {
                compose.onAllNodesWithTag("offerCountdown", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("offerDeparture").assertIsDisplayed()
            cutShort("offerCountdown")?.let { fail("Abfahrt gekürzt: $it") }
        }
    }

    /**
     * Across at [scale]: head, the break's message (the offer when [offered], else "nothing found") with both buttons, arrival
     * and "Beenden" all whole in view at once, without scrolling.
     */
    private fun assertBreakMessageWholeAcross(scenario: ActivityScenario<MainActivity>, scale: String, offered: Boolean) {
        compose.turnTo(scenario, across = true)
        fixes.trySend(LocationOutcome.Fix(home, 8f, false))
        if (offered) {
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("offerDeparture").fetchSemanticsNodes().isNotEmpty() }
        } else {
            waitForText("replanFailure", "Keine andere Verbindung gefunden.")
        }
        compose.waitForIdle()
        val head = compose.onNodeWithTag("maneuver").fetchSemanticsNode().boundsInRoot
        val column = compose.onNodeWithTag("guidanceColumn").fetchSemanticsNode().boundsInRoot
        val foot = compose.onNodeWithTag("navigationArrival").fetchSemanticsNode().boundsInRoot.top
        // Head, the message with both buttons, arrival and "Beenden": all whole in view at once, without scrolling.
        // "an … · … später" may give way where the offer has no room for it, as the foot says it too; the rest stands.
        val whole = if (offered) {
            listOf("offerLabel", "offerDeparture", "offerWhere", "takeOffer", "otherOffers") +
                listOf("offerCost").filter { compose.onAllNodesWithTag(it).fetchSemanticsNodes().isNotEmpty() }
        } else {
            listOf("replanFailure", "replanConnection", "otherWays")
        }
        whole.forEach { tag ->
            val node = compose.onNodeWithTag(tag).fetchSemanticsNode()
            val top = node.positionInRoot.y
            assertTrue(
                "$scale: $tag bei $top..${top + node.size.height} nicht ganz zwischen Kopf ${head.bottom} und Fuß $foot",
                top >= head.bottom - 1 && top + node.size.height <= foot + 1
            )
        }
        if (offered) cutShort("offerCountdown")?.let { fail("$scale: Abfahrt gekürzt: $it") }
        assertWholeOnScreen("maneuverDistance", "$scale, ${if (offered) "Angebot" else "keine Verbindung"}: ")
        listOf("navigationArrival", "stopNavigation").forEach { tag ->
            val node = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
            assertTrue(
                "$scale: $tag $node nicht ganz in der Spalte $column",
                node.top >= head.bottom && node.bottom <= column.bottom + 1
            )
        }
        // The message itself does not scroll here: it is whole, not cut at its own edge.
        val message = compose.onNodeWithTag("guidanceMessage").fetchSemanticsNode()
        assertTrue(
            "$scale: Meldung scrollt (${columnSizes()})",
            SemanticsActions.ScrollBy !in message.config ||
                message.config[SemanticsProperties.VerticalScrollAxisRange].maxValue() == 0f
        )
        // What the rows still show stands above the message, as upright, never under it.
        compose.onAllNodesWithTag("thenManeuver").fetchSemanticsNodes().forEach { row ->
            assertTrue(
                "$scale: Abfahrtszeile bei ${row.positionInRoot.y}..${row.positionInRoot.y + row.size.height} nicht über der Meldung " +
                    "(${message.boundsInRoot.top})",
                row.positionInRoot.y + row.size.height <= message.boundsInRoot.top + 1
            )
        }
        compose.onNodeWithTag("guidanceBand").assertIsDisplayed()
    }

    /**
     * Across, at the usual font and at 1.3, the open steps show where the rider is and the stop after it whole between head (or
     * the top of the column, where the head scrolls with the course) and foot, also where the title and "Andere Verbindungen"
     * alone would fill the room between head and foot.
     */
    @Test fun acrossTheOpenStepsShowWhereTheRiderIsAndTheNextStop() = atFontScales("1.0", "1.3") {
        now = at(7, 58)
        asked.clear()
        guided { scenario -> stepsAcrossShowWhereTheRiderIs(scenario) }
    }

    private fun stepsAcrossShowWhereTheRiderIs(scenario: ActivityScenario<MainActivity>) {
        compose.waitUntil(5_000) { asked.isNotEmpty() }
        now = at(8, 5)
        fixes.trySend(LocationOutcome.Fix(at0805, 8f, false))
        waitForText("maneuverDistance", "Noch 3 Halte")
        compose.turnTo(scenario, across = true)
        waitForText("maneuverDistance", "Noch 3 Halte")
        compose.onNodeWithTag("showTimeline").performClick()
        markerSays("Aktuell: Fahrt mit Stadtbahn 12, noch 3 Halte bis Ebertplatz")
        assertWholeInView("hereMarker")
        // The stop after the marker: the first one ahead, below it.
        val ahead = compose.onAllNodesWithTag("stopAhead", useUnmergedTree = true).fetchSemanticsNodes()
        val next = ahead.indices.minBy { ahead[it].positionInRoot.y }
        val here = marker().fetchSemanticsNode().let { it.positionInRoot.y + it.size.height }
        assertTrue(
            "nach „Du bist hier“ (bis $here) kommt Gottesweg: ${ahead[next].config}",
            ahead[next].config[SemanticsProperties.Text].joinToString().contains("Gottesweg") &&
                ahead[next].positionInRoot.y >= here - 1
        )
        assertWholeInView("stopAhead", next)
        // Across only the title stands fixed: "Andere Verbindungen" is the first thing in what scrolls.
        compose.onNode(hasTestTag("replanTransit") and hasAnyAncestor(hasTestTag("timeline"))).performScrollTo().assertIsDisplayed()
    }

    /**
     * Across at the usual font, walking to the stop and waiting there, "Danach" fills the room under the stage with as many whole
     * rows as fit: at least one, each whole between head and foot, and where a step is left out less room below the last one than
     * a row takes.
     */
    @Test fun acrossTheRowsAfterTheStageFillTheRoomRowByRow() = atFontScales("1.0") {
        now = at(7, 58)
        asked.clear()
        guided { scenario ->
            compose.turnTo(scenario, across = true)
            compose.waitUntil(5_000) { asked.isNotEmpty() }
            fixes.trySend(LocationOutcome.Fix(home, 8f, false))
            compose.waitUntil(5_000) { application.navigation.state.value?.transit?.stage is TransitStage.Walk }
            compose.waitForIdle()
            assertLaterRowsFill("zu Fuß")
            now = at(8, 1)
            fixes.trySend(LocationOutcome.Fix(stopPoint, 8f, false))
            compose.waitUntil(5_000) { application.navigation.state.value?.transit?.stage is TransitStage.Wait }
            compose.waitForIdle()
            assertLaterRowsFill("wartend")
        }
    }

    private fun assertLaterRowsFill(what: String) {
        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag("laterStep", useUnmergedTree = true).fetchSemanticsNodes().any { it.layoutInfo.isPlaced }
        }
        val (from, foot) = rowsArea()
        val rows = compose.onAllNodesWithTag("laterStep", useUnmergedTree = true).fetchSemanticsNodes()
            .filter { it.layoutInfo.isPlaced }
            .map { Rect(it.positionInRoot, androidx.compose.ui.geometry.Size(it.size.width.toFloat(), it.size.height.toFloat())) }
            .sortedBy { it.top }
        val all = compose.onAllNodesWithTag("laterStep", useUnmergedTree = true).fetchSemanticsNodes().size
        rows.forEach { assertTrue("$what: Zeile $it nicht ganz zwischen $from und $foot", it.top >= from - 1 && it.bottom <= foot + 1) }
        if (rows.size < all) {
            assertTrue(
                "$what: ${rows.size} von $all Zeilen, darunter ${foot - rows.last().bottom} px frei",
                foot - rows.last().bottom < rows.maxOf { it.height } + 2 * compose.onRoot().fetchSemanticsNode().layoutInfo.density.density
            )
        }
    }

    /**
     * Across, the stops up to the one to get off at stand one below the other in the column, in their order, instead of the
     * short band; the head is a size larger than upright, and turning the phone keeps the stage. At the usual font and at 1.3
     * times its size the next stop and the exit are whole in view; where only two rows fit, the stop between gives way.
     */
    @Test fun acrossTheStopsInTheVehicleStandOneBelowTheOther() = atFontScales("1.0", "1.3") { scale ->
        now = at(7, 58)
        asked.clear()
        guided { scenario -> stopsAcrossOneBelowTheOther(scenario, scale) }
    }

    /**
     * Across, at 1.3 and twice the font size, each row of stops in the vehicle stands whole between the head (or the message
     * below it) and the foot, or not at all: with and without a message, a few stops before the exit and just before getting off.
     * Measured at the fixed parts, not at the scrolling rows.
     */
    @Test fun acrossAtLargeFontsEachStopRowStandsWholeOrNotAtAll() = atFontScales("1.3", "2.0") { scale ->
        for (late in listOf(false, true)) {
            now = at(7, 58)
            asked.clear()
            // The tram arrives twelve minutes late: "Andere Verbindungen" stands as a message below the head.
            arrivalDelays = if (late) mapOf("nv:t1" to 720L) else emptyMap()
            guided { scenario -> stopRowsWholeUpToTheExit(scenario, "$scale${if (late) ", verspätet" else ""}", late) }
        }
    }

    private fun stopRowsWholeUpToTheExit(scenario: ActivityScenario<MainActivity>, what: String, late: Boolean) {
        compose.waitUntil(5_000) { asked.isNotEmpty() }
        now = at(8, 5)
        fixes.trySend(LocationOutcome.Fix(at0805, 8f, false))
        waitForText("maneuverDistance", "Noch 3 Halte")
        compose.turnTo(scenario, across = true)
        waitForText("maneuverDistance", "Noch 3 Halte")
        if (late) compose.waitUntil(5_000) { compose.onAllNodesWithTag("guidanceMessage").fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
        assertStopRowsWhole("$what, unterwegs")
        // „Gleich aussteigen“ from three minutes before the live arrival, twelve minutes later when late.
        now = if (late) at(8, 32) else at(8, 21)
        fixes.trySend(LocationOutcome.Fix(at0821, 8f, false))
        waitForText("maneuverDistance", "Gleich aussteigen")
        compose.waitForIdle()
        assertStopRowsWhole("$what, gleich aussteigen")
    }

    /**
     * Fails where a row of the stop column is not whole in view: from below the head, or across with a large font where the head
     * scrolls with the rows the top of the column, to the top of the message below the rows where one stands, else of the foot. A
     * row reaches 6 dp beyond its name above and below.
     */
    private fun assertStopRowsWhole(what: String) {
        val (from, foot) = rowsArea()
        val margin = with(compose.onRoot().fetchSemanticsNode().layoutInfo.density) { 6.dp.toPx() }
        val rows = listOf("stopColumnPassed", "stopColumnStop", "stopColumnFolded", "stopColumnExit").flatMap { tag ->
            compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().map { node ->
                Triple(
                    node.config[SemanticsProperties.Text].joinToString(),
                    node.positionInRoot.y - margin,
                    node.positionInRoot.y + node.size.height + margin
                )
            }
        }
        rows.forEach { (name, top, bottom) ->
            assertTrue(
                "$what: Haltezeile „$name“ bei $top..$bottom nicht ganz zwischen $from und $foot",
                top >= from - 1 && bottom <= foot + 1
            )
        }
        // Where a stop shows, the exit is among them: it goes last.
        if (rows.isNotEmpty()) assertEquals("$what: Ausstieg unter den Halten ${rows.map { it.first }}", "Ebertplatz", rows.last().first)
    }

    private fun stopsAcrossOneBelowTheOther(scenario: ActivityScenario<MainActivity>, scale: String) {
        compose.waitUntil(5_000) { asked.isNotEmpty() }
        now = at(8, 5)
        fixes.trySend(LocationOutcome.Fix(at0805, 8f, false))
        waitForText("maneuverDistance", "Noch 3 Halte")
        compose.turnTo(scenario, across = false)
        waitForText("maneuverDistance", "Noch 3 Halte")
        val upright = headSize()
        compose.onNodeWithTag("nextStops").assertIsDisplayed()
        compose.onNodeWithTag("stopColumn").assertDoesNotExist()

        compose.turnTo(scenario, across = true)
        waitForText("maneuverDistance", "Noch 3 Halte")
        compose.onNodeWithTag("guidanceColumn").assertIsDisplayed()
        compose.onNodeWithTag("nextStops").assertDoesNotExist()
        // TalkBack still hears every stop, also one that gives way.
        compose.onNodeWithTag(
            "stopColumn"
        ).assertContentDescriptionEquals("Nächste Halte: Gottesweg, Friesenplatz. Aussteigen: Ebertplatz, 1\u00A0Min. später")
        // In the order they stand, top to bottom: the row holding the vehicle is drawn above the others and so comes last in the tree.
        fun rows(tag: String) = compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes()
            .map { it.config[androidx.compose.ui.semantics.SemanticsProperties.Text].joinToString() to it.positionInRoot.y }
            .sortedBy { it.second }
        val passed = rows("stopColumnPassed").singleOrNull()
        val between = rows("stopColumnStop")
        val exit = rows("stopColumnExit").single()
        assertEquals("Ebertplatz", exit.first)
        // Two stops ahead never fold into a row; where all four do not fit between head and foot, the passed stop gives way,
        // and where not even three fit, the stop between the next one and the exit.
        compose.onNodeWithTag("stopColumnFolded", useUnmergedTree = true).assertDoesNotExist()
        val room = rowsArea().let { (from, to) -> to - from }
        val stopsHeight = compose.onNodeWithTag("stopColumn").fetchSemanticsNode().size.height
        val oneRow = exit.second - between.last().second
        if (between.size == 1) {
            assertEquals("$scale: nächster Halt", "Gottesweg", between.single().first)
            assertEquals("$scale: gefahrener Halt trotz zu wenig Platz", null, passed)
            assertTrue(
                "$scale: Friesenplatz fehlt, obwohl drei Zeilen ($stopsHeight + $oneRow) in $room passen",
                stopsHeight + oneRow > room
            )
        } else {
            assertEquals("$scale: Halte", listOf("Gottesweg", "Friesenplatz"), between.map { it.first })
        }
        if (passed != null) {
            assertEquals("Zollstockgürtel", passed.first)
        } else if (between.size == 2) {
            assertTrue(
                "$scale: Gefahrener Halt fehlt, obwohl vier Zeilen ($stopsHeight + $oneRow) in $room passen",
                stopsHeight + oneRow > room
            )
        }
        val tops = listOfNotNull(passed?.second) + between.map { it.second } + exit.second
        assertEquals("$scale: Halte von oben nach unten: $tops", tops.sorted(), tops)
        // The next stop and the exit are in view without scrolling.
        assertWholeInView("stopColumnExit")
        between.indices.forEach { assertWholeInView("stopColumnStop", it) }
        if (passed != null) assertWholeInView("stopColumnPassed")
        cutShort("stopColumnExit")?.let { fail("$scale: Ausstieg gekürzt: $it") }
        // Across the head is a size larger; where that leaves the rows less than about two rows, as at 1.3 times the font size
        // here, it gives up its larger size first, but it is never smaller than upright.
        if (scale == "1.0") {
            assertTrue("Kopf quer ${headSize()} nicht größer als hochkant $upright", headSize() > upright)
        } else {
            assertTrue("$scale: Kopf quer ${headSize()} kleiner als hochkant $upright", headSize() >= upright)
        }
        // The line band of the whole connection stays above the bar at the bottom, in the column.
        val column = compose.onNodeWithTag("guidanceColumn").fetchSemanticsNode().boundsInRoot
        val band = compose.onNodeWithTag("guidanceBand").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue("$scale: Band $band nicht in der Spalte $column", band.left >= column.left - 1 && band.right <= column.right + 1)
    }

    /** The font size of the large text in the head, in pixels as laid out. */
    private fun headSize() = mutableListOf<TextLayoutResult>().also {
        compose.onNodeWithTag("maneuverDistance").fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(it)
    }.single().layoutInput.let { with(it.density) { it.style.fontSize.toPx() } }

    /** At twice the font size in the tram the foot keeps its three words and what remains whole, upright and across. */
    @Test fun atTwiceTheFontSizeInTheVehicleTheFootKeepsItsWords() = atFontScales("2.0") {
        guided { scenario ->
            fixes.trySend(LocationOutcome.Fix(stopPoint, 8f, false))
            waitForText("maneuverText", "Richtung Merkenich ·\u00A0Gleis\u00A01")
            now = at(8, 5)
            fixes.trySend(LocationOutcome.Fix(at0805, 8f, false))
            waitForText("maneuverDistance", "Noch 3 Halte")
            for (across in listOf(false, true)) {
                compose.turnTo(scenario, across)
                assertTheFootControlsKeepTheirWords()
                compose.onNodeWithTag("navigationRemaining", useUnmergedTree = true).assertIsDisplayed()
                cutShort("navigationRemaining")?.let { fail("across=$across: Restzeit gekürzt: $it") }
                cutShort("navigationArrival")?.let { fail("across=$across: Ankunft gekürzt: $it") }
                assertEquals("across=$across: Ankunft in einer Zeile", 1, lineCount("navigationArrival"))
                // „noch 29 Min.“ never breaks inside, "noch" never alone.
                assertEquals("across=$across: Restzeit in einer Zeile", 1, lineCount("navigationRemaining"))
                compose.onNodeWithTag("navigationRemaining").assertTextContains("noch ", substring = true)
            }
        }
    }

    /**
     * Across at 1.0 and 1.3, the transfer lost while the rider sits in the 12: the second line of the break's head says why in
     * both, never "Bleib in …", which the offer drops where it has no room.
     */
    @Test fun acrossTheBreaksHeadKeepsItsReasonAtEveryFontSize() {
        val said = mutableMapOf<String, String>()
        atFontScales("1.0", "1.3") { scale ->
            now = at(7, 58)
            goingOnToZoo()
            searches.clear()
            guided { scenario ->
                compose.turnTo(scenario, across = true)
                fixes.trySend(LocationOutcome.Fix(home, 8f, false))
                fixes.trySend(LocationOutcome.Fix(stopPoint, 8f, false))
                waitForTheTram12AtTheStop()
                now = at(8, 5)
                fixes.trySend(LocationOutcome.Fix(at0805, 8f, false))
                waitForTheOffer()
                now = at(8, 35)
                fixes.trySend(LocationOutcome.Fix(at0821, 8f, false))
                waitForText("maneuverDistance", "schaffst du nicht")
                waitForTheOffer()
                said[scale] = compose.onNodeWithTag("maneuverText").fetchSemanticsNode()
                    .config[SemanticsProperties.Text].joinToString { it.text }
            }
        }
        assertEquals("Kopf bei 1,0 und 1,3: $said", said["1.0"], said["1.3"])
        assertFalse("Kopf sagt „Bleib in …“: $said", said.values.any { "Bleib in" in it })
    }

    /**
     * Across, an offer found by hand in the tram stands whole with "Alte behalten", without scrolling, and tells that nothing is known
     * of its ride: in its line where that fits, else to a screen reader.
     */
    @Test fun acrossAnOfferInTheTramStandsWholeAndSaysThatItsRideIsNotKnown() = atFontScales("1.0", "1.3") { scale ->
        now = at(7, 58)
        asked.clear()
        searches.clear()
        replacement = fromEbertplatz()
        guided { scenario ->
            compose.waitUntil(5_000) { asked.isNotEmpty() }
            now = at(8, 5)
            fixes.trySend(LocationOutcome.Fix(at0805, 8f, false))
            waitForText("maneuverDistance", "Noch 3 Halte")
            compose.turnTo(scenario, across = true)
            compose.onNodeWithText("Schritte", useUnmergedTree = true).performClick()
            compose.onNodeWithTag("replanTransit").performScrollTo().performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("replanOffer").fetchSemanticsNodes().isNotEmpty() }
            compose.waitForIdle()
            assertBreakWholeAcross(scale, offered = true)
            val message = compose.onNodeWithTag("guidanceMessage").fetchSemanticsNode().boundsInRoot
            val keep = compose.onNodeWithTag("dismissReplan").fetchSemanticsNode()
            val bottom = keep.positionInRoot.y + keep.size.height
            assertTrue("$scale: „Alte behalten“ endet bei $bottom, Meldung bei ${message.bottom}", bottom <= message.bottom + 1)
            val where = compose.onNodeWithTag(
                "offerWhere"
            ).assertTextContains("ab Ebertplatz", substring = true).fetchSemanticsNode().config
            val told = where[SemanticsProperties.Text].joinToString { it.text } + where.getOrNull(SemanticsProperties.ContentDescription)
            assertTrue("$scale: $told", "ohne Live-Daten" in told)
        }
    }

    /**
     * At twice the font size a cancelled tram's offer keeps the verb on its button ("16 nehmen" where "Linie 16 nehmen" does not
     * fit, or the buttons stacked) and where the new ride leaves whole, upright and across.
     */
    @Test fun atTwiceTheFontSizeTheOfferIsTakenWithNehmenAndSaysWhereItLeaves() = try {
        cancelled = setOf("nv:t1")
        replacement = later()
        atFontScales("2.0") {
            guided { scenario ->
                bringAbout(Break.CANCELLED)
                for (across in listOf(false, true)) {
                    compose.turnTo(scenario, across)
                    compose.waitUntil(5_000) { compose.onAllNodesWithTag("takeOffer").fetchSemanticsNodes().isNotEmpty() }
                    val take = compose.onNodeWithTag("takeOffer").inColumn().assertIsDisplayed().fetchSemanticsNode()
                        .config[SemanticsProperties.Text].joinToString(" ") { it.text }
                    assertTrue("across=$across: Knopf sagt „$take“", take.endsWith("nehmen"))
                    compose.onNodeWithTag("otherOffers").inColumn().assertIsDisplayed()
                    compose.onNodeWithTag("offerWhere").inColumn().assertIsDisplayed()
                    cutShort("offerWhere")?.let { fail("across=$across: Abfahrtsort gekürzt: $it") }
                    val where = compose.onNodeWithTag("offerWhere").fetchSemanticsNode()
                    val foot = compose.onNodeWithTag("guidanceFoot").fetchSemanticsNode().boundsInRoot
                    assertTrue(
                        "across=$across: Abfahrtsort endet bei ${where.positionInRoot.y + where.size.height}, Fuß ab ${foot.top}",
                        where.positionInRoot.y + where.size.height <= foot.top + 1
                    )
                }
            }
        }
    } finally {
        cancelled = emptySet()
    }

    /**
     * Across, a break keeps what upright shows, in the same order from the top: the head, the departure row, the message and the
     * band above arrival and controls. The band stands in every state; an offer stands whole, never scrolled or in a fade; at the
     * usual font and at 1.3 times its size.
     */
    @Test fun acrossABreakKeepsTheBandAndTheOrderOfUpright() {
        try {
            restoringFontScale { Break.entries.forEach { breakAcrossAsUpright(it) } }
        } finally {
            cancelled = emptySet()
            delays = emptyMap()
        }
    }

    /**
     * Across at twice the font size, a cancelled ride or a lost connection with an offer: the column gives way as the design set,
     * the offer never scrolls, and what never gives way stands whole in view: the head's first line, the offer's first line and
     * its departure, both buttons with their verb, the arrival and the three controls with their words. The band may give way.
     */
    @Test fun acrossAtTwiceTheFontSizeABreakKeepsWhatNeverGivesWay() {
        try {
            atFontScales("2.0") { scale -> listOf(Break.CANCELLED, Break.LOST).forEach { keepsWhatNeverGivesWay(scale, it) } }
        } finally {
            cancelled = emptySet()
            delays = emptyMap()
        }
    }

    private fun keepsWhatNeverGivesWay(scale: String, kind: Break) {
        now = at(7, 58)
        asked.clear()
        searches.clear()
        cancelled = if (kind == Break.CANCELLED) setOf("nv:t1") else emptySet()
        delays = emptyMap()
        replacement = later()
        guided { scenario ->
            compose.turnTo(scenario, across = true)
            bringAbout(kind)
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("takeOffer").fetchSemanticsNodes().isNotEmpty() }
            compose.waitForIdle()
            val what = "$scale, $kind"
            val message = compose.onNodeWithTag("guidanceMessage").fetchSemanticsNode()
            assertTrue(
                "$what: Angebot scrollt (${columnSizes()})",
                SemanticsActions.ScrollBy !in message.config ||
                    message.config[SemanticsProperties.VerticalScrollAxisRange].maxValue() == 0f
            )
            val column = compose.onNodeWithTag("guidanceColumn").fetchSemanticsNode().boundsInRoot
            listOf(
                "maneuverDistance",
                "offerDeparture",
                "offerWhere",
                "takeOffer",
                "otherOffers",
                "navigationArrival",
                "stopNavigation",
                "muteNavigation",
                "showTimeline"
            ).forEach { tag ->
                val node = compose.onNodeWithTag(tag).fetchSemanticsNode()
                val shown = node.boundsInRoot
                assertTrue(
                    "$what: $tag nicht ganz zu sehen: $shown von ${node.size} (${columnSizes()})",
                    shown.height >= node.size.height - 1 && shown.top >= column.top - 1 && shown.bottom <= column.bottom + 1
                )
            }
            listOf("maneuverDistance", "offerCountdown", "offerWhere", "navigationArrival").forEach { tag ->
                cutShort(tag)?.let { fail("$what: $tag gekürzt: $it") }
            }
            val take = compose.onNodeWithTag("takeOffer").fetchSemanticsNode().config[SemanticsProperties.Text].joinToString(" ") {
                it.text
            }
            assertTrue("$what: Knopf sagt „$take“", take.endsWith("nehmen"))
            compose.onNodeWithTag("otherOffers").assertTextEquals("Andere")
            assertTheFootControlsKeepTheirWords()
            assertHeadAtFullStrength(what)
            assertNoLineCutToASliver(what, column)
        }
    }

    /**
     * The head's ground beside its large line has, at every height of that line, the colour it has at the head's top: no fade
     * of what scrolls lies over the head.
     */
    private fun assertHeadAtFullStrength(what: String) {
        val image = compose.onRoot().captureToImage().asAndroidBitmap()
        val head = compose.onNodeWithTag("maneuver").fetchSemanticsNode()
        val line = compose.onNodeWithTag("maneuverDistance").fetchSemanticsNode()
        val x = (head.positionInRoot.x + 4).toInt()
        val top = maxOf(head.boundsInRoot.top, head.positionInRoot.y).toInt() + 2
        val ground = image.getPixel(x, top)
        val from = line.positionInRoot.y.toInt()
        // Within what of the head is in view.
        val to = minOf(from + line.size.height, head.boundsInRoot.bottom.toInt())
        val washed = (from until to).filter { image.getPixel(x, it) != ground }
        assertTrue("$what: Kopf beim Bruch ausgeblendet bei y ${washed.take(5)}… von $from+${line.size.height}", washed.isEmpty())
    }

    /** Every line of text in the [column] is in view whole, or at least half of it, or not at all: never a sliver. */
    private fun assertNoLineCutToASliver(what: String, column: Rect) {
        val texts = compose.onAllNodes(hasAnyAncestor(hasTestTag("guidanceColumn")), useUnmergedTree = true).fetchSemanticsNodes()
            .filter { SemanticsActions.GetTextLayoutResult in it.config && it.layoutInfo.isPlaced }
        texts.forEach { node ->
            val layouts = mutableListOf<TextLayoutResult>()
            node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
            val layout = layouts.firstOrNull() ?: return@forEach
            val shown = node.boundsInRoot
            if (shown.isEmpty) return@forEach
            val top = node.positionInRoot.y
            for (line in 0 until layout.lineCount) {
                val from = top + layout.getLineTop(line)
                val to = top + layout.getLineBottom(line)
                val seen = minOf(to, shown.bottom, column.bottom) - maxOf(from, shown.top, column.top)
                assertTrue(
                    "$what: Zeile ${line + 1} von „${layout.layoutInput.text}“ nur $seen von ${to - from} px zu sehen",
                    seen <= 0f || seen >= (to - from) / 2f - 1f
                )
            }
        }
    }

    /**
     * One guidance for each [kind], launched at 1.3: the break is brought about upright and read there and across, then the
     * system font changes to 1.0 while it stands across, which recreates the activity, and it is read across and upright again.
     */
    private fun breakAcrossAsUpright(kind: Break) {
        now = at(7, 58)
        asked.clear()
        searches.clear()
        cancelled = if (kind == Break.CANCELLED) setOf("nv:t1") else emptySet()
        // Ten minutes or more: "Andere Verbindungen" stands in a row of its own.
        delays = if (kind == Break.DELAY) mapOf("nv:t1" to 720L) else emptyMap()
        replacement = later()
        fontBeforeLaunch("1.3")
        guided { scenario ->
            compose.turnTo(scenario, across = false)
            bringAbout(kind)
            val upright = blockOrder()
            compose.turnTo(scenario, across = true)
            awaitMessage(kind)
            assertSameOrder("1.3, $kind", upright, blockOrder())
            assertBreakWholeAcross("1.3, $kind", offered = kind != Break.DELAY)
            atEachFont(scenario, listOf("1.0")) {
                awaitMessage(kind)
                val across = blockOrder()
                assertBreakWholeAcross("1.0, $kind", offered = kind != Break.DELAY)
                compose.turnTo(scenario, across = false)
                awaitMessage(kind)
                assertSameOrder("1.0, $kind", upright = blockOrder(), across = across)
            }
        }
    }

    /** The blocks of the guidance shown, from the top: head, departure row, message, band and foot. */
    private fun blockOrder(): List<String> =
        listOf("maneuver", "thenManeuver", "transitDelay", "replanOffer", "guidanceBand", "navigationArrival")
            .mapNotNull { tag -> compose.onAllNodesWithTag(tag).fetchSemanticsNodes().firstOrNull()?.let { tag to it.positionInRoot.y } }
            .sortedBy { it.second }
            .map { it.first }

    /** Across shows the blocks [upright] shows, in the same order, with the band among them. */
    private fun assertSameOrder(what: String, upright: List<String>, across: List<String>) {
        assertTrue("$what: Band fehlt quer: $across", "guidanceBand" in across)
        assertEquals("$what: Reihenfolge quer wie hochkant", upright.filter { it in across }, across)
        assertTrue("$what: quer fehlt, was hochkant steht: $upright, quer $across", across.containsAll(upright - "thenManeuver"))
    }

    /** Across, the message of the break, offered or not, stands whole and does not scroll. */
    private fun assertBreakWholeAcross(what: String, offered: Boolean) {
        // The message is whole: it does not scroll, and what it says lies within it.
        val message = compose.onNodeWithTag("guidanceMessage").fetchSemanticsNode()
        assertTrue(
            "$what: Meldung scrollt (${columnSizes()})",
            SemanticsActions.ScrollBy !in message.config ||
                message.config[SemanticsProperties.VerticalScrollAxisRange].maxValue() == 0f
        )
        val tags = if (offered) {
            listOf("offerLabel", "offerDeparture", "offerWhere", "offerCost", "offerKeep", "offerLeaveBy")
        } else {
            listOf("transitDelay", "replanDelay")
        }
        tags.forEach { tag ->
            compose.onAllNodesWithTag(tag).fetchSemanticsNodes().forEach { node ->
                val top = node.positionInRoot.y
                val bottom = top + node.size.height
                assertTrue(
                    "$what: $tag bei $top..$bottom nicht ganz in der Meldung ${message.boundsInRoot}",
                    top >= message.boundsInRoot.top - 1 && bottom <= message.boundsInRoot.bottom + 1
                )
            }
        }
        if (offered) {
            compose.onNodeWithTag("offerDeparture").assertIsDisplayed()
            cutShort("offerCountdown")?.let { fail("$what: Abfahrt gekürzt: $it") }
            listOf("takeOffer", "otherOffers").forEach { compose.onNodeWithTag(it).assertIsDisplayed() }
        }
    }

    /**
     * "Schritte" opens with a whole row at the top of its course and "Du bist hier" in view, at the usual font, at 1.3 and at
     * twice its size. Upright its title, its close button and "Andere Verbindungen" stay fixed at its top. Across only the title
     * and the close button stay, at every font size, and "Andere Verbindungen" is the first row that scrolls in the course, which
     * takes the whole column. Nothing of the sheet lies under the status bar.
     */
    @Test fun theStepsKeepTheirTopAndOpenOnAWholeRow() = atFontScales("1.0", "1.3", "2.0") { scale ->
        now = at(7, 58)
        asked.clear()
        guided { scenario ->
            compose.turnTo(scenario, across = false)
            compose.waitUntil(5_000) { asked.isNotEmpty() }
            now = at(8, 5)
            fixes.trySend(LocationOutcome.Fix(at0805, 8f, false))
            waitForText("maneuverDistance", "Noch 3 Halte")
            compose.onNodeWithTag("showTimeline").performClick()
            assertStepsTopFixedAndWholeRow(scenario, "$scale, hochkant", fixed = listOf("Schritte", "closeTimeline", "replanTransit"))
            compose.turnTo(scenario, across = true)
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("timelineSheet").fetchSemanticsNodes().isNotEmpty() }
            // Where the steps open comes first: the check of the fixed top scrolls the course to its start.
            assertStepsTakeTheColumn("$scale, quer")
            assertStepsTopFixedAndWholeRow(scenario, "$scale, quer", fixed = listOf("Schritte", "closeTimeline"))
        }
    }

    /**
     * Across, "Schritte" takes the whole column from the status bar to its lower edge, the foot included, and "Du bist hier"
     * lies in the upper third of the course, with the steps after it below, unless even the course's end leaves it lower.
     */
    private fun assertStepsTakeTheColumn(what: String) {
        compose.waitForIdle()
        val column = compose.onNodeWithTag("guidanceColumn").fetchSemanticsNode().boundsInRoot
        val sheet = compose.onNodeWithTag("timelineSheet").fetchSemanticsNode().boundsInRoot
        assertTrue("$what: Blatt $sheet reicht nicht bis zum Spaltenende $column", sheet.bottom >= column.bottom - 1)
        compose.onAllNodesWithTag("guidanceFoot").assertCountEquals(0)
        val course = compose.onNodeWithTag("timeline").fetchSemanticsNode()
        val range = course.config[SemanticsProperties.VerticalScrollAxisRange]
        val marker = compose.onAllNodesWithTag("hereMarker", useUnmergedTree = true).fetchSemanticsNodes().first()
        val top = marker.positionInRoot.y
        // Lower only where even the course's end would leave it lower.
        val third = course.boundsInRoot.top + course.boundsInRoot.height / 3
        assertTrue(
            "$what: „Du bist hier“ bei $top nicht im oberen Drittel von ${course.boundsInRoot} (${range.value()}/${range.maxValue()})",
            top - (range.maxValue() - range.value()) > third || top <= third
        )
    }

    private fun assertStepsTopFixedAndWholeRow(scenario: ActivityScenario<MainActivity>, what: String, fixed: List<String>) {
        fun course() = compose.onNodeWithTag("timeline").fetchSemanticsNode().boundsInRoot
        fun marker() = compose.onAllNodesWithTag("hereMarker", useUnmergedTree = true).fetchSemanticsNodes().firstOrNull()

        // Whole where it fits; where the course shows less than the marker is high (across at twice the font size, below the
        // sheet's fixed top and above the foot), the marker stands at the course's top.
        fun markerInCourse(): Boolean {
            val marker = marker() ?: return false
            val top = marker.positionInRoot.y
            val bottom = top + minOf(marker.size.height.toFloat(), course().height)
            return top >= course().top - 1 && bottom <= course().bottom + 1
        }
        runCatching { compose.waitUntil(3_000) { markerInCourse() } }
        compose.waitForIdle()
        assertTrue(
            "$what: „Du bist hier“ nicht ganz im Verlauf ${course()}: ${marker()?.let { "${it.positionInRoot.y}+${it.size.height}" }}",
            markerInCourse()
        )
        val statusBar = statusBarHeight(scenario)
        val sheet = compose.onNodeWithTag("timelineSheet").fetchSemanticsNode()
        assertTrue(
            "$what: Blatt beginnt bei ${sheet.positionInRoot.y} unter der Statusleiste ($statusBar)",
            sheet.positionInRoot.y >= statusBar - 1
        )
        // The fixed top stands whole above the course, which scrolls below it.
        fixed.map { stepsTopPart(it, "timelineSheet") }.forEach { node ->
            val bounds = node.assertIsDisplayed().fetchSemanticsNode().let { it.positionInRoot.y to it.positionInRoot.y + it.size.height }
            assertTrue(
                "$what: Kopf des Blatts $bounds nicht zwischen Statusleiste $statusBar und Verlauf ${course().top}",
                bounds.first >= statusBar - 1 && bounds.second <= course().top + 1
            )
        }
        // No text of the course is cut at its top edge: the first row in view is whole.
        val top = course().top
        compose.onAllNodes(
            hasAnyAncestor(hasTestTag("timeline")) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Text),
            useUnmergedTree = true
        )
            .fetchSemanticsNodes().forEach { node ->
                val from = node.positionInRoot.y
                val to = from + node.size.height
                assertTrue(
                    "$what: „${node.config[SemanticsProperties.Text].joinToString()}“ bei $from..$to an der Oberkante $top abgeschnitten",
                    to <= top + 1 || from >= top - 1
                )
            }
        // What is not fixed is part of what scrolls, and scrolling brings it whole into view.
        listOf("Schritte", "closeTimeline", "replanTransit").filterNot { it in fixed }.forEach { name ->
            stepsTopPart(name, "timeline").assertExists("$what: $name nicht im scrollenden Teil").performScrollTo().assertIsDisplayed()
        }
    }

    /** A part of the steps sheet's top inside [within]: the title "Schritte" or the node tagged [name]. */
    private fun stepsTopPart(name: String, within: String) = if (name == "Schritte") {
        compose.onNode(hasText("Schritte") and hasAnyAncestor(hasTestTag(within)), useUnmergedTree = true)
    } else {
        compose.onNode(hasTestTag(name) and hasAnyAncestor(hasTestTag(within)))
    }
}
