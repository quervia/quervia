package de.quervia.app.about

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import de.quervia.app.BuildConfig
import de.quervia.app.data.DataStatus
import de.quervia.app.guidance.NBSP
import de.quervia.app.map.HEIGHTS_ATTRIBUTION
import de.quervia.app.map.JAM_ATTRIBUTION
import de.quervia.app.map.MAP_ATTRIBUTION
import de.quervia.app.map.ROUGH_START_ATTRIBUTION
import de.quervia.app.planner.ListCaption
import de.quervia.app.planner.PlaceRow
import de.quervia.app.planner.RestingPlace
import de.quervia.app.planner.RowLine
import de.quervia.app.transit.dayLabel
import de.quervia.app.ui.Glyphs
import de.quervia.app.ui.Quervia
import de.quervia.app.ui.inControl

internal const val SOURCE_URL = "https://github.com/quervia/quervia"
internal const val IMPRINT_URL = "https://quervia.de/impressum"
internal const val PRIVACY_URL = "https://quervia.de/datenschutz"

/** A link as the row names it, without the scheme. */
private val String.shown get() = removePrefix("https://")

/** A page a source asks to be linked: [name] as its button shows it, [spoken] as a screen reader says it, telling it apart. */
internal data class SourceLink(val name: String, val url: String, val spoken: String = name)

/** One source of the data the app shows: what it supplies, and the name and licence it asks to be credited with. */
internal data class DataSource(val subject: String, val credit: String, val links: List<SourceLink> = emptyList())

private val GEO_NUTZ_V = SourceLink("GeoNutzV", "https://www.gesetze-im-internet.de/geonutzv/")

/** A state whose roadworks licence asks for the source, both pages and the note that the data was changed. */
private fun stateRoadworks(state: String, credit: String, offerId: String, licence: SourceLink) = DataSource(
    "Baustellen und Sperrungen in $state",
    "$credit. Daten verändert",
    listOf(SourceLink("Angebot in der Mobilithek", "https://mobilithek.info/offers/$offerId"), licence)
        .map { it.copy(spoken = "${it.name}, $state") }
)

private val STATE_ROADWORKS = listOf(
    stateRoadworks(
        "Bayern",
        "Bayerische Straßenbauverwaltung, Zentralstelle für Verkehrsmanagement, GeoNutzV",
        "110000000002507001",
        GEO_NUTZ_V
    ),
    stateRoadworks(
        "Sachsen",
        "Landesamt für Straßenbau und Verkehr des Freistaates Sachsen, „Arbeitsstellen längerer Dauer auf Bundes-, Staats-, " +
            "Kreis- und Gemeindestraßen in Sachsen“, CC BY 4.0",
        "608439575154401280",
        SourceLink("CC BY 4.0", "https://creativecommons.org/licenses/by/4.0/deed.de")
    ),
    stateRoadworks(
        "Mecklenburg-Vorpommern",
        "Landesamt für Straßenbau und Verkehr Mecklenburg-Vorpommern, „Arbeitsstellen auf klassifizierten Straßen in " +
            "Mecklenburg-Vorpommern“, GeoNutzV",
        "110000000002802000",
        GEO_NUTZ_V
    )
)

/**
 * The sources behind what the app shows, as far as the active data release of the own service names them. Without a status those
 * of a car route's traffic are named too: a route may show them although the status request failed.
 */
internal fun dataSources(status: DataStatus?): List<DataSource> = buildList {
    add(
        DataSource(
            "Karte, Suche und Routen",
            MAP_ATTRIBUTION + status?.mapDay?.let { "$NBSP· Stand ${dayLabel(it, year = true)}" }.orEmpty()
        )
    )
    status?.transitAttribution?.let { add(DataSource("Fahrpläne", it)) }
    status?.rentalAttribution?.takeIf { status.rental }?.let { add(DataSource("Leihräder", it)) }
    if (status?.heights == true) add(DataSource("Höhen der Radrouten", HEIGHTS_ATTRIBUTION))
    if (status == null || status.carArea != null) {
        add(DataSource("Staus auf Autobahnen", JAM_ATTRIBUTION))
        addAll(STATE_ROADWORKS)
    }
    add(DataSource("Ungefährer Ort beim Start", ROUGH_START_ATTRIBUTION))
}

