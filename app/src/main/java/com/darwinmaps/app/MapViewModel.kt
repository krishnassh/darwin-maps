package com.darwinmaps.app

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.darwinmaps.app.apple.AppleMaps
import com.darwinmaps.app.apple.network
import com.darwinmaps.app.routing.OfflineRoutes
import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.coroutineContext

/** What the user is looking at, and the requests that fill it in. */
class MapViewModel(app: Application) : AndroidViewModel(app) {
    private val apple = AppleMaps(
        network, Locale.getDefault().toLanguageTag(), Locale.getDefault().country.ifEmpty { "US" })

    val library = Library(app)
    private val offline = OfflineRoutes(OfflineLibrary.of(app).offline)
    /** "home", "work" or "favourite" while the next place chosen is to be saved as that. */
    var saving by mutableStateOf<String?>(null)

    var query by mutableStateOf("")
    /** Everything that is open, from which the rest of the screen follows. */
    private var sessions by mutableStateOf(Sessions())
    val places get() = sessions.find<Session.Results>()?.places.orEmpty()
    val selected get() = sessions.find<Session.Card>()?.place
    /** More about the chosen place, once it has arrived. */
    val details get() = sessions.find<Session.Card>()?.details
    private var detailing: Job? = null
    /** How long it takes to get to the chosen place, once known. */
    var seconds by mutableStateOf<Int?>(null)
        private set
    private var timing: Job? = null

    /** Works out how long it takes to get to the chosen place. */
    fun time(from: LatLon?) {
        timing?.cancel()
        seconds = null
        val to = selected ?: return
        // Not for a whole country, or somewhere too far to go.
        if (from == null || distanceMeters(from, to.location) > 1_000_000) return
        timing = viewModelScope.launch {
            delay(400)
            val driving = library.travelMode == "driving"
            seconds = apple.time(from, to.location, library.travelMode,
                library.avoidTolls && driving, library.avoidHighways && driving)
                ?: offline.routes(from, to.location, library.travelMode, library.avoidHighways && driving)
                    ?.minOfOrNull { it.seconds }
        }
    }

    private val planning get() = sessions.find<Session.Planning>()
    /** Set while directions are shown. */
    val destination get() = planning?.to
    val mode get() = planning?.mode ?: library.travelMode
    val routes get() = planning?.routes.orEmpty()
    var selectedRoute: Int
        get() = planning?.chosen ?: 0
        set(value) {
            sessions = sessions.change<Session.Planning> { it.copy(chosen = value) }
        }
    val navigating get() = sessions.top is Session.Navigating
    val rerouting get() = sessions.find<Session.Navigating>()?.rerouting == true
    var following by mutableStateOf(true)
    /** Where the route calls on its way. */
    val stops get() = planning?.stops.orEmpty()

    /** Matches for what is being typed. */
    var suggestions by mutableStateOf<List<Place>>(emptyList())
        private set
    private var typing: Job? = null

    var mapType by mutableStateOf("")
    /** Whether the map names what is on it. */
    var labels by mutableStateOf(true)

