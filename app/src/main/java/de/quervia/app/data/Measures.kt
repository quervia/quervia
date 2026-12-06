package de.quervia.app.data

import kotlin.math.cos

internal const val MAX_LATITUDE = 90.0
internal const val MAX_LONGITUDE = 180.0
internal const val FULL_CIRCLE_DEGREES = 360.0
internal const val EARTH_RADIUS_METERS = 6_371_000.0

/** Close enough on the scale of a city: a degree of latitude is nearly the same length everywhere. */
internal const val METERS_PER_DEGREE_LATITUDE = 110_574.0

/** Shrinks with the cosine of the latitude. */
internal const val METERS_PER_DEGREE_LONGITUDE_AT_EQUATOR = 111_320.0

internal fun metersPerDegreeLongitude(latitude: Double) = METERS_PER_DEGREE_LONGITUDE_AT_EQUATOR * cos(Math.toRadians(latitude))

internal const val METERS_PER_KILOMETER = 1000
internal const val SECONDS_PER_MINUTE = 60
internal const val MINUTES_PER_HOUR = 60
internal const val SECONDS_PER_HOUR = 3600
internal const val SECONDS_PER_DAY = 86_400
internal const val MILLIS_PER_SECOND = 1000
