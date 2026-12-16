package de.quervia.app.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp
import de.quervia.app.guidance.Turn

/** Line icons drawn in code on a 24-unit grid, so the app ships no icon font or library. Tint them with Icon's tint. */
internal object Glyphs {
    val Search = stroke("search", circle(11f, 11f, 7f) + "M20 20l-4-4")
    val Bicycle = stroke("bicycle", circle(5.5f, 17f, 3.5f) + circle(18.5f, 17f, 3.5f) + "M5.5 17L9 9h6l3.5 8M9 9l3 8h-1M14 6h2l-1 3")

    // A small bicycle below a small bus: by bicycle to the stop, then on by transit.
    val BikeAndRide = stroke(
        "bikeAndRide",
        circle(4.5f, 18f, 3f) + circle(13f, 18f, 3f) + "M4.5 18l2.5-5h4.5l1.5 5M7 13l2.5 5" +
            "M15 2h5a2 2 0 0 1 2 2v6a2 2 0 0 1-2 2h-5a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2zM13 7h9"
    )
    val Car =
        stroke(
            "car",
            "M5 11l1.5-4.6A2 2 0 0 1 8.4 5h7.2a2 2 0 0 1 1.9 1.4L19 11M4 11h16a1 1 0 0 1 1 1v5H3v-5a1 1 0 0 1 1-1zM6 17v2M18 17v2" +
                circle(7.5f, 14f, 1f) + circle(16.5f, 14f, 1f)
        )
    val Transit = stroke("transit", "M8 3h8a3 3 0 0 1 3 3v8a3 3 0 0 1-3 3H8a3 3 0 0 1-3-3V6a3 3 0 0 1 3-3zM5 11h14M8 21l2-4M16 21l-2-4")
    val Star = stroke("star", STAR)
    val StarFilled = fill("starFilled", STAR)

    // A person walking: the way on foot to a stop, apart from "Zur Position".
    val Walk =
        stroke("walk", circle(13.5f, 4f, 2f) + "M12.5 8L11 14M12.5 8l-3.5 3.5M12.5 8l2.5 3 2.5 .5M11 14l-2.5 3.5L7 21M11 14l2.5 3L14 21")
    val Locate = stroke("locate", circle(12f, 12f, 4f) + "M12 2v3M12 19v3M2 12h3M19 12h3")
    val Saved = stroke("saved", "M6 3h12v18l-6-4-6 4z")
    val Recent = stroke("recent", circle(12f, 12f, 8f) + "M12 8v4l3 2")
    val Close = stroke("close", "M6 6l12 12M18 6L6 18")
    val Back = stroke("back", "M19 12H5M11 6l-6 6 6 6")

    // Two arrows passing each other: start and destination change places.
    val Swap = stroke("swap", "M7 4v16M3 8l4-4 4 4M17 20V4M13 16l4 4 4-4")

    // Two arrows around a circle: search the connection again.
    val Replan = stroke("replan", "M20 11a8 8 0 0 0-14.3-4.9M4 4v4h4M4 13a8 8 0 0 0 14.3 4.9M20 20v-4h-4")
    val ChevronDown = stroke("chevronDown", "M6 9l6 6 6-6")
    val ChevronUp = stroke("chevronUp", "M6 15l6-6 6 6")
    val ChevronRight = stroke("chevronRight", "M9 6l6 6-6 6")

    // The course of a connection: stops on a line.
    val Timeline = stroke("timeline", circle(5f, 6f, 1.5f) + circle(5f, 12f, 1.5f) + circle(5f, 18f, 1.5f) + "M10 6h10M10 12h10M10 18h10")

    val More = fill("more", circle(12f, 5f, 2f) + circle(12f, 12f, 2f) + circle(12f, 19f, 2f))

    // A circle with an i: the place view from the header of the column, and the page about Quervia.
    val Info = stroke("info", circle(12f, 12f, 9f) + "M12 11v6M12 7.5v.01")
    val Check = stroke("check", "M5 12l5 5 9-10")
    val Alert = stroke("alert", "M12 3l10 18H2zM12 10v5M12 18v.01")
    val Go = fill("go", "M12 2l7 19-7-4-7 4z")
    val Settings =
        stroke("settings", circle(12f, 12f, 3f) + "M12 2v3M12 19v3M4.9 4.9l2.1 2.1M17 17l2.1 2.1M2 12h3M19 12h3M4.9 19.1L7 17M17 7l2.1-2.1")

