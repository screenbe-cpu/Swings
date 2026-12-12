package com.swings.lab.detection

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class SwingClassifierTest {

    @Test
    fun `classifies as REAL_SHOT when audio impact occurs within swing window`() {
        val motion = SwingMotionEvent(startMs = 1000L, peakMs = 1350L, endMs = 1600L, peakEnergy = 45f)
        val impacts = listOf(
            AudioImpactEvent(timestampMs = 1380L, score = 62f)
        )
        val classified = SwingClassifier.classify(motion, impacts, audioThreshold = 35f)
        assertEquals(SwingType.REAL_SHOT, classified.type)
        assertNotNull(classified.matchedImpact)
    }

    @Test
    fun `classifies as PRACTICE_SWING when no impact exceeds threshold`() {
        val motion = SwingMotionEvent(startMs = 1000L, peakMs = 1350L, endMs = 1600L, peakEnergy = 40f)
        val impacts = listOf(
            AudioImpactEvent(timestampMs = 1380L, score = 20f),
            AudioImpactEvent(timestampMs = 5000L, score = 80f)
        )
        val classified = SwingClassifier.classify(motion, impacts, audioThreshold = 35f)
        assertEquals(SwingType.PRACTICE_SWING, classified.type)
        assertNull(classified.matchedImpact)
    }
}
