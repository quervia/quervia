package de.quervia.app.map

import androidx.compose.runtime.staticCompositionLocalOf
import org.maplibre.android.maps.MapLibreMap

/** Told the map once it is ready, for what is drawn over it and follows its camera. */
internal val LocalMapReady = staticCompositionLocalOf<(MapLibreMap) -> Unit> { {} }
