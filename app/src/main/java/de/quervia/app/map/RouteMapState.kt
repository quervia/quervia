package de.quervia.app.map

import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.mapSaver
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * Saved camera and framing state of a [RouteMap], hoisted above portrait/landscape layout switches so rotating keeps
 * the map's position without deprecated custom `rememberSaveable` keys.
 */
@Stable
internal class RouteMapState(
    camera: DoubleArray = DEFAULT_CAMERA.copyOf(),
    framed: Int = 0,
    stripSize: Int = 0,
    touched: Boolean = false,
    shownPlace: String? = null,
    walkStart: DoubleArray? = null
) {
    val camera = mutableStateOf(camera)
    val framed = mutableIntStateOf(framed)
    val stripSize = mutableIntStateOf(stripSize)
    val touched = mutableStateOf(touched)
    val shownPlace = mutableStateOf(shownPlace)
    val walkStart = mutableStateOf(walkStart)

    companion object {
        val saver: Saver<RouteMapState, Any> = mapSaver(
            save = {
                mapOf(
                    "camera" to it.camera.value,
                    "framed" to it.framed.intValue,
                    "strip" to it.stripSize.intValue,
                    "touched" to it.touched.value,
                    "shownPlace" to it.shownPlace.value,
                    "walkStart" to it.walkStart.value
                )
            },
            restore = {
                RouteMapState(
                    camera = it["camera"] as DoubleArray,
                    framed = it["framed"] as Int,
                    stripSize = it["strip"] as Int,
                    touched = it["touched"] as Boolean,
                    shownPlace = it["shownPlace"] as String?,
                    walkStart = it["walkStart"] as DoubleArray?
                )
            }
        )
    }
}

private val DEFAULT_CAMERA = doubleArrayOf(50.94, 6.96, 12.4, 0.0, 0.0)

/** Hoisted [RouteMapState] instances by [RouteMap] `saveKey`, provided above portrait/landscape layout branches. */
internal val LocalMapStates = staticCompositionLocalOf<Map<String, RouteMapState>> { emptyMap() }
