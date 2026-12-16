package com.darwinmaps.app

import kotlin.math.asin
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
)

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
