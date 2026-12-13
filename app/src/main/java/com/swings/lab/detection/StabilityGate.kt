package com.swings.lab.detection

data class StabilitySnapshot(
    val isStable: Boolean,
    val angularSpeed: Float,
    val stableProgress: Float
)

class StabilityGate(
    private val stableThresholdRadPerSec: Float = 0.22f,
    private val shakeSpikeThresholdRadPerSec: Float = 0.45f,
    private val requiredStillMs: Long = 900L,
    private val sustainedShakeMs: Long = 250L
) {
    private var isStable: Boolean = false
    private var stillStartMs: Long = -1L
    private var unstableStartMs: Long = -1L

    fun reset() {
        isStable = false
        stillStartMs = -1L
        unstableStartMs = -1L
    }

    fun update(angularSpeedRadPerSec: Float, timestampMs: Long): StabilitySnapshot {
        val speed = angularSpeedRadPerSec.coerceAtLeast(0f)

        if (isStable) {
            if (speed >= shakeSpikeThresholdRadPerSec) {
                isStable = false
                stillStartMs = -1L
                unstableStartMs = -1L
            } else if (speed > stableThresholdRadPerSec) {
                if (unstableStartMs < 0L) {
                    unstableStartMs = timestampMs
                } else if (timestampMs - unstableStartMs >= sustainedShakeMs) {
                    isStable = false
                    stillStartMs = -1L
                    unstableStartMs = -1L
                }
            } else {
                unstableStartMs = -1L
            }
        } else {
            if (speed < stableThresholdRadPerSec) {
                if (stillStartMs < 0L) {
                    stillStartMs = timestampMs
                } else if (timestampMs - stillStartMs >= requiredStillMs) {
                    isStable = true
                    unstableStartMs = -1L
                }
            } else {
                stillStartMs = -1L
            }
        }

        val progress = when {
            isStable -> 1f
            stillStartMs >= 0L -> ((timestampMs - stillStartMs).toFloat() / requiredStillMs.toFloat()).coerceIn(0f, 1f)
            else -> 0f
        }

        return StabilitySnapshot(
            isStable = isStable,
            angularSpeed = speed,
            stableProgress = progress
        )
    }
}
