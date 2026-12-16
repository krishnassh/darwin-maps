package com.darwinmaps.app

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout

/** The server's reply: an HTTP status and a JSON body. */
data class Answer(val status: Int, val body: String)

/** The app's end of the protocol in server/pipe.go: a line for each request and each answer. */
class ServerPipe(input: InputStream, private val output: OutputStream) {
    private val waiting = ConcurrentHashMap<String, CompletableDeferred<Answer>>()
    private var requests = 0

    /** True once the server has gone away. */
    @Volatile
    var closed = false
        private set

    init {
        thread(isDaemon = true) {
            runCatching { input.bufferedReader().forEachLine(::receive) }
            synchronized(this) {
                closed = true
                waiting.values.forEach { it.completeExceptionally(stopped()) }
            }
        }
    }

    /** Blocks while writing, so not for the UI thread. */
    suspend fun get(target: String, timeoutMillis: Long = 15_000): Answer {
        val answer = CompletableDeferred<Answer>()
        val id = synchronized(this) {
            if (closed) throw stopped()
            val id = (++requests).toString()
            waiting[id] = answer
            output.write("$id $target\n".toByteArray())
            output.flush()
            id
        }
        try {
            return withTimeout(timeoutMillis) { answer.await() }
        } catch (e: TimeoutCancellationException) {
            throw IOException("The maps server did not answer")
        } finally {
            waiting.remove(id)
            // Given up on, so the server can stop fetching it.
            if (!answer.isCompleted) runCatching {
                synchronized(this) {
                    output.write("cancel $id\n".toByteArray())
                    output.flush()
                }
            }
        }
    }

    private fun receive(line: String) {
        val parts = line.split(' ', limit = 3)
        val status = parts.getOrNull(1)?.toIntOrNull() ?: return
        waiting[parts[0]]?.complete(Answer(status, parts.getOrElse(2) { "" }))
    }

    private fun stopped() = IOException("The maps server stopped")
}
