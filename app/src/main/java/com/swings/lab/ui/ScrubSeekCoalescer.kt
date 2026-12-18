package com.swings.lab.ui

/**
 * Coalesces high-frequency scrubbing seek requests so an in-flight EXACT hardware decode
 * finishes rendering its frame instead of being cancelled by back-to-back seekTo() calls.
 */
class ScrubSeekCoalescer(
    private val watchdogTimeoutMs: Long = 180L,
    private val readySettleMs: Long = 45L
) {
    private var inFlight: Boolean = false
    private var inFlightSinceMs: Long = 0L
    private var lastDispatchedTargetMs: Long = -1L
    private var pendingTargetMs: Long = -1L

    fun requestSeek(targetMs: Long, nowElapsedMs: Long): Long? {
        val clamped = targetMs.coerceAtLeast(0L)
        if (clamped == lastDispatchedTargetMs && pendingTargetMs < 0L) {
            return null
        }
        if (!inFlight || (nowElapsedMs - inFlightSinceMs) >= watchdogTimeoutMs) {
            inFlight = true
            inFlightSinceMs = nowElapsedMs
            lastDispatchedTargetMs = clamped
            pendingTargetMs = -1L
            return clamped
        }
        pendingTargetMs = clamped
        return null
    }

    fun onPlayerReady(nowElapsedMs: Long): Long? {
        if (pendingTargetMs >= 0L && pendingTargetMs != lastDispatchedTargetMs) {
            val next = pendingTargetMs
            pendingTargetMs = -1L
            inFlight = true
            inFlightSinceMs = nowElapsedMs
            lastDispatchedTargetMs = next
            return next
        }
        pendingTargetMs = -1L
        inFlight = false
        return null
    }

    fun pollWatchdog(isPlayerReady: Boolean, nowElapsedMs: Long): Long? {
        if (!inFlight) return null
        val elapsed = nowElapsedMs - inFlightSinceMs
        if (pendingTargetMs >= 0L) {
            if ((isPlayerReady && elapsed >= readySettleMs) || elapsed >= watchdogTimeoutMs) {
                return onPlayerReady(nowElapsedMs)
            }
        } else if (isPlayerReady && elapsed >= readySettleMs) {
            inFlight = false
        }
        return null
    }

    fun flushFinal(targetMs: Long, nowElapsedMs: Long): Long {
        val clamped = targetMs.coerceAtLeast(0L)
        pendingTargetMs = -1L
        inFlight = true
        inFlightSinceMs = nowElapsedMs
        lastDispatchedTargetMs = clamped
        return clamped
    }

    fun reset() {
        inFlight = false
        inFlightSinceMs = 0L
        lastDispatchedTargetMs = -1L
        pendingTargetMs = -1L
    }
}
