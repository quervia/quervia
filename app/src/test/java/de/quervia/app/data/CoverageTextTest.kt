package de.quervia.app.data

import org.junit.Assert.assertEquals
import org.junit.Test

class CoverageTextTest {
    private fun status(
        planningArea: String?,
        search: String? = planningArea,
        bicycle: String? = planningArea,
        transit: String? = planningArea
    ) = DataStatus(
        false, "r", null, null, null, null,
        planningArea = planningArea, searchArea = search, bicycleArea = bicycle, transitArea = transit
    )

    @Test fun eachKindOfPlanningIsNamedOnlyAsFarAsTheServiceStatesIt() {
        assertEquals("Karte: ganze Welt. Suche und Routing bisher nur im Planungsgebiet des eigenen Dienstes.", coverageText(null))
        assertEquals("Karte: ganze Welt. Suche und Routing bisher nur Köln–Bonn.", coverageText(status("Köln–Bonn")))
        assertEquals(
            "Karte: ganze Welt. Suche und Fahrrad: Deutschland. ÖPNV bisher nur Köln–Bonn.",
            coverageText(status("Köln–Bonn", "Deutschland", "Deutschland", "Köln–Bonn"))
        )
        assertEquals(
            "Karte: ganze Welt. Suche: Deutschland. Fahrrad und ÖPNV bisher nur Köln–Bonn.",
            coverageText(status("Köln–Bonn", "Deutschland", "Köln–Bonn", "Köln–Bonn"))
        )
        assertEquals(
            "Karte: ganze Welt. Suche: Deutschland. Fahrrad: NRW. ÖPNV: Köln–Bonn.",
            coverageText(status("Köln–Bonn", "Deutschland", "NRW", "Köln–Bonn"))
        )
        assertEquals(
            "Karte: ganze Welt. Suche und Routing bisher nur Köln–Bonn.",
            coverageText(status("Köln–Bonn", null, "Deutschland", "Köln–Bonn"))
        )
    }

    @Test fun walkingIsNamedWithTransitWhereTheServicePlansIt() {
        fun walking(search: String, bicycle: String) = coverageText(status("Köln–Bonn", search, bicycle, "Köln–Bonn").copy(walk = true))
        assertEquals(
            "Karte: ganze Welt. Suche und Fahrrad: Deutschland. ÖPNV und Fußwege bisher nur Köln–Bonn.",
            walking("Deutschland", "Deutschland")
        )
        assertEquals(
            "Karte: ganze Welt. Suche: Deutschland. Fahrrad, ÖPNV und Fußwege bisher nur Köln–Bonn.",
            walking("Deutschland", "Köln–Bonn")
        )
        assertEquals("Karte: ganze Welt. Suche: Deutschland. Fahrrad: NRW. ÖPNV und Fußwege: Köln–Bonn.", walking("Deutschland", "NRW"))
        assertEquals("Karte: ganze Welt. Suche und Routing bisher nur Köln–Bonn.", walking("Köln–Bonn", "Köln–Bonn"))
    }
}
