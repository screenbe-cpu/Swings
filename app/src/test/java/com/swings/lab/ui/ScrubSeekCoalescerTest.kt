package com.swings.lab.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ScrubSeekCoalescerTest {

    @Test
    fun `dispatches first seek immediately, coalesces rapid drags, and chains latest on ready`() {
        val c = ScrubSeekCoalescer(watchdogTimeoutMs = 180L, readySettleMs = 45L)

        // Initial seek dispatches immediately
        assertEquals(1000L, c.requestSeek(1000L, nowElapsedMs = 0L))

        // Rapid drag events while hardware decoder is in-flight are coalesced (no decode cancellation)
        assertNull(c.requestSeek(1050L, nowElapsedMs = 15L))
        assertNull(c.requestSeek(1120L, nowElapsedMs = 30L))
        assertNull(c.requestSeek(1250L, nowElapsedMs = 45L))

        // Once decoder finishes rendering frame 1000ms -> STATE_READY, latest target (1250ms) chains immediately
        assertEquals(1250L, c.onPlayerReady(nowElapsedMs = 55L))

        // No further pending targets -> next ready clears in-flight
        assertNull(c.onPlayerReady(nowElapsedMs = 95L))

        // Subsequent seek dispatches immediately again
        assertEquals(1400L, c.requestSeek(1400L, nowElapsedMs = 110L))
    }

    @Test
    fun `pollWatchdog dispatches pending seek when player stays ready or exceeds watchdog timeout`() {
        val c = ScrubSeekCoalescer(watchdogTimeoutMs = 180L, readySettleMs = 45L)

        assertEquals(2000L, c.requestSeek(2000L, nowElapsedMs = 100L))
        assertNull(c.requestSeek(2034L, nowElapsedMs = 110L))

        // Before readySettleMs (45ms): wait
        assertNull(c.pollWatchdog(isPlayerReady = true, nowElapsedMs = 130L))

        // After readySettleMs while player remained STATE_READY: dispatches coalesced target
        assertEquals(2034L, c.pollWatchdog(isPlayerReady = true, nowElapsedMs = 150L))

        // Even if player never fired STATE_READY, watchdog timeout recovers after 180ms
        assertNull(c.requestSeek(2100L, nowElapsedMs = 160L))
        assertNull(c.pollWatchdog(isPlayerReady = false, nowElapsedMs = 300L))
        assertEquals(2100L, c.pollWatchdog(isPlayerReady = false, nowElapsedMs = 340L))
    }

    @Test
    fun `flushFinal always returns exact resting timestamp on finger release`() {
        val c = ScrubSeekCoalescer()

        assertEquals(500L, c.requestSeek(500L, nowElapsedMs = 0L))
        assertNull(c.requestSeek(600L, nowElapsedMs = 20L))

        // Releasing finger always flushes the final target immediately
        assertEquals(640L, c.flushFinal(640L, nowElapsedMs = 28L))
        assertNull(c.onPlayerReady(nowElapsedMs = 70L))
    }
}
