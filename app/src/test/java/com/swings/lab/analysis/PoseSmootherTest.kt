package com.swings.lab.analysis

import com.swings.lab.detection.PoseFrame
import com.swings.lab.detection.PosePoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class PoseSmootherTest {

    private fun frameWithLeg(
        tMs: Long,
        kneeX: Float,
        kneeY: Float,
        kneeConf: Float = 0.90f,
        wristX: Float = 0.40f,
        wristY: Float = 0.45f
    ): TimedPoseFrame {
        return TimedPoseFrame(
            videoTimeMs = tMs,
            frame = PoseFrame(
                timestampMs = tMs,
                leftShoulder = PosePoint(0.45f, 0.30f, 0.95f),
                rightShoulder = PosePoint(0.55f, 0.30f, 0.95f),
                leftHip = PosePoint(0.46f, 0.50f, 0.95f),
                rightHip = PosePoint(0.54f, 0.50f, 0.95f),
                leftWrist = PosePoint(wristX, wristY, 0.95f),
                rightWrist = PosePoint(wristX + 0.02f, wristY, 0.95f),
                leftKnee = PosePoint(kneeX, kneeY, kneeConf),
                rightKnee = PosePoint(0.54f, 0.68f, 0.92f),
                leftAnkle = PosePoint(0.46f, 0.85f, 0.92f),
                rightAnkle = PosePoint(0.54f, 0.85f, 0.92f)
            )
        )
    }

    @Test
    fun `drops low confidence leg point and interpolates smoothly from neighbors`() {
        val raw = listOf(
            frameWithLeg(0L, 0.46f, 0.68f, 0.92f),
            frameWithLeg(65L, 0.46f, 0.68f, 0.92f),
            frameWithLeg(130L, 0.62f, 0.54f, 0.40f), // occluded low-confidence glitch
            frameWithLeg(195L, 0.46f, 0.68f, 0.92f),
            frameWithLeg(260L, 0.46f, 0.68f, 0.92f)
        )

        val smoothed = PoseSmoother.smoothSequence(raw)
        val repaired = smoothed[2].frame.leftKnee
        assertNotNull(repaired)
        assertEquals(0.46f, repaired!!.x, 0.01f)
        assertEquals(0.68f, repaired.y, 0.01f)
    }

    @Test
    fun `rejects 1-frame and 2-frame occluded leg spikes even at high confidence`() {
        val singleSpike = listOf(
            frameWithLeg(0L, 0.46f, 0.68f, 0.90f),
            frameWithLeg(65L, 0.46f, 0.68f, 0.90f),
            frameWithLeg(130L, 0.30f, 0.80f, 0.85f), // 1-frame jump
            frameWithLeg(195L, 0.46f, 0.68f, 0.90f),
            frameWithLeg(260L, 0.46f, 0.68f, 0.90f)
        )
        val smoothedSingle = PoseSmoother.smoothSequence(singleSpike)
        assertEquals(0.46f, smoothedSingle[2].frame.leftKnee!!.x, 0.01f)
        assertEquals(0.68f, smoothedSingle[2].frame.leftKnee!!.y, 0.01f)

        val doubleSpike = listOf(
            frameWithLeg(0L, 0.46f, 0.68f, 0.90f),
            frameWithLeg(65L, 0.46f, 0.68f, 0.90f),
            frameWithLeg(130L, 0.31f, 0.82f, 0.85f), // 2-frame jump start
            frameWithLeg(195L, 0.32f, 0.81f, 0.85f), // 2-frame jump end
            frameWithLeg(260L, 0.46f, 0.68f, 0.90f),
            frameWithLeg(325L, 0.46f, 0.68f, 0.90f)
        )
        val smoothedDouble = PoseSmoother.smoothSequence(doubleSpike)
        assertEquals(0.46f, smoothedDouble[2].frame.leftKnee!!.x, 0.01f)
        assertEquals(0.68f, smoothedDouble[3].frame.leftKnee!!.y, 0.01f)
    }

    @Test
    fun `preserves continuous knee motion and keeps wrist coordinates crisp`() {
        val frames = listOf(
            frameWithLeg(0L, 0.42f, 0.68f, 0.92f, wristX = 0.20f, wristY = 0.20f),
            frameWithLeg(65L, 0.46f, 0.68f, 0.92f, wristX = 0.55f, wristY = 0.52f),
            frameWithLeg(130L, 0.50f, 0.68f, 0.92f, wristX = 0.72f, wristY = 0.30f)
        )

        val smoothed = PoseSmoother.smoothSequence(frames)
        // Continuous leg motion stays monotonic and close to center
        assertTrue(abs(smoothed[1].frame.leftKnee!!.x - 0.46f) < 0.01f)
        // Wrists are not blurred by 3-point smoothing
        assertEquals(0.55f, smoothed[1].frame.leftWrist!!.x, 0.0001f)
        assertEquals(0.52f, smoothed[1].frame.leftWrist!!.y, 0.0001f)
    }
}
