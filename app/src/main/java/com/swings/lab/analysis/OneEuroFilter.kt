package com.swings.lab.analysis

import com.swings.lab.detection.PoseFrame
import com.swings.lab.detection.PosePoint
import kotlin.math.PI
import kotlin.math.abs

/**
 * Casiez et al. (CHI 2012) 1-Euro adaptive low-pass filter.
 * Strongly suppresses stationary landmark shimmer at low velocity while
 * raising cutoff frequency proportionally to speed so fast swings track with minimal lag.
 */
class OneEuroFilter1D(
    private val minCutoff: Float = 1.0f,
    private val beta: Float = 0.08f,
    private val dCutoff: Float = 1.0f
) {
    private var initialized: Boolean = false
    private var xPrev: Float = 0f
    private var dxPrev: Float = 0f
    private var lastTimeMs: Long = 0L

    fun filter(value: Float, timestampMs: Long): Float {
        if (!initialized) {
            initialized = true
            xPrev = value
            dxPrev = 0f
            lastTimeMs = timestampMs
            return value
        }
        val dtSec = (timestampMs - lastTimeMs) / 1000f
        if (dtSec <= 0f || dtSec > 0.6f) {
            xPrev = value
            dxPrev = 0f
            lastTimeMs = timestampMs
            return value
        }

        val dx = (value - xPrev) / dtSec
        val aD = smoothingFactor(dtSec, dCutoff)
        val dxHat = aD * dx + (1f - aD) * dxPrev

        val cutoff = minCutoff + beta * abs(dxHat)
        val aX = smoothingFactor(dtSec, cutoff)
        val xHat = aX * value + (1f - aX) * xPrev

        xPrev = xHat
        dxPrev = dxHat
        lastTimeMs = timestampMs
        return xHat
    }

    fun reset() {
        initialized = false
        xPrev = 0f
        dxPrev = 0f
        lastTimeMs = 0L
    }

    private fun smoothingFactor(dtSec: Float, cutoffHz: Float): Float {
        val tau = 1f / (2f * PI.toFloat() * cutoffHz.coerceAtLeast(0.01f))
        return 1f / (1f + tau / dtSec)
    }
}

class OneEuroFilter2D(
    minCutoff: Float = 1.0f,
    beta: Float = 0.08f,
    dCutoff: Float = 1.0f
) {
    private val fx = OneEuroFilter1D(minCutoff, beta, dCutoff)
    private val fy = OneEuroFilter1D(minCutoff, beta, dCutoff)

    fun filter(x: Float, y: Float, timestampMs: Long): Pair<Float, Float> {
        return fx.filter(x, timestampMs) to fy.filter(y, timestampMs)
    }

    fun reset() {
        fx.reset()
        fy.reset()
    }
}

/**
 * Real-time per-joint stabilizer for live camera skeleton overlay.
 */
class LivePoseStabilizer {
    private val lShoulder = OneEuroFilter2D(minCutoff = 1.1f, beta = 0.12f)
    private val rShoulder = OneEuroFilter2D(minCutoff = 1.1f, beta = 0.12f)
    private val lHip = OneEuroFilter2D(minCutoff = 1.0f, beta = 0.10f)
    private val rHip = OneEuroFilter2D(minCutoff = 1.0f, beta = 0.10f)
    private val lElbow = OneEuroFilter2D(minCutoff = 1.6f, beta = 0.35f)
    private val rElbow = OneEuroFilter2D(minCutoff = 1.6f, beta = 0.35f)
    private val lWrist = OneEuroFilter2D(minCutoff = 1.8f, beta = 0.45f)
    private val rWrist = OneEuroFilter2D(minCutoff = 1.8f, beta = 0.45f)
    private val lKnee = OneEuroFilter2D(minCutoff = 0.9f, beta = 0.08f)
    private val rKnee = OneEuroFilter2D(minCutoff = 0.9f, beta = 0.08f)
    private val lAnkle = OneEuroFilter2D(minCutoff = 0.85f, beta = 0.06f)
    private val rAnkle = OneEuroFilter2D(minCutoff = 0.85f, beta = 0.06f)

    private var consecutiveNulls: Int = 0

    fun stabilize(frame: PoseFrame?): PoseFrame? {
        if (frame == null) {
            consecutiveNulls++
            if (consecutiveNulls >= 4) {
                reset()
            }
            return null
        }
        consecutiveNulls = 0
        val t = frame.timestampMs
        return PoseFrame(
            timestampMs = t,
            leftShoulder = filterJoint(frame.leftShoulder, lShoulder, t),
            rightShoulder = filterJoint(frame.rightShoulder, rShoulder, t),
            leftHip = filterJoint(frame.leftHip, lHip, t),
            rightHip = filterJoint(frame.rightHip, rHip, t),
            leftElbow = filterJoint(frame.leftElbow, lElbow, t),
            rightElbow = filterJoint(frame.rightElbow, rElbow, t),
            leftWrist = filterJoint(frame.leftWrist, lWrist, t),
            rightWrist = filterJoint(frame.rightWrist, rWrist, t),
            leftKnee = filterJoint(frame.leftKnee, lKnee, t),
            rightKnee = filterJoint(frame.rightKnee, rKnee, t),
            leftAnkle = filterJoint(frame.leftAnkle, lAnkle, t),
            rightAnkle = filterJoint(frame.rightAnkle, rAnkle, t)
        )
    }

    fun reset() {
        consecutiveNulls = 0
        lShoulder.reset()
        rShoulder.reset()
        lHip.reset()
        rHip.reset()
        lElbow.reset()
        rElbow.reset()
        lWrist.reset()
        rWrist.reset()
        lKnee.reset()
        rKnee.reset()
        lAnkle.reset()
        rAnkle.reset()
    }

    private fun filterJoint(pt: PosePoint?, filter: OneEuroFilter2D, t: Long): PosePoint? {
        if (pt == null || pt.confidence < 0.25f) {
            filter.reset()
            return null
        }
        val (fx, fy) = filter.filter(pt.x, pt.y, t)
        return PosePoint(x = fx, y = fy, confidence = pt.confidence)
    }
}
