package de.quervia.app.transit

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import de.quervia.app.ui.QuerviaTheme
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A way on the street too short for metres names its minutes and no length, never "0 m". */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h914dp-420dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ShortStreetLegTest {
    @get:Rule val compose = createComposeRule()

    private val start = Instant.parse("2026-11-18T07:00:00Z")

    private fun leg(mode: String, meters: Double, rental: Rental? = null, seconds: Long = 120) =
        TransitLeg(mode, null, null, null, null, null, null, start, start.plusSeconds(seconds), meters, emptyList(), rental = rental)

    private fun connection(vararg legs: TransitLeg) = TransitConnection(start, start.plusSeconds(120), legs.toList())

    private fun row(leg: TransitLeg) = compose.setContent {
        QuerviaTheme(dark = false) { Column { StreetRow(connection(leg), 0, emptyList(), here = null) } }
    }

    @Test fun aWalkSaysOnlyItsMinutes() = assertEquals("Fußweg 2\u00A0Min. zum Ziel", walkLine(120, 0.0, " zum Ziel"))

    @Test fun aBicycleLegSaysOnlyItsMinutes() {
        row(leg("BICYCLE", 3.0))
        compose.onNodeWithTag("cycleLeg").assertTextEquals("Rad 2\u00A0Min. zum Ziel")
    }

    @Test fun aRentalLegSaysOnlyItsMinutes() {
        row(leg("BICYCLE", 3.0, Rental("KVB Rad", null, null)))
        compose.onNodeWithText("Leihrad 2\u00A0Min. zum Ziel").assertIsDisplayed()
    }

    private fun band(vararg legs: TransitLeg) = compose.setContent {
        QuerviaTheme(dark = false) { LineBand(connection(*legs), Modifier) }
    }

    @Test fun theLineBandReadsOutAShortWalkBeforeARideWithItsDuration() {
        band(leg("WALK", 3.0), leg("TRAM", 2_000.0))
        compose.onNodeWithTag("lineBand").assertContentDescriptionEquals("0 Umstiege · Fußweg (2 Minuten)")
    }

    @Test fun theLineBandReadsOutNoLengthOfZero() {
        band(leg("WALK", 3.0), leg("BICYCLE", 2.0), leg("WALK", 0.0))
        compose.onNodeWithTag("lineBand").assertContentDescriptionEquals("Rad (2 Minuten) · Fußweg (4 Minuten)")
    }

    @Test fun theLineBandReadsOutNoWalkOrRideWithoutLengthAndTime() {
        band(leg("BICYCLE", 0.0, seconds = 0), leg("WALK", 0.0, seconds = 0), leg("TRAM", 2_000.0))
        compose.onNodeWithTag("lineBand").assertContentDescriptionEquals("0 Umstiege")
    }
}
