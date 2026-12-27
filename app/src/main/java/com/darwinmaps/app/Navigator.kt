// Ported from Organic Maps (https://github.com/organicmaps/organicmaps), commit 563d104:
// libs/routing/routing_session.cpp, route.cpp and routing_settings.cpp
// Copyright 2020 My.com B.V. (Mail.Ru Group), 2020-2026 Organic Maps Contributors.
// Licensed under the Apache License 2.0, see licenses/organic-maps-LICENSE.txt.
// Changed here: translated from C++ and Java to Kotlin and cut to what this app uses.

package com.darwinmaps.app

import kotlin.math.abs
import kotlin.math.atan2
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
    /** How far along the route the traveller is, or null when shown off the route. */
    val along: Double? = null,
    /** Metres a second. */
    val speed: Double = 0.0,
    /** Whether [bearing] is from this reading, so that the compass should not replace it. */
    val steering: Boolean = false,
)

/** How closely each way of travelling is held to the route. */
private class Settings(
    /** Half the width of the passage around the route. */
    val matchingThreshold: Double,
    /** Whether the arrow turns the way the road goes. */
    val matchRoute: Boolean,
    val minSpeedForRebuild: Double,
    val finishTolerance: Double,
)

private fun settings(mode: String) = when (mode) {
    "walking" -> Settings(20.0, false, -1.0, 15.0)
    "cycling" -> Settings(30.0, true, -1.0, 15.0)
    else -> Settings(50.0, true, 3.0 / 3.6, 20.0)
}

/**
 * Follows a route from position readings. A reading within the threshold moves the arrow along
 * the line and is drawn on it; others count against the route until it has to be found again.
 */
class Navigator(private val route: Route, mode: String, imperial: Boolean = false) {
    private val settings = settings(mode)
    private val walking = mode == "walking"
    private val driving = mode != "walking" && mode != "cycling"
    private val line = FollowedPolyline(route.points)
    private val notifications = TurnNotifications(walking, imperial)

    private var moveAway = 0
    private var lastDistance = 0.0
    private var offRoute = false
    private var finished = false
    private var course = route.bearingAt(0.0)

    fun update(fix: Fix): Guidance {
        if (!finished) follow(fix)

        // The arrow is put on the road only while the reading is close enough to it.
        val at = line.current
        val matched = distanceOnEarth(at.lat, at.lng, fix.lat, fix.lng) < settings.matchingThreshold
        val bearing = if (matched && settings.matchRoute) segmentBearing(at.index) else fix.bearing
        // A car's arrow goes by the road; on foot GPS only knows the way once moving.
        val steering = bearing != null && (!walking || (fix.speed ?: 0.0) > MIN_BEARING_SPEED)
        if (bearing != null) course = bearing

        val along = line.distanceFromStartMeters()
        val passed = route.points[at.index].offset
        val ahead = route.steps.filter { it.offset > passed + 0.001 }
        val turns = ahead.take(2).map {
            TurnAhead(route.steps.indexOf(it) + 1, (it.offset - along).coerceAtLeast(0.0), it.instruction)
        }
        val speed = fix.speed ?: 0.0
        val showThen = notifications.showSecondTurn(turns, speed)
        val remaining = (line.totalMeters - along).coerceAtLeast(0.0)

        return Guidance(
            lat = if (matched) at.lat else fix.lat,
            lng = if (matched) at.lng else fix.lng,
            bearing = course,
            next = ahead.firstOrNull(),
            then = ahead.getOrNull(1).takeIf { showThen && driving },
            toNext = turns.firstOrNull()?.meters ?: remaining,
            remainingMeters = remaining,
            remainingSeconds = if (line.totalMeters > 0)
                (route.seconds * remaining / line.totalMeters).roundToInt() else 0,
            offRoute = offRoute,
            arrived = finished,
            speak = if (offRoute || finished) null else notifications.generate(turns, speed),
            along = along.takeIf { matched },
            speed = speed,
            steering = steering,
        )
    }

    private fun follow(fix: Fix) {
        val rect = PositionRect(fix.lat, fix.lng, maxOf(settings.matchingThreshold, fix.accuracy))
        if (line.updateMatchingProjection(rect)) {
            moveAway = 0
            lastDistance = 0.0
            offRoute = false
            finished = line.totalMeters - line.distanceFromStartMeters() < settings.finishTolerance
            return
        }
        if (offRoute) return
        // How far from the last place on the route; the same again says nothing new.
        val distance = distanceOnEarth(line.current.lat, line.current.lng, fix.lat, fix.lng)
        if (abs(distance - lastDistance) < 0.01) return
        moveAway += if (fix.speed == null || fix.speed < settings.minSpeedForRebuild) 1 else 2
        lastDistance = distance
        offRoute = moveAway > MISSED_COUNT
    }

    /** The way segment [index] goes, past any repeated points. */
    private fun segmentBearing(index: Int): Double {
        val a = route.points[index]
        val b = route.points.drop(index + 1).firstOrNull { it.lat != a.lat || it.lng != a.lng }
            ?: return course
        val (east, north) = metres(a.lat, a.lng, b.lat, b.lng)
        return (Math.toDegrees(atan2(east, north)) + 360) % 360
    }

    private companion object {
        const val MISSED_COUNT = 10
        const val MIN_BEARING_SPEED = 0.7
    }
}

fun formatDistance(meters: Double, imperial: Boolean): String = when {
    imperial && meters < 160 -> "${roundTo(meters * 3.28084, 10)} ft"
    imperial -> "%.1f mi".format(meters / 1609.344)
    meters < 1000 -> "${roundTo(meters, 10)} m"
    else -> "%.1f km".format(meters / 1000)
}

private fun roundTo(value: Double, step: Int) = (value / step).roundToInt() * step

fun formatDuration(seconds: Int): String {
    val minutes = ((seconds + 30) / 60).coerceAtLeast(1)
    return if (minutes < 60) "$minutes min" else "${minutes / 60} hr" + if (minutes % 60 > 0) " ${minutes % 60} min" else ""
}

/** Whether distances are shown in miles. */
fun imperial() = java.util.Locale.getDefault().country in setOf("US", "GB", "LR", "MM")
