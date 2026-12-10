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

    @Test fun withoutAnAnswerFromTheServiceOnlyTheSourcesTheAppAlwaysUsesAreNamed() {
        assertEquals(
            listOf(
                DataSource("Karte, Suche und Routen", "© OpenMapTiles © OpenStreetMap contributors · ODbL"),
                DataSource("Ungefährer Ort beim Start", "IP Geolocation by DB-IP (db-ip.com), CC BY 4.0")
            ),
            dataSources(null)
        )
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

    @Test fun aSourceIsLeftOutWhileTheServiceDoesNotOfferWhatItSupplies() {
        val subjects = dataSources(status(rental = false, rentalAttribution = "Leihräder: nextbike")).map(DataSource::subject)
        assertEquals(listOf("Karte, Suche und Routen", "Ungefährer Ort beim Start"), subjects)
    }
}
