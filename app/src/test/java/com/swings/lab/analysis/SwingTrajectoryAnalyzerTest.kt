package com.swings.lab.analysis

import com.swings.lab.detection.PoseFrame
import com.swings.lab.detection.PosePoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SwingTrajectoryAnalyzerTest {

    private fun makeTimedPose(tMs: Long, relX: Float, relY: Float): TimedPoseFrame {
        val sx = 0.50f
        val sy = 0.35f
        val torso = 0.16f
        return TimedPoseFrame(
            videoTimeMs = tMs,
            frame = PoseFrame(
                timestampMs = tMs,
                leftShoulder = PosePoint(sx - 0.04f, sy, 0.95f),
                rightShoulder = PosePoint(sx + 0.04f, sy, 0.95f),
                leftHip = PosePoint(sx - 0.03f, sy + torso, 0.95f),
                rightHip = PosePoint(sx + 0.03f, sy + torso, 0.95f),
                leftWrist = PosePoint(sx + relX * torso, sy + relY * torso, 0.95f),
                rightWrist = PosePoint(sx + relX * torso, sy + relY * torso, 0.95f)
            )
        )
    }

    @Test
    fun `infers slow-motion multiplier from filename`() {
        assertEquals(8.0, SwingTrajectoryAnalyzer.inferSlowFactorFromName("SHOT_20261214_240fps_slow.mp4"), 0.01)
        assertEquals(4.0, SwingTrajectoryAnalyzer.inferSlowFactorFromName("PRACTICE_20261214_120fps_slow.mp4"), 0.01)
        assertEquals(1.0, SwingTrajectoryAnalyzer.inferSlowFactorFromName("youtube_dtl_swing.mp4"), 0.01)
    }

    @Test
    fun `analyzes 4x slow-mo swing with tempo ratio and colored wrist trail`() {
        val frames = mutableListOf<TimedPoseFrame>()
        var t = 0L
        repeat(8) {
            frames.add(makeTimedPose(t, 0f, 0.90f))
            t += 400L // 100ms real-time per step
        }
        // Slow-mo backswing (2400ms video = 600ms real)
        for ((wx, wy) in listOf(-0.25f to 0.72f, -0.50f to 0.45f, -0.70f to 0.10f, -0.82f to -0.35f)) {
            frames.add(makeTimedPose(t, wx, wy))
            t += 600L
        }
        // Downswing + follow-through (1280ms video = 320ms real)
        for ((wx, wy) in listOf(-0.45f to 0.35f, 0.15f to 0.80f, 0.65f to 0.10f, 0.85f to -0.30f)) {
            frames.add(makeTimedPose(t, wx, wy))
            t += 320L
        }
        repeat(10) {
            frames.add(makeTimedPose(t, 0.85f, -0.30f))
            t += 400L
        }

        val result = SwingTrajectoryAnalyzer.analyze(
            frames = frames,
            durationMs = t,
            slowFactor = 4.0
        )

        assertEquals(1, result.swings.size)
        val seg = result.swings.first()
        assertTrue("Expected backswing > downswing, got ${seg.backswingSec} vs ${seg.downswingSec}", seg.backswingSec > seg.downswingSec)
        assertTrue("Expected tempo ratio > 1.2, got ${seg.tempoRatio}", seg.tempoRatio > 1.2)
        assertTrue(result.trail.any { it.phase == TrailPhase.BACKSWING })
        assertTrue(result.trail.any { it.phase == TrailPhase.DOWNSWING })
    }

    @Test
    fun `segments multiple swings from a longer 1x video`() {
        val frames = mutableListOf<TimedPoseFrame>()
        var t = 0L

        fun appendSwing() {
            repeat(8) {
                frames.add(makeTimedPose(t, 0f, 0.90f))
                t += 100L
            }
            for ((wx, wy) in listOf(-0.35f to 0.65f, -0.65f to 0.15f, -0.80f to -0.35f)) {
                frames.add(makeTimedPose(t, wx, wy))
                t += 120L
            }
            for ((wx, wy) in listOf(-0.45f to 0.35f, 0.15f to 0.80f, 0.65f to 0.10f, 0.85f to -0.30f)) {
                frames.add(makeTimedPose(t, wx, wy))
                t += 80L
            }
            repeat(9) {
                frames.add(makeTimedPose(t, 0.85f, -0.30f))
                t += 100L
            }
        }

        appendSwing()
        // Wait 3.2s between swings so cooldown expires
        repeat(32) {
            frames.add(makeTimedPose(t, 0f, 0.90f))
            t += 100L
        }
        appendSwing()

        val result = SwingTrajectoryAnalyzer.analyze(frames, durationMs = t, slowFactor = 1.0)
        assertEquals(2, result.swings.size)
        assertTrue(result.swings[1].videoStartMs > result.swings[0].videoEndMs)
    }

    @Test
    fun `detects post-zoom swing starting immediately without static address hold`() {
        val frames = mutableListOf<TimedPoseFrame>()
        var t = 0L
        // Shaky/zoom frames instead of calm address
        for ((wx, wy) in listOf(0.0f to 0.90f, -0.30f to 0.72f, 0.12f to 0.96f)) {
            frames.add(makeTimedPose(t, wx, wy))
            t += 90L
        }
        for ((wx, wy) in listOf(-0.35f to 0.65f, -0.65f to 0.15f, -0.80f to -0.35f)) {
            frames.add(makeTimedPose(t, wx, wy))
            t += 100L
        }
        for ((wx, wy) in listOf(-0.45f to 0.35f, 0.15f to 0.80f, 0.65f to 0.10f, 0.85f to -0.30f)) {
            frames.add(makeTimedPose(t, wx, wy))
            t += 80L
        }
        repeat(4) {
            frames.add(makeTimedPose(t, 0.85f, -0.30f))
            t += 100L
        }

        val result = SwingTrajectoryAnalyzer.analyze(frames, durationMs = t, slowFactor = 1.0)
        assertEquals(1, result.swings.size)
    }

    @Test
    fun `detects unlabeled 4x slow-motion clip via peak-arc fallback when slowFactor is 1_0`() {
        val frames = mutableListOf<TimedPoseFrame>()
        var t = 0L
        repeat(6) {
            frames.add(makeTimedPose(t, 0f, 0.90f))
            t += 300L
        }
        for (i in 1..10) {
            val f = i / 10f
            frames.add(makeTimedPose(t, -0.85f * f, 0.90f - 1.35f * f))
            t += 300L
        }
        for (i in 1..8) {
            val f = i / 8f
            val rx = -0.85f + 1.70f * f
            val ry = -0.45f + 1.30f * kotlin.math.sin(Math.PI * f).toFloat()
            frames.add(makeTimedPose(t, rx, ry))
            t += 300L
        }
        repeat(6) {
            frames.add(makeTimedPose(t, 0.85f, -0.35f))
            t += 300L
        }

        val result = SwingTrajectoryAnalyzer.analyze(frames, durationMs = t, slowFactor = 1.0)
        assertEquals(1, result.swings.size)
        assertTrue(result.trail.any { it.phase == TrailPhase.DOWNSWING })
    }

    @Test
    fun `does not falsely detect swing in standing or waggling clip`() {
        val frames = mutableListOf<TimedPoseFrame>()
        var t = 0L
        for (i in 0 until 40) {
            val rx = if (i % 4 == 0) -0.12f else 0.12f
            val ry = if (i % 3 == 0) 0.82f else 0.92f
            frames.add(makeTimedPose(t, rx, ry))
            t += 100L
        }

        val result = SwingTrajectoryAnalyzer.analyze(frames, durationMs = t, slowFactor = 1.0)
        assertEquals(0, result.swings.size)
    }
}
