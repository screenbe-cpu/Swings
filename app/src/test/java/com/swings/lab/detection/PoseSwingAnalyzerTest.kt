package com.swings.lab.detection

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class PoseSwingAnalyzerTest {

    private fun makePose(
        timestampMs: Long,
        relWristX: Float,
        relWristY: Float,
        camOffsetX: Float = 0f,
        camOffsetY: Float = 0f
    ): PoseFrame {
        val torso = 0.16f
        val sx = 0.50f + camOffsetX
        val sy = 0.35f + camOffsetY
        val hx = sx
        val hy = sy + torso
        val wx = sx + relWristX * torso
        val wy = sy + relWristY * torso

        return PoseFrame(
            timestampMs = timestampMs,
            leftShoulder = PosePoint(sx - 0.04f, sy, 0.95f),
            rightShoulder = PosePoint(sx + 0.04f, sy, 0.95f),
            leftHip = PosePoint(hx - 0.03f, hy, 0.95f),
            rightHip = PosePoint(hx + 0.03f, hy, 0.95f),
            leftWrist = PosePoint(wx, wy, 0.95f),
            rightWrist = PosePoint(wx + 0.01f, wy, 0.95f)
        )
    }

    @Test
    fun `empty frame sequence stays NO_PERSON`() {
        val analyzer = PoseSwingAnalyzer()
        repeat(5) {
            val upd = analyzer.update(null)
            assertFalse(upd.hasPerson)
            assertNull(upd.completedSwing)
        }
        assertEquals(PoseSwingState.NO_PERSON, analyzer.state)
    }

    @Test
    fun `rejects small waggle despite address hold`() {
        val analyzer = PoseSwingAnalyzer()
        var t = 0L
        repeat(8) {
            analyzer.update(makePose(t, 0f, 0.90f))
            t += 100L
        }
        assertEquals(PoseSwingState.ADDRESS_READY, analyzer.state)

        val waggle = listOf(-0.20f to 0.85f, -0.30f to 0.82f, -0.10f to 0.88f, 0.0f to 0.90f)
        for ((wx, wy) in waggle) {
            assertNull(analyzer.update(makePose(t, wx, wy)).completedSwing)
            t += 100L
        }
        repeat(10) {
            assertNull(analyzer.update(makePose(t, 0f, 0.90f)).completedSwing)
            t += 100L
        }
    }

    @Test
    fun `detects full distant golf swing even with mild camera tremor`() {
        val analyzer = PoseSwingAnalyzer()
        var t = 0L

        val jitter = floatArrayOf(-0.02f, 0.015f, -0.01f, 0.02f, -0.015f, 0.01f, 0f, -0.01f)
        for (j in jitter) {
            analyzer.update(makePose(t, 0f, 0.90f, camOffsetX = j, camOffsetY = j * 0.5f))
            t += 100L
        }
        assertEquals(PoseSwingState.ADDRESS_READY, analyzer.state)

        val swingPath = listOf(
            -0.35f to 0.65f,
            -0.65f to 0.15f,
            -0.80f to -0.35f,
            -0.45f to 0.35f,
            0.15f to 0.80f,
            0.65f to 0.10f,
            0.85f to -0.30f
        )
        var detected: PoseSwingEvent? = null
        for ((wx, wy) in swingPath) {
            val upd = analyzer.update(makePose(t, wx, wy))
            if (upd.completedSwing != null) detected = upd.completedSwing
            t += 80L
        }

        repeat(9) {
            val upd = analyzer.update(makePose(t, 0.85f, -0.30f))
            if (upd.completedSwing != null) detected = upd.completedSwing
            t += 100L
        }

        assertNotNull("Expected full golf swing to be detected", detected)
        assertTrue(detected!!.peakHandSpeed >= 2.6f)
        assertTrue(detected!!.maxExcursion >= 0.70f)
    }

    @Test
    fun `does not cut off during 1 second pause at top of backswing`() {
        val analyzer = PoseSwingAnalyzer()
        var t = 0L
        repeat(8) {
            analyzer.update(makePose(t, 0f, 0.90f))
            t += 100L
        }
        assertEquals(PoseSwingState.ADDRESS_READY, analyzer.state)

        for ((wx, wy) in listOf(-0.35f to 0.65f, -0.65f to 0.15f, -0.80f to -0.35f)) {
            analyzer.update(makePose(t, wx, wy))
            t += 100L
        }
        assertEquals(PoseSwingState.BACKSWING, analyzer.state)

        // Pause at top for 1.0s: must stay in BACKSWING and NOT emit premature clip
        repeat(10) {
            val pauseUpd = analyzer.update(makePose(t, -0.80f, -0.35f))
            assertEquals(PoseSwingState.BACKSWING, pauseUpd.state)
            assertNull(pauseUpd.completedSwing)
            t += 100L
        }

        var detected: PoseSwingEvent? = null
        for ((wx, wy) in listOf(-0.45f to 0.35f, 0.15f to 0.80f, 0.65f to 0.10f, 0.85f to -0.30f)) {
            val upd = analyzer.update(makePose(t, wx, wy))
            if (upd.completedSwing != null) detected = upd.completedSwing
            t += 80L
        }
        repeat(9) {
            val upd = analyzer.update(makePose(t, 0.85f, -0.30f))
            if (upd.completedSwing != null) detected = upd.completedSwing
            t += 100L
        }

        assertNotNull("Expected swing with top pause to complete after finish", detected)
        assertTrue((detected!!.endMs - detected!!.startMs) >= 1800L)
    }

    @Test
    fun `captures slow 4_2 second full-tempo rehearsal swing without premature timeout`() {
        val analyzer = PoseSwingAnalyzer()
        var t = 0L
        repeat(8) {
            analyzer.update(makePose(t, 0f, 0.90f))
            t += 100L
        }

        // Slow backswing over 1.8s
        for (i in 1..18) {
            val f = i / 18f
            val upd = analyzer.update(makePose(t, -0.80f * f, 0.90f - 1.25f * f))
            assertNull("Must not cut off during slow backswing", upd.completedSwing)
            t += 100L
        }

        // Slow downswing + follow-through over 2.2s
        var detected: PoseSwingEvent? = null
        for (i in 1..22) {
            val f = i / 22f
            val rx = -0.80f + 1.65f * f
            val ry = -0.35f + 1.25f * sin(PI * f).toFloat()
            val upd = analyzer.update(makePose(t, rx, ry))
            if (upd.completedSwing != null) detected = upd.completedSwing
            t += 100L
        }

        repeat(9) {
            val upd = analyzer.update(makePose(t, 0.85f, -0.35f))
            if (upd.completedSwing != null) detected = upd.completedSwing
            t += 100L
        }

        assertNotNull("Expected slow 4.2s rehearsal swing to be captured", detected)
        assertTrue((detected!!.endMs - detected!!.startMs) > 3500L)
    }

    @Test
    fun `aborts abandoned backswing if golfer freezes at top over 2_5s without downswing`() {
        val analyzer = PoseSwingAnalyzer()
        var t = 0L
        repeat(8) {
            analyzer.update(makePose(t, 0f, 0.90f))
            t += 100L
        }
        for ((wx, wy) in listOf(-0.35f to 0.65f, -0.65f to 0.15f, -0.80f to -0.35f)) {
            analyzer.update(makePose(t, wx, wy))
            t += 100L
        }

        repeat(28) {
            val upd = analyzer.update(makePose(t, -0.80f, -0.35f))
            assertNull(upd.completedSwing)
            t += 100L
        }
        assertEquals(PoseSwingState.TRACKING, analyzer.state)
    }

    @Test
    fun `detects distant tee-box golfer with small torso height 0_04f`() {
        val analyzer = PoseSwingAnalyzer()
        fun distantPose(timestampMs: Long, relWristX: Float, relWristY: Float): PoseFrame {
            val torso = 0.04f
            val sx = 0.50f
            val sy = 0.42f
            return PoseFrame(
                timestampMs = timestampMs,
                leftShoulder = PosePoint(sx - 0.012f, sy, 0.90f),
                rightShoulder = PosePoint(sx + 0.012f, sy, 0.90f),
                leftHip = PosePoint(sx - 0.01f, sy + torso, 0.90f),
                rightHip = PosePoint(sx + 0.01f, sy + torso, 0.90f),
                leftWrist = PosePoint(sx + relWristX * torso, sy + relWristY * torso, 0.90f),
                rightWrist = PosePoint(sx + relWristX * torso, sy + relWristY * torso, 0.90f)
            )
        }

        var t = 0L
        repeat(8) {
            analyzer.update(distantPose(t, 0f, 0.90f))
            t += 100L
        }
        assertEquals(PoseSwingState.ADDRESS_READY, analyzer.state)

        var detected: PoseSwingEvent? = null
        val swingPath = listOf(
            -0.35f to 0.65f,
            -0.65f to 0.15f,
            -0.80f to -0.35f,
            -0.45f to 0.35f,
            0.15f to 0.80f,
            0.65f to 0.10f,
            0.85f to -0.30f
        )
        for ((wx, wy) in swingPath) {
            val upd = analyzer.update(distantPose(t, wx, wy))
            if (upd.completedSwing != null) detected = upd.completedSwing
            t += 80L
        }
        repeat(9) {
            val upd = analyzer.update(distantPose(t, 0.85f, -0.30f))
            if (upd.completedSwing != null) detected = upd.completedSwing
            t += 100L
        }
        assertNotNull("Expected distant golfer swing (torso=0.04) to be detected", detected)
    }

    @Test
    fun `salvages swing when camera pans away immediately after follow-through`() {
        val analyzer = PoseSwingAnalyzer()
        var t = 0L
        repeat(8) {
            analyzer.update(makePose(t, 0f, 0.90f))
            t += 100L
        }
        assertEquals(PoseSwingState.ADDRESS_READY, analyzer.state)

        var detected: PoseSwingEvent? = null
        val swingPath = listOf(
            -0.35f to 0.65f,
            -0.65f to 0.15f,
            -0.80f to -0.35f,
            -0.45f to 0.35f,
            0.15f to 0.80f,
            0.65f to 0.10f,
            0.85f to -0.30f
        )
        for ((wx, wy) in swingPath) {
            val upd = analyzer.update(makePose(t, wx, wy))
            if (upd.completedSwing != null) detected = upd.completedSwing
            t += 80L
        }

        // Camera pans away immediately: golfer disappears for 4 frames with no finish hold
        repeat(4) {
            val upd = analyzer.update(PoseFrame(timestampMs = t))
            if (upd.completedSwing != null) detected = upd.completedSwing
            t += 100L
        }
        assertNotNull("Expected swing to be salvaged before reset when camera pans away", detected)
    }

    @Test
    fun `detects behind-right occluded impact via cross-body horizontal reversal`() {
        val analyzer = PoseSwingAnalyzer()
        var t = 0L
        repeat(8) {
            analyzer.update(makePose(t, 0f, 0.90f))
            t += 100L
        }
        assertEquals(PoseSwingState.ADDRESS_READY, analyzer.state)

        for ((wx, wy) in listOf(-0.35f to 0.65f, -0.65f to 0.15f, -0.80f to -0.35f, -0.82f to -0.40f)) {
            analyzer.update(makePose(t, wx, wy))
            t += 100L
        }
        assertEquals(PoseSwingState.BACKSWING, analyzer.state)

        // Low-swing/impact frames occluded; hands reappear horizontally across body with < 0.18 drop
        var detected: PoseSwingEvent? = null
        val occludedFollow = listOf(0.65f to -0.25f, 0.85f to -0.30f)
        for ((wx, wy) in occludedFollow) {
            val upd = analyzer.update(makePose(t, wx, wy))
            if (upd.completedSwing != null) detected = upd.completedSwing
            t += 80L
        }
        repeat(9) {
            val upd = analyzer.update(makePose(t, 0.85f, -0.30f))
            if (upd.completedSwing != null) detected = upd.completedSwing
            t += 100L
        }

        assertNotNull("Expected occluded impact swing to be detected via cross-body reversal", detected)
    }
}
