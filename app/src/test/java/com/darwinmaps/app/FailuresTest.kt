package com.darwinmaps.app

import com.darwinmaps.app.apple.StatusException
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Test

class FailuresTest {
    @Test
    fun saysWhatWentWrong() {
        assertEquals("Apple Maps refused the request (error 403). Try again later", explain(StatusException("search", 403)))
        assertEquals("Apple Maps took too long to answer",
            explain(IOException("maps.apple.com can't be reached (SocketTimeoutException)")))
        assertEquals("Can't reach the backup directions server",
            explain(IOException("valhalla1.openstreetmap.de can't be reached (ConnectException)")))
        assertEquals("Directions are busy", explain(MapsException("Directions are busy")))
    }
}
