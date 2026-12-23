// Ported from Organic Maps (https://github.com/organicmaps/organicmaps), commit 563d104:
// libs/routing/base/followed_polyline.cpp
// Copyright 2020 My.com B.V. (Mail.Ru Group), 2020-2026 Organic Maps Contributors.
// Licensed under the Apache License 2.0, see licenses/organic-maps-LICENSE.txt.
// Changed here: translated from C++ and Java to Kotlin and cut to what this app uses.

package com.darwinmaps.app

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.tan

/** A position on the line: on segment [index], at [lat], [lng]. */
data class Iter(val lat: Double, val lng: Double, val index: Int)

/** The square around a fix in which the route is looked for, in Mercator degrees. */
class PositionRect(lat: Double, lng: Double, radiusMeters: Double) {
    val x = lng
    val y = mercatorY(lat)
    private val halfX = radiusMeters / (111_320 * cos(Math.toRadians(lat)))
    private val minY = mercatorY(lat - radiusMeters / 110_540)
    private val maxY = mercatorY(lat + radiusMeters / 110_540)

    fun contains(px: Double, py: Double) = abs(px - x) <= halfX && py in minY..maxY
}

fun mercatorY(lat: Double): Double = Math.toDegrees(ln(tan(PI / 4 + Math.toRadians(lat) / 2)))

fun latitude(mercatorY: Double): Double =
    Math.toDegrees(2 * kotlin.math.atan(kotlin.math.exp(Math.toRadians(mercatorY))) - PI / 2)

/** A route line and how far along it the traveller has got. It only looks forwards. */
class FollowedPolyline(private val points: List<RoutePoint>) {
    private val segments = points.size - 1

    var current = Iter(points.first().lat, points.first().lng, 0)
        private set

    val totalMeters get() = points.last().offset

    fun distanceFromStartMeters() = points[current.index].offset +
        distanceOnEarth(points[current.index].lat, points[current.index].lng, current.lat, current.lng)

    /** Moves to where [rect] meets the route, if it does. */
    fun updateMatchingProjection(rect: PositionRect): Boolean {
        // First the three segments from here, so a route that passes again doesn't take over.
        val hoppingBorder = minOf(segments, current.index + 3)
        current = closestInInterval(rect, current.index, hoppingBorder)
            ?: closestInInterval(rect, hoppingBorder, segments)
            ?: return false
        return true
    }

    private fun closestInInterval(rect: PositionRect, start: Int, end: Int): Iter? {
        var nearest: Iter? = null
        var minDistance = Double.MAX_VALUE
        val lat = latitude(rect.y)
        for (i in start until end) {
            val a = points[i]
            val b = points[i + 1]
            val ay = mercatorY(a.lat)
            val dx = b.lng - a.lng
            val dy = mercatorY(b.lat) - ay
            val length = dx * dx + dy * dy
            val t = if (length == 0.0) 0.0
            else (((rect.x - a.lng) * dx + (rect.y - ay) * dy) / length).coerceIn(0.0, 1.0)
            val px = a.lng + dx * t
            val py = ay + dy * t
            if (!rect.contains(px, py)) continue
            val distance = distanceOnEarth(latitude(py), px, lat, rect.x)
            if (distance >= minDistance) continue
            nearest = Iter(latitude(py), px, i)
            minDistance = distance
        }
        return nearest
    }
}
