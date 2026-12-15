package com.swings.lab.analysis

import com.swings.lab.detection.PoseFrame
import com.swings.lab.detection.PosePoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class PoseInterpolatorTest {

    @Test
    fun `linearly interpolates midpoint between two timed poses`() {
        val frames = listOf(
            TimedPoseFrame(1000L, PoseFrame(1000L, leftWrist = PosePoint(0.2f, 0.4f, 0.9f))),
            TimedPoseFrame(1400L, PoseFrame(1400L, leftWrist = PosePoint(0.6f, 0.8f, 0.9f)))
        )

        val mid = PoseInterpolator.interpolateAt(frames, 1200L)
        assertNotNull(mid)
        assertEquals(0.4f, mid!!.leftWrist!!.x, 0.001f)
        assertEquals(0.6f, mid.leftWrist!!.y, 0.001f)
    }

    @Test
    fun `holds at edges within edgeHoldMs and returns null past maxGapMs`() {
        val frames = listOf(
            TimedPoseFrame(500L, PoseFrame(500L, leftWrist = PosePoint(0.3f, 0.5f, 0.9f))),
            TimedPoseFrame(2500L, PoseFrame(2500L, leftWrist = PosePoint(0.7f, 0.5f, 0.9f)))
        )

        assertNotNull(PoseInterpolator.interpolateAt(frames, 200L))
        assertNull(PoseInterpolator.interpolateAt(frames, 0L))
        assertNull(PoseInterpolator.interpolateAt(frames, 1500L)) // 1000ms away from both (> 450ms edgeHold, span > 900ms)
    }
}
