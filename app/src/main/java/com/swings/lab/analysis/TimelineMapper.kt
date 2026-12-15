package com.swings.lab.analysis

import kotlin.math.abs
import kotlin.math.roundToLong

object TimelineMapper {

    /**
     * Maps a playback timestamp from ExoPlayer into the analyzed frame timeline.
     * Preserves 1:1 timestamps when durations match within 5%, and linearly scales
     * otherwise so slow-motion container metadata mismatches cannot desync overlays.
     */
    fun mapPlayerToAnalysisMs(
        playerPosMs: Long,
        playerDurationMs: Long,
        analysisDurationMs: Long
    ): Long {
        val clampedPos = playerPosMs.coerceAtLeast(0L)
        if (playerDurationMs <= 0L || analysisDurationMs <= 0L) {
            return clampedPos
        }
        val relDiff = abs(playerDurationMs - analysisDurationMs).toDouble() / analysisDurationMs.toDouble()
        if (relDiff <= 0.05) {
            return clampedPos.coerceIn(0L, analysisDurationMs)
        }
        val ratio = clampedPos.toDouble() / playerDurationMs.toDouble()
        return (ratio * analysisDurationMs.toDouble())
            .roundToLong()
            .coerceIn(0L, analysisDurationMs)
    }
}
