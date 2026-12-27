package com.darwinmaps.app.lookaround

import com.darwinmaps.app.LatLon
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * One of the six pictures of a panorama: a piece of a sphere, [width] radians wide, as high as
 * the picture's shape makes it, whose middle looks [azimuth] radians clockwise from north and
 * [elevation] radians above the horizon.
 */
class Face(val azimuth: Double, val elevation: Double, val width: Double)

/**
 * A place that was photographed. The faces are four around, from the one looking back the way
 * the camera travelled and on clockwise, then the sky and the ground.
 */
class Panorama(
    val id: Long, val build: Long, val location: LatLon,
    /** When it was taken, in milliseconds since 1970. */
    val taken: Long,
    val faces: List<Face>,
) {
    /** The way the camera travelled, in radians clockwise from north. */
    val heading: Double get() = faces[0].azimuth + Math.PI

    /** Where a face is under the address of the pictures; zoom 0 is the largest, 7 the smallest. */
    fun path(face: Int, zoom: Int): String {
        val digits = java.lang.Long.toUnsignedString(id).padStart(20, '0').chunked(4).joinToString("/")
        return "$digits/${build.toString().padStart(10, '0')}/t/$face/$zoom"
    }
}

/**
 * Reads the answer to "mpoint", which is a FlatBuffer: the panorama nearest to the asked point,
 * or nothing where there is no coverage.
 */
fun parsePanorama(answer: ByteArray): Panorama? {
    val root = Table.root(answer)
    val pano = root.tables(2).firstOrNull() ?: return null
    // Where it is, in metres from the middle of the Earth.
    val at = pano.position(2) ?: return null
    val faces = pano.tables(3)
    if (faces.size != 6) return null
    return Panorama(
        pano.long(0), pano.int(10).toLong() and 0xFFFFFFFFL, location(pano.double(at), pano.double(at + 8), pano.double(at + 16)),
        pano.long(6),
        faces.mapIndexed { i, face ->
            // The data turns anticlockwise. The sky and the ground are square to the first face.
            val azimuth = -(if (i < 4) face else faces[0]).float(1).toDouble()
            Face(azimuth, if (i < 4) elevation(face) else 0.0, face.float(4).toDouble())
        })
}

/**
 * How far above the horizon the middle of a side face is. It isn't told outright, but the face
 * comes with the corners of the flat shape that holds it, which is as far off centre.
 */
private fun elevation(face: Table): Double {
    val corners = face.table(3)?.vectors(1).orEmpty().filter { it[2] < 0 }
    if (corners.isEmpty()) return USUAL_ELEVATION
    val side = corners.maxOf { it[0] / -it[2] }.toDouble()
    val scale = sqrt(1 + side * side)
    val top = atan(corners.maxOf { it[1] / -it[2] } / scale)
    val bottom = atan(corners.minOf { it[1] / -it[2] } / scale)
    return (top + bottom) / 2
}

private const val USUAL_ELEVATION = 0.2749

/** WGS 84, for a point near the ground. */
private fun location(x: Double, y: Double, z: Double): LatLon {
    val squashed = 1 - 0.00669437999014
    return LatLon(Math.toDegrees(atan2(z, hypot(x, y) * squashed)), Math.toDegrees(atan2(y, x)))
}

/** As much of FlatBuffers as is needed. A field that is not there reads as zero. */
private class Table(private val data: ByteBuffer, private val start: Int) {
    private fun field(index: Int): Int? {
        val layout = start - data.getInt(start)
        val entry = 4 + 2 * index
        if (entry >= data.getShort(layout)) return null
        val offset = data.getShort(layout + entry).toInt()
        return if (offset == 0) null else start + offset
    }

    private fun follow(at: Int) = at + data.getInt(at)

    fun int(index: Int) = field(index)?.let { data.getInt(it) } ?: 0
    fun long(index: Int) = field(index)?.let { data.getLong(it) } ?: 0L
    fun float(index: Int) = field(index)?.let { data.getFloat(it) } ?: 0f
    fun double(at: Int) = data.getDouble(at)
    /** Where a struct that is held in the table itself starts. */
    fun position(index: Int) = field(index)

    fun table(index: Int) = field(index)?.let { Table(data, follow(it)) }

    private fun <T> list(index: Int, size: Int, item: (Int) -> T): List<T> {
        val vector = field(index)?.let(::follow) ?: return emptyList()
        val count = data.getInt(vector)
        require(count >= 0 && count <= (data.limit() - vector) / size) { "a list that doesn't fit" }
        return List(count) { item(vector + 4 + it * size) }
    }

    fun tables(index: Int) = list(index, 4) { Table(data, follow(it)) }

    fun vectors(index: Int) = list(index, 12) { at -> FloatArray(3) { data.getFloat(at + 4 * it) } }

    companion object {
        fun root(bytes: ByteArray): Table {
            val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            return Table(data, data.getInt(0))
        }
    }
}
