package de.quervia.app.about

import de.quervia.app.data.DataStatus
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Test

class DataSourcesTest {
    private fun status(
        transit: String? = null,
        rental: Boolean = false,
        rentalAttribution: String? = null,
        carArea: String? = null,
        mapDate: LocalDate? = null
    ) = DataStatus(
        false, "r", null, null, null, null,
        mapDate = mapDate, transitAttribution = transit, carArea = carArea, rental = rental, rentalAttribution = rentalAttribution
    )

    @Test fun withoutAnAnswerFromTheServiceTheTrafficSourcesAreNamedAsACarRouteMayShowThem() {
        val sources = dataSources(null)
        assertEquals(
            listOf(
                "Karte, Suche und Routen",
                "Staus auf Autobahnen",
                "Baustellen und Sperrungen in Bayern",
                "Baustellen und Sperrungen in Sachsen",
                "Baustellen und Sperrungen in Mecklenburg-Vorpommern",
                "Ungefährer Ort beim Start"
            ),
            sources.map(DataSource::subject)
        )
        assertEquals("© OpenMapTiles © OpenStreetMap contributors · ODbL", sources.first().credit)
        assertEquals("IP Geolocation by DB-IP (db-ip.com), CC BY 4.0", sources.last().credit)
        assertEquals(6, sources.flatMap(DataSource::links).size)
    }

    @Test fun eachSourceTheActiveDataReleaseNamesIsCreditedWithItsMapDate() {
        val sources = dataSources(
            status(
                transit = "Fahrplandaten: DELFI e. V., CC BY 4.0",
                rental = true,
                rentalAttribution = "Leihräder: nextbike, CC0 1.0",
                carArea = "Deutschland",
                mapDate = LocalDate.of(2026, 12, 1)
            ).copy(heights = true)
        )
        assertEquals(
            listOf(
                "Karte, Suche und Routen",
                "Fahrpläne",
                "Leihräder",
                "Höhen der Radrouten",
                "Staus auf Autobahnen",
                "Baustellen und Sperrungen in Bayern",
                "Baustellen und Sperrungen in Sachsen",
                "Baustellen und Sperrungen in Mecklenburg-Vorpommern",
                "Ungefährer Ort beim Start"
            ),
            sources.map(DataSource::subject)
        )
        assertEquals("© OpenMapTiles © OpenStreetMap contributors · ODbL · Stand Di 01.12.2026", sources[0].credit)
        assertEquals("Fahrplandaten: DELFI e. V., CC BY 4.0", sources[1].credit)
        assertEquals("Leihräder: nextbike, CC0 1.0", sources[2].credit)
        assertEquals(
            "Terrain Tiles (AWS Open Data): EU-DEM, erstellt mit Copernicus-Daten der Europäischen Union; SRTM, U.S. Geological Survey",
            sources[3].credit
        )
        assertEquals(
            "Die Autobahn GmbH des Bundes, verortet mit der Location Code List der BASt (CC BY 4.0)",
            sources[4].credit
        )
    }

    @Test fun theStatesRoadworksAreCreditedWithTheirChangesAndBothPages() {
        val states = dataSources(status(carArea = "Deutschland")).filter { it.links.isNotEmpty() }
        assertEquals(
            listOf(
                "Bayerische Straßenbauverwaltung, Zentralstelle für Verkehrsmanagement, GeoNutzV. Daten verändert",
                "Landesamt für Straßenbau und Verkehr des Freistaates Sachsen, „Arbeitsstellen längerer Dauer auf Bundes-, Staats-, " +
                    "Kreis- und Gemeindestraßen in Sachsen“, CC BY 4.0. Daten verändert",
                "Landesamt für Straßenbau und Verkehr Mecklenburg-Vorpommern, „Arbeitsstellen auf klassifizierten Straßen in " +
                    "Mecklenburg-Vorpommern“, GeoNutzV. Daten verändert"
            ),
            states.map(DataSource::credit)
        )
        val geoNutzV = "https://www.gesetze-im-internet.de/geonutzv/"
        assertEquals(
            listOf(
                listOf("https://mobilithek.info/offers/110000000002507001", geoNutzV),
                listOf("https://mobilithek.info/offers/608439575154401280", "https://creativecommons.org/licenses/by/4.0/deed.de"),
                listOf("https://mobilithek.info/offers/110000000002802000", geoNutzV)
            ),
            states.map { source -> source.links.map(SourceLink::url) }
        )
    }

    @Test fun aSourceIsLeftOutWhileTheServiceDoesNotOfferWhatItSupplies() {
        val subjects = dataSources(status(rental = false, rentalAttribution = "Leihräder: nextbike")).map(DataSource::subject)
        assertEquals(listOf("Karte, Suche und Routen", "Ungefährer Ort beim Start"), subjects)
    }
}
