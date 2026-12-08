package de.quervia.app

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import de.quervia.app.data.MapPoint
import de.quervia.app.transit.BandSpot
import de.quervia.app.transit.ConnectionRow
import de.quervia.app.transit.LineBand
import de.quervia.app.transit.LinePill
import de.quervia.app.transit.LineState
import de.quervia.app.transit.PillGround
import de.quervia.app.transit.TransitConnection
import de.quervia.app.transit.TransitLeg
import de.quervia.app.transit.TransitStop
import de.quervia.app.transit.asColor
import de.quervia.app.transit.lineColors
import de.quervia.app.ui.Quervia
import de.quervia.app.ui.QuerviaTheme
import java.io.File
import java.time.Instant
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Temporary: photos of every pill state for the pull request; removed before merging. */
@RunWith(AndroidJUnit4::class)
class Photos28Test {
    @get:Rule val compose = createComposeRule()

    private val start = Instant.parse("2026-12-10T09:00:00Z")
    private val point = MapPoint(50.93, 6.95)

    private fun leg(mode: String, line: String?, from: Long, to: Long, color: Int? = null, cancelled: Boolean = false) = TransitLeg(
        mode, line, null, null, null, TransitStop("A", null), TransitStop("B", null), start.plusSeconds(from * 60),
        start.plusSeconds(to * 60), 1_000.0, listOf(point, point), cancelled = cancelled, color = color
    )

    private val tram = leg("TRAM", "16", 4, 12)
    private val yellow = leg("RAIL", "RB48", 14, 40, color = 0xFFCB2E)
    private val re = leg("RAIL", "RE5", 14, 40, color = 0xFF6418)
    private val dark = leg("BUS", "N2", 0, 5, color = 0x15171A)
    private val connection = TransitConnection(
        start,
        start.plusSeconds(40 * 60),
        listOf(leg("WALK", null, 0, 4), tram, leg("WALK", null, 12, 14), re)
    )
    private val cancelledConnection = connection.copy(legs = listOf(leg("WALK", null, 0, 4), tram.copy(cancelled = true), leg("WALK", null, 12, 14), re))

    @Composable
    private fun Sheet() {
        val colors = Quervia.colors
        Column(Modifier.testTag("sheet").background(colors.surface).width(400.dp).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            LineState.entries.forEach { state ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(state.name.lowercase(), style = Quervia.type.note, color = colors.muted, modifier = Modifier.width(80.dp))
                    listOf(tram, re, yellow, dark).forEach { LinePill(it, state = state) }
                }
            }
            Text("Kopf", style = Quervia.type.note, color = colors.muted)
            Row(Modifier.background(colors.banner).padding(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(LineState.LOST, LineState.CANCELLED, LineState.NEUTRAL).forEach { LinePill(re, state = it, ground = PillGround.BANNER) }
            }
            Row(Modifier.background(tram.lineColors().background.asColor()).padding(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LinePill(tram, state = LineState.AHEAD, ground = PillGround.LINE)
                LinePill(tram, state = LineState.CANCELLED, ground = PillGround.LINE)
            }
            Text("Band: vor dir / unterwegs / nicht mehr erreichbar", style = Quervia.type.note, color = colors.muted)
            LineBand(connection, Modifier.fillMaxWidth())
            LineBand(connection, Modifier.fillMaxWidth(), here = BandSpot(2, .5f))
            LineBand(connection, Modifier.fillMaxWidth(), here = BandSpot(0, .5f), gone = 1)
            Text("Liste", style = Quervia.type.note, color = colors.muted)
            ConnectionRow(cancelledConnection, null, shown = false, liveColumn = false) {}
            ConnectionRow(connection, null, shown = false, liveColumn = false) {}
        }
    }

    private fun shoot(name: String, dark: Boolean, scale: Float) {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, scale)) {
                QuerviaTheme(dark = dark) { Sheet() }
            }
        }
        val image = compose.onNodeWithTag("sheet").captureToImage().asAndroidBitmap()
        val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "photos28").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun light() = shoot("pillen-hell", dark = false, scale = 1f)

    @Test fun dark() = shoot("pillen-dunkel", dark = true, scale = 1f)

    @Test fun font130() = shoot("pillen-schrift130", dark = false, scale = 1.3f)
}
