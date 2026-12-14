package com.swings.lab.detection

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot

data class TiltAngles(
    val rollDeg: Float,
    val pitchDeg: Float,
    val isLevel: Boolean
)

object TiltMath {
    fun computeTilt(
        gx: Float,
        gy: Float,
        gz: Float,
        levelToleranceDeg: Float = 2.5f
    ): TiltAngles {
        val inPlane = hypot(gx.toDouble(), gy.toDouble()).toFloat()
        if (inPlane < 1.0f && abs(gz) < 1.0f) {
            return TiltAngles(0f, 0f, false)
        }
        val rollDeg = Math.toDegrees(atan2(gx.toDouble(), gy.toDouble())).toFloat()
        val pitchDeg = Math.toDegrees(atan2(gz.toDouble(), inPlane.toDouble())).toFloat()
        val isLevel = inPlane >= 2.0f && abs(rollDeg) <= levelToleranceDeg
        return TiltAngles(rollDeg = rollDeg, pitchDeg = pitchDeg, isLevel = isLevel)
    }
}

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
