package com.swings.lab.detection

import kotlin.math.abs
import kotlin.math.hypot

data class PosePoint(
    val x: Float,
    val y: Float,
    val confidence: Float
)

data class PoseFrame(
    val timestampMs: Long,
    val leftShoulder: PosePoint? = null,
    val rightShoulder: PosePoint? = null,
    val leftHip: PosePoint? = null,
    val rightHip: PosePoint? = null,
    val leftElbow: PosePoint? = null,
    val rightElbow: PosePoint? = null,
    val leftWrist: PosePoint? = null,
    val rightWrist: PosePoint? = null,
    val leftKnee: PosePoint? = null,
    val rightKnee: PosePoint? = null,
    val leftAnkle: PosePoint? = null,
    val rightAnkle: PosePoint? = null
)

enum class PoseSwingState {
    NO_PERSON,
    TRACKING,
    ADDRESS_READY,
    BACKSWING,
    DOWNSWING,
    COOLDOWN
}

data class PoseSwingEvent(
    val startMs: Long,
    val peakMs: Long,
    val endMs: Long,
    val peakHandSpeed: Float,
    val maxExcursion: Float
)

data class PoseUpdate(
    val state: PoseSwingState,
    val handSpeedScore: Float,
    val completedSwing: PoseSwingEvent?,
    val hasPerson: Boolean
)

