// Ported from Organic Maps (https://github.com/organicmaps/organicmaps), commit 563d104:
// libs/drape_frontend/my_position_controller.cpp, screen_animations.cpp and libs/geometry/screenbase.cpp
// Copyright 2020 My.com B.V. (Mail.Ru Group), 2020-2026 Organic Maps Contributors.
// Licensed under the Apache License 2.0, see licenses/organic-maps-LICENSE.txt.
// Changed here: translated from C++ and Java to Kotlin and cut to what this app uses.

package com.darwinmaps.app

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log2
import kotlin.math.pow

/** Where the arrow is drawn and which way it points. */
data class ArrowPose(val lat: Double, val lng: Double, val bearing: Double)

/** How the arrow and the camera move during navigation. */
object PositionController {
    /** The zoom for driving and walking before any speed is known. */
    const val WALKING_ZOOM = 16.0
    const val DRIVING_ZOOM = 17.0
    /** After the camera is taken back to the arrow, the zoom stays as it is for this long. */
    const val BLOCK_AUTO_ZOOM_MS = 10_000L
    /** After the map is dragged away, the camera goes back by itself. */
    const val NOT_FOLLOW_MS = 20_000L

    private const val METERS_PER_DP_AT_ZOOM_0 = 78_271.517

    /**
     * Seconds the arrow takes to move [pixels] and turn [degrees] on a screen whose shorter
     * side is [side] pixels. Zero means it jumps.
     */
    fun arrowSeconds(pixels: Double, side: Double, degrees: Double): Double {
        val move = if (pixels < 1e-5) 0.0 else maxOf(0.2, pixels / (7 * side))
        val turn = 0.75 * abs(shortestTurn(0.0, degrees)) / 180
        val seconds = maxOf(move, turn)
        return if (seconds > 1.5) 0.0 else seconds
    }

    fun shortestTurn(from: Double, to: Double) = ((to - from) % 360 + 540) % 360 - 180

    fun between(from: ArrowPose, to: ArrowPose, fraction: Double) = ArrowPose(
        from.lat + (to.lat - from.lat) * fraction,
        from.lng + (to.lng - from.lng) * fraction,
        (from.bearing + shortestTurn(from.bearing, to.bearing) * fraction + 360) % 360,
    )

    fun metersPerDp(zoom: Double, lat: Double) =
        METERS_PER_DP_AT_ZOOM_0 * cos(Math.toRadians(lat)) / 2.0.pow(zoom)

    /** The zoom for [speed] in metres a second: further out the faster we go. */
    fun autoZoom(speed: Double, lat: Double): Double {
        // Kilometres an hour, and metres of ground to a density-independent pixel.
        val scales = listOf(
            20.0 to 0.25, 40.0 to 0.75, 60.0 to 1.5, 75.0 to 2.5, 85.0 to 3.75, 95.0 to 6.0)
        val kmh = speed * 3.6
        val i = scales.indexOfFirst { it.first >= kmh }
        val meters = when (i) {
            0 -> scales.first().second
            -1 -> scales.last().second
            else -> {
                val (lowSpeed, low) = scales[i - 1]
                val (highSpeed, high) = scales[i]
                low + (high - low) * (kmh - lowSpeed) / (highSpeed - lowSpeed)
            }
        }
        return log2(METERS_PER_DP_AT_ZOOM_0 * cos(Math.toRadians(lat)) / meters)
    }

    /** Seconds to zoom from one level to another. */
    fun zoomSeconds(from: Double, to: Double) = 0.6 * 2.0.pow(abs(to - from))

    /** The camera's tilt: none far out, up to 55° close in. */
    fun tilt(zoom: Double, density: Float): Double {
        // Mercator units to a screen pixel.
        val scale = 360 / (512 * 2.0.pow(zoom)) / density
        return when {
            scale > 1.7e-5 -> 0.0
            scale > 0.3e-5 -> 45 * (1.7e-5 - scale) / (1.7e-5 - 0.3e-5)
            scale > 0.13e-5 -> 45 + 10 * (0.3e-5 - scale) / (0.3e-5 - 0.13e-5)
            else -> 55 * 0.99
        }
    }
}
