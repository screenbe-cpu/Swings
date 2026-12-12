package com.swings.lab.detection

import kotlin.math.abs
import kotlin.math.sqrt

enum class SwingMotionState {
    IDLE,
    READY,
    SWING_IN_PROGRESS,
    COOLDOWN
}

data class SwingMotionEvent(
    val startMs: Long,
    val peakMs: Long,
    val endMs: Long,
    val peakEnergy: Float
)

data class MotionUpdate(
    val energy: Float,
    val state: SwingMotionState,
    val completedSwing: SwingMotionEvent?
)

class MotionAnalyzer(
    var swingThreshold: Float = 15f,
    var stillThreshold: Float = 6.0f,
    private val stillDurationMs: Long = 700L,
    private val minSwingDurationMs: Long = 220L,
    private val maxSwingDurationMs: Long = 2800L,
    private val quietExitMs: Long = 220L,
    private val cooldownMs: Long = 3000L
) {
    var state: SwingMotionState = SwingMotionState.IDLE
        private set

    private var stillStartMs: Long = -1L
    private var swingStartMs: Long = -1L
    private var swingPeakMs: Long = -1L
    private var swingPeakEnergy: Float = 0f
    private var quietAfterSwingStartMs: Long = -1L
    private var cooldownUntilMs: Long = -1L

    fun reset() {
        state = SwingMotionState.IDLE
        stillStartMs = -1L
        swingStartMs = -1L
        swingPeakMs = -1L
        swingPeakEnergy = 0f
        quietAfterSwingStartMs = -1L
        cooldownUntilMs = -1L
    }

    fun update(energy: Float, timestampMs: Long): MotionUpdate {
        var completed: SwingMotionEvent? = null

        when (state) {
            SwingMotionState.IDLE -> {
                if (energy <= stillThreshold) {
                    if (stillStartMs < 0L) {
                        stillStartMs = timestampMs
                    } else if (timestampMs - stillStartMs >= stillDurationMs) {
                        state = SwingMotionState.READY
                    }
                } else {
                    stillStartMs = -1L
                }
            }

            SwingMotionState.READY -> {
                if (energy >= swingThreshold) {
                    state = SwingMotionState.SWING_IN_PROGRESS
                    swingStartMs = timestampMs
                    swingPeakMs = timestampMs
                    swingPeakEnergy = energy
                    quietAfterSwingStartMs = -1L
                }
            }

            SwingMotionState.SWING_IN_PROGRESS -> {
                if (energy > swingPeakEnergy) {
                    swingPeakEnergy = energy
                    swingPeakMs = timestampMs
                }

                val elapsed = timestampMs - swingStartMs
                val exitLevel = swingThreshold * 0.65f
                if (energy < exitLevel) {
                    if (quietAfterSwingStartMs < 0L) {
                        quietAfterSwingStartMs = timestampMs
                    }
                } else {
                    quietAfterSwingStartMs = -1L
                }

                val settled = quietAfterSwingStartMs >= 0L && (timestampMs - quietAfterSwingStartMs) >= quietExitMs
                val timedOut = elapsed >= maxSwingDurationMs
                if (settled || timedOut) {
                    if (elapsed >= minSwingDurationMs) {
                        completed = SwingMotionEvent(
                            startMs = swingStartMs,
                            peakMs = swingPeakMs,
                            endMs = timestampMs,
                            peakEnergy = swingPeakEnergy
                        )
                        state = SwingMotionState.COOLDOWN
                        cooldownUntilMs = timestampMs + cooldownMs
                    } else {
                        reset()
                    }
                }
            }

            SwingMotionState.COOLDOWN -> {
                if (timestampMs >= cooldownUntilMs) {
                    reset()
                }
            }
        }

        return MotionUpdate(
            energy = energy,
            state = state,
            completedSwing = completed
        )
    }

    companion object {
        private const val PIXEL_NOISE_GATE = 10

        fun computeFrameDiffScore(prevGray: ByteArray, currGray: ByteArray): Float {
            if (prevGray.isEmpty() || prevGray.size != currGray.size) return 0f
            var activeCount = 0
            var activeExcessSum = 0L
            for (i in prevGray.indices) {
                val p = prevGray[i].toInt() and 0xFF
                val c = currGray[i].toInt() and 0xFF
                val diff = abs(c - p)
                if (diff > PIXEL_NOISE_GATE) {
                    activeCount++
                    activeExcessSum += (diff - PIXEL_NOISE_GATE)
                }
            }
            if (activeCount == 0) return 0f
            val activeRatio = activeCount.toDouble() / prevGray.size.toDouble()
            val avgActiveExcess = activeExcessSum.toDouble() / activeCount.toDouble()
            return (sqrt(activeRatio) * avgActiveExcess * 3.2).toFloat().coerceIn(0f, 100f)
        }

        fun extractCenterGrayscale(pixels: IntArray, width: Int, height: Int): ByteArray {
            if (width <= 0 || height <= 0 || pixels.size < width * height) return ByteArray(0)
            val xStart = (width * 0.15f).toInt()
            val xEnd = (width * 0.85f).toInt()
            val yStart = (height * 0.10f).toInt()
            val yEnd = (height * 0.90f).toInt()

            val roiW = (xEnd - xStart).coerceAtLeast(1)
            val roiH = (yEnd - yStart).coerceAtLeast(1)
            val out = ByteArray(roiW * roiH)
            var outIdx = 0

            for (y in yStart until yEnd) {
                val rowOffset = y * width
                for (x in xStart until xEnd) {
                    val argb = pixels[rowOffset + x]
                    val r = (argb ushr 16) and 0xFF
                    val g = (argb ushr 8) and 0xFF
                    val b = argb and 0xFF
                    val luma = (r * 77 + g * 150 + b * 29) ushr 8
                    out[outIdx++] = luma.toByte()
                }
            }
            return out
        }
    }
}