class PoseSwingAnalyzer(
    var swingTriggerSpeed: Float = 2.6f,
    private val addressSpeedLimit: Float = 1.25f,
    private val addressHoldMs: Long = 500L,
    private val minSwingDurationMs: Long = 350L,
    private val maxSwingDurationMs: Long = 6000L,
    private val finishHoldMs: Long = 550L,
    private val topPauseTimeoutMs: Long = 2200L,
    private val chipFinishHoldMs: Long = 900L,
    private val minExcursionTorso: Float = 0.70f,
    private val cooldownMs: Long = 2800L,
    private val allowLooseFallback: Boolean = false
) {
    var state: PoseSwingState = PoseSwingState.NO_PERSON
        private set

    private var hasPrevSample: Boolean = false
    private var smoothRelX: Float = 0f
    private var smoothRelY: Float = 0f
    private var prevTimestampMs: Long = 0L
    private var missingFrames: Int = 0

    private var addressStillStartMs: Long = -1L
    private var addressRelX: Float = 0f
    private var addressRelY: Float = 0f

    private var swingStartMs: Long = -1L
    private var swingPeakMs: Long = -1L
    private var swingPeakSpeed: Float = 0f
    private var swingMaxExcursion: Float = 0f
    private var minRelYDuringSwing: Float = Float.MAX_VALUE
    private var topRelX: Float = 0f
    private var addressNoiseFrames: Int = 0
    private var topQuietStartMs: Long = -1L
    private var quietFinishStartMs: Long = -1L
    private var cooldownUntilMs: Long = -1L

    fun reset() {
        state = PoseSwingState.NO_PERSON
        hasPrevSample = false
        smoothRelX = 0f
        smoothRelY = 0f
        prevTimestampMs = 0L
        missingFrames = 0
        addressStillStartMs = -1L
        addressNoiseFrames = 0
        swingStartMs = -1L
        swingPeakMs = -1L
        swingPeakSpeed = 0f
        swingMaxExcursion = 0f
        minRelYDuringSwing = Float.MAX_VALUE
        topRelX = 0f
        topQuietStartMs = -1L
        quietFinishStartMs = -1L
        cooldownUntilMs = -1L
    }

    fun flush(endTimestampMs: Long = prevTimestampMs): PoseSwingEvent? {
        if (state == PoseSwingState.DOWNSWING && swingStartMs >= 0L) {
            val elapsed = (endTimestampMs - swingStartMs).coerceAtLeast(0L)
            return tryCompleteSwing(endTimestampMs, elapsed, fromDownswing = true)
        }
        return null
    }

    fun update(frame: PoseFrame?): PoseUpdate {
        val nowMs = frame?.timestampMs ?: System.currentTimeMillis()
        val normalized = frame?.let { extractNormalizedHands(it, allowLooseFallback) }

        if (normalized == null) {
            missingFrames++
            if (missingFrames >= 4) {
                val panElapsed = (nowMs - swingStartMs).coerceAtLeast(0L)
                val canSalvage = state == PoseSwingState.DOWNSWING ||
                    (state == PoseSwingState.BACKSWING &&
                        (addressRelY - minRelYDuringSwing) >= 0.28f &&
                        abs(smoothRelX - topRelX) >= 0.45f)
                if (canSalvage && swingStartMs >= 0L) {
                    val saved = tryCompleteSwing(nowMs, panElapsed, fromDownswing = true)
                    if (saved != null) {
                        return PoseUpdate(
                            state = state,
                            handSpeedScore = 0f,
                            completedSwing = saved,
                            hasPerson = false
                        )
                    }
                }
                reset()
            }
            return PoseUpdate(
                state = state,
                handSpeedScore = 0f,
                completedSwing = null,
                hasPerson = false
            )
        }
        missingFrames = 0

        val rawX = normalized.first
        val rawY = normalized.second

        if (!hasPrevSample) {
            hasPrevSample = true
            smoothRelX = rawX
            smoothRelY = rawY
            prevTimestampMs = nowMs
            if (state == PoseSwingState.NO_PERSON) {
                state = PoseSwingState.TRACKING
            }
            return PoseUpdate(state = state, handSpeedScore = 0f, completedSwing = null, hasPerson = true)
        }

        val dtSec = ((nowMs - prevTimestampMs) / 1000f).coerceIn(0.02f, 0.5f)
        val nextX = 0.65f * rawX + 0.35f * smoothRelX
        val nextY = 0.65f * rawY + 0.35f * smoothRelY
        val handSpeed = hypot(nextX - smoothRelX, nextY - smoothRelY) / dtSec

        smoothRelX = nextX
        smoothRelY = nextY
        prevTimestampMs = nowMs

        val speedScore = (handSpeed * 12f).coerceIn(0f, 100f)
        var completed: PoseSwingEvent? = null

        when (state) {
            PoseSwingState.NO_PERSON -> {
                state = PoseSwingState.TRACKING
                addressStillStartMs = -1L
            }

            PoseSwingState.TRACKING -> {
                if (smoothRelY >= 0.25f && handSpeed <= addressSpeedLimit) {
                    addressNoiseFrames = 0
                    if (addressStillStartMs < 0L) {
                        addressStillStartMs = nowMs
                    } else if (nowMs - addressStillStartMs >= addressHoldMs) {
                        state = PoseSwingState.ADDRESS_READY
                        addressRelX = smoothRelX
                        addressRelY = smoothRelY
                    }
                } else if (smoothRelY >= 0.25f &&
                    handSpeed <= addressSpeedLimit * 1.5f &&
                    addressStillStartMs >= 0L &&
                    addressNoiseFrames < 1
                ) {
                    addressNoiseFrames++
                } else {
                    addressStillStartMs = -1L
                    addressNoiseFrames = 0
                }
            }

            PoseSwingState.ADDRESS_READY -> {
                val excursion = hypot(smoothRelX - addressRelX, smoothRelY - addressRelY)
                val speedStart = maxOf(1.4f, swingTriggerSpeed * 0.50f)
                if (handSpeed >= speedStart || excursion >= 0.40f) {
                    state = PoseSwingState.BACKSWING
                    swingStartMs = nowMs
                    swingPeakMs = nowMs
                    swingPeakSpeed = handSpeed
                    swingMaxExcursion = excursion
                    minRelYDuringSwing = smoothRelY
                    topRelX = smoothRelX
                    topQuietStartMs = -1L
                    quietFinishStartMs = -1L
                } else if (smoothRelY < 0.15f && handSpeed <= addressSpeedLimit) {
                    state = PoseSwingState.TRACKING
                    addressStillStartMs = -1L
                    addressNoiseFrames = 0
                } else if (handSpeed <= addressSpeedLimit * 0.6f) {
                    addressRelX = 0.9f * addressRelX + 0.1f * smoothRelX
                    addressRelY = 0.9f * addressRelY + 0.1f * smoothRelY
                }
            }

            PoseSwingState.BACKSWING -> {
                if (handSpeed > swingPeakSpeed) {
                    swingPeakSpeed = handSpeed
                    swingPeakMs = nowMs
                }
                val excursion = hypot(smoothRelX - addressRelX, smoothRelY - addressRelY)
                if (excursion > swingMaxExcursion) {
                    swingMaxExcursion = excursion
                }
                if (smoothRelY < minRelYDuringSwing) {
                    minRelYDuringSwing = smoothRelY
                    topRelX = smoothRelX
                }

                val elapsed = nowMs - swingStartMs
                val reachedTop = (addressRelY - minRelYDuringSwing) >= 0.28f
                val downswingDrop = smoothRelY - minRelYDuringSwing
                val quietThreshold = swingTriggerSpeed * 0.40f
                val crossBodyReversal = abs(smoothRelX - topRelX) >= 0.55f && swingPeakSpeed >= swingTriggerSpeed * 0.70f

                if (reachedTop && (downswingDrop >= 0.18f || crossBodyReversal)) {
                    // Golfer reversed from top of backswing into downswing
                    state = PoseSwingState.DOWNSWING
                    quietFinishStartMs = -1L
                    topQuietStartMs = -1L
                } else if (elapsed >= maxSwingDurationMs) {
                    state = PoseSwingState.TRACKING
                    addressStillStartMs = -1L
                    addressNoiseFrames = 0
                } else if (handSpeed < quietThreshold) {
                    if (topQuietStartMs < 0L) {
                        topQuietStartMs = nowMs
                    }
                    val quietElapsed = nowMs - topQuietStartMs
                    if (reachedTop) {
                        // Allow intentional pauses at top up to topPauseTimeoutMs
                        if (quietElapsed >= topPauseTimeoutMs) {
                            state = PoseSwingState.TRACKING
                            addressStillStartMs = -1L
                            addressNoiseFrames = 0
                        }
                    } else if (quietElapsed >= chipFinishHoldMs) {
                        // Short chip/pitch shot that never raised hands high
                        completed = tryCompleteSwing(nowMs, elapsed, fromDownswing = false)
                    }
                } else {
                    topQuietStartMs = -1L
                }
            }

            PoseSwingState.DOWNSWING -> {
                if (handSpeed > swingPeakSpeed) {
                    swingPeakSpeed = handSpeed
                    swingPeakMs = nowMs
                }
                val excursion = hypot(smoothRelX - addressRelX, smoothRelY - addressRelY)
                if (excursion > swingMaxExcursion) {
                    swingMaxExcursion = excursion
                }

                val elapsed = nowMs - swingStartMs
                val finishThreshold = swingTriggerSpeed * 0.40f
                if (handSpeed < finishThreshold) {
                    if (quietFinishStartMs < 0L) {
                        quietFinishStartMs = nowMs
                    }
                } else {
                    quietFinishStartMs = -1L
                }

                val finished = quietFinishStartMs >= 0L && (nowMs - quietFinishStartMs) >= finishHoldMs
                val timedOut = elapsed >= maxSwingDurationMs
                if (finished || timedOut) {
                    completed = tryCompleteSwing(nowMs, elapsed, fromDownswing = true)
                }
            }

            PoseSwingState.COOLDOWN -> {
                if (nowMs >= cooldownUntilMs) {
                    state = PoseSwingState.TRACKING
                    addressStillStartMs = -1L
                    addressNoiseFrames = 0
                }
            }
        }

        return PoseUpdate(
            state = state,
            handSpeedScore = speedScore,
            completedSwing = completed,
            hasPerson = true
        )
    }

    private fun tryCompleteSwing(nowMs: Long, elapsed: Long, fromDownswing: Boolean): PoseSwingEvent? {
        val fullSlowArc = fromDownswing &&
            swingMaxExcursion >= 1.0f &&
            swingPeakSpeed >= swingTriggerSpeed * 0.55f
        val speedMet = swingPeakSpeed >= swingTriggerSpeed || fullSlowArc
        return if (elapsed >= minSwingDurationMs &&
            speedMet &&
            swingMaxExcursion >= minExcursionTorso
        ) {
            state = PoseSwingState.COOLDOWN
            cooldownUntilMs = nowMs + cooldownMs
            PoseSwingEvent(
                startMs = swingStartMs,
                peakMs = swingPeakMs,
                endMs = nowMs,
                peakHandSpeed = swingPeakSpeed,
                maxExcursion = swingMaxExcursion
            )
        } else {
            state = PoseSwingState.TRACKING
            addressStillStartMs = -1L
            addressNoiseFrames = 0
            null
        }
    }

    companion object {
        fun extractNormalizedHands(
            frame: PoseFrame,
            allowLooseFallback: Boolean = false
        ): Pair<Float, Float>? {
            val shoulder = averagePoints(frame.leftShoulder, frame.rightShoulder, 0.35f)
                ?: (if (allowLooseFallback) averagePoints(frame.leftShoulder, frame.rightShoulder, 0.18f) else null)
                ?: return null
            val hip = averagePoints(frame.leftHip, frame.rightHip, 0.35f)
                ?: (if (allowLooseFallback) averagePoints(frame.leftHip, frame.rightHip, 0.18f) else null)
                ?: return null
            val wrist = averagePoints(frame.leftWrist, frame.rightWrist, 0.30f)
                ?: (if (allowLooseFallback) {
                    averagePoints(frame.leftWrist, frame.rightWrist, 0.14f)
                        ?: averagePoints(frame.leftElbow, frame.rightElbow, 0.22f)
                } else {
                    null
                })
                ?: return null

            val torsoHeight = hypot(hip.first - shoulder.first, hip.second - shoulder.second)
            if (torsoHeight < 0.025f) return null

            val relX = (wrist.first - shoulder.first) / torsoHeight
            val relY = (wrist.second - shoulder.second) / torsoHeight
            return relX to relY
        }

        private fun averagePoints(a: PosePoint?, b: PosePoint?, minConf: Float): Pair<Float, Float>? {
            val validA = a != null && a.confidence >= minConf
            val validB = b != null && b.confidence >= minConf
            return when {
                validA && validB -> ((a!!.x + b!!.x) * 0.5f) to ((a.y + b.y) * 0.5f)
                validA -> a!!.x to a.y
                validB -> b!!.x to b.y
                else -> null
            }
        }
    }
}
