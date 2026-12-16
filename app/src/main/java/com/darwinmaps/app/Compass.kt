package com.darwinmaps.app

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.view.Surface
import android.view.WindowManager
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.exp
import kotlin.math.hypot
import org.maplibre.android.location.CompassEngine
import org.maplibre.android.location.CompassListener

/**
 * Which way the user faces, in degrees from north, smoothed so the map neither shivers nor
 * lags. It holds up whether the phone is flat or upright, where the usual azimuth flips.
 */
class Compass(context: Context) : CompassEngine, SensorEventListener {
    private val sensors = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    @Suppress("DEPRECATION")
    private val display =
        (context.getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay
    private val listeners = CopyOnWriteArrayList<CompassListener>()
    private val matrix = FloatArray(9)
    private var heading = Float.NaN
    private var time = 0L
    private var accuracy = SensorManager.SENSOR_STATUS_ACCURACY_HIGH

    override fun addCompassListener(listener: CompassListener) {
        if (listeners.isEmpty()) {
            heading = Float.NaN
            sensors.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)?.let {
                sensors.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
            }
        }
        listeners.addIfAbsent(listener)
    }

    override fun removeCompassListener(listener: CompassListener) {
        listeners.remove(listener)
        if (listeners.isEmpty()) sensors.unregisterListener(this)
    }

    override fun getLastHeading() = if (heading.isNaN()) 0f else heading

    override fun getLastAccuracySensorStatus() = accuracy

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
        listeners.forEach { it.onCompassChanged(heading) }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
        this.accuracy = accuracy
        listeners.forEach { it.onCompassAccuracyChange(accuracy) }
    }
}
