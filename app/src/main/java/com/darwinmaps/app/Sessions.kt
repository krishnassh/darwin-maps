package com.darwinmaps.app

/** One thing the user is doing. Each opens over the one before, and closing it goes back. */
sealed interface Session {
    data class Results(val places: List<Place>) : Session
    data class Card(val place: Place, val details: PlaceDetails? = null) : Session
    data class Planning(
        val from: LatLon, val to: Place, val mode: String,
        val routes: List<Route> = emptyList(), val chosen: Int = 0,
        /** Places to call at on the way, the next first. */
        val stops: List<Place> = emptyList(),
    ) : Session
    data class Navigating(val rerouting: Boolean = false) : Session
}

/** What is open, the newest last. Apple's own app is built round such a stack. */
data class Sessions(val stack: List<Session> = emptyList()) {
    val top get() = stack.lastOrNull()

    inline fun <reified T : Session> find(): T? = stack.lastOrNull { it is T } as T?

    /** Opens [session], in place of one of its kind and all that was opened from that. */
    fun open(session: Session): Sessions {
        val same = stack.indexOfFirst { it::class == session::class }
        return Sessions((if (same < 0) stack else stack.take(same)) + session)
    }

    /** Changes the open session of a kind, if there is one. */
    inline fun <reified T : Session> change(how: (T) -> T): Sessions =
        Sessions(stack.map { if (it is T) how(it) else it })

    fun back(): Sessions {
        val left = stack.dropLast(1)
        val under = left.lastOrNull()
        // A list of one has nothing to choose from.
        return Sessions(if (under is Session.Results && under.places.size < 2) emptyList() else left)
    }
}
