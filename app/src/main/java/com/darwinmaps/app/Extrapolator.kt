// Ported from Organic Maps (https://github.com/organicmaps/organicmaps), commit 563d104:
// libs/map/extrapolation/extrapolator.cpp and the Android SDK's LocationUtils.java
// Copyright 2020 My.com B.V. (Mail.Ru Group), 2020-2026 Organic Maps Contributors.
// Licensed under the Apache License 2.0, see licenses/organic-maps-LICENSE.txt.
// Changed here: translated from C++ and Java to Kotlin and cut to what this app uses.

package com.darwinmaps.app

/** A position reading. [speed] is in metres a second and [bearing] in degrees from north. */
data class Fix(
    val lat: Double,
    val lng: Double,
    val accuracy: Double = 0.0,
    val speed: Double? = null,
    val bearing: Double? = null,
    val millis: Long = 0,
)

/**
 * Guesses where the traveller is between readings, which come only about once a second, by
 * carrying on in a straight line from the last two.
 */
object Extrapolator {
    const val PERIOD_MS = 200L
    const val MAX_MS = 2000L

    fun good(before: Fix, last: Fix): Boolean {
        val seconds = (last.millis - before.millis) / 1000.0
        if (seconds <= 0) return false
        val meters = distanceOnEarth(before.lat, before.lng, last.lat, last.lng)
        return meters / seconds <= 75 && meters <= 100 && seconds <= 2.1
    }

    /** Where the traveller should be [after] milliseconds past [last]. */
    fun extrapolate(before: Fix, last: Fix, after: Long): Fix {
        if (!good(before, last)) return last
        val t = after.toDouble() / (last.millis - before.millis)
        fun on(a: Double, b: Double) = b + (b - a) * t
        return last.copy(
            lat = on(before.lat, last.lat).coerceIn(-90.0, 90.0),
            lng = on(before.lng, last.lng).coerceIn(-180.0, 180.0),
            speed = if (before.speed != null && last.speed != null)
                on(before.speed, last.speed).coerceAtLeast(0.0) else last.speed,
            millis = last.millis + after,
        )
    }
}

/**
 * Whether a position reading is worth more than the last one used: the last one grows less
 * certain the longer ago it was taken and the faster we go.
 */
fun betterFix(
    accuracy: Float,
    nanos: Long,
    speed: Float,
    lastAccuracy: Float,
    lastNanos: Long,
    lastSpeed: Float,
): Boolean {
    if (nanos < lastNanos) return false
    if (lastAccuracy == 0f) return true
    val drift = maxOf(5.0, (speed + lastSpeed) / 2.0) * (nanos - lastNanos) / 1e9
    return accuracy < lastAccuracy + drift
}
