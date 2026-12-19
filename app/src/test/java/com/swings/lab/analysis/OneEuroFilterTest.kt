package com.swings.lab.analysis

import com.swings.lab.detection.PoseFrame
import com.swings.lab.detection.PosePoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class OneEuroFilterTest {

    @Test
    fun `suppresses stationary jitter by more than 60 percent at 30fps`() {
        val filter = OneEuroFilter1D(minCutoff = 1.0f, beta = 0.08f)
        val rawErrors = mutableListOf<Float>()
        val filteredErrors = mutableListOf<Float>()

        for (i in 0 until 30) {
            val tMs = i * 33L
            val jitter = if (i % 2 == 0) 0.015f else -0.015f
            val raw = 0.50f + jitter
            val smoothed = filter.filter(raw, tMs)
            if (i >= 10) {
                rawErrors.add(abs(raw - 0.50f))
                filteredErrors.add(abs(smoothed - 0.50f))
            }
        }

        val rawMean = rawErrors.average().toFloat()
        val filteredMean = filteredErrors.average().toFloat()
        assertTrue(
            "Expected >60% jitter suppression, got rawMean=$rawMean, filteredMean=$filteredMean",
            filteredMean < rawMean * 0.40f
        )
    }

    @Test
    fun `tracks fast ramp velocity with low lag`() {
        val filter = OneEuroFilter1D(minCutoff = 1.8f, beta = 0.45f)
        var prevOut = -1f
        var lastOut = 0f
        var lastTarget = 0f

        for (i in 0..12) {
            val tMs = i * 33L
            val target = 0.20f + i * 0.05f // 0.20 -> 0.80 (~1.5 units/sec)
            val out = filter.filter(target, tMs)
            if (i > 0) {
                assertTrue("Expected monotonic ramp tracking at i=$i", out > prevOut)
            }
            prevOut = out
            lastOut = out
            lastTarget = target
        }

        assertTrue(
            "Expected low lag on fast ramp, got lag=${abs(lastTarget - lastOut)}",
            abs(lastTarget - lastOut) < 0.08f
        )
    }

    @Test
    fun `live pose stabilizer resets filter state after 4 consecutive nulls`() {
        val stabilizer = LivePoseStabilizer()
        val first = stabilizer.stabilize(
            PoseFrame(
                timestampMs = 1000L,
                leftShoulder = PosePoint(0.20f, 0.30f, 0.95f),
                leftWrist = PosePoint(0.20f, 0.50f, 0.95f)
            )
        )
        assertNotNull(first)
        assertEquals(0.20f, first!!.leftShoulder!!.x, 0.0001f)

        repeat(4) {
            assertNull(stabilizer.stabilize(null))
        }

        val afterReset = stabilizer.stabilize(
            PoseFrame(
                timestampMs = 1132L,
                leftShoulder = PosePoint(0.80f, 0.30f, 0.95f),
                leftWrist = PosePoint(0.80f, 0.50f, 0.95f)
            )
        )
        assertNotNull(afterReset)
        // Because state was reset after 4 nulls, new position snaps immediately without blending from 0.20f
        assertEquals(0.80f, afterReset!!.leftShoulder!!.x, 0.0001f)
        assertEquals(0.80f, afterReset.leftWrist!!.x, 0.0001f)
    }
}
