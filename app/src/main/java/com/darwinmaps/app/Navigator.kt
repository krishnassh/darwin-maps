package com.darwinmaps.app

import kotlin.math.abs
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
    /** How far along the route the arrow is, or null when it is shown off the route. */
    val along: Double? = null,
    /** Metres a second. */
    val speed: Double = 0.0,
)

/**
 * Matches GPS fixes to a route and decides what to announce. The matching follows Organic
 * Maps: it only looks forwards from where the traveller last was, holds the arrow on the
 * line through stray readings, and calls it off the route only after several that move.
 */
class Navigator(private val route: Route, mode: String, private val imperial: Boolean = false) {
    private val promptDistances = when (mode) {
        "walking" -> listOf(60.0, 15.0)
        "cycling" -> listOf(150.0, 35.0)
        else -> listOf(500.0, 150.0, 40.0)
    }
    /** How far from the line a reading may be and still belong to it. */
    private val reach = when (mode) {
        "walking" -> 20.0
        "cycling" -> 30.0
        else -> 50.0
    }
    private val spoken = HashMap<Step, Double>()
    private var segment = 0
    private var along = 0.0
    private var matched = false
    /** How much the readings off the route count against being on it. */
    private var strays = 0
    private var strayDistance = 0.0
    private var course = route.bearingAt(0.0)

    private data class Match(val segment: Int, val t: Double, val distance: Double)

    /** [speed] is in metres a second, and [heading] the way of travel, where the phone knows. */
    fun update(
        lat: Double,
        lng: Double,
        accuracy: Double = 0.0,
        speed: Double? = null,
        heading: Double? = null,
    ): Guidance {
        val radius = maxOf(reach, accuracy.coerceAtMost(60.0))
        // Near ahead first, so a route that comes back past here doesn't make us jump.
        var match = closest(lat, lng, along + LOOK_AHEAD_METERS)
        if (match.distance > radius) match = closest(lat, lng, Double.MAX_VALUE)
        val onRoute = match.distance <= radius

        if (onRoute) {
            val a = route.points[match.segment]
            val b = route.points[match.segment + 1]
            val found = a.offset + (b.offset - a.offset) * match.t
            // Standing still, readings wander; a little way back is that too.
            val still = speed != null && speed < STILL_METERS_PER_SECOND &&
                abs(found - along) < maxOf(8.0, accuracy)
            val wobble = found < along && along - found < 30
            if (!matched || !(still || wobble)) {
                segment = match.segment
                along = found
            }
            matched = true
            strays = 0
            strayDistance = 0.0
        } else {
            val here = route.pointAt(along)
            val (dx, dy) = metres(here.lat, here.lon, lat, lng)
            val distance = hypot(dx, dy)
            // The same reading again says nothing new.
            if (abs(distance - strayDistance) > 0.5) {
                strays += if (speed != null && speed >= 1.0) 2 else 1
                strayDistance = distance
            }
        }
        val offRoute = strays > STRAY_LIMIT

        // The arrow leaves the line only once it is clear that the traveller has.
        val shown = if (offRoute || !matched) null else along
        val point = shown?.let(route::pointAt) ?: LatLon(lat, lng)
        course = shown?.let(route::bearingAt) ?: heading ?: course

        val end = route.points.last().offset
        val upcoming = route.steps.filter { it.offset > along + 5 }
        val next = upcoming.firstOrNull()
        val toNext = (next?.offset ?: end) - along
        val remaining = (end - along).coerceAtLeast(0.0)

        return Guidance(
            lat = point.lat,
            lng = point.lon,
            bearing = course,
            next = next,
            then = upcoming.getOrNull(1),
            toNext = toNext,
            remainingMeters = remaining,
            remainingSeconds = if (end > 0) (route.seconds * remaining / end).roundToInt() else 0,
            offRoute = offRoute,
            arrived = onRoute && remaining < 25,
            speak = if (onRoute) prompt(next, toNext) else null,
            along = shown,
            speed = speed ?: 0.0,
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

    /** The nearest point of the route from the current segment up to [until] metres along. */
    private fun closest(lat: Double, lng: Double, until: Double): Match {
        var best = Match(segment, 0.0, Double.MAX_VALUE)
        for (i in segment until route.points.size - 1) {
            val a = route.points[i]
            if (a.offset > until) break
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

    private companion object {
        const val LOOK_AHEAD_METERS = 200.0
        const val STILL_METERS_PER_SECOND = 0.7
        const val STRAY_LIMIT = 10
    }
}

/**
 * Whether a position reading is worth more than the last one used, as Organic Maps decides
 * it: the last one grows less certain the longer ago it was taken and the faster we go.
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
