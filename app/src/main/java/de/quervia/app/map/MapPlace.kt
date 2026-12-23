package de.quervia.app.map

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import de.quervia.app.QuerviaApplication

/**
 * The place of a map on the screen, which [map] fills with [modifier], or what the application draws there instead: MapLibre's
 * native library does not load in JVM tests, which check the layout around the map.
 */
@Composable
internal fun MapPlace(modifier: Modifier, map: @Composable (Modifier) -> Unit) {
    val standIn = (LocalContext.current.applicationContext as? QuerviaApplication)?.testMap
    if (standIn == null) map(modifier) else standIn(modifier)
}
