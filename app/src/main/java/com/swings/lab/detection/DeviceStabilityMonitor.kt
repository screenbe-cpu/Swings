package com.swings.lab.detection

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlin.math.sqrt

class DeviceStabilityMonitor(context: Context) : SensorEventListener {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val gyroscope: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    private val gate = StabilityGate()

    val hasGyroscope: Boolean = gyroscope != null

    @Volatile
    var currentSnapshot: StabilitySnapshot = StabilitySnapshot(
        isStable = !hasGyroscope,
        angularSpeed = 0f,
        stableProgress = if (hasGyroscope) 0f else 1f
    )
        private set

    fun start() {
        val sensor = gyroscope
        if (sensor == null) {
            currentSnapshot = StabilitySnapshot(isStable = true, angularSpeed = 0f, stableProgress = 1f)
            return
        }
        gate.reset()
        currentSnapshot = StabilitySnapshot(isStable = false, angularSpeed = 0f, stableProgress = 0f)
        sensorManager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_GAME)
    }

    fun stop() {
        if (gyroscope != null) {
            sensorManager.unregisterListener(this)
        }
        gate.reset()
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type != Sensor.TYPE_GYROSCOPE || event.values.size < 3) return
        val wx = event.values[0]
        val wy = event.values[1]
        val wz = event.values[2]
        val mag = sqrt(wx * wx + wy * wy + wz * wz)
        currentSnapshot = gate.update(mag, System.currentTimeMillis())
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}
