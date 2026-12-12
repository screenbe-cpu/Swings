package com.swings.lab.detection

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ImpactAudioDetectorTest {

    @Test
    fun `quiet noise produces low score without impact event`() {
        val processor = ImpactAudioProcessor()
        val quiet = ShortArray(1024) { if (it % 2 == 0) 60 else -60 }
        val result = processor.processChunk(quiet, quiet.size, 1000L)
        assertTrue(result.score < 12f)
        assertNull(result.event)
    }

    @Test
    fun `sharp transient crack produces high score and impact event`() {
        val processor = ImpactAudioProcessor()
        val quiet = ShortArray(1024) { 20 }
        processor.processChunk(quiet, quiet.size, 1000L)

        val crack = ShortArray(1024) { 20 }
        crack[400] = 18_000
        crack[401] = -16_000
        val result = processor.processChunk(crack, crack.size, 1250L)
        assertTrue("Expected score > 35, got ${result.score}", result.score > 35f)
        assertNotNull(result.event)
    }
}
