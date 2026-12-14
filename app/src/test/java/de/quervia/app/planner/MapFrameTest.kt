package de.quervia.app.planner

import androidx.compose.ui.geometry.Rect
import de.quervia.app.map.MapCover
import org.junit.Assert.*
import org.junit.Test

class MapFrameTest {
    private fun measured(chips: Float? = 300f, placeSheet: Float? = null) = MapFrame().apply {
        map = Rect(0f, 200f, 1080f, 1600f)
        topControlsEnd = chips
        attributionTop = 1540f
        centerButtonTop = 1450f
        placeSheetTop = placeSheet
    }

    @Test fun nothingIsCoveredBeforeTheControlsAreMeasured() {
        assertNull(MapFrame().cover(null, listShown = false, chipsShown = false))
        assertNull(MapFrame().apply { map = Rect(0f, 0f, 100f, 100f) }.cover(null, listShown = false, chipsShown = false))
        assertNull(measured(chips = null).cover(null, listShown = false, chipsShown = true))
    }

    @Test fun uprightTheQuickChoicesCoverTheTopAndTheHighestControlTheBottom() {
        assertEquals(MapCover(100f, 150f), measured().cover(null, listShown = false, chipsShown = true))
        assertEquals(MapCover(0f, 150f), measured().cover(null, listShown = false, chipsShown = false))
    }

    @Test fun overTheStripOnlyTheAttributionCountsAtTheBottom() {
        assertEquals(MapCover(0f, 60f), measured().cover(null, listShown = true, chipsShown = false))
    }

    @Test fun besideTheColumnTheStatusBarWithAirAndTheNavigationButtonsCount() {
        val beside = BesideColumn(statusBar = 250f, end = 120f, air = 40f)
        assertEquals(MapCover(90f, 150f, right = 120f, fade = 40f), measured().cover(beside, listShown = true, chipsShown = true))
        val below = BesideColumn(statusBar = 100f, end = 0f, air = 40f)
        assertEquals(MapCover(40f, 150f, fade = 40f), measured().cover(below, listShown = false, chipsShown = false))
    }

    @Test fun thePlaceIsFramedOnceTheMapHasMadeRoomForItsSheet() {
        val cover = MapCover(0f, 150f)
        assertNull(measured().placeCover(cover, beside = false))
        assertNull(measured(placeSheet = 1500f).placeCover(cover, beside = false))
        assertEquals(cover, measured(placeSheet = 1599.5f).placeCover(cover, beside = false))
        assertEquals(cover, measured().placeCover(cover, beside = true))
        assertNull(measured().placeCover(null, beside = true))
    }
}
