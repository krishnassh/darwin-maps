package com.darwinmaps.app

import kotlin.math.abs
import kotlin.math.hypot

/** Further apart than this, the arrow jumps rather than glides. */
private const val JUMP_METERS = 300.0

/**
 * Where the arrow is drawn [fraction] of the way from one fix to the next. On the route it
 * goes along the line, round the corners; [route] is null if the two are on different ones.
 */
fun between(from: Guidance, to: Guidance, route: Route?, fraction: Double): Guidance {
    val turn = (to.bearing - from.bearing + 540) % 360 - 180
    val bearing = (from.bearing + turn * fraction + 360) % 360
    if (route != null && from.along != null && to.along != null) {
        if (abs(to.along - from.along) > JUMP_METERS) return to
        val along = from.along + (to.along - from.along) * fraction
        val point = route.pointAt(along)
        return to.copy(lat = point.lat, lng = point.lon, bearing = bearing, along = along)
    }
    val (east, north) = metres(from.lat, from.lng, to.lat, to.lng)
    if (hypot(east, north) > JUMP_METERS) return to
    return to.copy(
        lat = from.lat + (to.lat - from.lat) * fraction,
        lng = from.lng + (to.lng - from.lng) * fraction,
        bearing = bearing,
    )
}

/** How close the camera is during navigation: further out the faster a car goes. */
fun navigationZoom(mode: String, speed: Double): Double = when (mode) {
    "walking" -> 17.5
    "cycling" -> 17.0
    // 17 up to 20 km/h, easing out to 15.5 from 90 km/h.
    else -> 17.0 - 1.5 * ((speed * 3.6 - 20) / 70).coerceIn(0.0, 1.0)
}
