package com.swings.lab.detection

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MotionAnalyzerTest {

    @Test
    fun `transitions IDLE to READY to SWING_IN_PROGRESS and emits SwingMotionEvent`() {
        val analyzer = MotionAnalyzer(
            swingThreshold = 18f,
            stillThreshold = 4.5f,
            stillDurationMs = 300L,
            minSwingDurationMs = 200L,
            quietExitMs = 200L,
            cooldownMs = 1000L
        )

        // Stay still for 400ms -> READY
        assertEquals(SwingMotionState.IDLE, analyzer.update(1.5f, 0L).state)
        assertEquals(SwingMotionState.IDLE, analyzer.update(1.5f, 150L).state)
        assertEquals(SwingMotionState.READY, analyzer.update(1.5f, 350L).state)

        // Swing starts at 500ms, peaks at 700ms
        assertEquals(SwingMotionState.SWING_IN_PROGRESS, analyzer.update(22f, 500L).state)
        assertEquals(SwingMotionState.SWING_IN_PROGRESS, analyzer.update(48f, 700L).state)

        // Quiets down from 800ms -> 1050ms -> emits completed swing
        assertNull(analyzer.update(5f, 800L).completedSwing)
        val done = analyzer.update(4f, 1050L)
        assertNotNull(done.completedSwing)
        assertEquals(SwingMotionState.COOLDOWN, done.state)
        assertEquals(500L, done.completedSwing!!.startMs)
        assertEquals(700L, done.completedSwing!!.peakMs)
        assertEquals(48f, done.completedSwing!!.peakEnergy, 0.01f)
    }

    @Test
    fun `computeFrameDiffScore returns 0 for identical frames and detects distant golfer over sensor noise`() {
        val a = ByteArray(1000) { 50 }
        val b = ByteArray(1000) { 50 }
        assertEquals(0f, MotionAnalyzer.computeFrameDiffScore(a, b), 0.001f)

        // 1% mild sensor noise (diff = 15) stays well below stillThreshold (6f)
        val noise = ByteArray(1000) { 50 }
        for (i in 0 until 10) noise[i] = 65
        assertTrue(MotionAnalyzer.computeFrameDiffScore(a, noise) < 3f)

        // 5% distant golfer + club swing (diff = 35) exceeds swingThreshold (15f)
        val golfer = ByteArray(1000) { 50 }
        for (i in 0 until 50) golfer[i] = 85
        val golferScore = MotionAnalyzer.computeFrameDiffScore(a, golfer)
        assertTrue("Expected distant golfer score >= 15f, got $golferScore", golferScore >= 15f)
    }
}
