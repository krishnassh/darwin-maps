package com.darwinmaps.app

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch


/** What the user is looking at, and the requests that fill it in. */
class MapViewModel(app: Application) : AndroidViewModel(app) {
    private val api = MapsApi { EmbeddedServer.connect(app).get(it) }

    val library = Library(app)
    /** "home", "work" or "favourite" while the next place chosen is to be saved as that. */
    var saving by mutableStateOf<String?>(null)

    var query by mutableStateOf("")
    var places by mutableStateOf<List<Place>>(emptyList())
        private set
    var selected by mutableStateOf<Place?>(null)
        private set

    /** More about the chosen place, once it has arrived. */
    var details by mutableStateOf<PlaceDetails?>(null)
        private set
    private var detailing: Job? = null

    /** Set while directions are shown. */
    var destination by mutableStateOf<Place?>(null)
        private set
    private var origin: LatLon? = null
    var mode by mutableStateOf("driving")
        private set
    var routes by mutableStateOf<List<Route>>(emptyList())
        private set
    var selectedRoute by mutableIntStateOf(0)
    var navigating by mutableStateOf(false)
        private set
    var rerouting by mutableStateOf(false)
        private set
    var following by mutableStateOf(true)

    /** Matches for what is being typed. */
    var suggestions by mutableStateOf<List<Place>>(emptyList())
        private set
    private var typing: Job? = null

    var styles by mutableStateOf<List<MapStyle>>(emptyList())
        private set
    var mapType by mutableStateOf("")

    var loading by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)

    private var request: Job? = null

    init {
        loadStyles()
    }

    fun loadStyles() {
        viewModelScope.launch {
            attempt {
                styles = api.styles()
            }
        }
    }

    /** Updates the text and, once typing pauses, the matches under it. */
    fun type(text: String, near: LatLon?) {
        query = text
        typing?.cancel()
        if (text.isBlank()) {
            suggestions = emptyList()
            return
        }
        typing = viewModelScope.launch {
            delay(120)
            attempt { suggestions = api.search(text, near, 12) }
        }
    }

    fun search(text: String, near: LatLon?) {
        if (text.isBlank()) return
        query = text
        find { api.search(text, near) }
    }

    /** Opens a place, saving it if that is what it was searched for. */
    fun select(place: Place) {
        when (saving) {
            "home" -> library.saveHome(place)
            "work" -> library.saveWork(place)
            "favourite" -> if (!library.isFavourite(place)) library.toggleFavourite(place)
        }
        saving = null
        library.visited(place)
        selected = place
        describe(place)
    }

    /** Fetches what there is to say about a place. Without it the card shows the basics. */
    private fun describe(place: Place) {
        detailing?.cancel()
        if (details?.id == place.id || !PlaceDetails.hasPage(place.id)) return
        details = null
        detailing = viewModelScope.launch {
            try {
                details = api.place(place.id, Locale.getDefault().toLanguageTag(), imperial())
            } catch (e: ServerException) {
                // Nothing more is known.
            } catch (e: java.io.IOException) {
            } catch (e: org.json.JSONException) {
            }
        }
    }

    fun deselect() {
        selected = null
    }

    fun category(label: String, near: LatLon) {
        query = label
        find {
            api.category(label.lowercase(Locale.ROOT), near)
                .sortedBy { distanceMeters(near, it.location) }
        }
    }

    private fun find(fetch: suspend () -> List<Place>) {
        clearResults()
        start {
            places = fetch()
            if (places.isEmpty()) error = "No results"
        }
    }

    fun directions(to: Place, from: LatLon?) {
        if (from == null) return fail("Your location is needed for directions")
        mode = library.travelMode
        start { route(from, to) }
    }

    private suspend fun route(from: LatLon, to: Place) {
        origin = from
        destination = to
        routes = emptyList()
        selectedRoute = 0
        routes = fetchRoutes(from, to)
        if (routes.isEmpty()) error = "No route found"
    }

    private suspend fun fetchRoutes(from: LatLon, to: Place) =
        api.routes(
            from, to.location, mode, Locale.getDefault().toLanguageTag(),
            listOfNotNull(
                "tolls".takeIf { library.avoidTolls },
                "highways".takeIf { library.avoidHighways },
            ).joinToString(",").takeIf { mode == "driving" && it.isNotEmpty() },
        )

    fun changeMode(newMode: String) {
        val from = origin ?: return
        val to = destination ?: return
        mode = newMode
        start { route(from, to) }
    }

    /** Replaces the route while navigating. The old one stays if the request fails. */
    fun reroute(from: LatLon) {
        val to = destination ?: return
        rerouting = true
        start {
            try {
                val found = fetchRoutes(from, to)
                if (found.isNotEmpty()) {
                    origin = from
                    selectedRoute = 0
                    routes = found
                }
            } finally {
                rerouting = false
            }
        }
    }

    fun startNavigation() {
        error = null
        navigating = true
        following = true
    }

    fun endNavigation() {
        if (rerouting) request?.cancel()
        navigating = false
        rerouting = false
        error = null
    }

    val canGoBack get() = navigating || destination != null || selected != null || places.isNotEmpty()

    fun back() {
        when {
            navigating -> endNavigation()
            destination != null -> closeDirections()
            selected != null && places.size > 1 -> selected = null
            else -> clear()
        }
    }

    /** Returns to what was on screen before directions: the results, or the plain map. */
    fun closeDirections() {
        request?.cancel()
        destination = null
        origin = null
        routes = emptyList()
        selectedRoute = 0
        error = null
        if (places.isEmpty() && selected == null) query = ""
    }

    fun clear() {
        saving = null
        clearResults()
        query = ""
    }

    private fun clearResults() {
        typing?.cancel()
        suggestions = emptyList()
        request?.cancel()
        places = emptyList()
        selected = null
        destination = null
        origin = null
        routes = emptyList()
        selectedRoute = 0
        error = null
    }

    private fun fail(message: String) {
        error = message
    }

    /** Runs a request the user is waiting for, replacing any earlier one. */
    private fun start(block: suspend () -> Unit) {
        request?.cancel()
        error = null
        loading = true
        val job = viewModelScope.launch { attempt(block) }
        request = job
        job.invokeOnCompletion { if (request === job) loading = false }
    }

    private suspend fun attempt(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: ServerException) {
            error = e.message
        } catch (e: java.io.IOException) {
            error = "The maps server stopped responding"
        } catch (e: org.json.JSONException) {
            error = "The maps server sent an answer the app can't read"
        }
    }
}
