package com.darwinmaps.app

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.view.Choreographer
import android.view.Display
import android.view.Surface
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.exp
import kotlin.math.hypot

/**
 * Which way the user faces, in degrees from north, smoothed so the map neither shivers nor
 * lags. It holds up whether the phone is flat or upright, where the usual azimuth flips.
 * Listeners hear of it once for each frame on the screen while it changes.
 */
class Compass(context: Context) : SensorEventListener, Choreographer.FrameCallback {
    private val sensors = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val display =
        (context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager).getDisplay(Display.DEFAULT_DISPLAY)
    private val listeners = CopyOnWriteArrayList<(Float) -> Unit>()
    private val matrix = FloatArray(9)
    private var heading = Float.NaN
    private var time = 0L
    /** What was last told, on its way to [heading]. */
    private var told = Float.NaN
    private var frame = 0L
    private var moving = false

    fun add(listener: (Float) -> Unit) {
        if (listeners.isEmpty()) {
            heading = Float.NaN
            told = Float.NaN
            sensors.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)?.let {
                sensors.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
            }
        }
        listeners.addIfAbsent(listener)
    }

    fun remove(listener: (Float) -> Unit) {
        listeners.remove(listener)
        if (listeners.isEmpty()) {
            sensors.unregisterListener(this)
            Choreographer.getInstance().removeFrameCallback(this)
            moving = false
        }
    }

    override fun onSensorChanged(event: SensorEvent) {
        SensorManager.getRotationMatrixFromVector(matrix, event.values)
        // The column of the matrix for the device axis that points up the screen.
        val (axis, sign) = when (display.rotation) {
            Surface.ROTATION_90 -> 0 to 1f
            Surface.ROTATION_180 -> 1 to -1f
            Surface.ROTATION_270 -> 0 to -1f
            else -> 1 to 1f
        }
        // Flat, the top of the screen points ahead; upright, the back of the phone does.
        // Their sum stays well defined all the way between.
        val east = sign * matrix[axis] - matrix[2]
        val north = sign * matrix[3 + axis] - matrix[5]
        if (hypot(east, north) < 0.3f) return
        val raw = Math.toDegrees(atan2(east, north).toDouble()).toFloat()

        val elapsed = ((event.timestamp - time) / 1e9f).coerceIn(0f, 0.2f)
        time = event.timestamp
        if (heading.isNaN()) {
            heading = (raw + 360) % 360
        } else {
            val turn = (raw - heading + 540) % 360 - 180
            if (abs(turn) < 0.5f) return
            // Follow a real turn quickly, and drift gently towards small changes.
            val lag = when {
                abs(turn) > 10 -> 0.04f
                abs(turn) > 3 -> 0.08f
                else -> 0.2f
            }
            heading = (heading + turn * (1 - exp(-elapsed / lag)) + 360) % 360
        }
        if (moving) return
        moving = true
        frame = 0
        Choreographer.getInstance().postFrameCallback(this)
    }

    /** The sensor has its own rhythm, which on the screen would look like stuttering. */
    override fun doFrame(now: Long) {
        val seconds = if (frame == 0L) 1 / 60f else ((now - frame) / 1e9f).coerceIn(0f, 0.1f)
        frame = now
        val turn = if (told.isNaN()) 0f else (heading - told + 540) % 360 - 180
        moving = abs(turn) > 0.05f
        told = if (moving) (told + turn * (1 - exp(-seconds / 0.09f)) + 360) % 360 else heading
        if (moving) Choreographer.getInstance().postFrameCallback(this)
        listeners.forEach { it(told) }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
}
