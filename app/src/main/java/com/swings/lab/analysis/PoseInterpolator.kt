package com.swings.lab.analysis

import com.swings.lab.detection.PoseFrame
import com.swings.lab.detection.PosePoint

object PoseInterpolator {

    fun interpolateAt(
        frames: List<TimedPoseFrame>,
        timeMs: Long,
        maxGapMs: Long = 900L,
        edgeHoldMs: Long = 450L
    ): PoseFrame? {
        if (frames.isEmpty()) return null

        if (timeMs <= frames.first().videoTimeMs) {
            return if ((frames.first().videoTimeMs - timeMs) <= edgeHoldMs) {
                frames.first().frame
            } else {
                null
            }
        }
        if (timeMs >= frames.last().videoTimeMs) {
            return if ((timeMs - frames.last().videoTimeMs) <= edgeHoldMs) {
                frames.last().frame
            } else {
                null
            }
        }

        // Binary search for largest index with videoTimeMs <= timeMs
        var lo = 0
        var hi = frames.size - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val midT = frames[mid].videoTimeMs
            when {
                midT < timeMs -> lo = mid + 1
                midT > timeMs -> hi = mid - 1
                else -> return frames[mid].frame
            }
        }

        val before = frames[hi]
        val after = frames[lo]
        val span = after.videoTimeMs - before.videoTimeMs
        if (span <= 0L) return before.frame

        if (span > maxGapMs) {
            val distBefore = timeMs - before.videoTimeMs
            val distAfter = after.videoTimeMs - timeMs
            return when {
                distBefore <= edgeHoldMs && distBefore <= distAfter -> before.frame
                distAfter <= edgeHoldMs -> after.frame
                else -> null
            }
        }

        val alpha = ((timeMs - before.videoTimeMs).toFloat() / span.toFloat()).coerceIn(0f, 1f)
        val a = before.frame
        val b = after.frame
        return PoseFrame(
            timestampMs = timeMs,
            leftShoulder = lerpPoint(a.leftShoulder, b.leftShoulder, alpha),
            rightShoulder = lerpPoint(a.rightShoulder, b.rightShoulder, alpha),
            leftHip = lerpPoint(a.leftHip, b.leftHip, alpha),
            rightHip = lerpPoint(a.rightHip, b.rightHip, alpha),
            leftElbow = lerpPoint(a.leftElbow, b.leftElbow, alpha),
            rightElbow = lerpPoint(a.rightElbow, b.rightElbow, alpha),
            leftWrist = lerpPoint(a.leftWrist, b.leftWrist, alpha),
            rightWrist = lerpPoint(a.rightWrist, b.rightWrist, alpha),
            leftKnee = lerpPoint(a.leftKnee, b.leftKnee, alpha),
            rightKnee = lerpPoint(a.rightKnee, b.rightKnee, alpha),
            leftAnkle = lerpPoint(a.leftAnkle, b.leftAnkle, alpha),
            rightAnkle = lerpPoint(a.rightAnkle, b.rightAnkle, alpha)
        )
    }

    private fun lerpPoint(p1: PosePoint?, p2: PosePoint?, alpha: Float): PosePoint? {
        return when {
            p1 != null && p2 != null -> PosePoint(
                x = p1.x + (p2.x - p1.x) * alpha,
                y = p1.y + (p2.y - p1.y) * alpha,
                confidence = p1.confidence + (p2.confidence - p1.confidence) * alpha
            )
            p1 != null && alpha < 0.5f -> p1
            p2 != null && alpha >= 0.5f -> p2
            else -> null
        }
    }
}
