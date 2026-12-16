package com.darwinmaps.app

import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import org.json.JSONObject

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

/** East and north offset in metres; accurate enough over one road segment. */
fun metres(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Pair<Double, Double> =
    (lng2 - lng1) * 111_320 * cos(Math.toRadians(lat1)) to (lat2 - lat1) * 110_540

/** Reads the answer to /v1/route, described in server/API.md. */
object RouteParser {
    /** Throws if this isn't a route answer at all. Routes too short to follow are dropped. */
    fun parse(json: String): List<Route> =
        JSONObject(json).getJSONArray("routes").objects().mapNotNull(::route)

    private fun route(json: JSONObject): Route? {
        val geometry = json.optJSONArray("geometry") ?: return null
        val points = ArrayList<RoutePoint>(geometry.length())
        var offset = 0.0
        for (i in 0 until geometry.length()) {
            val pair = geometry.getJSONArray(i)
            val lng = pair.getDouble(0)
            val lat = pair.getDouble(1)
            points.lastOrNull()?.let { offset += distance(it.lat, it.lng, lat, lng) }
            points += RoutePoint(lat, lng, offset)
        }
        if (points.size < 2) return null

        val steps = json.optJSONArray("steps").objects().mapNotNull {
            val text = it.optString("instruction")
            if (text.isBlank()) return@mapNotNull null
            val at = it.optInt("at").coerceIn(0, points.lastIndex)
            Step(points[at].offset, text, it.optString("type"))
        }
        return Route(
            name = json.optString("name"),
            meters = json.optDouble("distance", offset),
            seconds = json.optInt("duration"),
            note = json.optString("note"),
            points = points,
            steps = steps.sortedBy { it.offset },
        )
    }

    /** Great-circle distance in metres. */
    private fun distance(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
        val dLat = Math.toRadians(lat2 - lat1)
        val dLng = Math.toRadians(lng2 - lng1)
        val h = sin(dLat / 2) * sin(dLat / 2) +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLng / 2) * sin(dLng / 2)
        return 2 * 6_371_000 * asin(sqrt(h))
    }
}
