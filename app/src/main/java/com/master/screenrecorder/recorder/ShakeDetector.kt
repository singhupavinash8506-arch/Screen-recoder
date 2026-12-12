package com.master.screenrecorder.recorder

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.SystemClock
import com.master.screenrecorder.settings.AppSettings
import kotlin.math.sqrt

/** Two firm shakes within one second -> [onShake]. Accelerometer only; needs no permission. */
class ShakeDetector(
    context: Context,
    sensitivity: String,
    private val handler: Handler,
    private val onShake: () -> Unit
) : SensorEventListener {

    private val sm = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val threshold = when (sensitivity) {
        AppSettings.SENS_HIGH -> 2.0f
        AppSettings.SENS_LOW -> 3.0f
        else -> 2.5f
    }
    private var armedAt = 0L
    private var firstShakeAt = 0L
    private var lastPeakAt = 0L
    private var fired = false

    /** @return false when the phone has no accelerometer. */
    fun start(): Boolean {
        val accel = sm?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return false
        // Ignore the first 2 s so the motion of putting the phone down does not stop the recording.
        armedAt = SystemClock.elapsedRealtime() + 2_000L
        return sm.registerListener(this, accel, SensorManager.SENSOR_DELAY_UI, handler)
    }

    fun stop() {
        sm?.unregisterListener(this)
    }

    override fun onSensorChanged(event: SensorEvent) {
        val now = SystemClock.elapsedRealtime()
        if (fired || now < armedAt) return
        val x = event.values[0] / SensorManager.GRAVITY_EARTH
        val y = event.values[1] / SensorManager.GRAVITY_EARTH
        val z = event.values[2] / SensorManager.GRAVITY_EARTH
        val g = sqrt(x * x + y * y + z * z)
        if (g < threshold || now - lastPeakAt < 250L) return
        lastPeakAt = now
        if (firstShakeAt == 0L || now - firstShakeAt > 1_000L) {
            firstShakeAt = now
        } else {
            fired = true
            onShake()
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}
