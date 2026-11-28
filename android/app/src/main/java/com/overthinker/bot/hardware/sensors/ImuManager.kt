package com.overthinker.bot.hardware.sensors

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class Orientation(
    val pitch: Float = 0f,
    val roll: Float = 0f,
    val yaw: Float = 0f,
    val relativeYaw: Float = 0f,
    val timestampElapsedRealtimeNanos: Long = 0L
)

interface RelativeOrientationProvider {
    val orientation: StateFlow<Orientation>
    fun zeroRelativeYaw()
}

interface WheelEncoderFeedback {
    val leftTicks: Long
    val rightTicks: Long
    val timestampElapsedRealtimeNanos: Long
}

class ImuManager(context: Context) : SensorEventListener, RelativeOrientationProvider {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val rotationSensor = sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
    val isAvailable: Boolean
        get() = rotationSensor != null

    private val _orientation = MutableStateFlow(Orientation())
    override val orientation: StateFlow<Orientation> = _orientation.asStateFlow()
    private var yawOriginDegrees = 0f
    private var yawOriginEstablished = false

    @Synchronized
    override fun zeroRelativeYaw() {
        yawOriginDegrees = _orientation.value.yaw
        yawOriginEstablished = true
        _orientation.value = _orientation.value.copy(relativeYaw = 0f)
    }

    fun start() {
        rotationSensor?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_UI)
        }
    }

    fun stop() {
        sensorManager.unregisterListener(this)
    }

    override fun onSensorChanged(event: SensorEvent?) {
        if (event?.sensor?.type == Sensor.TYPE_ROTATION_VECTOR) {
            val rotationMatrix = FloatArray(9)
            SensorManager.getRotationMatrixFromVector(rotationMatrix, event.values)
            
            val orientationValues = FloatArray(3)
            SensorManager.getOrientation(rotationMatrix, orientationValues)
            
            // Values are in radians: 0: yaw, 1: pitch, 2: roll
            val yaw = Math.toDegrees(orientationValues[0].toDouble()).toFloat()
            if (!yawOriginEstablished) {
                yawOriginDegrees = yaw
                yawOriginEstablished = true
            }
            val relativeYaw = normalizeDegrees(yaw - yawOriginDegrees)
            _orientation.value = Orientation(
                yaw = yaw,
                pitch = Math.toDegrees(orientationValues[1].toDouble()).toFloat(),
                roll = Math.toDegrees(orientationValues[2].toDouble()).toFloat(),
                relativeYaw = relativeYaw,
                timestampElapsedRealtimeNanos = event.timestamp
            )
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
        // Not needed for now
    }

    private fun normalizeDegrees(degrees: Float): Float =
        ((degrees + 180f) % 360f + 360f) % 360f - 180f
}
