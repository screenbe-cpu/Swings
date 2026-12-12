package com.swings.lab.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CircularEncoderBufferTest {

    @Test
    fun `extractClip aligns start to preceding keyframe`() {
        val buffer = CircularEncoderBuffer(maxDurationUs = 10_000_000L)
        // Push frames at 100ms intervals; keyframes at 0s, 1s, 2s, 3s
        for (i in 0..35) {
            val pts = i * 100_000L
            val isKey = (i % 10 == 0)
            buffer.push(EncodedPacket(byteArrayOf(i.toByte()), pts, isKey))
        }

        // Request 1.5s to 2.5s -> should start at 1.0s keyframe (i = 10) up to 2.5s (i = 25)
        val clip = buffer.extractClip(startTargetUs = 1_500_000L, endTargetUs = 2_500_000L)
        assertTrue(clip.isNotEmpty())
        assertTrue(clip.first().isKeyFrame)
        assertEquals(1_000_000L, clip.first().ptsUs)
        assertEquals(2_500_000L, clip.last().ptsUs)
    }

    @Test
    fun `evicts old packets beyond maxDurationUs`() {
        val buffer = CircularEncoderBuffer(maxDurationUs = 2_000_000L)
        for (i in 0..40) {
            buffer.push(EncodedPacket(ByteArray(100), i * 100_000L, i % 10 == 0))
        }
        assertEquals(4_000_000L, buffer.latestPtsUs())
        assertTrue(buffer.packetCount() <= 22)
        assertTrue(buffer.bufferDurationSec() in 1.8..2.1)
    }

    @Test
    fun `computeScaledPtsUs scales duration and stays strictly monotonic`() {
        val packets = listOf(
            EncodedPacket(byteArrayOf(1), 1_000_000L, true),
            EncodedPacket(byteArrayOf(2), 1_008_333L, false),
            EncodedPacket(byteArrayOf(3), 1_016_666L, false)
        )
        // 120fps -> 30fps = 4.0x slow-mo
        val scaled = CircularEncoderBuffer.computeScaledPtsUs(packets, 4.0)
        assertEquals(0L, scaled[0])
        assertEquals(33_332L, scaled[1])
        assertEquals(66_664L, scaled[2])
        assertTrue(scaled[1] > scaled[0] && scaled[2] > scaled[1])
    }
}
