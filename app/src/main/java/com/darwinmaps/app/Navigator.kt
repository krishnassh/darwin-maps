package com.darwinmaps.app

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt

/** Where the traveller is on the route. */
data class Guidance(
    val lat: Double,
    val lng: Double,
    val bearing: Double,
    val next: Step?,
    val then: Step?,
    val toNext: Double,
    val remainingMeters: Double,
    val remainingSeconds: Int,
    val offRoute: Boolean,
    val arrived: Boolean,
    /** Text to speak now, if a new prompt is due. */
    val speak: String?,
)

/** Matches GPS fixes to a route and decides what to announce. */
class Navigator(private val route: Route, mode: String, private val imperial: Boolean = false) {
    private val promptDistances = when (mode) {
        "walking" -> listOf(60.0, 15.0)
        "cycling" -> listOf(150.0, 35.0)
        else -> listOf(500.0, 150.0, 40.0)
    }
    private val spoken = HashMap<Step, Double>()
    private var segment = 0
    private var strayFixes = 0

    private data class Match(val segment: Int, val t: Double, val distance: Double)

    fun update(lat: Double, lng: Double, accuracy: Double = 0.0): Guidance {
        // Look near the last position first, so a route that doubles back doesn't make us jump.
        var match = closest(lat, lng, segment - 2, segment + 40)
        if (match.distance > OFF_ROUTE_METERS) match = closest(lat, lng, 0, route.points.size)
        val limit = OFF_ROUTE_METERS + accuracy.coerceAtMost(60.0)
        strayFixes = if (match.distance > limit) strayFixes + 1 else 0
        val onRoute = match.distance <= limit
        if (onRoute) segment = match.segment

        val a = route.points[match.segment]
        val b = route.points[match.segment + 1]
        val along = a.offset + (b.offset - a.offset) * match.t
        val end = route.points.last().offset
        val upcoming = route.steps.filter { it.offset > along + 5 }
        val next = upcoming.firstOrNull()
        val toNext = (next?.offset ?: end) - along
        val remaining = (end - along).coerceAtLeast(0.0)
        val arrived = onRoute && remaining < 25

        val (dx, dy) = metres(a.lat, a.lng, b.lat, b.lng)
        return Guidance(
            lat = if (onRoute) a.lat + (b.lat - a.lat) * match.t else lat,
            lng = if (onRoute) a.lng + (b.lng - a.lng) * match.t else lng,
            bearing = (Math.toDegrees(atan2(dx, dy)) + 360) % 360,
            next = next,
            then = upcoming.getOrNull(1),
            toNext = toNext,
            remainingMeters = remaining,
            remainingSeconds = if (end > 0) (route.seconds * remaining / end).roundToInt() else 0,
            offRoute = strayFixes >= 3,
            arrived = arrived,
            speak = if (onRoute) prompt(next, toNext) else null,
        )
    }

    private fun prompt(step: Step?, distance: Double): String? {
        if (step == null) return null
        val due = promptDistances.lastOrNull { distance <= it } ?: return null
        if ((spoken[step] ?: Double.MAX_VALUE) <= due) return null
        spoken[step] = due
        return if (due == promptDistances.last()) step.instruction
        else "In ${spokenDistance(distance, imperial)}, ${step.instruction}"
    }

    private fun closest(lat: Double, lng: Double, from: Int, to: Int): Match {
        var best = Match(0, 0.0, Double.MAX_VALUE)
        for (i in from.coerceAtLeast(0) until to.coerceAtMost(route.points.size - 1)) {
            val a = route.points[i]
            val b = route.points[i + 1]
            val (bx, by) = metres(a.lat, a.lng, b.lat, b.lng)
            val (px, py) = metres(a.lat, a.lng, lat, lng)
            val length = bx * bx + by * by
            val t = if (length == 0.0) 0.0 else ((px * bx + py * by) / length).coerceIn(0.0, 1.0)
            val distance = hypot(px - bx * t, py - by * t)
            if (distance < best.distance) best = Match(i, t, distance)
        }
        return best
    }

    /** East and north offset in metres; accurate enough over one road segment. */
    private fun metres(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Pair<Double, Double> =
        (lng2 - lng1) * 111_320 * cos(Math.toRadians(lat1)) to (lat2 - lat1) * 110_540

    private companion object {
        const val OFF_ROUTE_METERS = 40.0
    }
}

fun formatDistance(meters: Double, imperial: Boolean): String = when {
    imperial && meters < 160 -> "${roundTo(meters * 3.28084, 10)} ft"
    imperial -> "%.1f mi".format(meters / 1609.344)
    meters < 1000 -> "${roundTo(meters, 10)} m"
    else -> "%.1f km".format(meters / 1000)
}

private fun spokenDistance(meters: Double, imperial: Boolean) = formatDistance(meters, imperial)
    .replace(" ft", " feet").replace(" mi", " miles")
    .replace(" km", " kilometres").replace(" m", " metres")

private fun roundTo(value: Double, step: Int) = (value / step).roundToInt() * step

fun formatDuration(seconds: Int): String {
    val minutes = ((seconds + 30) / 60).coerceAtLeast(1)
    return if (minutes < 60) "$minutes min" else "${minutes / 60} h ${minutes % 60} min"
}

/** Whether distances are shown in miles. */
fun imperial() = java.util.Locale.getDefault().country in setOf("US", "GB", "LR", "MM")
