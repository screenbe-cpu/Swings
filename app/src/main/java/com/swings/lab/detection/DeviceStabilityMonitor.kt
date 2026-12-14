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
    private val gravitySensor: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_GRAVITY)
    private val accelSensor: Sensor? = if (gravitySensor == null) {
        sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    } else {
        null
    }
    private val gate = StabilityGate()
    private val lpGravity = FloatArray(3)
    private var hasGravitySample = false

    val hasGyroscope: Boolean = gyroscope != null

    @Volatile
    var currentSnapshot: StabilitySnapshot = StabilitySnapshot(
        isStable = !hasGyroscope,
        angularSpeed = 0f,
        stableProgress = if (hasGyroscope) 0f else 1f
    )
        private set

    @Volatile
    var currentTilt: TiltAngles = TiltAngles(rollDeg = 0f, pitchDeg = 0f, isLevel = true)
        private set

    fun start() {
        val gyro = gyroscope
        if (gyro == null) {
            currentSnapshot = StabilitySnapshot(isStable = true, angularSpeed = 0f, stableProgress = 1f)
        } else {
            gate.reset()
            currentSnapshot = StabilitySnapshot(isStable = false, angularSpeed = 0f, stableProgress = 0f)
            sensorManager.registerListener(this, gyro, SensorManager.SENSOR_DELAY_GAME)
        }

        hasGravitySample = false
        val grav = gravitySensor ?: accelSensor
        if (grav != null) {
            sensorManager.registerListener(this, grav, SensorManager.SENSOR_DELAY_UI)
        }
    }

    fun stop() {
        sensorManager.unregisterListener(this)
        gate.reset()
    }

    override fun onSensorChanged(event: SensorEvent) {
        when (event.sensor.type) {
            Sensor.TYPE_GYROSCOPE -> {
                if (event.values.size < 3) return
                val wx = event.values[0]
                val wy = event.values[1]
                val wz = event.values[2]
                val mag = sqrt(wx * wx + wy * wy + wz * wz)
                currentSnapshot = gate.update(mag, System.currentTimeMillis())
            }

            Sensor.TYPE_GRAVITY -> {
                if (event.values.size < 3) return
                currentTilt = TiltMath.computeTilt(event.values[0], event.values[1], event.values[2])
            }

            Sensor.TYPE_ACCELEROMETER -> {
                if (event.values.size < 3) return
                if (!hasGravitySample) {
                    hasGravitySample = true
                    lpGravity[0] = event.values[0]
                    lpGravity[1] = event.values[1]
                    lpGravity[2] = event.values[2]
                } else {
                    val alpha = 0.2f
                    lpGravity[0] = alpha * event.values[0] + (1f - alpha) * lpGravity[0]
                    lpGravity[1] = alpha * event.values[1] + (1f - alpha) * lpGravity[1]
                    lpGravity[2] = alpha * event.values[2] + (1f - alpha) * lpGravity[2]
                }
                currentTilt = TiltMath.computeTilt(lpGravity[0], lpGravity[1], lpGravity[2])
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}
