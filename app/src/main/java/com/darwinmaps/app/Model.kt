package com.darwinmaps.app

import java.io.IOException
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import org.json.JSONArray
import org.json.JSONObject

data class LatLon(val lat: Double, val lon: Double) {
    override fun toString() = "$lat,$lon"
}

/** Great-circle distance. */
fun distanceMeters(a: LatLon, b: LatLon): Double {
    val dLat = Math.toRadians(b.lat - a.lat)
    val dLon = Math.toRadians(b.lon - a.lon)
    val h = sin(dLat / 2) * sin(dLat / 2) +
        cos(Math.toRadians(a.lat)) * cos(Math.toRadians(b.lat)) * sin(dLon / 2) * sin(dLon / 2)
    return 2 * 6_371_000 * asin(sqrt(h))
}

data class Place(
    val id: String, val name: String, val address: String, val location: LatLon,
    /** Apple's name for the icon of its kind, or empty. */
    val icon: String = "",
)

enum class MapType(val id: String, val label: String) {
    Default("default", "Explore"), Driving("driving", "Driving"), Satellite("satellite", "Satellite")
}

/** Something went wrong that has its own explanation, meant for the user. */
class MapsException(message: String) : IOException(message)

fun JSONArray?.objects(): List<JSONObject> =
    if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }
