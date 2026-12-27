package com.darwinmaps.app.map

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asinh
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.cosh
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sinh
import kotlin.math.tan
import kotlin.math.tanh

/** The world as a square from 0 to 1, x to the east and y to the south. */
object Mercator {
    fun x(lon: Double) = lon / 360 + 0.5
    fun y(lat: Double) = 0.5 - ln(tan(PI / 4 + Math.toRadians(lat.coerceIn(-85.05, 85.05)) / 2)) / (2 * PI)
    fun lon(x: Double) = (x - floor(x)) * 360 - 180
    fun lat(y: Double) = Math.toDegrees(2 * atan(exp((0.5 - y) * 2 * PI)) - PI / 2)
}

/**
 * Where the map is seen from. A tile is 512 dp wide at its own zoom. Immutable, so that it can
 * be handed to the drawing thread. The map draws with the same view: see camera.h.
 */
data class Camera(
    val x: Double,
    val y: Double,
    val zoom: Double,
    /** Degrees from north that point up the screen. */
    val bearing: Double = 0.0,
    /** Degrees from looking straight down. */
    val tilt: Double = 0.0,
    /** How far below the middle of the screen the centre is, in pixels. */
    val lower: Double = 0.0,
    val width: Int = 1,
    val height: Int = 1,
    val density: Float = 1f,
) {
    /** The width of the world in pixels. */
    val world get() = 512.0 * density * 2.0.pow(zoom)
    private val eye get() = 1.5 * height
    private val cosB = cos(Math.toRadians(bearing))
    private val sinB = sin(Math.toRadians(bearing))
    private val cosT = cos(Math.toRadians(tilt))
    private val sinT = sin(Math.toRadians(tilt))

    val lat get() = Mercator.lat(y)
    val lon get() = Mercator.lon(x)

    /** Puts a point of the world on the screen: x, y, and how much nearer than the centre it is. */
    fun project(wx: Double, wy: Double, out: FloatArray) {
        val dx = (wx - x) * world
        val dy = (wy - y) * world
        val sx = dx * cosB + dy * sinB
        val sy = -dx * sinB + dy * cosB
        val scale = eye / maxOf(eye - sy * sinT, 1.0)
        out[0] = (width / 2.0 + sx * scale).toFloat()
        out[1] = (height / 2.0 + lower + sy * cosT * scale).toFloat()
        out[2] = scale.toFloat()
    }

    /** The point of the world at a place on the screen. */
    fun unproject(px: Double, py: Double): Pair<Double, Double> {
        val sx = px - width / 2.0
        val sy = py - height / 2.0 - lower
        val down = sy * eye / maxOf(eye * cosT + sy * sinT, eye * 0.02)
        val across = sx * (eye - down * sinT) / eye
        return x + (across * cosB - down * sinB) / world to y + (across * sinB + down * cosB) / world
    }

    /** The camera moved so that a point of the world is under a place on the screen. */
    fun holding(point: Pair<Double, Double>, px: Double, py: Double): Camera {
        val now = unproject(px, py)
        return copy(x = x + point.first - now.first, y = y + point.second - now.second).valid()
    }

    fun valid(): Camera {
        val least = maxOf(1.0, log2(height / (512.0 * density)))
        val z = zoom.coerceIn(least, 20.0)
        val half = height / 2.0 / (512.0 * density * 2.0.pow(z))
        return copy(
            x = x - floor(x), y = if (half >= 0.5) 0.5 else y.coerceIn(half, 1 - half), zoom = z,
            bearing = (bearing % 360 + 360) % 360, tilt = tilt.coerceIn(0.0, 60.0),
        )
    }
}

/**
 * A move from one view to another that rises and sinks on the way, so that far journeys stay
 * easy to follow. From "Smooth and efficient zooming and panning", van Wijk and Nuij, 2003.
 */
class Flight(private val from: Camera, private val to: Camera) {
    private val dx = (to.x - from.x).let { it - Math.rint(it) }
    private val dy = to.y - from.y
    private val far = hypot(dx, dy)
    // How much of the world is seen, before and after.
    private val w0 = maxOf(from.width, from.height) / from.world
    private val w1 = maxOf(from.width, from.height) / to.world
    private val straight = far < w0 * 1e-3
    private val r0 = if (straight) 0.0 else -asinh((w1 * w1 - w0 * w0 + 4 * far * far) / (4 * w0 * far))
    private val r1 = if (straight) 0.0 else -asinh((w1 * w1 - w0 * w0 - 4 * far * far) / (4 * w1 * far))
    private val length = if (straight) abs(ln(w1 / w0)) / RHO else (r1 - r0) / RHO
    private val turn = ((to.bearing - from.bearing) % 360 + 540) % 360 - 180

    val millis = (300 + 350 * length).coerceIn(300.0, 2200.0).toLong()

    fun at(t: Double): Camera {
        if (t >= 1) return to.valid()
        var part = t
        var zoom = from.zoom + (to.zoom - from.zoom) * t
        if (!straight) {
            val s = RHO * length * t + r0
            part = w0 / 2 * (cosh(r0) * tanh(s) - sinh(r0)) / far
            zoom = from.zoom + log2(cosh(s) / cosh(r0))
        }
        return from.copy(
            x = from.x + dx * part, y = from.y + dy * part, zoom = zoom,
            bearing = from.bearing + turn * t, tilt = from.tilt + (to.tilt - from.tilt) * t,
            lower = from.lower + (to.lower - from.lower) * t,
        ).valid()
    }

    private companion object { val RHO = kotlin.math.sqrt(2.0) }
}

/** The camera that shows all of a box of the world within the free part of the screen. */
fun Camera.fitting(
    west: Double, north: Double, east: Double, south: Double,
    left: Int, top: Int, right: Int, bottom: Int,
): Camera {
    val free = maxOf(width - left - right, width / 5).toDouble()
    val tall = maxOf(height - top - bottom, height / 5).toDouble()
    val scale = minOf(free / maxOf(east - west, 1e-9), tall / maxOf(south - north, 1e-9))
    val flat = copy(zoom = log2(scale / (512 * density)).coerceAtMost(17.0), bearing = 0.0, tilt = 0.0, lower = 0.0).valid()
    return flat.holding((west + east) / 2 to (north + south) / 2, left + free / 2, top + tall / 2)
}
