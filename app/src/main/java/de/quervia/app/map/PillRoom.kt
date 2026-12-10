package de.quervia.app.map

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size

/**
 * What a pill needs on the screen: a leg [least] pixels long, [clear] pixels from the rides over a cancelled one's, and [half] of
 * room around its place inside the free map [within].
 */
internal data class PillRoom(val least: Float, val clear: Float, val within: Rect? = null, val half: Size = Size.Zero)
