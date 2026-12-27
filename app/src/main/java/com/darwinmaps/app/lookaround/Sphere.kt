package com.darwinmaps.app.lookaround

import kotlin.math.cos
import kotlin.math.sin

/** East, up and south, as OpenGL's x, y and z. */
internal fun direction(azimuth: Double, elevation: Double) = doubleArrayOf(
    cos(elevation) * sin(azimuth), sin(elevation), -cos(elevation) * cos(azimuth))

/**
 * The points of a face: a grid of x, y, z, then across and down in its picture, row by row from
 * the top. [index] 4 is the sky and 5 the ground; [height] is the angle the picture spans.
 */
internal fun faceGrid(face: Face, index: Int, height: Double, steps: Int): FloatArray {
    // What is to the right in the picture, up in it, and ahead.
    val ahead: DoubleArray
    val up: DoubleArray
    val right: DoubleArray
    if (index < 4) {
        ahead = direction(face.azimuth, 0.0)
        up = direction(0.0, Math.PI / 2)
        right = direction(face.azimuth + Math.PI / 2, 0.0)
    } else {
        // Looking straight up or down from the first face, which looks along the azimuth.
        val sky = index == 4
        ahead = direction(0.0, if (sky) Math.PI / 2 else -Math.PI / 2)
        up = direction(if (sky) face.azimuth else face.azimuth + Math.PI, 0.0)
        right = direction(face.azimuth - Math.PI / 2, 0.0)
    }
    val points = FloatArray((steps + 1) * (steps + 1) * 5)
    var at = 0
    for (row in 0..steps) for (column in 0..steps) {
        val u = column.toDouble() / steps
        val v = row.toDouble() / steps
        val across = (u - 0.5) * face.width
        val above = face.elevation + (0.5 - v) * height
        val x = cos(above) * sin(across)
        val y = sin(above)
        val z = cos(above) * cos(across)
        for (i in 0..2) points[at++] = (x * right[i] + y * up[i] + z * ahead[i]).toFloat()
        points[at++] = u.toFloat()
        points[at++] = v.toFloat()
    }
    return points
}