/**
 * What Quervia is and where it comes from: version, source code and licence, imprint, privacy and the data sources. A page of its
 * own over the planning, which stays as it was below; the planning's back closes it first.
 */
@Composable
internal fun AboutScreen(status: DataStatus?, close: () -> Unit) {
    val colors = Quervia.colors
    val uri = LocalUriHandler.current
    // No browser on the device: the row stays where it is instead of the app ending.
    val open: (String) -> Unit = { url -> runCatching { uri.openUri(url) } }
    // The focus comes onto the page, so a keyboard or a D-pad goes on from here instead of from the planning below.
    val resting = remember { FocusRequester() }
    LaunchedEffect(resting) { resting.requestFocus() }
    Surface(Modifier.fillMaxSize().testTag("aboutScreen"), color = colors.surface, contentColor = colors.text) {
        RestingPlace(resting)
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))) {
            AboutBar(close)
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 16.dp)) {
                Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 12.dp)) {
                    Text("Quervia", style = Quervia.type.placeName, fontWeight = FontWeight.Bold)
                    Text(
                        "Version ${BuildConfig.VERSION_NAME}",
                        style = Quervia.type.note,
                        color = colors.muted,
                        modifier = Modifier.testTag("aboutVersion")
                    )
                    Text(
                        "Plant Wege ${if (status?.walk == true) "zu Fuß, " else ""}mit Rad, Auto, Bus und Bahn und begleitet dich " +
                            "unterwegs. Karte, Suche und Routen kommen nur vom eigenen Server.",
                        style = Quervia.type.body,
                        modifier = Modifier.padding(top = 12.dp)
                    )
                }
                HorizontalDivider(color = colors.line)
                PlaceRow(
                    "Quellcode",
                    // The address on a line of its own: broken at a slash it would be hard to read.
                    "Freie Software unter der GNU AGPL 3.0\n${SOURCE_URL.shown}",
                    Glyphs.Code,
                    "aboutSource",
                    onClick = { open(SOURCE_URL) }
                )
                RowLine()
                PlaceRow("Impressum", IMPRINT_URL.shown, Glyphs.Website, "aboutImprint", onClick = { open(IMPRINT_URL) })
                RowLine()
                PlaceRow("Datenschutz", PRIVACY_URL.shown, Glyphs.Website, "aboutPrivacy", onClick = { open(PRIVACY_URL) })
                HorizontalDivider(color = colors.line)
                ListCaption("Datenquellen")
                dataSources(status).forEach { source ->
                    Column(
                        Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.padding(horizontal = 16.dp, vertical = 8.dp)
                            .testTag("aboutDataSource")
                    ) {
                        Text(source.subject, style = Quervia.type.body, fontWeight = FontWeight.SemiBold)
                        Text(source.credit, style = Quervia.type.note, color = colors.muted)
                        SourceLinks(source.links, open)
                    }
                }
            }
        }
    }
}

@Composable
private fun SourceLinks(links: List<SourceLink>, open: (String) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        links.forEach { link ->
            TextButton(
                onClick = { open(link.url) },
                contentPadding = PaddingValues(0.dp),
                modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = link.spoken }
            ) {
                Text(link.name, style = Quervia.type.note.inControl(), color = Quervia.colors.accent, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun AboutBar(close: () -> Unit) {
    val colors = Quervia.colors
    Column {
        Row(
            Modifier.fillMaxWidth().statusBarsPadding().heightIn(min = 64.dp).padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = close, modifier = Modifier.testTag("closeAbout")) {
                Icon(Glyphs.Back, contentDescription = "Zurück", tint = colors.text)
            }
            Text(
                "Über Quervia",
                style = Quervia.type.title,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(horizontal = 4.dp).semantics { heading() }
            )
        }
        HorizontalDivider(color = colors.line)
    }
}