    val TurnRight = stroke("turnRight", "M7 21V12a3 3 0 0 1 3-3h9M15 5l4 4-4 4")
    val TurnLeft = stroke("turnLeft", "M17 21V12a3 3 0 0 0-3-3H5M9 5L5 9l4 4")
    val Straight = stroke("straight", "M12 21V4M6 10l6-6 6 6")
    val SlightRight = stroke("slightRight", "M8 21v-7l8-8M10 6h6v6")
    val SlightLeft = stroke("slightLeft", "M16 21v-7L8 6M14 6H8v6")
    val SharpRight = stroke("sharpRight", "M8 3v10l8 7M10 20h6v-6")
    val SharpLeft = stroke("sharpLeft", "M16 3v10l-8 7M14 20H8v-6")
    val UTurn = stroke("uTurn", "M8 21V10a4 4 0 0 1 8 0v8M12 15l4 4 4-4")

    // A fork: the road kept to runs on with the arrow, the other one ends short.
    val KeepRight = stroke("keepRight", "M9 21v-8L5 8M9 13l7-7M11 6h5v5")
    val KeepLeft = stroke("keepLeft", "M15 21v-8l4-5M15 13L8 6M13 6H8v5")

    // A wide ring, the exit a short stub out of it with the turn arrows' head; a small ring on a long stem read as a key.
    val Roundabout = stroke("roundabout", circle(9.5f, 12f, 6f) + "M15.5 12H21M18 9l3 3-3 3")
    val Speaker = stroke("speaker", "M4 9h4l5-4v14l-5-4H4zM17 8a5 5 0 0 1 0 8M19.5 5.5a8.5 8.5 0 0 1 0 13")
    val SpeakerOff = stroke("speakerOff", "M4 9h4l5-4v14l-5-4H4zM17 9l5 6M22 9l-5 6")
    val Arrive = stroke("arrive", "M12 21s-7-6-7-11a7 7 0 0 1 14 0c0 5-7 11-7 11z" + circle(12f, 10f, 2f))

    // Place view: opening hours, phone, website and wheelchair access.
    val Clock = stroke("clock", circle(12f, 12f, 9f) + "M12 7v5l3 2")
    val Phone = stroke("phone", "M5 4h4l2 5-2.5 1.5a11 11 0 0 0 5 5L15 13l5 2v4a2 2 0 0 1-2 2A16 16 0 0 1 3 6a2 2 0 0 1 2-2")

    val Website = stroke("website", circle(12f, 12f, 9f) + "M3 12h18M12 3a14 14 0 0 1 0 18M12 3a14 14 0 0 0 0 18")
    val Wheelchair = stroke("wheelchair", circle(12f, 4.5f, 1.5f) + "M12 7v6h5l2 5M12 10h4M8.5 10.5a5.5 5.5 0 1 0 7.2 7.5")

    // Angle brackets around a slash: the source code, on the page about Quervia.
    val Code = stroke("code", "M8 7l-5 5 5 5M16 7l5 5-5 5M14 4l-4 16")

    fun turn(turn: Turn) = when (turn) {
        Turn.DEPART, Turn.CONTINUE -> Straight
        Turn.SLIGHT_LEFT -> SlightLeft
        Turn.LEFT -> TurnLeft
        Turn.SHARP_LEFT -> SharpLeft
        Turn.SLIGHT_RIGHT -> SlightRight
        Turn.RIGHT -> TurnRight
        Turn.SHARP_RIGHT -> SharpRight
        Turn.UTURN -> UTurn
        Turn.ROUNDABOUT -> Roundabout
        Turn.KEEP_LEFT -> KeepLeft
        Turn.KEEP_RIGHT -> KeepRight
        Turn.ARRIVE -> Arrive
    }

    /** Material symbols are drawn on a 24-unit grid at 24 dp. */
    private const val GRID = 24f

    private const val STAR = "M12 3l2.7 5.6 6.1.8-4.5 4.2 1.1 6-5.4-3-5.4 3 1.1-6L3.2 9.4l6.1-.8z"

    private fun circle(cx: Float, cy: Float, r: Float) = "M${cx - r} ${cy}a$r $r 0 1 0 ${2 * r} 0a$r $r 0 1 0 ${-(2 * r)} 0"

    private fun builder(name: String) = ImageVector.Builder(name, GRID.dp, GRID.dp, GRID, GRID)

    private fun stroke(name: String, path: String) = builder(name).addPath(
        PathParser().parsePathString(path).toNodes(),
        stroke = SolidColor(Color.Black),
        strokeLineWidth = 2f,
        strokeLineCap = StrokeCap.Round,
        strokeLineJoin = StrokeJoin.Round
    ).build()

    private fun fill(name: String, path: String) =
        builder(name).addPath(PathParser().parsePathString(path).toNodes(), fill = SolidColor(Color.Black)).build()
}
