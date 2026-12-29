package com.darwinmaps.app

import com.darwinmaps.app.apple.Pb
import com.darwinmaps.app.lookaround.Face
import com.darwinmaps.app.lookaround.Heic
import com.darwinmaps.app.lookaround.Panorama
import com.darwinmaps.app.lookaround.heading
import com.darwinmaps.app.lookaround.parseCoverage
import com.darwinmaps.app.lookaround.ahead
import com.darwinmaps.app.lookaround.faceGrid
import com.darwinmaps.app.lookaround.rgb
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class LookAroundTest {
    /** A tile with one panorama in it, as a camera going north on the equator would give. */
    private fun coverage(): ByteArray = Pb().apply {
        message(1) {
            int(1, -2L)
            int(5, 1_600_189_967_435)
            for (i in 0 until 6) int(9, i)
            message(10) {
                int(1, 0)
                int(2, 255 * 64)
            }
        }
        message(4) { int(3, 4_294_967_291) }
        for (i in 0 until 6) message(5) {
            message(4) {
                double(2, 2.0)
                double(8, if (i < 4) 0.3 else 0.0)
            }
            message(5) { double(4, i % 4 * Math.PI / 2) }
        }
    }.done()

    @Test
    fun readsWhatATileCovers() {
        // The tile whose top left corner is where the equator meets longitude 0.
        val panorama = parseCoverage(coverage(), 1 shl 16, 1 shl 16).single()
        assertEquals(-2L, panorama.id)
        assertEquals(4_294_967_291, panorama.build)
        assertEquals(0.0, panorama.location.lat, 1e-9)
        assertEquals(0.0, panorama.location.lon, 1e-9)
        assertEquals(1_600_189_967_435, panorama.taken)
        assertEquals(6, panorama.faces.size)
        assertEquals(Math.PI / 2, panorama.faces[1].azimuth - panorama.faces[0].azimuth, 1e-9)
        assertEquals(2.0, panorama.faces[0].width, 1e-9)
        assertEquals(0.3, panorama.faces[0].elevation, 1e-9)
        assertEquals(0.0, panorama.faces[5].elevation, 0.0)
        assertEquals("1844/6744/0737/0955/1614/4294967291/t/3/2", panorama.path(3, 2))
        assertEquals(emptyList<Panorama>(), parseCoverage(ByteArray(0), 0, 0))
    }

    @Test
    fun knowsTheWayTheCameraWent() {
        // As read off a car in New York that went on to the south-south-west.
        assertEquals(194.2, Math.toDegrees(heading(LatLon(40.758, -73.9855), 3868, 14244, 8820)), 0.2)
    }

    private fun box(name: String, vararg contents: ByteArray): ByteArray {
        val body = contents.fold(ByteArray(0), ByteArray::plus)
        return ByteBuffer.allocate(8 + body.size).putInt(8 + body.size).put(name.toByteArray()).put(body).array()
    }

    @Test
    fun takesAHeicPictureApart() {
        val header = ByteArray(23).apply {
            this[21] = 3
            this[22] = 1
        }
        val sets = ByteArrayOutputStream().apply {
            write(header)
            // One array, of one parameter set of two bytes.
            write(byteArrayOf(32, 0, 1, 0, 2, 7, 8))
        }.toByteArray()
        val size = ByteBuffer.allocate(12).putInt(0).putInt(640).putInt(480).array()
        val file = box("ftyp", "heic".toByteArray()) +
            box("meta", ByteArray(4), box("iprp", box("ipco", box("hvcC", sets), box("ispe", size)))) +
            box("mdat", byteArrayOf(0, 0, 0, 2, 5, 6, 0, 0, 0, 1, 9))
        val picture = Heic.parse(file)
        assertEquals(640, picture.width)
        assertEquals(480, picture.height)
        assertArrayEquals(byteArrayOf(0, 0, 0, 1, 7, 8), picture.config)
        assertArrayEquals(byteArrayOf(0, 0, 0, 1, 5, 6, 0, 0, 0, 1, 9), picture.frame)
        assertThrows(IOException::class.java) { Heic.parse(file.copyOf(file.size - 3)) }
        assertThrows(IOException::class.java) { Heic.parse(ByteArray(40)) }
    }

    @Test
    fun laysTheFacesOnASphere() {
        // The middle of a face that looks east and level.
        val side = faceGrid(Face(Math.PI / 2, 0.0, 1.0), 0, 1.0, 2)
        assertArrayEquals(floatArrayOf(1f, 0f, 0f, 0.5f, 0.5f), side.copyOfRange(20, 25), 1e-6f)
        // The middle of the sky is straight up, and of the ground straight down.
        assertEquals(1f, faceGrid(Face(1.0, 0.0, 1.0), 4, 1.0, 2)[21], 1e-6f)
        assertEquals(-1f, faceGrid(Face(1.0, 0.0, 2.0), 5, 2.0, 2)[21], 1e-6f)
    }

    @Test
    fun stepsAheadAndTurnsColours() {
        val east = ahead(LatLon(40.0, -74.0), Math.PI / 2, 30.0)
        assertEquals(30.0, distanceMeters(LatLon(40.0, -74.0), east), 0.2)
        assertEquals(40.0, east.lat, 1e-9)
        assertEquals(0xFF808080.toInt(), rgb(128, 0, 0))
        assertEquals(0xFFFE0100.toInt(), rgb(76, -43, 127))
    }

    @Test
    fun namesAPanoramaWithPaddedNumbers() {
        val panorama = Panorama(5, 7, LatLon(0.0, 0.0), 0, emptyList())
        assertEquals("0000/0000/0000/0000/0005/0000000007/t/0/0", panorama.path(0, 0))
    }
}