    var loading by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)

    private var request: Job? = null

    suspend fun areas(name: String) = apple.areas(name)

    /** Updates the text and, once typing pauses, the matches under it. */
    fun type(text: String, near: LatLon?) {
        query = text
        typing?.cancel()
        if (text.isBlank()) {
            suggestions = emptyList()
            return
        }
        // Apple would look for places with these numbers in their names.
        Coordinates.read(text)?.let {
            suggestions = listOf(Coordinates.place(it))
            return
        }
        typing = viewModelScope.launch {
            delay(120)
            attempt {
                suggestions = apple.search(text, near, 12)
                // What went wrong for an earlier letter is no longer so.
                error = null
            }
        }
    }

    fun search(text: String, near: LatLon?) {
        if (text.isBlank()) return
        query = text
        Coordinates.read(text)?.let {
            clearResults()
            return select(Coordinates.place(it))
        }
        find { apple.search(text, near) }
    }

    /** Opens a place, saving it if that is what it was searched for. */
    fun select(found: Place) {
        val place = library.known(found)
        when (saving) {
            "home" -> library.saveHome(place)
            "work" -> library.saveWork(place)
            "favourite" -> if (!library.isFavourite(place)) library.toggleFavourite(place)
        }
        saving = null
        library.visited(place)
        sessions = sessions.open(Session.Card(place))
        describe(place)
    }

    /** Changes a place's name, the note about it or its picture, wherever it is shown. */
    fun edit(place: Place, name: String, note: String, icon: String) {
        val changed = place.copy(name = name.trim().ifEmpty { place.name }, address = note.trim(), icon = icon)
        library.edit(place, changed)
        fun swap(it: Place) = if (it.location == place.location) changed else it
        sessions = sessions.change<Session.Card> { it.copy(place = swap(it.place)) }
            .change<Session.Results> { it.copy(places = it.places.map(::swap)) }
    }

    /** Opens a place tapped on the map, which only says its name, and then looks it up. */
    fun open(name: String, at: LatLon, icon: String) {
        val shown = name.replace('\n', ' ')
        val known = Place("", shown, "", at, icon)
        sessions = sessions.open(Session.Card(known))
        detailing?.cancel()
        detailing = viewModelScope.launch {
            val found = try {
                apple.search(shown, at, 12).filter { distanceMeters(it.location, at) < 300 }
                    .let { near -> near.firstOrNull { it.name.equals(shown, true) } ?: near.firstOrNull() }
            } catch (e: java.io.IOException) {
                null // The card still shows the name and the way there.
            }
            if (selected != known) return@launch
            // The pin stays where the map has it.
            select(found?.copy(name = shown, location = at, icon = icon) ?: known)
        }
    }

    /** Opens a place named on another's page, which doesn't say where it is. */
    fun openNearby(other: Nearby) = start {
        val found = apple.place(other.id, imperial())
        val at = found?.coordinates?.let(Coordinates::read)
            ?: throw MapsException("Apple Maps has nothing on this place right now")
        select(Place(other.id, other.name, found.location.joinToString(", "), at, other.icon.ifEmpty { found.icon }))
    }

    /** Fetches what there is to say about a place. Without it the card shows the basics. */
    private fun describe(place: Place) {
        detailing?.cancel()
        val point = Coordinates.isPoint(place)
        if (!point && !PlaceDetails.hasPage(place.id)) return
        detailing = viewModelScope.launch {
            val details = try {
                if (point) apple.address(place.location) else apple.place(place.id, imperial())
            } catch (e: java.io.IOException) {
                null
            } catch (e: org.json.JSONException) {
                null
            }
            sessions = sessions.change<Session.Card> {
                if (it.place == place) it.copy(details = details) else it
            }
        }
    }

    fun deselect() {
        if (sessions.top is Session.Card) sessions = Sessions(sessions.stack.dropLast(1))
    }

    fun category(label: String, near: LatLon) {
        query = label
        find {
            apple.category(label.lowercase(Locale.ROOT), near)
                .sortedBy { distanceMeters(near, it.location) }
        }
    }

    private fun find(fetch: suspend () -> List<Place>) {
        clearResults()
        start {
            val found = fetch()
            sessions = Sessions().open(Session.Results(found))
            if (found.isEmpty()) error = "No results"
        }
    }

    fun directions(to: Place, from: LatLon?) {
        if (from == null) return fail("Your location is needed for directions")
        plan(from, to, library.travelMode)
    }

    private fun plan(from: LatLon, to: Place, mode: String) {
        sessions = sessions.open(Session.Planning(from, to, mode))
        start {
            val found = fetchRoutes(from, to, mode)
            sessions = sessions.change<Session.Planning> { it.copy(routes = found) }
            if (found.isEmpty()) error = "No route found"
        }
    }

    /** Asks over the network, and failing that finds the way over the maps kept on the phone. */
    private suspend fun fetchRoutes(from: LatLon, to: Place, mode: String): List<Route> {
        val driving = mode == "driving"
        suspend fun online() = apple.routes(
            from, to.location, mode,
            avoidTolls = library.avoidTolls && driving,
            avoidHighways = library.avoidHighways && driving)
        if (!offline.covers(from, to.location)) return online()
        val failure = try {
            // A connection that only seems to be there must not keep anyone waiting.
            withTimeoutOrNull(PATIENCE) { online() }?.let { return it }
            IOException("No answer")
        } catch (e: IOException) {
            e
        }
        val found = offline.routes(from, to.location, mode, library.avoidHighways && driving) ?: throw failure
        if (found.isEmpty()) throw MapsException("The maps on this phone don't join these places")
        return found
    }

    fun changeMode(newMode: String) {
        planning?.let { plan(it.from, it.to, newMode) }
    }

    /**
     * Replaces the route while navigating, to go by way of [via]. The old one stays if the
     * request fails.
     */
    fun reroute(from: LatLon, via: List<Place> = stops) {
        val now = planning ?: return
        sessions = sessions.change<Session.Navigating> { it.copy(rerouting = true) }
        start {
            try {
                val found = if (via.isEmpty()) fetchRoutes(from, now.to, now.mode)
                else listOfNotNull(fetchVia(from, via, now.to, now.mode))
                if (found.isEmpty()) error = "No route found"
                else sessions = sessions.change<Session.Planning> {
                    it.copy(from = from, routes = found, chosen = 0, stops = via)
                }
            } finally {
                // One that was replaced leaves this to the request that replaced it.
                if (coroutineContext.isActive) {
                    sessions = sessions.change<Session.Navigating> { it.copy(rerouting = false) }
                }
            }
        }
    }

    /** Goes to [stop] first, and then on as before. */
    fun addStop(stop: Place, from: LatLon) = reroute(from, listOf(stop) + stops.filter { it != stop })

    fun removeStop(stop: Place, from: LatLon) = reroute(from, stops - stop)

    /** Forgets the stops that lie behind, [along] metres down the route. */
    fun reached(along: Double) {
        val ahead = routes.getOrNull(selectedRoute)?.stops?.count { it > along + AT_STOP } ?: return
        if (ahead < stops.size) {
            sessions = sessions.change<Session.Planning> { it.copy(stops = it.stops.takeLast(ahead)) }
        }
    }

    /** The quickest way from stop to stop, or null if a part of it can't be found. */
    private suspend fun fetchVia(from: LatLon, via: List<Place>, to: Place, mode: String): Route? {
        var at = from
        val legs = (via + to).map { next ->
            val leg = fetchRoutes(at, next, mode).firstOrNull() ?: return null
            at = next.location
            leg
        }
        return joined(legs, via.map { it.name })
    }

    /** Places matching [text], for a stop to add on the way. */
    suspend fun lookUp(text: String, near: LatLon?): List<Place> =
        Coordinates.read(text)?.let { listOf(Coordinates.place(it)) } ?: apple.search(text, near, 12)

    fun startNavigation() {
        error = null
        sessions = sessions.open(Session.Navigating())
        following = true
    }

    fun endNavigation() {
        if (rerouting) request?.cancel()
        if (navigating) sessions = sessions.back()
        error = null
        // The stops were for the journey that is over.
        planning?.takeIf { it.stops.isNotEmpty() }?.let { plan(it.from, it.to, it.mode) }
    }

    val canGoBack get() = sessions.stack.isNotEmpty()

    fun back() {
        when (sessions.top) {
            is Session.Navigating -> endNavigation()
            is Session.Planning -> closeDirections()
            else -> {
                request?.cancel()
                detailing?.cancel()
                sessions = sessions.back()
                if (!canGoBack) clear()
            }
        }
    }

    /** Returns to what was on screen before directions: the results, or the plain map. */
    fun closeDirections() {
        request?.cancel()
        sessions = Sessions(sessions.stack.takeWhile { it !is Session.Planning })
        error = null
        if (!canGoBack) query = ""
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
        detailing?.cancel()
        sessions = Sessions()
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
        } catch (e: java.io.IOException) {
            error = explain(e)
        } catch (e: org.json.JSONException) {
            error = "Apple Maps sent an answer the app can't read"
        }
    }

    private companion object {
        /** Milliseconds that directions are waited for when they can be worked out on the phone. */
        const val PATIENCE = 9_000L
        /** Metres short of a stop from which it counts as reached. */
        const val AT_STOP = 50.0
    }
}
