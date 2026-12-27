package com.darwinmaps.app

import com.darwinmaps.app.apple.StatusException
import java.io.IOException

/** What to tell the user about a request that came to nothing. */
fun explain(e: IOException): String {
    // See send(): the message names the host and the kind of failure.
    val said = e.message.orEmpty()
    val server = if ("openstreetmap" in said) "the backup directions server" else "Apple Maps"
    fun has(vararg words: String) = words.any { it in said }
    return when {
        e is MapsException -> said
        e is StatusException -> "Apple Maps refused the request (error ${e.status}). Try again later"
        has("UnknownHostException") -> "No internet connection, or something on this network blocks $server"
        has("SocketTimeoutException", "InterruptedIOException") -> "$server took too long to answer".replaceFirstChar { it.uppercase() }
        has("SSL") -> "No secure connection to $server. Check the phone's date and network"
        else -> "Can't reach $server"
    }
}
