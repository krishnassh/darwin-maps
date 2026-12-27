package com.darwinmaps.app

import com.darwinmaps.app.apple.MapKey
import com.darwinmaps.app.lookaround.Face
import com.darwinmaps.app.lookaround.Heic
import com.darwinmaps.app.lookaround.Panorama
import com.darwinmaps.app.lookaround.ahead
import com.darwinmaps.app.lookaround.faceGrid
import com.darwinmaps.app.lookaround.imageAddress
import com.darwinmaps.app.lookaround.parsePanorama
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

/** Writes FlatBuffers from the front, each thing before what it points to. */
private class Flat {
    private val data = ByteBuffer.allocate(4096).order(ByteOrder.LITTLE_ENDIAN).apply { position(4) }

    /** A table with its fields held in it; a null one is left out. Gives where each field is. */
    fun table(vararg sizes: Int?): Pair<Int, List<Int>> {
        val layout = data.position()
        var offset = 4
        val offsets = sizes.map { size -> if (size == null) 0 else offset.also { offset += size } }
        data.putShort((4 + 2 * sizes.size).toShort()).putShort(offset.toShort())
        offsets.forEach { data.putShort(it.toShort()) }
        val start = data.position()
        data.putInt(start - layout)
        data.position(start + offset)
        return start to offsets.map { start + it }
    }

    fun vector(count: Int, size: Int): Int = data.position().also {
        data.putInt(count)
        data.position(it + 4 + count * size)
    }

    fun point(at: Int, to: Int) { data.putInt(at, to - at) }
    fun float(at: Int, value: Float) { data.putFloat(at, value) }
    fun double(at: Int, value: Double) { data.putDouble(at, value) }
    fun int(at: Int, value: Int) { data.putInt(at, value) }
    fun long(at: Int, value: Long) { data.putLong(at, value) }

    fun finish(root: Int): ByteArray {
        data.putInt(0, root)
        return data.array().copyOf(data.position())
    }
}

class LookAroundTest {
    /** A panorama on the equator at longitude 0, travelling north. */
    private fun answer(): ByteArray {
        val flat = Flat()
        val (root, fields) = flat.table(null, null, 4)
        val panoramas = flat.vector(1, 4)
        flat.point(fields[2], panoramas)
        val (pano, p) = flat.table(8, null, 44, 4, null, null, 8, null, null, null, 4)
        flat.point(panoramas + 4, pano)
        flat.long(p[0], -2L)
        flat.double(p[2], 6_378_137.0)
        flat.long(p[6], 1_600_189_967_435)
        flat.int(p[10], -5)
        val faces = flat.vector(6, 4)
        flat.point(p[3], faces)
        for (i in 0 until 6) {
            val (face, f) = flat.table(null, 4, null, 4, 4)
            flat.point(faces + 4 + 4 * i, face)
            flat.float(f[1], Math.PI.toFloat())
            flat.float(f[4], 2f)
            // The flat shape around the face: 45 degrees to each side, level at the bottom.
            val (mesh, m) = flat.table(null, 4)
            flat.point(f[3], mesh)
            val corners = flat.vector(2, 12)
            flat.point(m[1], corners)
            val top = (Math.sqrt(2.0) * Math.tan(0.6)).toFloat()
            listOf(floatArrayOf(-1f, 0f, -1f), floatArrayOf(1f, top, -1f)).forEachIndexed { c, corner ->
                corner.forEachIndexed { axis, value -> flat.float(corners + 4 + 12 * c + 4 * axis, value) }
            }
        }
        return flat.finish(root)
    }

    @Test
    fun readsTheNearestPanorama() {
        val panorama = parsePanorama(answer())!!
        assertEquals(-2L, panorama.id)
        assertEquals(4_294_967_291, panorama.build)
        assertEquals(0.0, panorama.location.lat, 1e-9)
        assertEquals(0.0, panorama.location.lon, 1e-9)
        assertEquals(1_600_189_967_435, panorama.taken)
        assertEquals(6, panorama.faces.size)
        assertEquals(-Math.PI, panorama.faces[0].azimuth, 1e-6)
        assertEquals(0.0, panorama.heading, 1e-6)
        assertEquals(2.0, panorama.faces[0].width, 1e-9)
        assertEquals(0.3, panorama.faces[0].elevation, 1e-6)
        assertEquals(0.0, panorama.faces[5].elevation, 0.0)
        assertEquals("1844/6744/0737/0955/1614/4294967291/t/3/2", panorama.path(3, 2))
    }

    @Test
    fun saysWhenThereIsNoCoverage() {
        val flat = Flat()
        assertNull(parsePanorama(flat.finish(flat.table(null, null, null).first)))
    }

    @Test
    fun takesOnlyApplesPictureAddress() {
        val manifest = "\u0001https://gspe72.apple-mapkit.com/mnn_us\u0000".toByteArray()
        assertEquals("https://gspe72.apple-mapkit.com/mnn_us", imageAddress(manifest))
        assertNull(imageAddress("https://example.com/mnn_us".toByteArray()))
    }

    @Test
    fun keepsWhatLookAroundNeedsOfTheKey() {
        val key = MapKey.parse("""{"accessKey":"k","mmanPath":"/ma/v1/mman","authInfo":{"access_token":"t"},
            "tileSources":[{"tileSource":"standard","path":"/t?v=1"},{"tileSource":"satellite","path":"/t?v=2"}]}""", 0)
        assertEquals("t", key.token)
        assertEquals("/ma/v1/mman", key.manifest)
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
