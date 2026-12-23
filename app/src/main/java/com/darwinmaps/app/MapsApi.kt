package com.darwinmaps.app

import java.io.IOException
import java.net.URLEncoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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

data class Place(val id: String, val name: String, val address: String, val location: LatLon)

/** A map type the server offers. [dark] is the same as [light] if it has no dark style. */
data class MapStyle(val id: String, val name: String, val light: String, val dark: String)

/** The server said no; the message is meant for the user. */
class ServerException(message: String) : IOException(message)

/**
 * Asks the server in server/, whose contract is in server/API.md. [send] delivers a request
 * such as "/v1/styles" and returns the answer.
 */
class MapsApi(private val send: suspend (String) -> Answer) {
    suspend fun styles(): List<MapStyle> = parseStyles(get("styles"))

    suspend fun search(query: String, near: LatLon?, limit: Int = 20): List<Place> =
        parsePlaces(get("search", "q" to query, "near" to near, "limit" to limit))

    suspend fun category(category: String, near: LatLon, limit: Int = 20): List<Place> =
        parsePlaces(get("search", "category" to category, "near" to near, "limit" to limit))

    suspend fun place(id: String, language: String, imperial: Boolean): PlaceDetails =
        PlaceDetails.parse(id, get("place", "id" to id, "lang" to language), imperial)

    suspend fun routes(
        from: LatLon,
        to: LatLon,
        mode: String,
        language: String,
        avoid: String? = null,
    ): List<Route> =
        RouteParser.parse(
            get("route", "from" to from, "to" to to, "mode" to mode, "lang" to language, "avoid" to avoid))

    /** Parameters with a null value are left out. */
    fun target(path: String, vararg params: Pair<String, Any?>): String {
        val query = params.filter { it.second != null }.joinToString("&") {
            "${it.first}=${URLEncoder.encode(it.second.toString().trim(), "UTF-8")}"
        }
        return "/v1/$path" + if (query.isEmpty()) "" else "?$query"
    }

    private suspend fun get(path: String, vararg params: Pair<String, Any?>): String =
        withContext(Dispatchers.IO) {
            val answer = send(target(path, *params))
            if (answer.status !in 200..299) {
                throw ServerException(errorMessage(answer.body, answer.status))
            }
            answer.body
        }

    companion object {
        fun errorMessage(body: String, status: Int): String =
            runCatching { JSONObject(body).getString("error") }
                .getOrDefault("The maps server answered with error $status")

        // These throw on an answer that isn't the agreed JSON, so it shows as a failure
        // rather than as "no results".
        fun parsePlaces(json: String): List<Place> =
            JSONObject(json).getJSONArray("places").objects().mapNotNull {
                val name = it.optString("name")
                val lat = it.optDouble("lat")
                val lon = it.optDouble("lon")
                if (name.isBlank() || lat.isNaN() || lon.isNaN()) null
                else Place(it.optString("id"), name, it.optString("address"), LatLon(lat, lon))
            }

        fun parseStyles(json: String): List<MapStyle> =
            JSONObject(json).getJSONArray("styles").objects().mapNotNull {
                val id = it.optString("id")
                val light = it.optString("light")
                if (id.isBlank() || light.isBlank()) null
                else MapStyle(
                    id,
                    it.optString("name").ifBlank { id },
                    light,
                    it.optString("dark").ifBlank { light },
                )
            }
    }
}

fun JSONArray?.objects(): List<JSONObject> =
    if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }
