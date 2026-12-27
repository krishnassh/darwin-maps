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

    init {
        // Those of places that have been removed since, or whose editing was given up.
        Photos.sweep(context, (listOfNotNull(home, work) + favourites + recents).map { it.icon })
    }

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

    /** A place with the name and note it has here, if it has been saved or looked at. */
    fun known(place: Place): Place {
        val mine = (listOfNotNull(home, work) + favourites + recents).firstOrNull { it.location == place.location }
        return if (mine == null) place else place.copy(
            name = mine.name, address = mine.address,
            icon = if (Photos.isPhoto(mine.icon)) mine.icon else place.icon)
    }

    /** Gives a place another name and note. One that wasn't saved is saved, or they would be lost. */
    fun edit(place: Place, changed: Place) {
        fun swap(list: List<Place>) = list.map { if (it.location == place.location) changed else it }
        val saved = home?.location == place.location || work?.location == place.location || isFavourite(place)
        if (home?.location == place.location) saveHome(changed)
        if (work?.location == place.location) saveWork(changed)
        favourites = if (saved) swap(favourites) else listOf(changed) + favourites
        recents = swap(recents)
        write("favourites", favourites)
        write("recents", recents)
    }

    /** Forgets a saved place altogether. */
    fun remove(place: Place) {
        if (home?.location == place.location) { home = null; write("home", emptyList()) }
        if (work?.location == place.location) { work = null; write("work", emptyList()) }
        favourites = favourites.filter { it.location != place.location }
        write("favourites", favourites)
        forget(place)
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
