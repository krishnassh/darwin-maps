package com.darwinmaps.app.map

import java.nio.ByteBuffer
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

/** Something drawn over the map that stays upright on the screen. */
class Marker(
    val x: Double, val y: Double, val image: String,
    /** Degrees from north it points to, or null to stay upright. */
    val bearing: Double? = null,
    /** Whether [x] and [y] are at the foot of the picture, rather than its middle. */
    val foot: Boolean = false,
)

/** A line over the map: pairs of world positions, less the first one to stay precise. */
class Trail(val x: Double, val y: Double, val points: FloatArray, val color: Int, val width: Float, val edge: Int, val edgeWidth: Float)

/** A colour as the map has it, with red in the low byte. */
fun rgba(rgb: Int, alpha: Int = 255) =
    (rgb shr 16 and 0xff) or (rgb and 0xff00) or (rgb and 0xff shl 16) or (alpha shl 24)

/** Pixels, four bytes each, with the colours already multiplied by the opacity. */
class Picture(val width: Int, val height: Int, val pixels: ByteBuffer) {
    companion object { val NONE = Picture(0, 0, ByteBuffer.allocateDirect(0)) }
}

/** Draws writing for the map. The system's own text engine does it, so every script is shaped correctly. */
interface Painter {
    /**
     * The width of one line in pixels. [spacing] is in parts of the size, and [face] is made
     * of [BOLD], [ITALIC] and [NARROW].
     */
    fun measure(text: String, size: Float, spacing: Float, face: Int): Float

    /** Lines are parted by '\n', and [align] is -1, 0 or 1 for the left, the middle or the right. */
    fun paint(
        text: String, size: Float, spacing: Float, halo: Float, face: Int, color: Int, haloColor: Int, align: Int,
    ): Picture

    companion object {
        const val BOLD = 1
        const val ITALIC = 2
        const val NARROW = 4
        /** From one line to the next, in parts of the size. */
        const val LINE = 1.12f
    }
}

/** One of Apple's places, as it stands on the map. */
class Found(val name: String, val x: Double, val y: Double, val icon: String)

/**
 * The map's drawing, which is in C++ and goes to the graphics chip through Vulkan: see
 * src/main/cpp. It draws and places names on threads of its own, which call the functions
 * given here. Throws IllegalStateException if this device can't do it.
 */
class NativeMap(
    private val painter: Painter,
    /** Apple's pictures by name, for the night or not, or null while one is on its way. */
    private val pictures: (String, Boolean) -> Picture?,
    private val markers: (String) -> Picture,
    /** Told which tiles are missing, the most wanted first, whenever that changes. */
    private val wanted: (LongArray) -> Unit,
) {
    private val lock = ReentrantReadWriteLock()
    private var handle = create()

    /** Nothing is done once the map is closed. */
    private inline fun <T> open(use: (Long) -> T): T? = lock.read { if (handle == 0L) null else use(handle) }

    fun close() = lock.write {
        if (handle != 0L) destroy(handle)
        handle = 0
    }

    /** Draws on an android.view.Surface from now on, or on nothing. Does not wait for it. */
    fun drawOn(surface: Any?) { open { surface(it, surface) } }
    fun resize() { open { resized(it) } }
    fun refresh() { open { refresh(it) } }
    fun look(c: Camera) { open { look(it, c.x, c.y, c.zoom, c.bearing, c.tilt, c.lower, c.width, c.height, c.density) } }
    fun style(dark: Boolean, satellite: Boolean, labels: Boolean = true, driving: Boolean = false) {
        open { style(it, dark, satellite, labels, driving) }
    }

    fun markers(list: List<Marker>) {
        val numbers = DoubleArray(list.size * 3)
        list.forEachIndexed { i, m ->
            numbers[3 * i] = m.x
            numbers[3 * i + 1] = m.y
            numbers[3 * i + 2] = m.bearing ?: Double.NaN
        }
        open { markers(it, Array(list.size) { i -> list[i].image }, numbers, BooleanArray(list.size) { i -> list[i].foot }) }
    }

    fun trails(list: List<Trail>) {
        val origins = DoubleArray(list.size * 2) { if (it % 2 == 0) list[it / 2].x else list[it / 2].y }
        val looks = IntArray(list.size * 4) {
            val t = list[it / 4]
            when (it % 4) { 0 -> t.color; 1 -> t.edge; 2 -> t.width.toRawBits(); else -> t.edgeWidth.toRawBits() }
        }
        open { trails(it, Array(list.size) { i -> list[i].points }, origins, looks) }
    }

    /** Takes a vector tile. Returns whether it could be read. */
    fun tile(key: TileKey, data: ByteArray) = open { tile(it, key.packed, data) } ?: true
    /** Takes a picture of the ground. */
    fun ground(key: TileKey, picture: Picture) = open { ground(it, key.packed, picture.width, picture.height, picture.pixels) } ?: true

    /** The place whose name or icon is at a point of the screen. */
    fun find(x: Float, y: Float): Found? {
        val at = DoubleArray(2)
        val (name, icon) = open { find(it, x, y, at) } ?: return null
        return Found(name, at[0], at[1], icon)
    }

    /** Draws off the screen, where the library was built for that. */
    fun picture(width: Int, height: Int) = open { snapshot(it, width, height) }

    // Called by the map's own threads, by name.
    private fun measure(text: String, size: Float, spacing: Float, face: Int) = painter.measure(text, size, spacing, face)
    private fun paint(text: String, size: Float, spacing: Float, halo: Float, face: Int, color: Int, haloColor: Int, align: Int) =
        painter.paint(text, size, spacing, halo, face, color, haloColor, align)
    private fun picture(name: String, dark: Boolean): Picture? = pictures(name, dark)
    private fun marker(name: String): Picture = markers.invoke(name)
    private fun want(keys: LongArray) = wanted(keys)

    private external fun create(): Long
    private external fun destroy(map: Long)
    private external fun surface(map: Long, surface: Any?)
    private external fun resized(map: Long)
    private external fun refresh(map: Long)
    private external fun look(
        map: Long, x: Double, y: Double, zoom: Double, bearing: Double, tilt: Double, lower: Double,
        width: Int, height: Int, density: Float)
    private external fun style(map: Long, dark: Boolean, satellite: Boolean, labels: Boolean, driving: Boolean)
    private external fun markers(map: Long, images: Array<String>, numbers: DoubleArray, feet: BooleanArray)
    private external fun trails(map: Long, points: Array<FloatArray>, origins: DoubleArray, looks: IntArray)
    private external fun tile(map: Long, key: Long, data: ByteArray): Boolean
    private external fun ground(map: Long, key: Long, width: Int, height: Int, pixels: ByteBuffer): Boolean
    private external fun find(map: Long, x: Float, y: Float, at: DoubleArray): Array<String>?
    private external fun snapshot(map: Long, width: Int, height: Int): ByteArray?

    private companion object {
        init {
            System.loadLibrary("darwinmap")
        }
    }
}

/** Reads what a tile holds, apart from any map. */
object TileNames {
    init {
        System.loadLibrary("darwinmap")
    }

    /** Takes Apple's stylesheet, by which every tile is read. Returns whether it made sense. */
    external fun style(data: ByteArray): Boolean

    /** The names of Apple's pictures in a tile of the kind with that number, or null if it can't be read. */
    external fun pictures(kind: Int, data: ByteArray): Array<String>?
}
