package com.darwinmaps.app

import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** A point on a route, with its distance from the start. */
data class RoutePoint(val lat: Double, val lng: Double, val offset: Double)

/** A manoeuvre to make [offset] metres along the route. */
data class Step(val offset: Double, val instruction: String, val type: String)

data class Route(
    val name: String,
    val meters: Double,
    val seconds: Int,
    val note: String,
    val points: List<RoutePoint>,
    val steps: List<Step>,
    /** How far along it each stop on the way is, in order. */
    val stops: List<Double> = emptyList(),
) {
    /** The point [offset] metres along. */
    fun pointAt(offset: Double): LatLon {
        var low = 0
        var high = points.lastIndex
        while (high - low > 1) {
            val middle = (low + high) / 2
            if (points[middle].offset <= offset) low = middle else high = middle
        }
        val a = points[low]
        val b = points[high]
        val length = b.offset - a.offset
        val t = if (length == 0.0) 0.0 else ((offset - a.offset) / length).coerceIn(0.0, 1.0)
        return LatLon(a.lat + (b.lat - a.lat) * t, a.lng + (b.lng - a.lng) * t)
    }

    /**
     * Which way the route goes at [offset], in degrees from north. Taken over a few metres,
     * so that repeated points and kinks in the line don't swing the map about.
     */
    fun bearingAt(offset: Double): Double {
        val from = offset.coerceAtMost(points.last().offset - 8).coerceAtLeast(0.0)
        val a = pointAt(from)
        val b = pointAt(from + 8)
        val (east, north) = metres(a.lat, a.lon, b.lat, b.lon)
        return (Math.toDegrees(atan2(east, north)) + 360) % 360
    }
}

/**
 * One route out of several, each of which starts where the one before ends, at the stop named
 * in [stops]. So that every way of finding a route can also go by way of somewhere.
 */
fun joined(legs: List<Route>, stops: List<String>): Route {
    val points = ArrayList<RoutePoint>()
    val steps = ArrayList<Step>()
    val reached = ArrayList<Double>()
    legs.forEachIndexed { i, leg ->
        val last = points.lastOrNull()
        val first = leg.points.first()
        val gap = if (last == null) 0.0 else distanceOnEarth(last.lat, last.lng, first.lat, first.lng)
        val base = (last?.offset ?: 0.0) + gap
        for (point in leg.points) {
            if (point === first && last != null && gap < 0.5) continue
            points += point.copy(offset = base + point.offset)
        }
        val moves = leg.steps.map { it.copy(offset = base + it.offset) }
        val stop = stops.getOrNull(i)
        if (i == legs.lastIndex || stop == null) {
            steps += moves
        } else {
            val end = points.last().offset
            steps += moves.filter { it.type != "ARRIVE" }
            steps += Step(end, "Arrive at $stop", "ARRIVE")
            reached += end
        }
    }
    return Route(
        legs.first().name, legs.sumOf { it.meters }, legs.sumOf { it.seconds },
        legs.map { it.note }.filter { it.isNotEmpty() }.distinct().joinToString(" · "), points, steps, reached)
}

/** East and north offset in metres; accurate enough over one road segment. */
fun metres(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Pair<Double, Double> =
    (lng2 - lng1) * 111_320 * cos(Math.toRadians(lat1)) to (lat2 - lat1) * 110_540

/** Great-circle distance in metres. */
fun distanceOnEarth(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
    val dLat = Math.toRadians(lat2 - lat1)
    val dLng = Math.toRadians(lng2 - lng1)
    val h = sin(dLat / 2) * sin(dLat / 2) +
        cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLng / 2) * sin(dLng / 2)
    return 2 * 6_371_000 * asin(sqrt(h))
}
