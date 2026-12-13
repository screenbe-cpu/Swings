package com.swings.lab.detection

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
    SWING_ACTIVE,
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
    var swingTriggerSpeed: Float = 3.2f,
    private val addressSpeedLimit: Float = 1.25f,
    private val addressHoldMs: Long = 500L,
    private val minSwingDurationMs: Long = 280L,
    private val maxSwingDurationMs: Long = 2800L,
    private val finishHoldMs: Long = 260L,
    private val minExcursionTorso: Float = 0.70f,
    private val cooldownMs: Long = 2800L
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
        swingStartMs = -1L
        swingPeakMs = -1L
        swingPeakSpeed = 0f
        swingMaxExcursion = 0f
        quietFinishStartMs = -1L
        cooldownUntilMs = -1L
    }

    fun update(frame: PoseFrame?): PoseUpdate {
        val nowMs = frame?.timestampMs ?: System.currentTimeMillis()
        val normalized = frame?.let { extractNormalizedHands(it) }

        if (normalized == null) {
            missingFrames++
            if (missingFrames >= 4) {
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
                // Address: hands positioned below chest (relY >= 0.30) and held calm
                if (smoothRelY >= 0.30f && handSpeed <= addressSpeedLimit) {
                    if (addressStillStartMs < 0L) {
                        addressStillStartMs = nowMs
                    } else if (nowMs - addressStillStartMs >= addressHoldMs) {
                        state = PoseSwingState.ADDRESS_READY
                        addressRelX = smoothRelX
                        addressRelY = smoothRelY
                    }
                } else {
                    addressStillStartMs = -1L
                }
            }

            PoseSwingState.ADDRESS_READY -> {
                val excursion = hypot(smoothRelX - addressRelX, smoothRelY - addressRelY)
                val speedStart = maxOf(1.6f, swingTriggerSpeed * 0.55f)
                if (handSpeed >= speedStart || excursion >= 0.45f) {
                    state = PoseSwingState.SWING_ACTIVE
                    swingStartMs = nowMs
                    swingPeakMs = nowMs
                    swingPeakSpeed = handSpeed
                    swingMaxExcursion = excursion
                    quietFinishStartMs = -1L
                } else if (smoothRelY < 0.15f && handSpeed <= addressSpeedLimit) {
                    // User stood upright out of address stance
                    state = PoseSwingState.TRACKING
                    addressStillStartMs = -1L
                } else if (handSpeed <= addressSpeedLimit * 0.6f) {
                    // Gently adapt address anchor to minor waggle/posture shifts
                    addressRelX = 0.9f * addressRelX + 0.1f * smoothRelX
                    addressRelY = 0.9f * addressRelY + 0.1f * smoothRelY
                }
            }

            PoseSwingState.SWING_ACTIVE -> {
                if (handSpeed > swingPeakSpeed) {
                    swingPeakSpeed = handSpeed
                    swingPeakMs = nowMs
                }
                val excursion = hypot(smoothRelX - addressRelX, smoothRelY - addressRelY)
                if (excursion > swingMaxExcursion) {
                    swingMaxExcursion = excursion
                }

                val elapsed = nowMs - swingStartMs
                val finishThreshold = swingTriggerSpeed * 0.42f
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
                    if (elapsed >= minSwingDurationMs &&
                        swingPeakSpeed >= swingTriggerSpeed &&
                        swingMaxExcursion >= minExcursionTorso
                    ) {
                        completed = PoseSwingEvent(
                            startMs = swingStartMs,
                            peakMs = swingPeakMs,
                            endMs = nowMs,
                            peakHandSpeed = swingPeakSpeed,
                            maxExcursion = swingMaxExcursion
                        )
                        state = PoseSwingState.COOLDOWN
                        cooldownUntilMs = nowMs + cooldownMs
                    } else {
                        state = PoseSwingState.TRACKING
                        addressStillStartMs = -1L
                    }
                }
            }

            PoseSwingState.COOLDOWN -> {
                if (nowMs >= cooldownUntilMs) {
                    state = PoseSwingState.TRACKING
                    addressStillStartMs = -1L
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

    private fun extractNormalizedHands(frame: PoseFrame): Pair<Float, Float>? {
        val shoulder = averagePoints(frame.leftShoulder, frame.rightShoulder, 0.35f) ?: return null
        val hip = averagePoints(frame.leftHip, frame.rightHip, 0.35f) ?: return null
        val wrist = averagePoints(frame.leftWrist, frame.rightWrist, 0.30f) ?: return null

        val torsoHeight = hypot(hip.first - shoulder.first, hip.second - shoulder.second)
        if (torsoHeight < 0.06f) return null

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
