package com.darwinmaps.app.lookaround

import com.darwinmaps.app.LatLon
import com.darwinmaps.app.apple.PbField
import com.darwinmaps.app.apple.readProto
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sinh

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

/** The zoom of the tiles that say where there are panoramas. */
const val COVERAGE_ZOOM = 17

private fun List<PbField>.field(number: Int) = firstOrNull { it.number == number }
private fun List<PbField>.int(number: Int) = field(number)?.value?.toInt() ?: 0
private fun List<PbField>.double(number: Int) = field(number)?.double ?: 0.0

/** How one of the cameras sees: how wide and high its picture is, how far up it looks, and which way. */
private class Lens(val width: Double, val height: Double, val elevation: Double, val yaw: Double)

/**
 * Reads what there is on one tile: the panoramas in tile [x], [y] of zoom [COVERAGE_ZOOM]. The message and what
 * its numbers mean are as worked out by sk-zk/streetlevel (MIT).
 */
fun parseCoverage(data: ByteArray, x: Int, y: Int): List<Panorama> {
    val tile = readProto(data)
    val builds = tile.filter { it.number == 4 }.map { it.fields().field(3)?.value ?: 0L }
    val cameras = tile.filter { it.number == 5 }.map { camera ->
        val fields = camera.fields()
        val lens = fields.field(4)?.fields().orEmpty()
        Lens(lens.double(2), lens.double(3), lens.double(8), fields.field(5)?.fields().orEmpty().double(4))
    }
    return tile.filter { it.number == 1 }.mapNotNull { pano ->
        val fields = pano.fields()
        val own = fields.filter { it.number == 9 }.flatMap {
            // A list of small numbers may come packed, a byte to each.
            if (it.wire == 0) listOf(it.value.toInt()) else (it.from until it.to).map { at -> it.data[at].toInt() }
        }.mapNotNull(cameras::getOrNull)
        val build = builds.getOrNull(fields.int(7))
        val position = fields.field(10)?.fields()
        if (own.size != 6 || build == null || position == null) return@mapNotNull null
        // Where it is, in 64ths of 255ths of the tile, counted from its left and its foot.
        val at = onEarth(x + position.int(1) / 64.0 / 255, y + (255 - position.int(2) / 64.0) / 255)
        val heading = heading(at, position.int(4), position.int(5), position.int(6))
        // The first camera looks back the way it travelled.
        val back = heading + PI + own[0].yaw
        Panorama(fields.field(1)?.value ?: 0L, build, at, fields.field(5)?.value ?: 0L,
            own.mapIndexed { i, lens ->
                Face(if (i < 4) heading + PI + lens.yaw else back, if (i < 4) lens.elevation else 0.0, lens.width)
            })
    }
}

private fun onEarth(x: Double, y: Double): LatLon {
    val scale = (1 shl COVERAGE_ZOOM).toDouble()
    return LatLon(Math.toDegrees(atan(sinh(PI * (1 - 2 * y / scale)))), x / scale * 360 - 180)
}

private fun times(a: DoubleArray, b: DoubleArray) = doubleArrayOf(
    a[3] * b[0] + a[0] * b[3] + a[1] * b[2] - a[2] * b[1],
    a[3] * b[1] - a[0] * b[2] + a[1] * b[3] + a[2] * b[0],
    a[3] * b[2] + a[0] * b[1] - a[1] * b[0] + a[2] * b[3],
    a[3] * b[3] - a[0] * b[0] - a[1] * b[1] - a[2] * b[2])

/**
 * The way the camera travelled, in radians clockwise from north. It is told as three turns, each in 16383rds of a
 * circle, against the axes through the middle of the Earth.
 */
internal fun heading(at: LatLon, yaw: Int, pitch: Int, roll: Int): Double {
    fun turn(axis: Int, raw: Int) = DoubleArray(4).also {
        it[axis] = sin(raw * PI / 16383)
        it[3] = cos(raw * PI / 16383)
    }
    val q = times(times(times(turn(2, roll), turn(1, pitch)), turn(0, yaw)), doubleArrayOf(0.5, 0.5, -0.5, -0.5))
    val (x, y, z, w) = doubleArrayOf(q[3], -q[2], -q[0], q[1])
    // The third column of that turn, which is where it points.
    val px = 2 * (x * z + y * w)
    val py = 2 * (y * z - x * w)
    val pz = 1 - 2 * (x * x + y * y)
    val lat = Math.toRadians(at.lat)
    val lon = Math.toRadians(at.lon)
    // The same as seen from the spot.
    val first = -sin(lon) * px + cos(lon) * py
    val third = cos(lon) * sin(lat) * px + sin(lon) * sin(lat) * py - cos(lat) * pz
    return (2 * PI - atan2(first, third)).mod(2 * PI)
}
