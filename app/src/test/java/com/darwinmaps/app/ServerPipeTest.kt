package com.darwinmaps.app

import java.io.IOException
import java.io.PipedInputStream
import java.io.PipedOutputStream
import kotlin.concurrent.thread
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ServerPipeTest {
    private val fromServer = PipedOutputStream()
    private val toServer = PipedOutputStream()
    private val requests = PipedInputStream(toServer).bufferedReader()
    private val pipe = ServerPipe(PipedInputStream(fromServer), toServer)

    @Test
    fun matchesAnswersToRequests() {
        // Answers both requests, the second one first.
        thread {
            val ids = List(2) { requests.readLine().split(' ') }
            ids.reversed().forEach { (id, target) ->
                fromServer.write("$id 200 {\"for\": \"$target\"}\n".toByteArray())
            }
            fromServer.flush()
        }
        runBlocking {
            val first = async { pipe.get("/a") }
            val second = async { pipe.get("/b") }
            assertEquals(Answer(200, """{"for": "/a"}"""), first.await())
            assertEquals(Answer(200, """{"for": "/b"}"""), second.await())
        }
    }

    @Test
    fun failsWhenTheServerStops() {
        thread {
            requests.readLine()
            fromServer.close()
        }
        assertThrows(IOException::class.java) { runBlocking { pipe.get("/a") } }
    }
}
