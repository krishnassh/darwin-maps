package com.darwinmaps.app

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject

/** What is kept on the phone: saved places, recent ones and preferences. */
class Library(context: Context) {
    private val prefs = context.getSharedPreferences("library", Context.MODE_PRIVATE)

    var home by mutableStateOf(read("home").firstOrNull())
        private set
    var work by mutableStateOf(read("work").firstOrNull())
        private set
    var favourites by mutableStateOf(read("favourites"))
        private set
    var recents by mutableStateOf(read("recents"))
        private set

    private var travelState by mutableStateOf(prefs.getString("mode", null) ?: "driving")
    private var spokenState by mutableStateOf(prefs.getBoolean("spoken", true))
    private var tollsState by mutableStateOf(prefs.getBoolean("avoidTolls", false))
    private var highwaysState by mutableStateOf(prefs.getBoolean("avoidHighways", false))

    var travelMode: String
        get() = travelState
        set(value) { travelState = value; prefs.edit().putString("mode", value).apply() }
    var spoken: Boolean
        get() = spokenState
        set(value) { spokenState = value; prefs.edit().putBoolean("spoken", value).apply() }
    var avoidTolls: Boolean
        get() = tollsState
        set(value) { tollsState = value; prefs.edit().putBoolean("avoidTolls", value).apply() }
    var avoidHighways: Boolean
        get() = highwaysState
        set(value) { highwaysState = value; prefs.edit().putBoolean("avoidHighways", value).apply() }

    fun saveHome(place: Place) { home = place; write("home", listOf(place)) }
    fun saveWork(place: Place) { work = place; write("work", listOf(place)) }

    fun isFavourite(place: Place) = favourites.any { it.location == place.location }

    fun toggleFavourite(place: Place) {
        favourites = if (isFavourite(place)) favourites.filter { it.location != place.location }
        else listOf(place) + favourites
        write("favourites", favourites)
    }

    fun visited(place: Place) {
        recents = (listOf(place) + recents.filter { it.location != place.location }).take(8)
        write("recents", recents)
    }

    fun forget(place: Place) {
        recents = recents.filter { it.location != place.location }
        write("recents", recents)
    }

    private fun read(key: String): List<Place> = runCatching {
        JSONArray(prefs.getString(key, "[]")).objects().map {
            Place(
                it.optString("id"), it.getString("name"), it.optString("address"),
                LatLon(it.getDouble("lat"), it.getDouble("lon")), it.optString("icon"),
            )
        }
    }.getOrDefault(emptyList())

    private fun write(key: String, places: List<Place>) {
        val json = places.map {
            JSONObject().put("id", it.id).put("name", it.name).put("address", it.address)
                .put("lat", it.location.lat).put("lon", it.location.lon).put("icon", it.icon)
        }
        prefs.edit().putString(key, JSONArray(json).toString()).apply()
    }
}
